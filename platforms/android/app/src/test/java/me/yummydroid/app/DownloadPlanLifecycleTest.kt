package me.yummydroid.app

import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import me.yummydroid.app.data.AnimeDetails
import me.yummydroid.app.data.AppSettingsStorage
import me.yummydroid.app.data.PreferredQuality
import me.yummydroid.app.data.VideoVariant
import me.yummydroid.app.data.YummyAnimeRepository
import me.yummydroid.app.data.downloadPlanVoiceKey
import me.yummydroid.app.ui.profileNavigationApi
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowNetworkCapabilities

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
class DownloadPlanLifecycleTest {
    @Test fun restoredLastCheckpointFinishesWithoutLookingUpTheTitleAgain() {
        val batch = GuestBatch()
        val summaryId = batch.addSummary()
        batch.storage.record(batch.plan.id, batch.plan.items.first().slot, DownloadTaskState.Completed)
        batch.storage.record(batch.plan.id, batch.plan.items.last().slot, DownloadTaskState.Cancelled)

        batch.runPlan(summaryId)

        assertEquals(0, batch.lookups)
        assertEquals(summaryId, batch.summary.id)
        assertEquals(DownloadTaskState.Completed, batch.summary.state)
        assertEquals(1, batch.summary.batchCompleted)
        assertEquals(2, batch.summary.batchTotal)
        assertEquals(1f, batch.summary.progress)
        assertNull(batch.saved())
    }

    @Test fun mismatchedTitleFailsOnlyTheRequestedSummaryAndKeepsTheOriginalPlan() {
        val batch = GuestBatch()
        val summaryId = batch.addSummary()

        batch.runPlan(summaryId, animeId = 999L)

        assertEquals(DownloadTaskState.Failed, batch.summary.state)
        assertEquals(batch.runtime.text(R.string.ui_download_plan_failed), batch.summary.message)
        assertEquals(batch.plan, batch.saved())
        assertEquals(0, batch.lookups)
    }

    @Test fun unavailableEpisodesStayRetryableAlongsideAPreviouslyCancelledEpisode() {
        val batch = GuestBatch()
        val cancelled = batch.plan.items.first().slot
        batch.storage.record(batch.plan.id, cancelled, DownloadTaskState.Cancelled)
        batch.available = emptyList()

        batch.runPlan()

        assertEquals(DownloadTaskState.Failed, batch.summary.state)
        assertEquals(0.5f, batch.summary.progress)
        assertEquals(2, batch.summary.batchTotal)
        assertEquals(0, batch.summary.batchCompleted)
        val saved = requireNotNull(batch.saved())
        assertEquals(setOf(cancelled), saved.results.cancelled)
        assertEquals(batch.plan.items.last(), saved.items.single())
        assertEquals(1, batch.tasks.size)
    }

    @Test fun occupiedEpisodesDoNotCreateDuplicateWorkers() {
        val batch = GuestBatch()
        val occupied = batch.videos.map { video ->
            batch.queue.addTask(DownloadTaskRequest(video.animeId, video.id, "Standalone", video.episode))
        }

        batch.runPlan()

        assertEquals(DownloadTaskState.Completed, batch.summary.state)
        assertEquals(0, batch.summary.batchTotal)
        assertEquals(1f, batch.summary.progress)
        assertEquals(occupied.toSet(), batch.tasks.filterNot { it.isBatchSummary }.map { it.id }.toSet())
        assertNull(batch.saved())
    }

    @Test fun losingConnectivityBeforeTransferKeepsThePlanAndItsEpisodeRowsForRetry() {
        val batch = GuestBatch()
        batch.runPlan()

        val children = batch.tasks.filterNot { it.isBatchSummary }
        assertEquals(DownloadTaskState.Paused, batch.summary.state)
        assertEquals(0, batch.summary.batchCompleted)
        assertEquals(2, children.size)
        assertEquals(setOf("1", "2"), children.map { it.episodeKey }.toSet())
        assertTrue(children.all { it.state == DownloadTaskState.Paused && it.waitingForUnmetered })
        assertTrue(children.all { it.batchKey == batch.plan.id })
        assertEquals(batch.plan, batch.saved())
    }

    @Test fun restoredWifiResumesOnlyTheBatchUnlessTheViewerPausedIt() {
        val automatic = GuestBatch()
        automatic.runDuringWifiLoss(pauseByUser = false)
        assertEquals(DownloadTaskState.Paused, automatic.summary.state)
        assertEquals(2, automatic.tasks.count { !it.isBatchSummary && it.waitingForUnmetered })
        assertEquals(listOf(automatic.summary), automatic.tasks.automaticResumeTargets(includeInterrupted = false))

        val manual = GuestBatch()
        manual.runDuringWifiLoss(pauseByUser = true)
        assertEquals(DownloadTaskState.Paused, manual.summary.state)
        assertTrue(manual.tasks.any { !it.isBatchSummary && it.waitingForUnmetered })
        assertFalse(manual.summary.waitingForUnmetered)
        assertTrue(manual.tasks.automaticResumeTargets(includeInterrupted = false).isEmpty())
    }

    @Test fun cancellationAtAdmissionRemovesBothWorkersAndReleasesTheirPlan() {
        val batch = GuestBatch()
        batch.cancelNewChildren = true
        batch.runPlan()

        assertEquals(2, batch.cancelled.size)
        assertEquals(DownloadTaskState.Cancelled, batch.summary.state)
        assertEquals(1f, batch.summary.progress)
        assertEquals(0, batch.summary.batchCompleted)
        assertEquals(1, batch.tasks.size)
        assertNull(batch.saved())
    }

    @Test fun offlineRetryKeepsSavedResultsAndDoesNotRefreshMetadata() {
        val batch = GuestBatch()
        val summaryId = batch.addSummary()
        val completed = batch.plan.items.first().slot
        batch.storage.record(batch.plan.id, completed, DownloadTaskState.Completed)
        batch.metadataAvailable = false
        batch.runPlan(summaryId)

        assertEquals(0, batch.lookups)
        assertEquals(DownloadTaskState.Failed, batch.summary.state)
        assertFalse(batch.summary.waitingForUnmetered)
        assertEquals(1, batch.summary.batchCompleted)
        assertEquals(setOf(completed), requireNotNull(batch.saved()).results.completed)
    }

    @Test fun separateEpisodeRetriesCheckpointEachResultBeforeReleasingTheBatch() {
        val batch = GuestBatch()
        val id = batch.addSummary()
        batch.retryChild(0, DownloadTaskState.Completed)

        val checkpoint = requireNotNull(batch.saved())
        assertEquals(setOf(batch.plan.items.first().slot), checkpoint.results.completed)
        assertEquals(batch.plan.items.last(), checkpoint.items.single())
        assertEquals(1, batch.summary.batchCompleted)
        assertEquals(0.5f, batch.summary.progress)
        assertTrue(batch.summary.isUnfinished)

        batch.retryChild(1, DownloadTaskState.Cancelled)

        assertEquals(id, batch.summary.id)
        assertEquals(DownloadTaskState.Completed, batch.summary.state)
        assertEquals(1f, batch.summary.progress)
        assertEquals(1, batch.summary.batchCompleted)
        assertEquals(1, batch.tasks.size)
        assertNull(batch.saved())
    }

    @Test fun failedRetryNeverConsumesItsPositionOrAdvancesTheSummary() {
        val batch = GuestBatch()
        batch.addSummary()
        batch.retryChild(0, DownloadTaskState.Failed)

        assertEquals(DownloadTaskState.Failed, batch.tasks.single { !it.isBatchSummary }.state)
        assertEquals(0f, batch.summary.progress)
        assertEquals(0, batch.summary.batchCompleted)
        assertEquals(batch.plan, batch.saved())
    }

    private class GuestBatch {
        val videos = (1L..2L).map { id ->
            downloadPlanTestVideo(id, "Fixture", "Voice", id.toString(), 720)
                .copy(playerId = 3, url = "https://media.example.test/$id.mp4")
        }
        private val voice = videos.first().downloadPlanVoiceKey
        val plan = buildDownloadPlan(
            100, "Saved", videos, listOf(PreferredQuality.P720), setOf(voice), listOf(voice), onlyMissing = false,
        ).plan
        private val app = RuntimeEnvironment.getApplication()
        private val settings = AppSettingsStorage(app)
        val storage = DownloadPlanStorage(app, null)
        val queue = DownloadCenterController(onPublish = ::onQueueChanged)
        val tasks get() = queue.state.value.tasks
        val summary get() = tasks.single { it.isBatchSummary }
        val runtime = DownloadTaskRuntime(app, settings, {}, queue)
        private val controller = DownloadIntentTaskController(app, settings, runtime, queue)
        private var onChildChange: (DownloadTaskUi) -> Unit = {}
        var cancelNewChildren = false
        val cancelled = mutableSetOf<Long>()
        var metadataAvailable = true
        var available = videos
        var lookups = 0
        private val repository = YummyAnimeRepository(isNetworkAvailable = { metadataAvailable }, api = profileNavigationApi {
            lookups++
            val rows = available.joinToString(",") { video ->
                """{"video_id":${video.id},"number":"${video.episode}","index":${video.index},
                   "data":{"player":"Fixture","player_id":3,"dubbing":"Voice"},"iframe_url":"${video.url}"}"""
            }
            """{"anime_id":100,"title":"Refreshed","videos":[$rows]}"""
        })

        init {
            setWifi(true)
            storage.save(plan)
        }

        private fun setWifi(connected: Boolean) {
            val manager = requireNotNull(app.getSystemService(ConnectivityManager::class.java))
            val capabilities = ShadowNetworkCapabilities.newInstance()
            shadowOf(capabilities).addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            val transport = if (connected) NetworkCapabilities.TRANSPORT_WIFI else NetworkCapabilities.TRANSPORT_CELLULAR
            shadowOf(capabilities).addTransportType(transport)
            shadowOf(manager).setNetworkCapabilities(requireNotNull(manager.activeNetwork), capabilities)
            check(DownloadNetworkPolicy.canDownloadNow(app, settings.read()) == connected)
        }

        fun runDuringWifiLoss(pauseByUser: Boolean) {
            var lostWifi = false
            onChildChange = { child ->
                if (!lostWifi && child.state == DownloadTaskState.Queued) {
                    check(summary.state == DownloadTaskState.Running)
                    setWifi(false)
                    lostWifi = true
                }
                if (pauseByUser && child.waitingForUnmetered && summary.state == DownloadTaskState.Running) {
                    queue.requestPause(summary.id)
                }
            }
            runPlan()
            check(lostWifi)
            setWifi(true)
        }

        private fun onQueueChanged(snapshot: DownloadQueueSnapshot) {
            snapshot.tasks.firstOrNull { !it.isBatchSummary }?.let(onChildChange)
            if (!cancelNewChildren) return
            val child = snapshot.tasks.firstOrNull { !it.isBatchSummary && it.state == DownloadTaskState.Queued } ?: return
            if (cancelled.add(child.id)) queue.requestCancel(child.id)
        }

        fun saved() = storage.read(plan.id)

        fun addSummary() = queue.addTask(DownloadTaskRequest(
            plan.animeId, null, plan.animeTitle, "Batch", planId = plan.id, batchKey = plan.id,
            batchTotal = plan.total, isBatchSummary = true,
        ))

        fun runPlan(summaryId: Long = 0L, animeId: Long = plan.animeId) = runBlocking {
            // The worker can see the simulated metered network, but never a usable connection.
            val offline = object : ContextWrapper(app) {
                override fun getSystemService(name: String): Any? =
                    if (name == Context.CONNECTIVITY_SERVICE && DownloadNetworkPolicy.canDownloadNow(app, settings.read())) {
                        null
                    } else super.getSystemService(name)
            }
            check(!DownloadNetworkPolicy.canDownloadNow(offline, settings.read()))
            val worker = DownloadVideoProcessor(offline, repository, settings, DownloadExecutionLimits(), runtime, queue)
            val intent = Intent(DOWNLOAD_ACTION_PLAN)
                .putExtra(DOWNLOAD_EXTRA_PLAN_ID, plan.id)
                .putExtra(DOWNLOAD_EXTRA_ANIME_ID, animeId)
                .putExtra(DOWNLOAD_EXTRA_TASK_ID, summaryId)
            DownloadPlanIntentProcessor(storage, queue, repository, runtime, worker, controller).process(intent)
        }

        fun retryChild(index: Int, result: DownloadTaskState) = runBlocking {
            val entry = plan.pendingProgress().entry(index)
            val member = requireNotNull(entry.member)
            val request = member.request(videos[index], plan.preferredQuality, plan.animeTitle, summary.batchCompleted)
            val id = queue.addTask(request)
            val attempts = mutableListOf<Pair<Long, Long>>()
            val worker = object : DownloadVideoTaskProcessor {
                override suspend fun process(
                    taskId: Long, detailsTitle: String, details: AnimeDetails, video: VideoVariant,
                    preferredQuality: PreferredQuality, parentTaskId: Long?,
                ) {
                    attempts += taskId to video.id
                    queue.updateTask(taskId, DownloadTaskUpdate(state = result))
                }
            }
            DownloadRequestIntentProcessor(repository, runtime, worker, controller, queue, storage)
                .process(Intent().putExtra(DOWNLOAD_EXTRA_TASK_ID, id))
            assertEquals(listOf(id to videos[index].id), attempts)
        }
    }
}
