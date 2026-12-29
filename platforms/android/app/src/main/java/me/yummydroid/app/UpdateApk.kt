package me.yummydroid.app

import android.content.Context
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.pm.PackageInfoCompat
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import me.yummydroid.app.data.AppUpdateInfo
import me.yummydroid.app.data.isProjectUpdateAsset
import okhttp3.OkHttpClient

internal class UpdateVerificationException : IOException("Invalid update file")

internal data class UpdateApk(
    val url: String,
    val version: String,
    val prerelease: Boolean,
    val size: Long?,
    val sha256: String?,
) {
    constructor(info: AppUpdateInfo) : this(info.apkUrl, info.version, info.prerelease, info.apkSize, info.apkSha256)
}

private val releaseHosts = setOf(
    "github.com", "release-assets.githubusercontent.com", "objects.githubusercontent.com",
    "github-releases.githubusercontent.com",
)

internal val updateApkClient by lazy {
    OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .followSslRedirects(false)
        .addNetworkInterceptor { chain ->
            val url = chain.request().url
            if (!url.isHttps || url.port != 443 || url.host !in releaseHosts) {
                throw UpdateVerificationException()
            }
            chain.proceed(chain.request())
        }
        .build()
}

internal fun Context.updateApkFile(version: String) = File(cacheDir, "updates/${updateApkFileName(version)}")

/** Both the worker and the foreground service enter through the update command coordinator. */
internal suspend fun Context.prepareUpdateApk(
    request: UpdateApk,
    client: OkHttpClient,
    checkPolicy: () -> Unit = {},
    onProgress: (Long, Long) -> Unit = { _, _ -> },
): PendingUpdateInstall {
    fun checkAllowed() {
        checkPolicy()
        if (!allowsUpdate(request.version, request.prerelease) || !isProjectUpdateAsset(request.version, request.url)) {
            throw IOException(getString(R.string.update_incompatible))
        }
    }

    checkAllowed()
    val target = updateApkFile(request.version)
    target.parentFile?.mkdirs()
    val code = cachedOrDownloadUpdate(client, request, target, validate = { file ->
        verifiedUpdateVersionCode(file, request.version)
    }, checkAllowed = ::checkAllowed, onProgress = { downloaded, total ->
        checkAllowed()
        onProgress(downloaded, total)
    })
    return PendingUpdateInstall(target.absolutePath, request.version, request.prerelease, code, request.sha256)
}

internal suspend fun cachedOrDownloadUpdate(
    client: OkHttpClient,
    request: UpdateApk,
    target: File,
    validate: (File) -> Long,
    checkAllowed: () -> Unit = {},
    onProgress: (Long, Long) -> Unit,
): Long {
    suspend fun verifiedCode(file: File): Long {
        verifyUpdatePayload(file, request.size, request.sha256)
        return validate(file)
    }

    if (target.isFile) {
        val cachedCode = try {
            verifiedCode(target)
        } catch (_: IOException) {
            // A stale or corrupted cache entry must not be handed to the installer.
            currentCoroutineContext().ensureActive()
            null
        }
        checkAllowed()
        if (cachedCode != null) return cachedCode
    }
    return downloadUpdateApk(client, request.url, target, expectedSize = request.size, validateArchive = {
        val code = verifiedCode(it)
        checkAllowed()
        code
    }, onProgress = onProgress)
}

internal suspend fun verifyUpdatePayload(file: File, expectedSize: Long?, sha256: String?) {
    if (file.length() <= 0L || (expectedSize != null && file.length() != expectedSize)) {
        throw UpdateVerificationException()
    }
    if (sha256 == null) return
    val operation = currentCoroutineContext()
    val digest = MessageDigest.getInstance("SHA-256")
    file.inputStream().use { input ->
        val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
        while (true) {
            operation.ensureActive()
            val count = input.read(buffer)
            if (count < 0) break
            digest.update(buffer, 0, count)
        }
    }
    if (!digest.digest().toHexString().equals(sha256, ignoreCase = true)) throw UpdateVerificationException()
}

@Suppress("DEPRECATION")
internal fun Context.verifiedUpdateVersionCode(file: File, version: String): Long {
    val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) PackageManager.GET_SIGNING_CERTIFICATES
        else PackageManager.GET_SIGNATURES
    val archive = packageManager.getPackageArchiveInfo(file.absolutePath, flags)
    val code = archive?.let(PackageInfoCompat::getLongVersionCode) ?: 0L
    if (archive == null || !matchesUpdateArchive(version, archive.packageName, archive.versionName, code)) {
        throw UpdateVerificationException()
    }
    val installed = try {
        packageManager.getPackageInfo(packageName, flags)
    } catch (_: PackageManager.NameNotFoundException) {
        throw UpdateVerificationException()
    }
    if (!matchingUpdateSigners(installed.signers(), archive.signers())) throw UpdateVerificationException()
    return code
}

@Suppress("DEPRECATION")
private fun PackageInfo.signers(): Set<String> {
    val current = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) signingInfo?.apkContentsSigners else signatures
    return current.orEmpty().mapTo(mutableSetOf()) { it.toCharsString() }
}

internal fun matchingUpdateSigners(installed: Set<String>, candidate: Set<String>): Boolean =
    installed.isNotEmpty() && installed == candidate
