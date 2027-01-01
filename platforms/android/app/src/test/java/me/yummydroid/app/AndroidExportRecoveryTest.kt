package me.yummydroid.app

import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.content.ContentProvider
import android.content.ContentValues
import android.content.ContextWrapper
import android.content.SharedPreferences
import android.database.Cursor
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import java.io.File
import java.io.IOException
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import me.yummydroid.app.data.AppSettingsStorage
import me.yummydroid.app.data.OfflineAnimeStorage
import me.yummydroid.app.data.OfflineVideoFile
import me.yummydroid.app.data.PreferredQuality
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowEnvironment
import org.robolectric.shadows.ShadowNetworkCapabilities

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class, shadows = [DownloadAttemptLifecycleTest.HostFileUris::class])
class AndroidExportRecoveryTest {
    @get:Rule val folder = TemporaryFolder()

    private val app: Application get() = RuntimeEnvironment.getApplication()
    private val destination = DocumentsContract.buildDocumentUri("export.test", "episode")
    private val video = downloadPlanTestVideo(71, "Fixture", "Studio", "3", 720)
    private val request = DownloadTaskRequest(15, 42, "Series", "Episode 2")

    private fun document() = Robolectric.buildContentProvider(ExportDestination::class.java)
        .create("export.test").get().apply { file = folder.newFile("destination.mp4") }

    private fun register(): Pair<File, OfflineVideoFile> {
        ShadowEnvironment.setExternalStorageDirectory(folder.root.toPath())
        val storage = OfflineAnimeStorage(app)
        val file = storage.targetFile(video, "mp4", "720p")
        check(file.toPath().startsWith(folder.root.toPath()))
        file.writeText("synthetic episode")
        return file to storage.markVideoDownloaded(
            hostAnimeDetails(video.animeId), listOf(video), video, file, "video/mp4",
        )
    }

    @Test
    fun occupiedDestinationIsNeitherTruncatedNorDeleted() = runBlocking {
        val provider = document()
        provider.file.writeText("keep this document")
        val missing = OfflineVideoFile("file:///missing.mp4", bytes = 10)

        val failure = assertFailsWith<ExportFailure> {
            exportOfflineVideo(app, video.animeId, missing, destination) { error("Unexpected copy") }
        }
        assertEquals(ExportProblem.Destination, failure.problem)
        assertEquals("keep this document", provider.file.readText())
        assertEquals(0, provider.deletions)
    }

    @Test
    fun deniedOpenLeavesTheDestinationAloneAndARetryRechecksTheRegisteredSource() = runBlocking {
        val provider = document()
        val (source, record) = register()
        provider.denyOpen = true
        val denied = assertFailsWith<ExportFailure> {
            exportOfflineVideo(app, video.animeId, record, destination) { error("Unexpected copy") }
        }
        assertEquals(ExportProblem.Destination, denied.problem)
        assertTrue(provider.file.isFile)
        assertEquals(0, provider.deletions)

        provider.denyOpen = false
        source.appendText("changed while the picker was open")
        val stale = assertFailsWith<ExportFailure> {
            exportOfflineVideo(app, video.animeId, record, destination) { error("Unexpected copy") }
        }
        assertEquals(ExportProblem.Source, stale.problem)
        assertEquals(1, provider.deletions)
        assertFalse(provider.file.exists())
        assertTrue(source.isFile)
    }

    @Test
    fun cancellationAfterOpeningTheSourceDeletesTheNewDocumentAndKeepsTheDownload() = runBlocking {
        val provider = document()
        val (source, record) = register()
        val reports = mutableListOf<Int>()

        assertFailsWith<CancellationException> {
            exportOfflineVideo(app, video.animeId, record, destination) { percent ->
                reports += percent
                throw CancellationException("Viewer cancelled export")
            }
        }
        assertEquals(listOf(0), reports)
        assertEquals(1, provider.deletions)
        assertFalse(provider.file.exists())
        assertEquals("synthetic episode", source.readText())
        val reopened = assertNotNull(OfflineAnimeStorage(app).read(video.animeId))
        assertEquals(record.playbackUrl, reopened.videos.single().localPlaybackUrl)
    }

    @Test
    fun cleanupRefusalReportsTheIncompleteDocumentAndRetainsTheOriginalFailure() = runBlocking {
        val provider = document().apply { denyDelete = true }
        val missing = OfflineVideoFile("file:///missing.mp4", bytes = 10)
        val failure = assertFailsWith<ExportFailure> {
            exportOfflineVideo(app, video.animeId, missing, destination) { error("Unexpected copy") }
        }

        assertEquals(ExportProblem.Incomplete, failure.problem)
        assertEquals(ExportProblem.Source, assertIs<ExportFailure>(failure.cause).problem)
        assertEquals(1, provider.deletions)
        assertTrue(provider.file.isFile)
        assertEquals(0L, provider.file.length())
    }

    class ExportDestination : ContentProvider() {
        lateinit var file: File
        var denyOpen = false
        var denyDelete = false
        var deletions = 0

        override fun onCreate() = true
        override fun getType(uri: Uri) = "video/mp4"
        override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
            if (denyOpen) throw SecurityException("No write permission")
            check(mode == "rw")
            return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_WRITE)
        }

        override fun call(method: String, arg: String?, extras: Bundle?): Bundle? {
            check(method == "android:deleteDocument")
            deletions++
            if (denyDelete) throw SecurityException("No delete permission")
            check(file.delete())
            return null
        }

        override fun query(
            uri: Uri, projection: Array<out String>?, selection: String?,
            selectionArgs: Array<out String>?, sortOrder: String?,
        ): Cursor? = null

        override fun insert(uri: Uri, values: ContentValues?) = error("Unexpected insert")
        override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?) = 0
        override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?) = error("Unexpected delete")
    }

    @Test
    fun lostQueueAccessLeavesPartialOwnershipUnknownUntilAllViewersCanBeReadAgain() {
        val unavailable = object : ContextWrapper(app) {
            override fun getSharedPreferences(name: String, mode: Int): SharedPreferences =
                throw IllegalStateException("Profile storage unavailable")
        }
        val guest = DownloadQueueStorage(app, null)
        val viewer = DownloadQueueStorage(app, 41)
        guest.write(listOf(request.createTask(1).copy(state = DownloadTaskState.Paused)))
        viewer.write(listOf(request.copy(videoId = 43).createTask(2).copy(state = DownloadTaskState.Interrupted)))

        assertNull(DownloadQueueStorage.unfinishedVideoIds(unavailable, request.animeId))
        assertEquals(setOf(42L, 43L), DownloadQueueStorage.unfinishedVideoIds(app, request.animeId))
        assertEquals(42L, guest.read().single().videoId)
        assertEquals(43L, viewer.read().single().videoId)
    }

    @Test
    fun bothNetworkEventsWakeTheSameObserverWithoutRegisteringTwice() {
        val manager = assertNotNull(app.getSystemService(ConnectivityManager::class.java))
        val previous = shadowOf(manager).networkCallbacks.toSet()
        val observer = DownloadNetworkObserver()
        var checks = 0
        observer.register(app) { checks++ }
        observer.register(app) { error("Repeated registration replaced the original callback") }
        val callback = (shadowOf(manager).networkCallbacks - previous).single()
        try {
            val network = assertNotNull(manager.activeNetwork)
            val before = checks
            callback.onAvailable(network)
            assertEquals(before + 1, checks)
            callback.onCapabilitiesChanged(network, ShadowNetworkCapabilities.newInstance())
            assertEquals(before + 2, checks)
        } finally {
            manager.unregisterNetworkCallback(callback)
        }
    }

    @Test
    fun networkLossAtStartPausesTheTransferButAnOnlineFailureUsesTheFallbackMessage() {
        val manager = assertNotNull(app.getSystemService(ConnectivityManager::class.java))
        val network = assertNotNull(manager.activeNetwork)
        val settings = AppSettingsStorage(app)
        val queue = DownloadCenterController()
        var notifications = 0
        val runtime = DownloadTaskRuntime(app, settings, { notifications++ }, queue)
        val controller = DownloadIntentTaskController(app, settings, runtime, queue)
        val fallback = R.string.ui_download_start_failed
        val pausedId = queue.addTask(request)
        queue.updateTask(pausedId, DownloadTaskUpdate(
            state = DownloadTaskState.Running, downloadedBytes = 250L, totalBytes = 1_000L, bytesPerSecond = 15L,
        ))
        shadowOf(manager).setNetworkCapabilities(network, ShadowNetworkCapabilities.newInstance())
        controller.handleStartFailure(pausedId, IOException("Interrupted"), fallback)
        val paused = assertNotNull(queue.task(pausedId))
        assertEquals(DownloadTaskState.Paused, paused.state)
        assertTrue(paused.waitingForUnmetered)
        assertEquals(250L, paused.downloadedBytes)
        assertEquals(0L, paused.bytesPerSecond)

        val wifi = ShadowNetworkCapabilities.newInstance()
        shadowOf(wifi).addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
        shadowOf(wifi).addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        shadowOf(manager).setNetworkCapabilities(network, wifi)
        val failedId = queue.addTask(request.copy(videoId = 43))
        controller.handleStartFailure(failedId, IOException(" "), fallback)
        val failed = assertNotNull(queue.task(failedId))
        assertEquals(DownloadTaskState.Failed, failed.state)
        assertEquals(runtime.text(fallback), failed.message)
        assertFalse(failed.waitingForUnmetered)
        assertEquals(paused, queue.task(pausedId))
        assertEquals(2, notifications)
    }

    @Test
    fun switchingViewerDiscardsUndeliveredVideoAndTitleCommandsAndRejectsLateRetries() {
        DownloadCenter.switchAccount(app, 41L)
        val old = DownloadCenter.controller
        try {
            DownloadService.enqueueVideo(app, 15, 42)
            val episode = assertNotNull(shadowOf(app).nextStartedService)
            assertEquals(DownloadTaskIdentity(15, 42), episode.downloadTarget())
            assertEquals("profile_41", episode.getStringExtra(DOWNLOAD_EXTRA_OWNER))
            DownloadService.enqueueAnime(app, 15)
            val title = assertNotNull(shadowOf(app).nextStartedService)
            assertEquals(DownloadTaskIdentity(15, null), title.downloadTarget())
            assertEquals("profile_41", title.getStringExtra(DOWNLOAD_EXTRA_OWNER))
            assertFalse(DownloadService.commands.isIdle())

            DownloadCenter.switchAccount(app, null)
            assertTrue(old.retired)
            assertTrue(DownloadService.commands.isIdle())
            assertFailsWith<CancellationException> {
                DownloadServiceStarter.enqueueVideo(app, DownloadTaskIdentity(15, 42), old)
            }
            assertNull(shadowOf(app).nextStartedService)
            assertTrue(DownloadService.commands.isIdle())

            DownloadServiceStarter.enqueueAnime(app, 15)
            val guest = assertNotNull(shadowOf(app).nextStartedService)
            assertEquals("guest", guest.getStringExtra(DOWNLOAD_EXTRA_OWNER))
            assertEquals(PreferredQuality.Auto.name, guest.downloadTarget()?.preferredQualityName)
            DownloadService.commands.discard(assertNotNull(guest.getStringExtra(DOWNLOAD_EXTRA_COMMAND_ID)))
        } finally {
            DownloadCenter.switchAccount(app, null)
            DownloadService.commands.cancelForAccountChange()
        }
    }

    @Test
    fun firstUpdateStartsForegroundAndARepeatedStartRepublishesTheSameNotification() {
        val service = Robolectric.buildService(DownloadService::class.java).get()
        val controller = DownloadNotificationController(service, AppSettingsStorage(app))
        val manager = assertNotNull(service.getSystemService(NotificationManager::class.java))
        controller.createChannel()
        controller.update()
        val shadow = shadowOf(service)
        val initial = assertNotNull(shadow.lastForegroundNotification)
        val id = shadow.lastForegroundNotificationId
        try {
            assertEquals(Notification.CATEGORY_PROGRESS, initial.category)
            manager.cancel(id)
            assertNull(shadowOf(manager).getNotification(id))
            controller.start()
            val renewed = assertNotNull(shadowOf(manager).getNotification(id))
            assertEquals(initial.`when`, renewed.`when`)
            assertEquals(initial.channelId, renewed.channelId)
        } finally {
            controller.finish(1)
        }
        assertTrue(shadow.isForegroundStopped)
    }
}
