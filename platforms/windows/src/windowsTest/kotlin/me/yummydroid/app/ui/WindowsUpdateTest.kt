package me.yummydroid.app.ui

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Path
import java.security.MessageDigest
import java.util.Base64
import java.util.HexFormat
import java.util.concurrent.TimeUnit
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import me.yummydroid.app.data.AppUpdateInfo
import me.yummydroid.app.data.HttpRequestPolicy
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.asResponseBody
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.rules.TemporaryFolder

class WindowsUpdateTest {
    @get:Rule val temporary = TemporaryFolder()
    private val root by lazy {
        temporary.newFolder("Приложение [1] и файлы").apply {
            for ((file, content) in image("1.0.0")) {
                resolve(file).apply { parentFile.mkdirs() }.writeText(content)
            }
            resolve("личный файл.txt").writeText("keep")
        }
    }
    private val requests = mutableListOf<Request>()
    private val stages: List<File>
        get() = root.listFiles().orEmpty().filter { it.name.startsWith(".yd-") }

    private val launcher get() = root.resolve("YummyDroid.exe").toPath()

    @Test
    fun packagedRetryRechecksTheInstalledVersionAfterNetworkLoss() = runBlocking {
        val offer = release(zip(image()))
        val progress = mutableListOf<Int>()
        val offline = object : HttpRequestPolicy() {
            override fun beforeRequest(): Unit = throw IOException("offline")
            override fun onResponse(statusCode: Int) = error("No request should leave the test")
        }
        withContext(offline) {
            withProperty("os.arch", "amd64") {
                withProperty("jpackage.app-path", launcher.toString()) {
                    withProperty("jpackage.app-version", "1.0.0") {
                        assertFailsWith<IOException> { prepareWindowsUpdate(offer) { progress.add(it) } }
                    }
                    assertEquals(listOf(0), progress)
                    assertTrue(stages.isEmpty())
                    withProperty("jpackage.app-version", "2.0.0") {
                        assertFailsWith<IllegalArgumentException> { prepareWindowsUpdate(offer) { progress.add(it) } }
                    }
                    assertEquals(listOf(0), progress)
                    assertTrue(stages.isEmpty())
                }
            }
        }
    }

    @Test
    fun truncatedStreamCanBeRetriedButAnIncompleteStagedImageCannotRestart() = runBlocking {
        val bytes = zip(image())
        val offer = release(bytes)
        val progress = mutableListOf<Int>()
        var attempts = 0
        val client = OkHttpClient.Builder().followRedirects(false).addInterceptor { chain ->
            val payload = if (++attempts == 1) bytes.copyOf(bytes.size / 2) else bytes
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(200).message("fixture").body(Buffer().write(payload).asResponseBody()).build()
        }.build()
        suspend fun prepare() = stageWindowsUpdate(offer, launcher, "1.0.0", client) { progress.add(it) }

        assertFailsWith<IllegalStateException> { prepare() }
        assertTrue(progress.last() in 1..99)
        assertTrue(stages.isEmpty())
        progress.clear()
        val prepared = prepare()
        prepared.use {
            assertEquals(2, attempts)
            assertEquals(0, progress.first())
            assertEquals(100, progress.last())
            val stage = stages.single()
            val replacement = stage.resolve("YummyDroid")
            checkWindowsImage(replacement.toPath(), "2.0.0")
            assertTrue(replacement.resolve("app/client-player.jar").delete())
            assertFailsWith<IllegalStateException> { it.installOnExit() }
            assertTrue(stage.isDirectory)
            assertFalse(stage.resolve("ready").exists())
        }
        assertTrue(stages.isEmpty())
        assertFailsWith<IllegalStateException> { prepared.installOnExit() }
        checkWindowsImage(root.toPath(), "1.0.0")
        assertEquals("1.0.0", launcher.toFile().readText())
    }

    private inline fun withProperty(name: String, value: String, block: () -> Unit) {
        val previous = System.setProperty(name, value)
        try {
            block()
        } finally {
            if (previous == null) System.clearProperty(name) else System.setProperty(name, previous)
        }
    }

    @Test
    fun signedRedirectAndDotNetArchivePrepareWithoutReplacingAnythingUntilConfirmed() = runBlocking {
        val progress = mutableListOf<Int>()
        val bytes = zip(image(), separator = '\\')
        prepare(bytes, redirect = "https://release-assets.githubusercontent.com/path?token=a") {
            progress.add(it)
        }.use {
            assertEquals(listOf("github.com", "release-assets.githubusercontent.com"), requests.map { it.url.host })
            assertTrue(requests.all { it.header("Authorization") == null && it.header("Cookie") == null })
            assertEquals(0, progress.first())
            assertEquals(100, progress.last())
            assertEquals(progress.distinct().sorted(), progress)
            val stage = stages.single()
            checkWindowsImage(stage.resolve("YummyDroid").toPath(), "2.0.0")
            assertFalse(stage.resolve("update.zip").exists())
            checkWindowsImage(root.toPath(), "1.0.0")
        }
        assertTrue(stages.isEmpty())
    }

    @Test
    fun unpackingHandlesImplicitParentsAndLateDirectoryEntriesPerArchive() = runBlocking {
        val files = linkedMapOf(
            "app/assets/icons/first.png" to "first",
            "app/assets/" to "",
            "app/assets/empty/" to "",
            "app/assets/icons/" to "",
            "app/assets/icons/second.png" to "second",
        )
        val bytes = zip(files + image())
        repeat(2) {
            prepare(bytes).use {
                val assets = stages.single().resolve("YummyDroid/app/assets")
                assertEquals("first", assets.resolve("icons/first.png").readText())
                assertEquals("second", assets.resolve("icons/second.png").readText())
                assertTrue(assets.resolve("empty").isDirectory)
            }
        }
        assertTrue(stages.isEmpty())
    }

    @Test
    fun cachedDirectoriesStillRejectAliasesAndNonemptyDirectoryEntries() = runBlocking {
        val files = image() + ("app/" to "")
        assertFailsWith<IllegalArgumentException> { prepare(zip(files + ("app\\" to ""))) }
        assertFailsWith<IllegalArgumentException> { prepare(zip(files + ("app/" to "payload"))) }
        assertTrue(stages.isEmpty())
    }

    @Test
    fun rejectsUntrustedAndIncompleteMetadataBeforeAnyRequest() = runBlocking {
        val bytes = zip(image())
        val info = release(bytes)
        for (invalid in listOf(
            info.copy(apkUrl = info.apkUrl.replace("github.com", "github.com.example")),
            info.copy(version = "v1.0.0", apkUrl = info.apkUrl.replace("2.0.0", "1.0.0")),
            info.copy(prerelease = true), info.copy(apkSize = null), info.copy(apkSize = Long.MAX_VALUE),
            info.copy(apkSha256 = null), info.copy(apkSha256 = "bad"),
        )) {
            assertFailsWith<IllegalArgumentException> { prepare(bytes, invalid) }
        }
        assertTrue(requests.isEmpty())
        assertTrue(stages.isEmpty())
    }

    @Test
    fun deniesForeignAndInsecureRedirectsAndInvalidBodies() = runBlocking {
        val bytes = zip(image())
        val asset = "release-assets.githubusercontent.com"
        for (url in listOf("https://$asset.evil/a", "http://$asset/a", "https://user@$asset/a", "https://$asset:80/a")) {
            assertFailsWith<IllegalArgumentException> { prepare(bytes, redirect = url) }
        }
        assertTrue(requests.all { it.url.host == "github.com" })
        val info = release(bytes)
        assertFailsWith<IllegalStateException> { prepare(bytes, info.copy(apkSize = bytes.size + 1L)) }
        assertFailsWith<IllegalStateException> { prepare(bytes, info.copy(apkSha256 = "0".repeat(64))) }
        assertTrue(stages.isEmpty())
    }

    @Test
    fun replacingTheInstalledClientBeforeRestartInvalidatesThePendingUpdate() = runBlocking {
        prepare(zip(image())).use { prepared ->
            val stage = stages.single()
            for ((file, content) in image("3.0.0")) root.resolve(file).writeText(content)
            assertFailsWith<IllegalStateException> { prepared.installOnExit() }
            assertFalse(stage.resolve("ready").exists())
            checkWindowsImage(stage.resolve("YummyDroid").toPath(), "2.0.0")
        }
        assertTrue(stages.isEmpty())
        checkWindowsImage(root.toPath(), "3.0.0")
        assertEquals("3.0.0", launcher.toFile().readText())
    }

    @Test
    fun anIncompleteImageNeverReportsOneHundredPercent() = runBlocking {
        val progress = mutableListOf<Int>()
        val incomplete = zip(image() - "app/client-player.jar")
        assertFails { prepare(incomplete) { progress.add(it) } }
        assertEquals(99, progress.last())
        assertTrue(stages.isEmpty())
        checkWindowsImage(root.toPath(), "1.0.0")
    }

    @Test
    fun rejectsTraversalAliasesAndIncompleteOrWrongImages() = runBlocking {
        for (path in listOf("../outside", "app/../../outside", "app/..\\..\\outside", "app/C:/file",
            "app/nul.jar", "app/DESKTOP.jar", "app/a:stream", "app/.. /escape", "unknown/file")) {
            assertFails { prepare(zip(image() + (path to "unsafe"))) }
        }
        assertFails { prepare(zip(image() - "vlc/libvlc.dll")) }
        assertFails { prepare(zip(image() - "vlc/plugins/audio_output/libdirectsound_plugin.dll")) }
        assertFails { prepare(zip(image() - "app/libheif.dll")) }
        assertFails { prepare(zip(image() - "app/YummyWebView.dll")) }
        assertFails { prepare(zip(image("3.0.0"))) }
        assertFalse(root.resolve("outside").exists())
        assertTrue(stages.isEmpty())
    }

    @Test
    fun rejectsOversizedAndUnderreportedEntriesWithoutExpandingLargeFixtures() = runBlocking {
        for (size in listOf(Int.MAX_VALUE, 1)) {
            val bytes = zip(image())
            // In this comment-free ZIP the last six bytes give the central directory offset and comment length.
            val fields = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            val central = fields.getInt(bytes.size - 6)
            fields.putInt(central + 24, size)
            assertFailsWith<IllegalArgumentException> { prepare(bytes) }
            assertTrue(stages.isEmpty())
        }
    }

    @Test
    fun cancellationDuringTransferAndAfterVerificationRemovesStaging() = runBlocking {
        for (cancelAt in listOf(99, 100)) {
            assertFailsWith<CancellationException> {
                coroutineScope {
                    prepare(zip(image())) { if (it == cancelAt) cancel() }
                }
            }
            assertTrue(stages.isEmpty())
        }
    }

    @Test
    fun aPreviousReadyMarkerCannotAuthorizeARestart() = runBlocking {
        prepare(zip(image())).use { prepared ->
            val marker = stages.single().resolve("ready")
            marker.writeText("stale")
            assertFailsWith<IllegalStateException> { prepared.installOnExit() }
            assertEquals("stale", marker.readText())
            assertTrue(marker.delete())
            assertTrue(marker.mkdir())
            assertFailsWith<IllegalStateException> { prepared.installOnExit() }
        }
        assertTrue(stages.isEmpty())
        checkWindowsImage(root.toPath(), "1.0.0")
    }

    @Test
    fun helperConfirmsOnlyAfterOpeningTheCurrentProcess() {
        assumeTrue(System.getProperty("os.name").startsWith("Windows"))
        val blocker = temporary.newFile("blocked")
        blocker.writeText("keep")
        assertFailsWith<IllegalStateException> { launchWindowsUpdateHelper(blocker.toPath()) }
        assertEquals("keep", blocker.readText())

        val stage = temporary.newFolder("stage")
        val helper = launchWindowsUpdateHelper(stage.toPath())
        try {
            assertTrue(helper.isAlive)
            assertTrue(stage.resolve("ready").isFile)
            assertFalse(stage.resolve("backup").exists())
        } finally {
            helper.destroyForcibly()
            assertTrue(helper.waitFor(10, java.util.concurrent.TimeUnit.SECONDS))
        }
    }

    @Test
    fun helperRestoresOriginalOnBackupMoveOrStartupFailureAndKeepsCleanExit() = runBlocking {
        assumeTrue(System.getProperty("os.name").startsWith("Windows"))
        checkHelperInstall(listOf("1.0.0")) { stage ->
            stage.resolve("backup").writeText("blocked")
        }
        checkHelperInstall(listOf("1.0.0")) { stage ->
            check(stage.resolve("YummyDroid/vlc").renameTo(stage.resolve("missing-vlc")))
        }
        checkHelperInstall(listOf("2.0.0", "1.0.0"), failStartup = true)
        checkHelperInstall(listOf("2.0.0"))
    }

    private suspend fun checkHelperInstall(
        expectedLaunches: List<String>, failStartup: Boolean = false, changeStage: (File) -> Unit = {},
    ) {
        prepare(zip(image())).use {
            val stage = stages.single()
            changeStage(stage)
            val launches = root.resolve("restart.txt")
            launches.writeText("")
            runHelperWithProcess(stage, failStartup)
            for ((file, content) in image(expectedLaunches.last())) {
                assertEquals(content, root.resolve(file).readText(), file)
            }
            assertEquals(expectedLaunches, launches.readLines())
            assertEquals("keep", root.resolve("личный файл.txt").readText())
            assertFalse(stage.exists())
        }
    }

    private fun runHelperWithProcess(stage: File, failStartup: Boolean) {
        val script = checkNotNull(javaClass.getResourceAsStream("/WindowsUpdate.ps1")).bufferedReader().use {
            it.readText() + $$"""

                Install-YummyDroidImage $env:YD_TEST_STAGE {
                    param($root)
                    $value = [IO.File]::ReadAllText([IO.Path]::Combine($root, 'YummyDroid.exe'))
                    [IO.File]::AppendAllText([IO.Path]::Combine($root, 'restart.txt'), $value + [Environment]::NewLine)
                    $code = if ($env:YD_FAIL_START -eq 'true' -and $value -eq '2.0.0') { 23 } else { 0 }
                    $start = [Diagnostics.ProcessStartInfo]::new([IO.Path]::Combine($PSHOME, 'powershell.exe'))
                    $start.Arguments = "-NoLogo -NoProfile -NonInteractive -WindowStyle Hidden -Command exit $code"
                    $start.UseShellExecute = $false
                    $start.CreateNoWindow = $true
                    [Diagnostics.Process]::Start($start)
                }
            """
        }
        val encoded = Base64.getEncoder().encodeToString(script.toByteArray(Charsets.UTF_16LE))
        val shell = Path.of(System.getenv("SystemRoot"), "System32", "WindowsPowerShell", "v1.0", "powershell.exe")
        val child = ProcessBuilder(
            shell.toString(), "-NoProfile", "-NonInteractive", "-WindowStyle", "Hidden", "-EncodedCommand", encoded,
        ).apply {
            environment()["YD_TEST_STAGE"] = stage.absolutePath
            environment()["YD_FAIL_START"] = failStartup.toString()
            redirectErrorStream(true)
        }.start()
        try {
            check(child.waitFor(20, TimeUnit.SECONDS))
            assertEquals(0, child.exitValue(), child.inputStream.bufferedReader().readText())
        } finally {
            if (child.isAlive) child.destroyForcibly()
        }
    }

    private suspend fun prepare(
        bytes: ByteArray,
        info: AppUpdateInfo = release(bytes),
        redirect: String? = null,
        progress: (Int) -> Unit = {},
    ): PreparedWindowsUpdate {
        val client = OkHttpClient.Builder().followRedirects(false).addInterceptor { chain ->
            val request = chain.request()
            requests.add(request)
            val response = Response.Builder().request(request).protocol(Protocol.HTTP_1_1).message("fixture")
            if (redirect != null && request.url.host == "github.com") {
                response.code(302).header("Location", redirect).body(ByteArray(0).toResponseBody()).build()
            } else {
                response.code(200).body(bytes.toResponseBody()).build()
            }
        }.build()
        return stageWindowsUpdate(info, root.resolve("YummyDroid.exe").toPath(), "1.0.0", client, progress)
    }

    private fun release(bytes: ByteArray) = AppUpdateInfo(
        version = "v2.0.0", title = "", body = "", pageUrl = "", publishedAt = "",
        apkUrl = "https://github.com/saltek1995/YummyDroid/releases/download/v2.0.0/YummyDroid-2.0.0-Windows-x64.zip",
        apkSize = bytes.size.toLong(),
        apkSha256 = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes)),
    )

    private fun image(version: String = "2.0.0") = listOf(
        "YummyDroid.exe", "app/desktop.jar", "app/client-data.jar", "app/client-player.jar",
        "app/libheif.dll", "app/YummyWebView.dll", "runtime/bin/server/jvm.dll", "vlc/libvlc.dll", "vlc/libvlccore.dll",
        "vlc/plugins/video_output/libvmem_plugin.dll", "vlc/plugins/audio_output/libdirectsound_plugin.dll",
    ).associateWith { version } + ("app/YummyDroid.cfg" to
        "app.mainclass=me.yummydroid.app.ui.DesktopMainKt\njava-options=-Djpackage.app-version=$version\n")

    private fun zip(files: Map<String, String>, separator: Char = '/'): ByteArray {
        val bytes = ByteArrayOutputStream()
        ZipOutputStream(bytes).use { zip ->
            for ((path, contents) in files) {
                zip.putNextEntry(ZipEntry("YummyDroid/$path".replace('/', separator)))
                zip.write(contents.encodeToByteArray())
                zip.closeEntry()
            }
        }
        return bytes.toByteArray()
    }
}
