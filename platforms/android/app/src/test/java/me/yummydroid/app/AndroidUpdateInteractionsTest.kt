package me.yummydroid.app

import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.Signature
import android.content.pm.SigningInfo
import android.os.Looper
import android.provider.Settings
import java.io.IOException
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.asResponseBody
import okio.Buffer
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, shadows = [CacheFileProviderShadow::class])
@LooperMode(LooperMode.Mode.PAUSED)
class AndroidUpdateInteractionsTest {
    private val controller = Robolectric.buildService(UpdateDownloadService::class.java).create()
    private val service = controller.get()
    private val app = shadowOf(service.application)
    private val request = UpdateApk(
        "https://github.com/saltek1995/YummyDroid/releases/download/v999.0.0/YummyDroid-999.0.0.apk",
        "v999.0.0", prerelease = false, size = null, sha256 = null,
    )
    private val target = service.updateApkFile(request.version)

    @After
    fun stopService() {
        controller.destroy()
    }

    @Test
    fun interruptedTransferReplacesItsPercentageWithAFailureWithoutACompletedProgressBar() = runBlocking {
        val runtime = offlineRuntime(contentLength = 6L)
        val failure = assertFailsWith<IOException> { runtime.downloadAndInstall(request) }
        val progress = notice().extras
        val unit = service.getString(R.string.ui_unit_byte)
        assertEquals(50, progress.getInt(Notification.EXTRA_PROGRESS))
        assertFalse(progress.getBoolean(Notification.EXTRA_PROGRESS_INDETERMINATE))
        assertEquals(
            service.getString(R.string.ui_update_download_progress, 50, "3 $unit", "6 $unit"),
            progress.getString(Notification.EXTRA_TEXT),
        )
        runtime.notifyFailure(failure)
        assertFinished(R.string.ui_update_download_failed, service.getString(R.string.ui_update_incomplete))
        assertFalse(target.exists())
        assertNull(app.nextStartedActivity)
    }

    @Test
    fun unknownLengthShowsBytesUntilVerificationRejectsThePayload() = runBlocking {
        val runtime = offlineRuntime(contentLength = -1L)
        val failure = assertFailsWith<UpdateVerificationException> {
            runtime.downloadAndInstall(request.copy(sha256 = "0".repeat(64)))
        }
        val progress = notice().extras
        assertTrue(progress.getBoolean(Notification.EXTRA_PROGRESS_INDETERMINATE))
        assertEquals("3 ${service.getString(R.string.ui_unit_byte)}", progress.getString(Notification.EXTRA_TEXT))
        runtime.notifyFailure(failure)
        assertFinished(R.string.ui_update_download_failed, service.getString(R.string.update_verification_failed))
        assertNull(PendingUpdateInstallStore.read(service))
        assertNull(app.nextStartedActivity)
    }

    @Test
    fun verifiedDownloadExplainsThePermissionPromptAndRetainsTheSelectedVersion() = runBlocking {
        registerArchive(allowInstall = false)
        offlineRuntime().downloadAndInstall(request)
        assertFinished(R.string.ui_update_install_permission_title, service.getString(R.string.ui_update_install_permission_text))
        val pending = assertNotNull(PendingUpdateInstallStore.read(service))
        assertEquals(request.version, pending.version)
        assertEquals(target.absolutePath, pending.apkPath)
        assertEquals(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, app.nextStartedActivity?.action)
        assertNull(app.nextStartedActivity)
    }

    @Test
    fun verifiedDownloadWithPermissionOffersOnlyThePublishedArchive() = runBlocking {
        registerArchive(allowInstall = true)
        offlineRuntime().downloadAndInstall(request)
        assertFinished(R.string.ui_update_downloaded_title, service.getString(R.string.ui_update_downloaded_text))
        val intent = assertNotNull(app.nextStartedActivity)
        assertEquals(Intent.ACTION_VIEW, intent.action)
        assertEquals(listOf("update_cache", target.name), intent.data?.pathSegments)
        assertEquals("abc", target.readText())
        assertNull(PendingUpdateInstallStore.read(service))
    }

    @Test
    fun cacheEvictionBeforeTheMainThreadHandoffLeavesNoInstallPrompt() = runBlocking {
        registerArchive(allowInstall = false)
        val runtime = offlineRuntime()
        val download = async(Dispatchers.IO) { runtime.downloadAndInstall(request) }
        withTimeout(5_000L) {
            // Hold the main looper until the file has been published and evicted.
            while (!target.isFile && !download.isCompleted) delay(5)
            assertTrue(target.delete())
            while (!download.isCompleted) {
                shadowOf(Looper.getMainLooper()).idle()
                delay(5)
            }
            download.await()
        }
        assertFinished(R.string.ui_update_download_failed, service.getString(R.string.ui_update_save_apk_failed))
        assertNull(PendingUpdateInstallStore.read(service))
        assertNull(app.nextStartedActivity)
    }

    private fun offlineRuntime(contentLength: Long = 3L): UpdateDownloadRuntime {
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body(Buffer().writeUtf8("abc").asResponseBody(null, contentLength)).build()
        }.build()
        return UpdateDownloadRuntime(service, client).also { it.showDownloadNotification() }
    }

    private fun registerArchive(allowInstall: Boolean) {
        val packages = shadowOf(service.packageManager)
        packages.setCanRequestPackageInstalls(allowInstall)
        val fixture = SigningInfo().also { shadowOf(it).setSignatures(arrayOf(Signature(byteArrayOf(1, 2)))) }
        assertNotNull(packages.getInternalMutablePackageInfo(service.packageName)).signingInfo = fixture
        val archive = PackageInfo().apply {
            packageName = service.packageName
            versionName = request.version.removePrefix("v")
            longVersionCode = BuildConfig.VERSION_CODE + 1L
            signingInfo = fixture
        }
        val partial = target.resolveSibling("${target.nameWithoutExtension}.part.apk")
        packages.setPackageArchiveInfo(partial.absolutePath, archive)
    }

    private fun notice(): Notification {
        val manager = assertNotNull(service.getSystemService(NotificationManager::class.java))
        return assertNotNull(shadowOf(manager).getNotification(shadowOf(service).lastForegroundNotificationId))
    }

    private fun assertFinished(title: Int, message: String?) {
        val notification = notice()
        assertEquals(0, notification.flags and Notification.FLAG_ONGOING_EVENT)
        val extras = notification.extras
        assertEquals(service.getString(title), extras.getString(Notification.EXTRA_TITLE))
        assertEquals(message, extras.getString(Notification.EXTRA_TEXT))
        assertEquals(0, extras.getInt(Notification.EXTRA_PROGRESS_MAX))
        assertEquals(0, extras.getInt(Notification.EXTRA_PROGRESS))
        assertFalse(extras.getBoolean(Notification.EXTRA_PROGRESS_INDETERMINATE))
    }
}
