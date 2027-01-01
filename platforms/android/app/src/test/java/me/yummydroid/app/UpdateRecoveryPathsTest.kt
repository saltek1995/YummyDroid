package me.yummydroid.app

import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.app.Service
import android.content.ComponentName
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.Signature
import android.content.pm.SigningInfo
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Looper
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.work.Configuration
import androidx.work.Data
import androidx.work.ListenableWorker.Result
import androidx.work.WorkerParameters
import androidx.work.impl.utils.taskexecutor.WorkManagerTaskExecutor
import java.io.File
import java.io.IOException
import java.util.UUID
import java.util.concurrent.Executor
import javax.net.SocketFactory
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import me.yummydroid.app.data.AppUpdateInfo
import me.yummydroid.app.ui.ComposeTestApplication
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowConnectivityManager
import org.robolectric.shadows.ShadowNetwork
import org.robolectric.shadows.ShadowNetworkCapabilities

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class UpdateRecoveryPathsTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val packages get() = shadowOf(app.packageManager)
    private val info = AppUpdateInfo(
        version = "v999.0.0", title = "Fixture", body = "", pageUrl = "", publishedAt = "",
        apkUrl = "https://github.com/saltek1995/YummyDroid/releases/download/v999.0.0/YummyDroid-999.0.0.apk",
        apkSize = 3L, apkSha256 = "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
    )
    private val target get() = app.updateApkFile(info.version)
    private val code = BuildConfig.VERSION_CODE + 1L
    private val pending get() = PendingUpdateInstall(target.absolutePath, info.version, false, code, info.apkSha256)

    @Test
    fun rejectedReleaseOrForeignAssetDoesNotTouchTheCacheOrSendARequest() = runBlocking {
        val request = UpdateApk(info)
        val client = updateApkClient.newBuilder().addInterceptor { error("Unexpected update request") }.build()
        val invalid = listOf(
            request.copy(prerelease = true), request.copy(version = BuildConfig.VERSION_NAME),
            request.copy(url = "https://example.invalid/update.apk"),
        )
        for (candidate in invalid) {
            val failure = assertFailsWith<IOException> { app.prepareUpdateApk(candidate, client) }
            assertEquals(app.getString(R.string.update_incompatible), failure.message)
        }
        assertFalse(target.exists())
        assertNull(PendingUpdateInstallStore.read(app))
    }

    @Test
    @Config(shadows = [CacheFileProviderShadow::class])
    fun retryReplacesCorruptCacheOnlyAfterCheckingTheArchiveAndTheInstalledSigner() = runBlocking {
        val partial = File(target.parentFile, "${target.nameWithoutExtension}.part.apk")
        seedCache("old")
        val requests = mutableListOf<String>()
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            requests += request.url.toString()
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body("abc".toResponseBody()).build()
        }.build()
        registerArchive(partial, signer = "other")
        assertFailsWith<UpdateVerificationException> { app.prepareUpdateApk(UpdateApk(info), client) }
        assertEquals("old", target.readText())
        assertFalse(partial.exists())
        registerArchive(partial)
        val progress = mutableListOf<Pair<Long, Long>>()
        val ready = app.prepareUpdateApk(UpdateApk(info), client) { bytes, total -> progress += bytes to total }
        assertEquals(pending, ready)
        assertEquals(listOf(3L to 3L), progress)
        assertEquals("abc", target.readText())
        registerArchive(target)
        assertEquals(ready, app.prepareUpdateApk(UpdateApk(info), client))
        assertEquals(listOf(info.apkUrl, info.apkUrl), requests)

        packages.setCanRequestPackageInstalls(true)
        PendingUpdateInstallStore.save(app, pending.copy(version = "v998.0.0"))
        assertEquals(UpdateInstallResult.StartedInstall, UpdateInstallLauncher.startInstallOrRequestPermission(app, ready))
        assertNull(PendingUpdateInstallStore.read(app))
        assertEquals(listOf("update_cache", target.name), shadowOf(app).nextStartedActivity?.data?.pathSegments)
    }

    @Test
    fun missingOrIncompatibleUpdateNeverRequestsInstallPermission() {
        val launcher = UpdateInstallLauncher
        assertEquals(UpdateInstallResult.MissingApk, launcher.startInstallOrRequestPermission(app, pending))
        seedCache("abc")
        assertFailsWith<IOException> {
            launcher.startInstallOrRequestPermission(app, pending.copy(versionCode = BuildConfig.VERSION_CODE.toLong()))
        }
        assertNull(PendingUpdateInstallStore.read(app))
        assertNull(shadowOf(app).nextStartedActivity)
    }

    @Test
    @Config(application = ComposeTestApplication::class)
    fun grantingPermissionAfterThePayloadChangedDiscardsThePendingInstall() {
        seedCache("abc")
        packages.setCanRequestPackageInstalls(false)
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        try {
            val activity = controller.get()
            val launcher = UpdateInstallLauncher
            assertEquals(UpdateInstallResult.RequestedPermission, launcher.startInstallOrRequestPermission(activity, pending))
            val prompt = assertNotNull(shadowOf(app).nextStartedActivity)
            assertEquals(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, prompt.action)
            assertEquals("package:${app.packageName}", prompt.dataString)
            launcher.startPendingInstallIfAllowed(activity)
            assertEquals(pending, PendingUpdateInstallStore.read(app))
            target.writeText("bad")
            packages.setCanRequestPackageInstalls(true)
            launcher.startPendingInstallIfAllowed(activity)
            awaitMain { PendingUpdateInstallStore.read(app) == null }
            assertNull(shadowOf(app).nextStartedActivity)
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test
    @Config(application = ComposeTestApplication::class, shadows = [CacheFileProviderShadow::class])
    fun unchangedArchiveIsReverifiedAndSharedOnlyOnceAfterPermissionReturns() {
        seedCache("abc")
        registerArchive(target)
        PendingUpdateInstallStore.save(app, pending)
        packages.setCanRequestPackageInstalls(true)
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        try {
            UpdateInstallLauncher.startPendingInstallIfAllowed(controller.get())
            awaitMain { PendingUpdateInstallStore.read(app) == null }
            val install = assertNotNull(shadowOf(app).nextStartedActivity)
            assertEquals(Intent.ACTION_VIEW, install.action)
            assertEquals("application/vnd.android.package-archive", install.type)
            assertEquals("content", install.data?.scheme)
            assertEquals("${app.packageName}.fileprovider", install.data?.authority)
            assertEquals(listOf("update_cache", target.name), install.data?.pathSegments)
            assertTrue(install.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)
            assertEquals(0, install.flags and Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
            UpdateInstallLauncher.startPendingInstallIfAllowed(controller.get())
            assertNull(shadowOf(app).nextStartedActivity)
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test
    fun missingAssetDoesNotReserveAnUpdateOrPreventPrefetch() = runBlocking {
        UpdateDownloadService.start(app, info.copy(apkUrl = "  "))
        assertNull(shadowOf(app).nextStartedService)
        var prefetched = false
        UpdateDownloadService.prefetchIfIdle { prefetched = true }
        assertTrue(prefetched)
    }

    @Test
    fun rejectedForegroundStartReleasesTheSlotForTheNextPrefetch() = runBlocking {
        val restricted = object : ContextWrapper(app) {
            override fun startForegroundService(service: Intent): ComponentName? {
                throw IllegalStateException("Background start denied")
            }
        }
        assertFailsWith<IllegalStateException> { UpdateDownloadService.start(restricted, info) }
        val missing = object : ContextWrapper(app) {
            override fun startForegroundService(service: Intent): ComponentName? = null
        }
        assertFailsWith<IllegalStateException> { UpdateDownloadService.start(missing, info) }
        var resumed = false
        UpdateDownloadService.prefetchIfIdle { resumed = true }
        assertTrue(resumed)
    }

    @Test
    fun cacheMaintenanceCancelsTheWriterAndRemovesItsDeferredInstallBeforeCleanup() = runBlocking {
        val entered = CompletableDeferred<Unit>()
        var writing = false
        PendingUpdateInstallStore.save(app, pending)
        val prefetch = launch {
            UpdateDownloadService.prefetchIfIdle {
                writing = true
                entered.complete(Unit)
                try {
                    awaitCancellation()
                } finally {
                    writing = false
                }
            }
        }
        entered.await()
        UpdateDownloadService.prefetchIfIdle { error("Concurrent update writer") }
        UpdateDownloadService.withCacheMaintenance(app) {
            assertFalse(writing)
            assertNull(PendingUpdateInstallStore.read(app))
        }
        prefetch.join()
    }

    @Test
    fun emptyStartStopsWithoutDownloadingAndSystemTimeoutLeavesAnActionableNotification() {
        val controller = Robolectric.buildService(UpdateDownloadService::class.java).create()
        try {
            val service = controller.get()
            val shadow = shadowOf(service)
            assertNull(service.onBind(null))
            assertEquals(Service.START_NOT_STICKY, service.onStartCommand(null, 0, 3))
            assertEquals(3, shadow.stopSelfId)
            val runtime = UpdateDownloadRuntime(service)
            runtime.showDownloadNotification()
            val running = assertNotNull(shadow.lastForegroundNotification)
            assertTrue(running.flags and Notification.FLAG_ONGOING_EVENT != 0)
            val notifications = assertNotNull(service.getSystemService(NotificationManager::class.java))
            val channel = assertNotNull(notifications.getNotificationChannel(running.channelId))
            assertEquals(NotificationManager.IMPORTANCE_LOW, channel.importance)
            fun notice() = assertNotNull(shadowOf(notifications).getNotification(shadow.lastForegroundNotificationId))
            runtime.notifyFailure(UpdateVerificationException())
            assertEquals(service.getString(R.string.update_verification_failed), notice().extras.getString(Notification.EXTRA_TEXT))
            service.onTimeout(3, 0)
            val failure = notice()
            assertEquals(service.getString(R.string.ui_update_system_interrupted), failure.extras.getString(Notification.EXTRA_TEXT))
            assertEquals(0, failure.flags and Notification.FLAG_ONGOING_EVENT)
            assertEquals(0, failure.extras.getInt(Notification.EXTRA_PROGRESS_MAX))
            assertEquals(0, failure.extras.getInt(Notification.EXTRA_PROGRESS))
            assertNotNull(failure.contentIntent)
            assertTrue(shadow.isForegroundStopped)
            assertTrue(shadow.isStoppedBySelf)
        } finally {
            controller.destroy()
        }
    }

    @Test
    fun foregroundCommandRejectsAnInvalidAssetBeforeMakingAnyRequest() {
        val controller = Robolectric.buildService(UpdateDownloadService::class.java).create()
        try {
            val service = controller.get()
            val invalid = info.copy(apkUrl = "invalid-asset", prerelease = true)
            UpdateDownloadService.start(app, invalid)
            val intent = assertNotNull(shadowOf(app).nextStartedService)
            assertEquals(ComponentName(app, UpdateDownloadService::class.java), intent.component)
            assertEquals(info.apkSize, intent.getLongExtra("apk_size", -1L))
            assertEquals(info.apkSha256, intent.getStringExtra("apk_sha256"))
            assertEquals(Service.START_NOT_STICKY, service.onStartCommand(intent, 0, 7))
            val shadow = shadowOf(service)
            awaitMain { shadow.stopSelfResultId == 7 }
            val manager = assertNotNull(service.getSystemService(NotificationManager::class.java))
            val failure = assertNotNull(shadowOf(manager).getNotification(shadow.lastForegroundNotificationId))
            assertEquals(service.getString(R.string.update_incompatible), failure.extras.getString(Notification.EXTRA_TEXT))
            assertFalse(target.exists())
            assertNull(shadowOf(app).nextStartedActivity)
        } finally {
            controller.destroy()
        }
    }

    @Test
    @Config(shadows = [DisconnectedNetwork::class])
    fun prefetchSkipsDisabledOrMeteredNetworksAndBoundsRetriesAfterWifiLoss() = runBlocking {
        // The default networks may have been created before this method's shadow was installed.
        ShadowConnectivityManager.reset()
        val manager = assertNotNull(app.getSystemService(ConnectivityManager::class.java))
        val network = assertNotNull(manager.activeNetwork)
        // Verify the network boundary before opting in. Even a qualifying network cannot open a socket.
        assertFailsWith<IOException> { network.socketFactory }
        val preferences = InMemorySharedPreferences()
        val context = object : ContextWrapper(app) {
            override fun getApplicationContext(): Context = this
            override fun getSharedPreferences(name: String, mode: Int) = preferences
        }
        val capabilities = ShadowNetworkCapabilities.newInstance()
        val connection = shadowOf(capabilities)
        connection.addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
        connection.addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        connection.addCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
        shadowOf(manager).setNetworkCapabilities(network, capabilities)
        assertEquals(Result.success(), worker(context).doWork())
        UpdatePrefetchPreference(preferences, preview = false) {}.enabled = true
        assertEquals(Result.success(), worker(context).doWork())
        connection.addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
        assertEquals(Result.retry(), worker(context, attempt = 0).doWork())
        assertEquals(Result.retry(), worker(context, attempt = 1).doWork())
        assertEquals(Result.success(), worker(context, attempt = 2).doWork())
        shadowOf(manager).clearAllNetworks()
        assertEquals(Result.success(), worker(context).doWork())
        assertFalse(target.exists())
    }

    private fun worker(context: Context, attempt: Int = 0): UpdatePrefetchWorker {
        val direct = Executor { it.run() }
        val configuration = Configuration.Builder().setExecutor(direct).setTaskExecutor(direct).build()
        val params = WorkerParameters(
            UUID.randomUUID(), Data.EMPTY, emptyList(), WorkerParameters.RuntimeExtras(), attempt, 0,
            direct, Dispatchers.Unconfined, WorkManagerTaskExecutor(direct), configuration.workerFactory,
            { _, _, _ -> error("Unexpected progress request") }, { _, _, _ -> error("Unexpected foreground request") },
        )
        return UpdatePrefetchWorker(context, params)
    }

    @Implements(Network::class)
    class DisconnectedNetwork : ShadowNetwork() {
        @Implementation
        override fun getSocketFactory(): SocketFactory = throw IOException("Network disconnected")
    }

    private fun seedCache(payload: String) {
        target.parentFile?.mkdirs()
        target.writeText(payload)
    }

    private fun registerArchive(file: File, signer: String = "fixture") {
        fun signing(name: String) = SigningInfo().also {
            shadowOf(it).setSignatures(arrayOf(Signature(name.encodeToByteArray())))
        }
        assertNotNull(packages.getInternalMutablePackageInfo(app.packageName)).signingInfo = signing("fixture")
        val archive = PackageInfo().apply {
            packageName = app.packageName
            versionName = info.normalizedVersion
            longVersionCode = code
            signingInfo = signing(signer)
        }
        packages.setPackageArchiveInfo(file.absolutePath, archive)
    }

    private fun awaitMain(condition: () -> Boolean) {
        val main = shadowOf(Looper.getMainLooper())
        val deadline = System.nanoTime() + 5_000_000_000L
        while (!condition() && System.nanoTime() < deadline) {
            main.idle()
            Thread.sleep(5)
        }
        assertTrue(condition(), "Update operation did not finish")
    }

}
