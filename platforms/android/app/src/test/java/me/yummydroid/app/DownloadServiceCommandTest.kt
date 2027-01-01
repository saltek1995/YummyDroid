package me.yummydroid.app

import android.app.Application
import android.app.Notification
import android.app.Service
import android.content.ComponentName
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.os.Looper
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import me.yummydroid.app.data.AppSettingsStorage
import me.yummydroid.app.data.PreferredQuality
import me.yummydroid.app.data.YummyAnimeRepository
import me.yummydroid.app.ui.profileNavigationApi
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class DownloadServiceCommandTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val request = DownloadTaskRequest(15, 42, "Series", "Episode 2", groupKey = "Fixture|Voice")

    @Before fun disconnectDevice() {
        val connectivity = requireNotNull(app.getSystemService(ConnectivityManager::class.java))
        shadowOf(connectivity).setDefaultNetworkActive(false)
        check(!DownloadNetworkPolicy.canDownloadNow(app, AppSettingsStorage(app).read()))
    }

    @After fun releaseFixtureQueue() {
        DownloadCenter.controller.clearAll()
        DownloadCenter.switchAccount(app, null)
    }

    @Test fun emptyRestartAndStaleViewerDeliveryStopWithoutAdmittingWork() = withService { service ->
        assertNull(service.onBind(null))
        assertEquals(Service.START_NOT_STICKY, service.onStartCommand(null, 0, 1))
        assertEquals(1, shadowOf(service).stopSelfResultId)

        DownloadService.enqueueVideo(app, 15, 42, request.groupKey, PreferredQuality.P720)
        val intent = takeCommand().putExtra(DOWNLOAD_EXTRA_OWNER, "former-viewer")
        assertFalse(DownloadService.commands.isIdle())
        assertEquals(Service.START_NOT_STICKY, service.onStartCommand(intent, 0, 2))
        assertTrue(DownloadService.commands.isIdle())
        assertTrue(DownloadCenter.state.value.tasks.isEmpty())
        assertEquals(2, shadowOf(service).stopSelfResultId)
        assertTrue(shadowOf(service).isForegroundStopped)
    }

    @Test fun guestTitleCommandWaitsForNetworkAndCanBeDeliveredOnlyOnce() = withService { service ->
        DownloadService.enqueueAnime(app, 15, request.groupKey, PreferredQuality.P720)
        val intent = takeCommand()
        assertEquals(DOWNLOAD_ACTION_ANIME, intent.action)
        assertEquals(DownloadCenter.controller.profileId.downloadOwnerKey, intent.getStringExtra(DOWNLOAD_EXTRA_OWNER))
        deliverAndWait(service, intent, 3)

        val waiting = DownloadCenter.state.value.tasks.single()
        assertNull(waiting.videoId)
        assertEquals(15L, waiting.animeId)
        assertEquals(request.groupKey, waiting.groupKey)
        assertEquals(PreferredQuality.P720.name, waiting.preferredQualityName)
        assertEquals(DownloadTaskState.Paused, waiting.state)
        assertTrue(waiting.waitingForUnmetered)

        deliverAndWait(service, intent, 4)
        assertEquals(waiting, DownloadCenter.state.value.tasks.single())
    }

    @Test fun matchingOwnerExtraStillRequiresTheStoredViewerAtExecutionTime() = withService { service ->
        // The queue was opened for a viewer, but the device now has only a guest session.
        DownloadCenter.switchAccount(app, 37L)
        val queue = DownloadCenter.controller
        val id = queue.addTask(request)
        queue.updateTask(id, DownloadTaskUpdate(downloadedBytes = 250L, totalBytes = 1_000L))
        DownloadServiceStarter.enqueueTask(app, requireNotNull(queue.task(id)), queue)
        val command = takeCommand()
        assertEquals(queue.profileId.downloadOwnerKey, command.getStringExtra(DOWNLOAD_EXTRA_OWNER))
        deliverAndWait(service, command, 5)

        val stopped = requireNotNull(queue.task(id))
        assertEquals(DownloadTaskState.Paused, stopped.state)
        assertEquals(250L, stopped.downloadedBytes)
        assertFalse(stopped.waitingForUnmetered)
        assertFalse(stopped.shouldResumeAutomatically(includeInterrupted = true))
    }

    @Test fun timeoutPreservesBytesAndMarksOnlyRunningWorkForRecovery() = withService { service ->
        val queue = DownloadCenter.controller
        val id = queue.addTask(request)
        queue.updateTask(id, DownloadTaskUpdate(
            state = DownloadTaskState.Running, downloadedBytes = 512L, totalBytes = 2_048L, bytesPerSecond = 128L,
        ))
        val paused = queue.addTask(request.copy(videoId = 43))
        queue.requestPause(paused)
        service.onStartCommand(null, 0, 6)
        val shadow = shadowOf(service)
        val notification = assertNotNull(shadow.lastForegroundNotification)
        assertEquals(Notification.CATEGORY_PROGRESS, notification.category)
        assertTrue(notification.flags and Notification.FLAG_ONGOING_EVENT != 0)

        service.onTimeout(6, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)

        val interrupted = requireNotNull(queue.task(id))
        assertTrue(shadow.isStoppedBySelf)
        assertTrue(shadow.isForegroundStopped)
        assertEquals(DownloadTaskState.Interrupted, interrupted.state)
        assertEquals(512L, interrupted.downloadedBytes)
        assertEquals(0L, interrupted.bytesPerSecond)
        assertEquals(DownloadTaskState.Paused, queue.task(paused)?.state)
        assertEquals(listOf(interrupted), queue.state.value.tasks.automaticResumeTargets(includeInterrupted = true))
    }

    @Test fun failedServiceStartRollsBackTheResumeAndReleasesItsReservation() {
        DownloadCenter.initialize(app)
        val queue = DownloadCenter.controller
        val id = queue.addTask(request)
        queue.updateTask(id, DownloadTaskUpdate(
            state = DownloadTaskState.Interrupted, progress = 0.5f, downloadedBytes = 100L, totalBytes = 200L,
            attemptCount = 2, message = "Interrupted",
        ))
        val before = requireNotNull(queue.task(id))
        val unavailable = object : ContextWrapper(app) {
            override fun startForegroundService(service: Intent): ComponentName? = null
        }
        assertFailsWith<IllegalStateException> { queue.resumeTask(unavailable, id) }
        assertEquals(before, queue.task(id))
        assertTrue(DownloadService.commands.isIdle())
        assertNull(shadowOf(app).nextStartedService)
    }

    @Test fun removingATitleDiscardsItsPendingPlanBeforeTheDelayedStartArrives() = withService { service ->
        val queue = DownloadCenter.controller
        val summary = request.copy(videoId = null, isBatchSummary = true, planId = "pending", batchKey = "pending")
        val id = queue.addTask(summary)
        DownloadServiceStarter.enqueuePlan(app, summary.planId, summary.animeId, queue)
        val delayed = takeCommand()
        assertEquals(DOWNLOAD_ACTION_PLAN, delayed.action)
        assertFalse(DownloadService.commands.isIdle())

        var removed = false
        runBlocking {
            DownloadService.withCacheMaintenance(queue, DownloadRemoval(summary.animeId)) {
                assertTrue(DownloadService.commands.isIdle())
                assertEquals(DownloadTaskState.Cancelled, queue.task(id)?.state)
                removed = true
            }
        }
        assertTrue(removed)
        val cancelled = queue.state.value
        deliverAndWait(service, delayed, 7)
        assertEquals(cancelled, queue.state.value)
    }

    @Test fun staleTargetsCannotReplaceAnInterruptedEpisodeOrRestartAManualPause() = runBlocking {
        val saved = request.createTask(81).copy(state = DownloadTaskState.Running, downloadedBytes = 73L)
        val queue = DownloadCenterController(restored = listOf(saved))
        val dispatcher = offlineProcessor(queue)
        val restored = requireNotNull(queue.task(saved.id))
        val command = Intent(DOWNLOAD_ACTION_VIDEO)
            .putExtra(DOWNLOAD_EXTRA_TASK_ID, saved.id)
            .putExtra(DOWNLOAD_EXTRA_ANIME_ID, saved.animeId)
            .putExtra(DOWNLOAD_EXTRA_VIDEO_ID, 42L)
        val stale = listOf(
            Intent(command).setAction(DOWNLOAD_ACTION_ANIME),
            Intent(command).putExtra(DOWNLOAD_EXTRA_ANIME_ID, 16L),
            Intent(command).putExtra(DOWNLOAD_EXTRA_VIDEO_ID, 43L),
            Intent(command).putExtra(DOWNLOAD_EXTRA_PLAN_ID, "another-plan"),
            Intent(command).putExtra(DOWNLOAD_EXTRA_TASK_ID, 82L),
        )
        stale.forEach { dispatcher.process(it) }
        assertEquals(restored, queue.task(saved.id))
        dispatcher.process(command)
        val waiting = requireNotNull(queue.task(saved.id))
        assertEquals(DownloadTaskState.Paused, waiting.state)
        assertTrue(waiting.waitingForUnmetered)
        assertEquals(73L, waiting.downloadedBytes)
        queue.updateTask(saved.id, DownloadTaskUpdate(waitingForUnmetered = false, message = "Manual"))
        val manual = queue.task(saved.id)
        dispatcher.process(command)
        assertEquals(manual, queue.task(saved.id))
    }

    @Test fun missingPlanFailsItsSummaryWithoutStartingAnEpisode() = runBlocking {
        DownloadCenter.initialize(app)
        val queue = DownloadCenter.controller
        val summary = request.copy(videoId = null, isBatchSummary = true, planId = "missing", batchKey = "missing")
        val id = queue.addTask(summary)
        DownloadServiceStarter.enqueueTask(app, requireNotNull(queue.task(id)), queue)
        val command = takeCommand()
        try {
            assertEquals(DOWNLOAD_ACTION_PLAN, command.action)
            offlineProcessor(queue).process(command)
            assertEquals(DownloadTaskState.Failed, queue.state.value.tasks.single().state)
            assertEquals("missing", queue.task(id)?.planId)
        } finally {
            DownloadService.commands.discard(requireNotNull(command.getStringExtra(DOWNLOAD_EXTRA_COMMAND_ID)))
        }
    }

    private fun offlineProcessor(queue: DownloadCenterController): DownloadIntentProcessor {
        val repository = YummyAnimeRepository(
            api = profileNavigationApi { error("Offline dispatch must not request metadata") },
            isNetworkAvailable = { false },
        )
        val settings = AppSettingsStorage(app)
        val runtime = DownloadTaskRuntime(app, settings, {}, queue)
        val worker = DownloadVideoProcessor(app, repository, settings, DownloadExecutionLimits(), runtime, queue)
        return DownloadIntentProcessor(app, repository, settings, runtime, worker, queue)
    }

    private fun takeCommand() = assertNotNull(shadowOf(app).nextStartedService).also {
        assertEquals(DownloadService::class.java.name, it.component?.className)
    }

    private fun deliverAndWait(service: DownloadService, intent: Intent, startId: Int) {
        assertEquals(Service.START_NOT_STICKY, service.onStartCommand(intent, 0, startId))
        val main = shadowOf(Looper.getMainLooper())
        runBlocking {
            withTimeout(5_000) {
                while (shadowOf(service).stopSelfResultId != startId) {
                    main.idle()
                    delay(5)
                }
            }
        }
        assertTrue(DownloadService.commands.isIdle())
    }

    private fun withService(test: (DownloadService) -> Unit) {
        val controller = Robolectric.buildService(DownloadService::class.java).create()
        try {
            test(controller.get())
        } finally {
            controller.destroy()
        }
    }
}
