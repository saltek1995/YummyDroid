package me.yummydroid.app

import android.app.Application
import android.app.ForegroundServiceStartNotAllowedException
import android.content.ComponentName
import android.content.ContextWrapper
import android.content.Intent
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import java.io.File
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import me.yummydroid.app.data.AppSettingsStorage
import me.yummydroid.app.data.OfflineAnimeStorage
import me.yummydroid.app.data.PreferredQuality
import me.yummydroid.app.data.SiteDomainResolver
import me.yummydroid.app.data.VideoStreamResolver
import me.yummydroid.app.data.VideoVariant
import me.yummydroid.app.data.YummyAnimeRepository
import me.yummydroid.app.data.downloadEpisodeKey
import me.yummydroid.app.data.downloadPlanVoiceKey
import me.yummydroid.app.data.downloadSourceKey
import me.yummydroid.app.data.toOfflineLocalFile
import me.yummydroid.app.ui.profileNavigationApi
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowEnvironment
import org.robolectric.shadows.ShadowNetworkCapabilities

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
class DownloadAttemptLifecycleTest {
    @get:Rule val cache = TemporaryFolder()
    private val app: Application get() = RuntimeEnvironment.getApplication()
    private val video = downloadPlanTestVideo(71, "Fixture", "Studio", "3", 720)
        .copy(url = "https://media.example.test/episode-720p.mp4")

    @Before fun isolateStorage() {
        ShadowEnvironment.setExternalStorageDirectory(cache.root.toPath())
    }

    @Test @Config(shadows = [HostFileUris::class])
    fun recoveredFilePublishesProgressBeforeTheIndexConfirmsCompletion() {
        val attempt = Attempt()
        val file = attempt.seedFile()
        assertEquals(file, Uri.fromFile(file).toString().toOfflineLocalFile())
        val expected = file.readBytes()
        attempt.run()

        val running = attempt.history.first { it.state == DownloadTaskState.Running && it.downloadedBytes > 0 }
        assertEquals(1, running.attemptCount)
        assertEquals(expected.size.toLong(), running.totalBytes)
        assertTrue(running.qualityTitle.contains("Studio"))
        val finished = attempt.task
        assertEquals(DownloadTaskState.Completed, finished.state, finished.message)
        assertEquals(1f, finished.progress)
        assertEquals(expected.size.toLong(), finished.downloadedBytes)
        assertEquals(finished.totalBytes, finished.downloadedBytes)
        assertEquals(0L, finished.bytesPerSecond)
        val saved = requireNotNull(attempt.storage.read(video.animeId)).videos.single()
        assertEquals(video.id, saved.id)
        assertEquals(expected.size.toLong(), saved.completedDownloadFile(PreferredQuality.P720)?.bytes)
        assertContentEquals(expected, file.readBytes())
        assertTrue(attempt.requests.isEmpty())
    }

    @Test fun pauseBetweenTransferAndRegistrationKeepsTheFileForResume() {
        val attempt = Attempt()
        val file = attempt.seedFile()
        attempt.onProgress = { attempt.queue.requestPause(it) }
        attempt.run()

        assertEquals(DownloadTaskState.Paused, attempt.task.state)
        assertEquals(file.length(), attempt.task.downloadedBytes)
        assertFalse(attempt.queue.isStopRequested(attempt.id))
        assertTrue(file.isFile)
        assertNull(attempt.storage.read(video.animeId, cleanup = false))
    }

    @Test fun cancellationBetweenTransferAndRegistrationRemovesTheUncommittedFile() {
        val attempt = Attempt()
        val file = attempt.seedFile()
        attempt.onProgress = attempt.queue::requestCancel
        attempt.run()

        assertEquals(DownloadTaskState.Cancelled, attempt.task.state)
        assertFalse(attempt.queue.isStopRequested(attempt.id))
        assertFalse(file.exists())
        assertNull(attempt.storage.read(video.animeId, cleanup = false))
    }

    @Test fun rejectedSourcePageRecordsOneFailedAttemptWithTheHttpStatus() {
        val source = video.copy(url = "https://media.example.test/player/71")
        val attempt = Attempt(source)
        attempt.run()

        assertEquals(listOf(source.url), attempt.requests)
        assertEquals(DownloadTaskState.Failed, attempt.task.state)
        assertEquals(1, attempt.task.attemptCount)
        assertEquals("${attempt.runtime.text(R.string.help_download_failed)} (HTTP 410)", attempt.task.message)
        assertEquals(0L, attempt.task.bytesPerSecond)
        assertNull(attempt.storage.read(source.animeId))
    }

    @Test fun automaticQualityCannotChooseBetweenManifestRenditions() {
        val attempt = Attempt(video.copy(url = "https://media.example.test/master.m3u8"), PreferredQuality.Auto)
        attempt.run()

        assertEquals(DownloadTaskState.Failed, attempt.task.state)
        assertEquals(attempt.runtime.text(R.string.ui_no_episodes_to_download), attempt.task.message)
        assertTrue(attempt.requests.isEmpty())
    }

    @Test fun offlinePauseDoesNotSpendAnAttemptAndManualCancelWinsAtTheNextCheckpoint() {
        val attempt = Attempt()
        attempt.connect(internet = false)
        attempt.run()
        assertEquals(DownloadTaskState.Paused, attempt.task.state)
        assertTrue(attempt.task.waitingForUnmetered)
        assertEquals(0, attempt.task.attemptCount)
        attempt.queue.requestCancel(attempt.id)
        attempt.run()
        assertEquals(DownloadTaskState.Cancelled, attempt.task.state)
        assertFalse(attempt.queue.isStopRequested(attempt.id))
        assertTrue(attempt.requests.isEmpty())
    }

    @Test fun resumeDispatchesThePinnedEpisodeOnceAndResetsAttemptCounters() {
        DownloadCenter.switchAccount(app, 42)
        val queue = DownloadCenter.controller
        val id = queue.addTask(request(video, PreferredQuality.P720))
        val service = ServiceCapture(app)
        try {
            queue.updateTask(id, checkpoint())
            queue.requestPause(id)
            DownloadCenter.resumeTask(service, id)
            DownloadCenter.resumeTask(service, id)
            val queued = requireNotNull(queue.task(id))
            assertEquals(DownloadTaskState.Queued, queued.state)
            assertFalse(queue.isStopRequested(id))
            assertEquals(0f, queued.progress)
            assertEquals(0L, queued.downloadedBytes)
            assertEquals(-1L, queued.totalBytes)
            assertEquals(0, queued.attemptCount)
            assertFalse(queued.waitingForUnmetered)
            assertPinnedEpisode(service.commands.single(), id)
        } finally {
            queue.removeTask(id)
        }
    }

    @Test fun failedServiceStartRestoresTheWholeBatchCheckpointAndPropagatesTheError() {
        val queue = DownloadCenter.controller
        val id = queue.addTask(DownloadTaskRequest(
            video.animeId, null, "Title", "Batch", isBatchSummary = true,
            planId = "batch", batchKey = "batch", batchTotal = 4, batchCompleted = 1,
        ))
        val failure = IllegalStateException("service unavailable")
        val service = ServiceCapture(app) {
            assertEquals(0.25f, queue.task(id)?.progress)
            throw failure
        }
        try {
            queue.updateTask(id, checkpoint().copy(state = DownloadTaskState.Failed))
            val before = requireNotNull(queue.task(id))
            assertSame(failure, assertFailsWith<IllegalStateException> { queue.resumeTask(service, id) })
            assertEquals(before, queue.task(id))
            assertEquals(DOWNLOAD_ACTION_PLAN, service.commands.single().action)
        } finally {
            queue.removeTask(id)
        }
    }

    @Test @Config(sdk = [35])
    fun backgroundStartRestrictionDefersResumeWithoutLosingTheCheckpoint() {
        val queue = DownloadCenter.controller
        val id = queue.addTask(request(video, PreferredQuality.P720))
        val service = ServiceCapture(app) { throw ForegroundServiceStartNotAllowedException("background") }
        try {
            queue.updateTask(id, checkpoint().copy(state = DownloadTaskState.Paused, waitingForUnmetered = true))
            val before = requireNotNull(queue.task(id))
            queue.resumeTask(service, id)
            assertEquals(before, queue.task(id))
            assertEquals(1, service.commands.size)
        } finally {
            queue.removeTask(id)
        }
    }

    private fun checkpoint() = DownloadTaskUpdate(
        state = DownloadTaskState.Running, progress = 0.25f,
        downloadedBytes = 250, totalBytes = 1_000, bytesPerSecond = 15, attemptCount = 3,
    )

    private fun assertPinnedEpisode(intent: Intent, id: Long) {
        assertEquals(DOWNLOAD_ACTION_VIDEO, intent.action)
        assertEquals("profile_42", intent.getStringExtra(DOWNLOAD_EXTRA_OWNER))
        assertEquals(id, intent.getLongExtra(DOWNLOAD_EXTRA_TASK_ID, -1))
        assertEquals(video.id, intent.getLongExtra(DOWNLOAD_EXTRA_VIDEO_ID, -1))
        assertEquals(video.animeId, intent.getLongExtra(DOWNLOAD_EXTRA_ANIME_ID, -1))
        assertEquals(video.downloadEpisodeKey, intent.getStringExtra(DOWNLOAD_EXTRA_EPISODE_KEY))
        assertEquals(video.downloadPlanVoiceKey, intent.getStringExtra(DOWNLOAD_EXTRA_VOICE_KEY))
        assertEquals(video.downloadSourceKey, intent.getStringExtra(DOWNLOAD_EXTRA_SOURCE_KEY))
        assertEquals(video.playerId, intent.getLongExtra(DOWNLOAD_EXTRA_PLAYER_ID, -1))
        assertEquals(PreferredQuality.P720.name, intent.getStringExtra(DOWNLOAD_EXTRA_QUALITY_NAME))
    }

    // Android's Uri.fromFile assumes an absolute path starts with '/'. A Windows drive needs a URI path.
    @Implements(Uri::class)
    class HostFileUris {
        companion object {
            @JvmStatic
            @Implementation
            fun fromFile(file: File): Uri = Uri.parse("file://${file.toURI().rawPath}")
        }
    }

    private class ServiceCapture(app: Application, val onStart: () -> Unit = {}) : ContextWrapper(app) {
        val commands = mutableListOf<Intent>()
        override fun startForegroundService(service: Intent): ComponentName {
            commands += service
            onStart()
            DownloadService.commands.discard(requireNotNull(service.getStringExtra(DOWNLOAD_EXTRA_COMMAND_ID)))
            return requireNotNull(service.component)
        }
    }

    private fun request(source: VideoVariant, quality: PreferredQuality) = DownloadTaskRequest(
        source.animeId, source.id, "Title", "Episode", groupKey = source.groupKey,
        preferredQualityName = quality.name, episodeKey = source.downloadEpisodeKey,
        voiceKey = source.downloadPlanVoiceKey, playerId = source.playerId, sourceKey = source.downloadSourceKey,
    )

    private inner class Attempt(
        private val source: VideoVariant = video,
        private val quality: PreferredQuality = PreferredQuality.P720,
    ) {
        val storage = OfflineAnimeStorage(app)
        val requests = mutableListOf<String>()
        val history = mutableListOf<DownloadTaskUi>()
        var onProgress: (Long) -> Unit = {}
        val queue = DownloadCenterController(onPublish = { snapshot ->
            val current = snapshot.tasks.single()
            history += current
            if (current.state == DownloadTaskState.Running && current.downloadedBytes > 0) onProgress(current.id)
        })
        val id = queue.addTask(request(source, quality))
        val task get() = requireNotNull(queue.task(id))
        private val settings = AppSettingsStorage(app)
        val runtime = DownloadTaskRuntime(app, settings, {}, queue)
        private val http = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            requests += request.url.toString()
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                .code(410).message("Gone").body("".toResponseBody()).build()
        }.build()
        private val domains = SiteDomainResolver(http, listOf("https://catalog.example.test"))
        private val repository = YummyAnimeRepository(
            api = profileNavigationApi { error("Unexpected title refresh") },
            siteDomainResolver = domains,
            videoStreamResolver = VideoStreamResolver(siteDomainResolver = domains, client = http),
            offlineStorage = storage,
        )

        init {
            connect(internet = true)
        }

        fun connect(internet: Boolean) {
            val manager = requireNotNull(app.getSystemService(ConnectivityManager::class.java))
            val network = ShadowNetworkCapabilities.newInstance()
            shadowOf(network).addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            if (internet) shadowOf(network).addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            shadowOf(manager).setNetworkCapabilities(requireNotNull(manager.activeNetwork), network)
        }

        fun seedFile(): File {
            // A complete MP4 at the writer's exact target exercises recovery without opening a media connection.
            val file = storage.targetFile(source, "mp4", "720p")
            check(file.toPath().startsWith(cache.root.toPath()))
            file.writeBytes(byteArrayOf(0, 0, 0, 16) + "ftypisom".encodeToByteArray() + ByteArray(4) +
                byteArrayOf(0, 0, 0, 16) + "mdat".encodeToByteArray() + ByteArray(8))
            return file
        }

        fun run() = runBlocking {
            val worker = DownloadVideoProcessor(app, repository, settings, DownloadExecutionLimits(), runtime, queue)
            val details = hostAnimeDetails(source.animeId)
            worker.process(id, details.title, details, source, quality, parentTaskId = null)
        }
    }
}
