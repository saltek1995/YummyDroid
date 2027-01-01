package me.yummydroid.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.os.Build
import android.os.IBinder
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.core.app.NotificationCompat
import androidx.core.content.FileProvider
import androidx.core.content.edit
import androidx.core.net.toUri
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import java.io.EOFException
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.yummydroid.app.data.AppSettingsStorage
import me.yummydroid.app.data.AppUpdateInfo
import me.yummydroid.app.data.isUpdateAllowed
import me.yummydroid.app.data.replaceAtomicallyWith
import me.yummydroid.app.data.uiLanguage
import me.yummydroid.app.data.updateAssetName
import me.yummydroid.app.data.withCancellableResponse
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.ResponseBody

// UpdateDownloadRuntime
internal class UpdateDownloadRuntime(
    private val service: UpdateDownloadService,
    private val client: OkHttpClient? = null,
) {
    fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val channel = NotificationChannel(
            CHANNEL_ID,
            service.getString(R.string.ui_update_channel_name),
            NotificationManager.IMPORTANCE_LOW,
        )
        notificationManager().createNotificationChannel(channel)
    }

    fun showDownloadNotification() {
        service.startForeground(
            NOTIFICATION_ID,
            notification(service.getString(R.string.ui_update_download_title), 0, null),
        )
    }

    suspend fun downloadAndInstall(request: UpdateApk) {
        val pending = service.prepareUpdateApk(request, client ?: updateApkClient) { downloaded, total ->
            notifyProgress(updateDownloadProgress(downloaded, total), downloaded, total)
        }
        withContext(Dispatchers.Main.immediate) {
            currentCoroutineContext().ensureActive()
            notifyDone(
                service.getString(R.string.ui_update_downloaded_title),
                service.getString(R.string.ui_update_downloaded_text),
            )
            installApk(pending)
        }
    }

    fun notifyFailure(throwable: Throwable) {
        val message = when (throwable) {
            is UpdateVerificationException -> service.getString(R.string.update_verification_failed)
            is EOFException -> service.getString(R.string.ui_update_incomplete)
            else -> throwable.message.orEmpty()
        }
        notifyDone(service.getString(R.string.ui_update_download_failed), message)
    }

    private fun installApk(pending: PendingUpdateInstall) {
        when (UpdateInstallLauncher.startInstallOrRequestPermission(service, pending)) {
            UpdateInstallResult.RequestedPermission -> {
                notifyDone(
                    service.getString(R.string.ui_update_install_permission_title),
                    service.getString(R.string.ui_update_install_permission_text),
                )
            }
            UpdateInstallResult.MissingApk -> {
                notifyDone(
                    service.getString(R.string.ui_update_download_failed),
                    service.getString(R.string.ui_update_save_apk_failed),
                )
            }
            UpdateInstallResult.StartedInstall -> Unit
        }
    }

    private fun notifyProgress(progress: Int, downloadedBytes: Long, totalBytes: Long) {
        val text = if (totalBytes > 0L) {
            service.getString(
                R.string.ui_update_download_progress,
                progress,
                updateByteSize(downloadedBytes),
                updateByteSize(totalBytes),
            )
        } else {
            updateByteSize(downloadedBytes)
        }
        notificationManager().notify(
            NOTIFICATION_ID,
            notification(service.getString(R.string.ui_update_download_title), progress, text),
        )
    }

    private fun updateByteSize(bytes: Long): String {
        return formatByteSize(
            bytes = bytes,
            units = ByteSizeUnits(
                byteUnit = service.getString(R.string.ui_unit_byte),
                kilobyteUnit = service.getString(R.string.ui_unit_kilobyte),
                megabyteUnit = service.getString(R.string.ui_unit_megabyte),
                gigabyteUnit = service.getString(R.string.ui_unit_gigabyte),
            ),
        )
    }

    private fun notifyDone(title: String, text: String) {
        notificationManager().notify(NOTIFICATION_ID, notification(title, null, text))
    }

    private fun notification(
        title: String,
        progress: Int?,
        text: String?,
    ): Notification {
        val pendingIntent = PendingIntent.getActivity(
            service,
            0,
            Intent(service, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(service, CHANNEL_ID)
            .setSmallIcon(if (progress == null) android.R.drawable.stat_sys_download_done else android.R.drawable.stat_sys_download)
            .setContentTitle(title)
            .setContentText(text.orEmpty())
            .setContentIntent(pendingIntent)
            .setOngoing(progress != null)
            .setOnlyAlertOnce(true)
            .apply { if (progress != null) setProgress(100, progress.coerceIn(0, 100), progress <= 0) }
            .build()
    }

    private fun notificationManager(): NotificationManager {
        return service.getSystemService(NotificationManager::class.java)
    }
}

internal enum class UpdateInstallResult {
    StartedInstall,
    RequestedPermission,
    MissingApk,
}

internal fun matchesUpdateArchive(
    version: String,
    packageName: String?,
    versionName: String?,
    versionCode: Long,
): Boolean = packageName == BuildConfig.APPLICATION_ID &&
    versionCode > BuildConfig.VERSION_CODE &&
    versionName == version.trim().removePrefix("v").removePrefix("V")

internal fun allowsUpdate(version: String, prerelease: Boolean): Boolean =
    !BuildConfig.UI_PREVIEW && isUpdateAllowed(version, BuildConfig.VERSION_NAME, prerelease)

internal object UpdateInstallLauncher {
    fun startInstallOrRequestPermission(
        context: Context,
        pending: PendingUpdateInstall,
    ): UpdateInstallResult {
        val apkFile = File(pending.apkPath)
        if (!apkFile.isFile) return UpdateInstallResult.MissingApk
        if (!pending.isAllowed()) throw IOException(context.getString(R.string.update_incompatible))
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !context.packageManager.canRequestPackageInstalls()) {
            PendingUpdateInstallStore.save(context, pending)
            context.startActivity(
                Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, "package:${context.packageName}".toUri())
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
            return UpdateInstallResult.RequestedPermission
        }

        PendingUpdateInstallStore.clear(context)
        context.startActivity(updateInstallIntent(context, apkFile))
        return UpdateInstallResult.StartedInstall
    }

    fun startPendingInstallIfAllowed(context: ComponentActivity) {
        val pending = PendingUpdateInstallStore.read(context) ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !context.packageManager.canRequestPackageInstalls()) return
        context.lifecycleScope.launch {
            val apkFile = context.updateApkFile(pending.version)
            val valid = withContext(Dispatchers.IO) {
                pending.matchesArchive(context, apkFile)
            }
            if (!context.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) ||
                PendingUpdateInstallStore.read(context) != pending
            ) return@launch
            PendingUpdateInstallStore.clear(context)
            if (valid && pending.isAllowed()) context.startActivity(updateInstallIntent(context, apkFile))
        }
    }

    private suspend fun PendingUpdateInstall.matchesArchive(context: Context, apkFile: File): Boolean {
        return try {
            if (apkFile.absolutePath != apkPath || !isAllowed()) return false
            verifyUpdatePayload(apkFile, null, sha256)
            context.verifiedUpdateVersionCode(apkFile, version) == versionCode
        } catch (_: IOException) {
            false
        }
    }

    private fun updateInstallIntent(context: Context, apkFile: File): Intent {
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", apkFile)
        return Intent(Intent.ACTION_VIEW)
            .setDataAndType(uri, APK_MIME_TYPE)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
}

internal data class PendingUpdateInstall(
    val apkPath: String,
    val version: String,
    val prerelease: Boolean = false,
    val versionCode: Long = 0L,
    val sha256: String? = null,
) {
    fun isAllowed(): Boolean =
        versionCode > BuildConfig.VERSION_CODE && allowsUpdate(version, prerelease)
}

internal object PendingUpdateInstallStore {
    fun save(context: Context, pending: PendingUpdateInstall) {
        save(preferences(context), pending.apkPath, pending.version, pending.prerelease, pending.versionCode, pending.sha256)
    }

    fun read(context: Context): PendingUpdateInstall? {
        return read(preferences(context))
    }

    fun clear(context: Context) {
        clear(preferences(context))
    }

    fun save(
        preferences: SharedPreferences,
        apkPath: String,
        version: String,
        prerelease: Boolean = false,
        versionCode: Long = 0L,
        sha256: String? = null,
    ) {
        preferences.edit {
            putString(KEY_APK_PATH, apkPath)
            putString(KEY_VERSION, version)
            putBoolean(KEY_PRERELEASE, prerelease)
            putLong(KEY_VERSION_CODE, versionCode)
            putString(KEY_SHA256, sha256)
        }
    }

    fun read(preferences: SharedPreferences): PendingUpdateInstall? {
        val apkPath = preferences.getString(KEY_APK_PATH, null)?.takeIf { it.isNotBlank() }
            ?: return null
        val version = preferences.getString(KEY_VERSION, null).orEmpty()
        return PendingUpdateInstall(
            apkPath, version, preferences.getBoolean(KEY_PRERELEASE, false), preferences.getLong(KEY_VERSION_CODE, 0L),
            preferences.getString(KEY_SHA256, null),
        )
    }

    fun clear(preferences: SharedPreferences) {
        preferences.edit { clear() }
    }

    private fun preferences(context: Context): SharedPreferences {
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    }

    private const val PREFS_NAME = "pending_update_install"
    private const val KEY_APK_PATH = "apk_path"
    private const val KEY_VERSION = "version"
    private const val KEY_PRERELEASE = "prerelease"
    private const val KEY_VERSION_CODE = "version_code"
    private const val KEY_SHA256 = "sha256"
}

// File publication and Android installation have separate cancellation boundaries.
internal suspend fun downloadUpdateApk(
    client: OkHttpClient,
    url: String,
    apkFile: File,
    validateArchive: suspend (File) -> Long = { 0L },
    expectedSize: Long? = null,
    onProgress: (Long, Long) -> Unit,
): Long {
    val operation = currentCoroutineContext()
    val partial = File(apkFile.parentFile, "${apkFile.nameWithoutExtension}.part.apk")
    val request = Request.Builder().url(url).header("User-Agent", "YummyDroid Android").build()
    try {
        operation.ensureActive()
        client.withCancellableResponse(request) { response ->
            if (response.code != 200) throw IOException("HTTP ${response.code}")
            response.body.writeUpdateArchive(partial, expectedSize, operation, onProgress)
        }
        operation.ensureActive()
        val versionCode = validateArchive(partial)
        operation.ensureActive()
        apkFile.replaceAtomicallyWith(partial)
        return versionCode
    } finally {
        partial.delete()
    }
}

private fun ResponseBody.writeUpdateArchive(
    partial: File,
    expectedSize: Long?,
    operation: CoroutineContext,
    onProgress: (Long, Long) -> Unit,
) {
    val total = contentLength()
    if (expectedSize != null && total >= 0L && total != expectedSize) throw UpdateVerificationException()
    val downloaded = FileOutputStream(partial).use { output ->
        byteStream().use { input ->
            input.copyUpdateBytes(output, expectedSize, operation) { onProgress(it, total) }
        }
    }
    operation.ensureActive()
    if (downloaded == 0L || (total >= 0L && downloaded != total)) {
        throw EOFException("Incomplete update response")
    }
}

private fun InputStream.copyUpdateBytes(
    output: FileOutputStream,
    expectedSize: Long?,
    operation: CoroutineContext,
    onProgress: (Long) -> Unit,
): Long {
    val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
    var downloaded = 0L
    var lastNotifyAt = 0L
    while (true) {
        operation.ensureActive()
        val read = read(buffer)
        if (read < 0) return downloaded
        if (expectedSize != null && downloaded + read > expectedSize) throw UpdateVerificationException()
        output.write(buffer, 0, read)
        downloaded += read
        val now = System.currentTimeMillis()
        if (now - lastNotifyAt >= PROGRESS_UPDATE_INTERVAL_MS) {
            lastNotifyAt = now
            onProgress(downloaded)
        }
    }
}

internal fun updateApkFileName(version: String): String = updateAssetName(version)

internal fun updateDownloadProgress(downloadedBytes: Long, totalBytes: Long): Int {
    if (totalBytes <= 0L) return 0
    return (downloadedBytes * 100L / totalBytes).toInt().coerceIn(0, 100)
}

private const val CHANNEL_ID = "yummydroid_updates"
private const val NOTIFICATION_ID = 2001
private const val APK_MIME_TYPE = "application/vnd.android.package-archive"
private const val PROGRESS_UPDATE_INTERVAL_MS = 600L

// UpdateDownloadService
class UpdateDownloadService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var latestStartId = 0
    private val runtime by lazy(LazyThreadSafetyMode.NONE) { UpdateDownloadRuntime(this) }

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(newBase.localizedConfigurationContext(AppSettingsStorage(newBase).read().uiLanguage))
    }

    override fun onCreate() {
        super.onCreate()
        runtime.createNotificationChannel()
        currentService = this
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        latestStartId = startId
        val url = intent?.getStringExtra(EXTRA_URL).orEmpty()
        val version = intent?.getStringExtra(EXTRA_VERSION).orEmpty().ifBlank { "update" }
        val prerelease = intent?.getBooleanExtra(EXTRA_PRERELEASE, false) ?: false
        val size = intent?.getLongExtra(EXTRA_SIZE, -1L)?.takeIf { it > 0 }
        val sha256 = intent?.getStringExtra(EXTRA_SHA256)
        if (url.isBlank()) {
            stopSelf(startId)
            return START_NOT_STICKY
        }

        runtime.showDownloadNotification()
        commands.launch(scope, id = intent?.getStringExtra(DOWNLOAD_EXTRA_COMMAND_ID).orEmpty()) {
            try {
                runtime.downloadAndInstall(UpdateApk(url, version, prerelease, size, sha256))
            } catch (failure: Throwable) {
                currentCoroutineContext().ensureActive()
                if (failure is CancellationException) throw failure
                runtime.notifyFailure(failure)
            }
        }.invokeOnCompletion {
            scope.launch(Dispatchers.Main.immediate) { finishIfIdle(startId, removeNotification = false) }
        }
        return START_NOT_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onTimeout(startId: Int, fgsType: Int) {
        scope.cancel()
        runtime.notifyFailure(IOException(getString(R.string.ui_update_system_interrupted)))
        stopForeground(STOP_FOREGROUND_DETACH)
        stopSelf()
    }

    override fun onDestroy() {
        if (currentService === this) currentService = null
        scope.cancel()
        super.onDestroy()
    }

    private fun finishIfIdle(startId: Int, removeNotification: Boolean) {
        if (!commands.isIdle() || !stopSelfResult(startId)) return
        stopForeground(if (removeNotification) STOP_FOREGROUND_REMOVE else STOP_FOREGROUND_DETACH)
    }

    companion object {
        private val commands = DownloadCommandCoordinator()
        @Volatile private var currentService: UpdateDownloadService? = null
        private const val EXTRA_URL = "url"
        private const val EXTRA_VERSION = "version"
        private const val EXTRA_PRERELEASE = "prerelease"
        private const val EXTRA_SIZE = "apk_size"
        private const val EXTRA_SHA256 = "apk_sha256"

        // A manual command takes precedence and cache maintenance cancels both writers.
        internal suspend fun prefetchIfIdle(action: suspend () -> Unit) = coroutineScope {
            val command = synchronized(commands) {
                if (currentService != null || !commands.isIdle()) return@coroutineScope
                commands.launch(this) { action() }
            }
            command.join()
        }

        internal suspend fun withCacheMaintenance(context: Context, action: suspend () -> Unit) {
            commands.withMaintenance {
                withContext(Dispatchers.Main.immediate) {
                    PendingUpdateInstallStore.clear(context)
                    currentService?.let { it.finishIfIdle(it.latestStartId, removeNotification = true) }
                    context.getSystemService(NotificationManager::class.java).cancel(NOTIFICATION_ID)
                }
                action()
            }
        }

        fun start(context: Context, info: AppUpdateInfo) {
            if (info.apkUrl.isBlank()) return
            val intent = Intent(context, UpdateDownloadService::class.java)
                .putExtra(EXTRA_URL, info.apkUrl)
                .putExtra(EXTRA_VERSION, info.version)
                .putExtra(EXTRA_PRERELEASE, info.prerelease)
                .putExtra(EXTRA_SIZE, info.apkSize ?: -1L)
                .putExtra(EXTRA_SHA256, info.apkSha256)
            val commandId = synchronized(commands) { commands.reserve(0L, null, replacePending = true) }
            try {
                context.startTransferService(intent.putExtra(DOWNLOAD_EXTRA_COMMAND_ID, commandId))
            } catch (failure: Throwable) {
                commands.discard(commandId)
                throw failure
            }
        }
    }
}
