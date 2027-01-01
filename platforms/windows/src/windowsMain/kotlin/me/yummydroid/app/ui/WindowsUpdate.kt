package me.yummydroid.app.ui

import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardOpenOption.CREATE_NEW
import java.security.MessageDigest
import java.util.Base64
import java.util.HexFormat
import java.util.concurrent.TimeUnit
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.deleteRecursively
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import me.yummydroid.app.data.AppUpdateInfo
import me.yummydroid.app.data.isNewerThanVersion
import me.yummydroid.app.data.isProjectWindowsUpdateAsset
import me.yummydroid.app.data.withCancellableResponse
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response

private const val MAX_DOWNLOAD_BYTES = 512L * 1024 * 1024
private val releaseAssetHosts = setOf(
    "release-assets.githubusercontent.com", "objects.githubusercontent.com", "github-releases.githubusercontent.com",
)
private val updateClient = OkHttpClient.Builder()
    .followRedirects(false)
    .connectTimeout(15, TimeUnit.SECONDS)
    .readTimeout(30, TimeUnit.SECONDS)
    .build()

internal suspend fun prepareWindowsUpdate(
    info: AppUpdateInfo,
    onProgress: (Int) -> Unit,
): PreparedWindowsUpdate {
    check(System.getProperty("os.arch") in setOf("amd64", "x86_64"))
    return stageWindowsUpdate(
        info,
        Path.of(checkNotNull(System.getProperty("jpackage.app-path"))),
        checkNotNull(System.getProperty("jpackage.app-version")),
        updateClient,
        onProgress,
    )
}

internal suspend fun stageWindowsUpdate(
    info: AppUpdateInfo,
    launcher: Path,
    installedVersion: String,
    client: OkHttpClient,
    onProgress: (Int) -> Unit,
): PreparedWindowsUpdate {
    var pending: PreparedWindowsUpdate? = null
    // Keep ownership across the cancellable dispatch back to the caller.
    try {
        return withContext(Dispatchers.IO) {
            require(info.isNewerThanVersion(installedVersion))
            require(isProjectWindowsUpdateAsset(info.version, info.apkUrl))
            val size = requireNotNull(info.apkSize)
            require(size in 1..MAX_DOWNLOAD_BYTES)
            val sha256 = requireNotNull(info.apkSha256)
            require(sha256.length == 64)
            val digest = HexFormat.of().parseHex(sha256)
            require(launcher.isAbsolute && launcher.fileName.toString().equals("YummyDroid.exe", true))
            val root = launcher.parent.toRealPath()
            checkWindowsImage(root, installedVersion)

            val stage = Files.createTempDirectory(root, ".yd-")
            val version = info.version.removePrefix("v").removePrefix("V")
            val prepared = PreparedWindowsUpdate(stage, installedVersion, version)
            pending = prepared
            val archive = stage.resolve("update.zip")
            downloadWindowsUpdate(client, info.apkUrl, size, digest, archive, onProgress)
            currentCoroutineContext().ensureActive()
            unpackWindowsUpdate(archive, stage, version)
            Files.delete(archive)
            currentCoroutineContext().ensureActive()
            onProgress(100)
            currentCoroutineContext().ensureActive()
            prepared
        }
    } catch (failure: Throwable) {
        withContext(NonCancellable + Dispatchers.IO) { pending?.close() }
        throw failure
    }
}

private suspend fun downloadWindowsUpdate(
    client: OkHttpClient,
    url: String,
    size: Long,
    digest: ByteArray,
    destination: Path,
    onProgress: (Int) -> Unit,
) {
    require(!client.followRedirects)
    var request = Request.Builder().url(url).header("Accept-Encoding", "identity").build()
    onProgress(0)
    // A GitHub release URL redirects once to a short-lived, signed asset URL.
    repeat(2) { hop ->
        val redirect = client.withCancellableResponse(request) { response ->
            if (hop == 0 && response.isRedirect) {
                val target = requireNotNull(response.header("Location")?.toHttpUrlOrNull())
                require(target.isHttps && target.port == 443 && target.host in releaseAssetHosts)
                require(target.username.isEmpty() && target.password.isEmpty() && target.fragment == null)
                return@withCancellableResponse request.newBuilder().url(target).build()
            }
            response.writeWindowsUpdate(destination, size, digest, onProgress)
            null
        }
        request = redirect ?: return
    }
}

private suspend fun Response.writeWindowsUpdate(
    destination: Path, size: Long, digest: ByteArray, onProgress: (Int) -> Unit,
) {
    check(code == 200 && body.contentLength() in setOf(-1L, size))
    val sha256 = MessageDigest.getInstance("SHA-256")
    val input = body.byteStream()
    val buffer = ByteArray(64 * 1024)
    var received = 0L
    var progress = 0
    Files.newOutputStream(destination, CREATE_NEW).use { output ->
        while (true) {
            currentCoroutineContext().ensureActive()
            val count = input.read(buffer)
            if (count < 0) break
            received += count
            check(received <= size)
            output.write(buffer, 0, count)
            sha256.update(buffer, 0, count)
            val percent = (received * 100 / size).toInt().coerceAtMost(99)
            if (percent > progress) onProgress(percent)
            progress = percent
        }
    }
    check(received == size && MessageDigest.isEqual(sha256.digest(), digest))
}

internal class PreparedWindowsUpdate(
    private val stage: Path,
    private val installedVersion: String,
    private val version: String,
) : PendingDesktopUpdate {
    private var pending = true

    @Synchronized
    override fun installOnExit() {
        check(pending)
        checkWindowsImage(stage.parent, installedVersion)
        checkWindowsImage(stage.resolve("YummyDroid"), version)
        launchWindowsUpdateHelper(stage)
        pending = false
    }

    @OptIn(ExperimentalPathApi::class)
    @Synchronized
    override fun close() {
        if (pending) {
            stage.deleteRecursively()
            pending = false
        }
    }
}

/** The helper must acquire this process before it can take ownership of the staged files. */
internal fun launchWindowsUpdateHelper(stage: Path): Process {
    val ready = stage.resolve("ready")
    check(Files.notExists(ready, NOFOLLOW_LINKS))
    val script = checkNotNull(PreparedWindowsUpdate::class.java.getResourceAsStream("/WindowsUpdate.ps1")).bufferedReader().use {
        it.readText() + "\nStart-YummyDroidUpdate"
    }
    val encoded = Base64.getEncoder().encodeToString(script.toByteArray(Charsets.UTF_16LE))
    val shell = Path.of(System.getenv("SystemRoot"), "System32", "WindowsPowerShell", "v1.0", "powershell.exe")
    val process = ProcessBuilder(
        shell.toString(), "-NoLogo", "-NoProfile", "-NonInteractive", "-WindowStyle", "Hidden",
        "-EncodedCommand", encoded,
    ).apply {
        directory(shell.parent.toFile())
        environment()["YUMMYDROID_STAGE"] = stage.toString()
        environment()["YUMMYDROID_PID"] = ProcessHandle.current().pid().toString()
        redirectOutput(ProcessBuilder.Redirect.DISCARD)
        redirectError(ProcessBuilder.Redirect.DISCARD)
    }.start()
    try {
        // Only let the UI close after the helper has opened a handle to this process.
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (!Files.isRegularFile(ready, NOFOLLOW_LINKS)) {
            check(process.isAlive && System.nanoTime() < deadline)
            Thread.sleep(25)
        }
        check(process.isAlive)
        return process
    } catch (failure: Throwable) {
        process.destroyForcibly()
        throw failure
    }
}
