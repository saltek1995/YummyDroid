package me.yummydroid.app.ui

import java.io.ByteArrayOutputStream
import java.io.File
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
import me.yummydroid.app.data.AppUpdateInfo
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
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
    fun cancellationDuringTransferAndBeforeUnpackingRemovesStaging() = runBlocking {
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
    fun helperRestoresOriginalOnBackupMoveOrStartupFailureAndKeepsCleanExit() = runBlocking {
        assumeTrue(System.getProperty("os.name").startsWith("Windows"))
        for (failure in listOf("backup", "move", "startup", "none")) {
            prepare(zip(image())).use {
                val stage = stages.single()
                if (failure == "backup") stage.resolve("backup").writeText("blocked")
                if (failure == "move") check(stage.resolve("YummyDroid/vlc").renameTo(stage.resolve("missing-vlc")))
                val launches = root.resolve("restart.txt")
                launches.writeText("")
                runHelperWithProcess(stage, failStartup = failure == "startup")
                val version = if (failure == "none") "2.0.0" else "1.0.0"
                for ((file, content) in image(version)) assertEquals(content, root.resolve(file).readText())
                val expected = if (failure == "startup") listOf("2.0.0", "1.0.0") else listOf(version)
                assertEquals(expected, launches.readLines())
                assertEquals("keep", root.resolve("личный файл.txt").readText())
                assertFalse(stage.exists())
            }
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
