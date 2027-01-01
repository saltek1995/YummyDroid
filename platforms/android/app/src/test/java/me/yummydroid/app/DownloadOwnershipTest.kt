package me.yummydroid.app

import android.app.Application
import android.content.Context
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import me.yummydroid.app.data.encodeAppJson
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
class DownloadOwnershipTest {
    private val context: Application get() = RuntimeEnvironment.getApplication()
    private val request = DownloadTaskRequest(1, 2, "Anime", "Episode")

    @Test
    fun cleanupProtectsUnfinishedVideosAcrossPersistedGuestAndProfileQueues() {
        fun task(id: Long, state: DownloadTaskState) =
            request.copy(videoId = id).createTask(id).copy(state = state)
        val guest = DownloadQueueStorage(context, null)
        val profile = DownloadQueueStorage(context, 101L)
        guest.write(listOf(
            task(2, DownloadTaskState.Paused), task(3, DownloadTaskState.Failed),
            task(4, DownloadTaskState.Completed), task(5, DownloadTaskState.Cancelled),
        ))
        profile.write(listOf(
            task(6, DownloadTaskState.Interrupted), task(7, DownloadTaskState.Running),
            task(8, DownloadTaskState.Queued), task(9, DownloadTaskState.Paused).copy(animeId = 2L),
        ))
        assertEquals(setOf(2L, 3L, 6L, 7L, 8L), DownloadQueueStorage.unfinishedVideoIds(context, 1))
        assertEquals(setOf(9L), DownloadQueueStorage.unfinishedVideoIds(context, 2))
        profile.write(emptyList())
        assertEquals(setOf(2L, 3L), DownloadQueueStorage.unfinishedVideoIds(context, 1))
        guest.write(emptyList())
        assertEquals(emptySet(), DownloadQueueStorage.unfinishedVideoIds(context, 1))
    }

    @Test
    fun cleanupCannotInferOwnershipFromMissingCorruptOrUnpinnedQueues() {
        assertNull(DownloadQueueStorage.unfinishedVideoIds(context, 1))
        DownloadQueueStorage(context, null).write(listOf(
            request.copy(videoId = null, isBatchSummary = true).createTask(1).copy(state = DownloadTaskState.Paused),
        ))
        assertNull(DownloadQueueStorage.unfinishedVideoIds(context, 1))
        assertEquals(emptySet(), DownloadQueueStorage.unfinishedVideoIds(context, 2))
        context.getSharedPreferences("yummydroid_download_queue", Context.MODE_PRIVATE)
            .edit().putString("tasks_profile_101", "{broken").apply()
        assertNull(DownloadQueueStorage.unfinishedVideoIds(context, 2))
    }

    @Test
    fun leavingBeforeStartupResumePersistsManualPausesOnlyForAutomaticallyResumableWork() {
        val interrupted = request.createTask(1).copy(state = DownloadTaskState.Running, downloadedBytes = 512)
        val network = request.createTask(2).copy(state = DownloadTaskState.Paused, waitingForUnmetered = true)
        val manual = request.createTask(3).copy(state = DownloadTaskState.Paused, message = "manual")
        val failed = request.createTask(4).copy(state = DownloadTaskState.Failed, message = "failed")
        val snapshots = mutableListOf<List<DownloadTaskUi>>()
        val queue = DownloadCenterController(
            restored = listOf(interrupted, network, manual, failed),
            persist = { tasks, progressOnly ->
                assertFalse(progressOnly)
                snapshots += tasks
            },
        )
        assertEquals(listOf(1L, 2L), queue.state.value.tasks.automaticResumeTargets(true).map { it.id })
        queue.retire()

        val reopened = DownloadCenterController(restored = snapshots.single())
        assertTrue(reopened.state.value.tasks.automaticResumeTargets(true).isEmpty())
        assertEquals(DownloadTaskState.Paused, reopened.task(1)?.state)
        assertEquals(512L, reopened.task(1)?.downloadedBytes)
        assertEquals(DownloadTaskState.Paused, reopened.task(2)?.state)
        assertEquals(false, reopened.task(2)?.waitingForUnmetered)
        assertEquals(manual, reopened.task(3))
        assertEquals(failed, reopened.task(4))
    }

    @Test
    fun switchingThroughGuestPausesOutgoingWorkAndRejectsLateWritersEvenAfterReturning() {
        DownloadCenter.switchAccount(context, 101L)
        val first = DownloadCenter.controller
        val running = first.addTask(request)
        first.updateTask(running, DownloadTaskUpdate(
            state = DownloadTaskState.Running, downloadedBytes = 512, bytesPerSecond = 99,
        ))
        val waiting = first.addTask(request.copy(videoId = 3))
        first.updateTask(waiting, DownloadTaskUpdate(state = DownloadTaskState.Paused, waitingForUnmetered = true))
        val completed = first.addTask(request.copy(videoId = 4))
        first.updateTask(completed, DownloadTaskUpdate(state = DownloadTaskState.Completed))

        assertTrue(DownloadCenter.switchAccount(context, null).tasks.isEmpty())
        assertTrue(first.isPauseRequested(running))
        assertFalse(first.isCancelRequested(running))
        val guestId = DownloadCenter.controller.addTask(request)
        assertTrue(DownloadCenter.switchAccount(context, 202L).tasks.isEmpty())
        val secondId = DownloadCenter.controller.addTask(request)
        assertNotEquals(guestId, secondId)
        assertNotEquals(running, secondId)
        first.updateTask(running, DownloadTaskUpdate(state = DownloadTaskState.Completed))
        assertEquals(secondId, DownloadCenter.state.value.tasks.single().id)
        assertEquals(guestId, DownloadCenter.switchAccount(context, null).tasks.single().id)

        val restored = DownloadCenter.switchAccount(context, 101L)
        assertEquals(101L, restored.profileId)
        assertTrue(restored.tasks.automaticResumeTargets(includeInterrupted = true).isEmpty())
        val byId = restored.tasks.associateBy { it.id }
        assertEquals(DownloadTaskState.Paused, byId.getValue(running).state)
        assertEquals(512L, byId.getValue(running).downloadedBytes)
        assertEquals(0L, byId.getValue(running).bytesPerSecond)
        assertFalse(byId.getValue(waiting).waitingForUnmetered)
        assertEquals(DownloadTaskState.Completed, byId.getValue(completed).state)
        assertFailsWith<CancellationException> { first.addTask(request.copy(videoId = 5)) }
        assertFalse(first.updateTaskIfUnstopped(running, DownloadTaskUpdate(progress = 1f)))
        assertEquals(restored, DownloadCenter.state.value)
    }

    @Test
    fun persistedQueuesAndPlansKeepTheirOwnerAcrossReopenAndOutOfOrderWrites() {
        val legacy = request.copy(title = "legacy").createTask(1)
        context.getSharedPreferences("yummydroid_download_queue", Context.MODE_PRIVATE)
            .edit().putString("tasks", listOf(legacy).encodeAppJson()).apply()
        val oldPlan = DownloadPlan("same", 1, "legacy", onlyMissing = false, items = emptyList())
        DownloadPlanStorage(File(context.filesDir, "download_plans")).save(oldPlan)
        val scheduled = mutableListOf<() -> Unit>()

        fun scheduleQueueAndSavePlan(owner: Long?) {
            val storage = DownloadQueueStorage(context, owner)
            val plans = DownloadPlanStorage(context, owner)
            assertTrue(storage.read().isEmpty())
            assertNull(plans.read(oldPlan.id))
            val title = owner.toString()
            val task = request.copy(title = title).createTask(1)
            val persistence = DownloadQueuePersistence(
                schedule = { _, write -> scheduled += write },
                write = storage::write,
            )
            persistence.submit(listOf(task), progressOnly = true)
            persistence.submit(listOf(task.copy(state = DownloadTaskState.Paused)), progressOnly = false)
            plans.save(oldPlan.copy(animeTitle = title))
        }

        fun assertReopenedQueueAndPlan(owner: Long?) {
            val task = DownloadQueueStorage(context, owner).read().single()
            assertEquals(owner.toString(), task.title)
            assertEquals(DownloadTaskState.Paused, task.state)
            assertEquals(owner.toString(), DownloadPlanStorage(context, owner).read(oldPlan.id)?.animeTitle)
        }

        scheduleQueueAndSavePlan(101L)
        scheduleQueueAndSavePlan(null)
        scheduleQueueAndSavePlan(202L)
        scheduled.asReversed().forEach { it() }
        assertReopenedQueueAndPlan(101L)
        assertReopenedQueueAndPlan(null)
        assertReopenedQueueAndPlan(202L)

        DownloadPlanStorage(context, null).clear()
        assertEquals("101", DownloadPlanStorage(context, 101L).read(oldPlan.id)?.animeTitle)
        assertEquals("202", DownloadPlanStorage(context, 202L).read(oldPlan.id)?.animeTitle)
    }

    @Test
    fun dispatchRequiresMatchingIdentityAndCredentialState() {
        val first = DownloadCenterController(profileId = 101)
        val guest = DownloadCenterController()
        assertTrue(first.acceptsDownloadSession(101, hasToken = true))
        assertFalse(first.acceptsDownloadSession(101, hasToken = false))
        assertFalse(first.acceptsDownloadSession(202, hasToken = true))
        assertFalse(first.acceptsDownloadSession(null, hasToken = false))
        assertTrue(guest.acceptsDownloadSession(null, hasToken = false))
        assertFalse(guest.acceptsDownloadSession(null, hasToken = true))
        assertFalse(guest.acceptsDownloadSession(101, hasToken = false))
        first.retire()
        assertFalse(first.acceptsDownloadSession(101, hasToken = true))
    }

    @Test
    fun switchingCancelsCurrentAndUndeliveredCommandsWithoutBlockingNextAccount() = runBlocking {
        val commands = DownloadCommandCoordinator()
        val started = CompletableDeferred<Unit>()
        val events = mutableListOf<String>()
        val outgoing = commands.launch(this) {
            started.complete(Unit)
            try {
                awaitCancellation()
            } finally {
                events += "stopped"
            }
        }
        started.await()
        val pending = commands.reserve(1, 2)
        commands.cancelForAccountChange()
        commands.launch(this, id = pending) { events += "stale" }.join()
        commands.launch(this) { events += "new" }.join()
        assertTrue(outgoing.isCancelled)
        assertEquals(listOf("stopped", "new"), events)
    }
}
