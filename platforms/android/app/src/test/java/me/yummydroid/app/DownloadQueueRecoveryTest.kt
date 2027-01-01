package me.yummydroid.app

import android.app.Application
import android.content.Intent
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import me.yummydroid.app.data.AnimeDetails
import me.yummydroid.app.data.AppSettings
import me.yummydroid.app.data.AppSettingsStorage
import me.yummydroid.app.data.DownloadProgressInfo
import me.yummydroid.app.data.PreferredQuality
import me.yummydroid.app.data.VideoVariant
import me.yummydroid.app.data.YummyAnimeRepository
import me.yummydroid.app.data.downloadEpisodeKey
import me.yummydroid.app.data.downloadPlanVoiceKey
import me.yummydroid.app.data.downloadSourceKey
import me.yummydroid.app.ui.profileNavigationApi
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
class DownloadQueueRecoveryTest {
    @Test fun legacyResumeSavesResolvedIdentityBeforeTheTransferStarts() {
        val fixture = QueueFixture()
        val id = fixture.enqueue()
        fixture.resume(id)

        val started = fixture.started.single()
        assertEquals(id, started.id)
        assertEquals(DownloadTaskState.Running, started.state)
        assertEquals(fixture.video.downloadEpisodeKey, started.episodeKey)
        assertEquals(fixture.video.downloadPlanVoiceKey, started.voiceKey)
        assertEquals(fixture.video.playerId, started.playerId)
        assertEquals(fixture.video.downloadSourceKey, started.sourceKey)
        assertEquals(PreferredQuality.P720.name, started.preferredQualityName)
    }

    @Test fun refreshedVideoIdCannotResumeAnUnrelatedEpisode() {
        val fixture = QueueFixture()
        val id = fixture.enqueue(episodeKey = "2")
        fixture.resume(id)

        val rejected = fixture.task(id)
        assertTrue(fixture.started.isEmpty())
        assertEquals(DownloadTaskState.Failed, rejected.state)
        assertEquals("2", rejected.episodeKey)
        assertEquals(fixture.runtime.text(R.string.ui_no_episodes_to_download), rejected.message)
        assertFalse(rejected.waitingForUnmetered)
    }

    @Test fun pauseDuringMetadataLookupPreventsTransferAndPreservesSavedBytes() {
        val fixture = QueueFixture()
        val id = fixture.enqueue()
        fixture.queue.updateTask(id, DownloadTaskUpdate(downloadedBytes = 150L, totalBytes = 400L))
        fixture.onLookup = { fixture.queue.requestPause(id) }

        fixture.resume(id)

        val paused = fixture.task(id)
        assertTrue(fixture.started.isEmpty())
        assertEquals(DownloadTaskState.Paused, paused.state)
        assertEquals(150L, paused.downloadedBytes)
        assertEquals(400L, paused.totalBytes)
        assertFalse(fixture.queue.isStopRequested(id))
        assertFalse(paused.shouldResumeAutomatically(includeInterrupted = true))
    }

    @Test fun invalidQualityOrMismatchedPlanFailsBeforeLookingUpAnEpisode() {
        val fixture = QueueFixture()
        fixture.onLookup = { error("Invalid task reached the catalog") }
        val invalidQuality = fixture.queue.addTask(
            DownloadTaskRequest(4L, 5L, "Title", "Episode", preferredQualityName = "obsolete"),
        )
        val qualityError = assertFailsWith<IllegalArgumentException> { fixture.resume(invalidQuality) }
        assertEquals(fixture.runtime.text(R.string.ui_download_start_failed), qualityError.message)

        val first = planEpisode(11)
        val plan = testDownloadPlan(listOf(first), listOf(first)).plan
        val storage = DownloadPlanStorage(RuntimeEnvironment.getApplication(), null)
        storage.save(plan)
        val wrongQuality = fixture.queue.addTask(
            DownloadTaskRequest(first.animeId, first.id, "Anime", "1",
                preferredQualityName = PreferredQuality.P720.name, planId = plan.id),
        )
        val planError = assertFailsWith<IllegalArgumentException> { fixture.resume(wrongQuality) }
        assertEquals(fixture.runtime.text(R.string.ui_download_plan_failed), planError.message)
        assertEquals(plan, storage.read(plan.id))
        assertTrue(fixture.started.isEmpty())
    }

    @Test fun manualStopClearsAutomaticRecoveryAndKeepsTheLastProgress() {
        val fixture = QueueFixture()
        val id = fixture.enqueue()
        fixture.queue.updateTask(id, DownloadTaskUpdate(downloadedBytes = 247L, totalBytes = 500L))
        fixture.runtime.pauseForNetwork(id, AppSettings(allowMeteredDownloads = true))
        val waiting = fixture.task(id)
        assertEquals(fixture.runtime.text(R.string.ui_download_network_waiting), waiting.message)
        assertTrue(waiting.shouldResumeAutomatically(includeInterrupted = true))
        fixture.runtime.updateInterruptedTask(id, DownloadTaskInterruption.Paused, waitingForUnmetered = false)
        val paused = fixture.task(id)
        assertFalse(paused.shouldResumeAutomatically(includeInterrupted = true))
        assertEquals(fixture.runtime.text(paused.state.titleRes), paused.message)
        assertEquals(247L, paused.downloadedBytes)
        fixture.runtime.updateInterruptedTask(id, DownloadTaskInterruption.Cancelled)
        val cancelled = fixture.task(id)
        assertEquals(DownloadTaskState.Cancelled, cancelled.state)
        assertEquals(fixture.runtime.text(cancelled.state.titleRes), cancelled.message)
        assertFalse(cancelled.shouldResumeAutomatically(includeInterrupted = true))
    }

    @Test fun allEpisodesReplacesThePreparingRowWithOneSharedBatch() {
        val fixture = QueueFixture()
        val request = Intent(DOWNLOAD_ACTION_ANIME)
            .putExtra(DOWNLOAD_EXTRA_ANIME_ID, fixture.video.animeId)
            .putExtra(DOWNLOAD_EXTRA_GROUP_KEY, fixture.video.groupKey)
            .putExtra(DOWNLOAD_EXTRA_QUALITY_NAME, PreferredQuality.P720.name)
        fixture.process(request)

        val queued = fixture.queue.state.value.tasks
        assertEquals(2, queued.size)
        assertEquals(setOf(5L, 6L), queued.mapNotNull { it.videoId }.toSet())
        assertEquals(setOf("1", "2"), queued.map { it.episodeKey }.toSet())
        assertTrue(queued.map { it.batchKey }.distinct().single().isNotBlank())
        assertEquals(queued.map { it.id }.toSet(), fixture.started.map { it.id }.toSet())
        assertTrue(queued.all { it.preferredQualityName == PreferredQuality.P720.name })
    }

    @Test fun networkPauseKeepsProgressAndOnlyResumesAutomaticallyUntilTheViewerChanges() {
        val fixture = QueueFixture()
        val id = fixture.enqueue()
        val runtime = fixture.runtime
        runtime.updateExecutionStatus(id, DownloadExecutionStatus.Running(2))
        runtime.updateAttemptSource(id, "Updated", fixture.video, PreferredQuality.P720)
        val progress = DownloadProgressInfo(
            fraction = 0.25f, downloadedBytes = 100L, totalBytes = 400L, bytesPerSecond = 20L,
            qualityTitle = "720p", voiceTitle = "Selected voice",
        )
        runtime.updateTaskProgress(id, fixture.video, PreferredQuality.P720, progress, attempt = 2)
        val running = fixture.task(id)
        assertEquals("Updated", running.title)
        assertTrue(running.qualityTitle.contains("Selected voice"))
        assertEquals(20L, running.bytesPerSecond)
        runtime.pauseForNetwork(id, AppSettings(allowMeteredDownloads = false))

        val paused = fixture.task(id)
        assertEquals(DownloadTaskState.Paused, paused.state)
        assertTrue(paused.shouldResumeAutomatically(includeInterrupted = false))
        assertEquals(100L, paused.downloadedBytes)
        assertEquals(400L, paused.totalBytes)
        assertEquals(0.25f, paused.progress)
        assertEquals(0L, paused.bytesPerSecond)
        assertEquals(2, paused.attemptCount)
        fixture.queue.retire()
        assertFalse(fixture.task(id).shouldResumeAutomatically(includeInterrupted = true))
        assertEquals(100L, fixture.task(id).downloadedBytes)
    }

    private class QueueFixture : DownloadRequestTaskController, DownloadVideoTaskProcessor {
        private val context = RuntimeEnvironment.getApplication()
        val queue = DownloadCenterController()
        val runtime = DownloadTaskRuntime(context, AppSettingsStorage(context), {}, queue)
        val video = playbackSourceVideo(5, "Fixture", 1, "https://media.example.test/1.mp4")
            .copy(animeId = 4, episode = "1", dubbing = "Voice")
        val started = mutableListOf<DownloadTaskUi>()
        var onLookup: () -> Unit = {}

        fun task(id: Long) = requireNotNull(queue.task(id))

        fun enqueue(episodeKey: String = "") = queue.addTask(
            DownloadTaskRequest(
                video.animeId, video.id, "Title", "Episode", groupKey = video.groupKey,
                preferredQualityName = PreferredQuality.P720.name, episodeKey = episodeKey,
            ),
        )

        fun resume(id: Long) = process(Intent().putExtra(DOWNLOAD_EXTRA_TASK_ID, id))

        fun process(intent: Intent) = runBlocking {
            val api = profileNavigationApi {
                onLookup()
                """{"anime_id":4,"title":"Title","videos":[${episode(1)},${episode(2)}]}"""
            }
            DownloadRequestIntentProcessor(
                YummyAnimeRepository(api = api), runtime, this@QueueFixture, this@QueueFixture, queue,
                DownloadPlanStorage(context, null),
            ).process(intent)
        }

        private fun episode(number: Int) = """
            {"video_id":${4 + number},"number":"$number","index":$number,
             "data":{"player":"Fixture","dubbing":"Voice"},"iframe_url":"https://media.example.test/$number.mp4"}
        """

        override fun canStart(taskId: Long) = true
        override fun handleStartFailure(taskId: Long, throwable: Throwable, fallbackMessageRes: Int): Nothing = throw throwable

        override fun removeFinishedTask(taskId: Long) {
            if (task(taskId).state.releasesDownload) queue.removeTask(taskId)
        }

        override suspend fun process(
            taskId: Long, detailsTitle: String, details: AnimeDetails, video: VideoVariant,
            preferredQuality: PreferredQuality, parentTaskId: Long?,
        ) {
            started += task(taskId)
        }
    }
}
