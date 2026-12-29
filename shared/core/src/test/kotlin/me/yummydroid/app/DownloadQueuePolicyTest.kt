package me.yummydroid.app

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame

class DownloadQueuePolicyTest {
    @Test
    fun viewerChangeAlsoRevokesAutomaticResumeWhileUserPauseRequiresAnActiveTransfer() {
        val active = setOf(DownloadTaskState.Queued, DownloadTaskState.Running)
        for (state in DownloadTaskState.entries) {
            for (network in listOf(false, true)) {
                val task = task(1, state, waitingForUnmetered = network)
                val canResume = state == DownloadTaskState.Interrupted || (state == DownloadTaskState.Paused && network)
                assertEquals(state in active, task.shouldPause(DownloadPauseReason.User), "$state, network=$network")
                assertEquals(
                    state in active || canResume,
                    task.shouldPause(DownloadPauseReason.ViewerChange),
                    "$state, network=$network",
                )
            }
        }
    }

    @Test
    fun pauseChecksBothTheSummaryAndEachChildBeforeSettingStopRequests() {
        val summary = task(1, DownloadTaskState.Running, batchKey = "plan", isBatchSummary = true)
        val children = listOf(
            task(2, DownloadTaskState.Queued, batchKey = "plan"),
            task(3, DownloadTaskState.Failed, batchKey = "plan"),
            task(4, DownloadTaskState.Completed, batchKey = "plan"),
            task(5, DownloadTaskState.Interrupted, batchKey = "plan"),
            task(6, DownloadTaskState.Paused, batchKey = "plan", waitingForUnmetered = true),
            task(7, DownloadTaskState.Running, batchKey = "other"),
        )
        val batch = children + summary
        assertEquals(setOf(1L, 2L), batch.stopTargetIds(1, DownloadPauseReason.User))
        assertEquals(setOf(1L, 2L, 5L, 6L), batch.stopTargetIds(1, DownloadPauseReason.ViewerChange))
        assertEquals(setOf(2L), batch.stopTargetIds(2, DownloadPauseReason.User))
        val finished = children + summary.copy(state = DownloadTaskState.Completed)
        for (reason in DownloadPauseReason.entries) {
            assertEquals(emptySet(), finished.stopTargetIds(1, reason))
            assertEquals(emptySet(), batch.stopTargetIds(99, reason))
        }
    }

    @Test
    fun restoreDistinguishesInterruptedTasksWithNetworkSpecificMessages() {
        val running = task(id = 1L, state = DownloadTaskState.Running, waitingForUnmetered = true)
        val queued = task(id = 2L, state = DownloadTaskState.Queued)
        val completed = task(id = 3L, state = DownloadTaskState.Completed)

        val restored = listOf(running, queued, completed).restoreInterruptedTasks(
            waitingForNetworkMessage = "network",
            waitingToResumeMessage = "resume",
        )

        assertEquals(DownloadTaskState.Interrupted, restored[0].state)
        assertEquals("network", restored[0].message)
        assertEquals(0L, restored[0].bytesPerSecond)
        assertEquals(DownloadTaskState.Interrupted, restored[1].state)
        assertEquals("resume", restored[1].message)
        assertSame(completed, restored[2])
    }

    @Test
    fun automaticResumeKeepsManualPausesAndResumesBatchOnlyOnce() {
        val summary = task(1, DownloadTaskState.Running, batchKey = "plan", isBatchSummary = true)
        val child = task(2, DownloadTaskState.Queued, batchKey = "plan")
        val single = task(3, DownloadTaskState.Running)
        val manual = task(4, DownloadTaskState.Paused)
        val network = task(5, DownloadTaskState.Paused, waitingForUnmetered = true)
        val failed = task(6, DownloadTaskState.Failed)
        val restored = listOf(summary, child, single, manual, network, failed).restoreInterruptedTasks("network", "resume")

        assertEquals(listOf(1L, 3L, 5L), restored.automaticResumeTargets(includeInterrupted = true).map { it.id })
        assertEquals(listOf(5L), restored.automaticResumeTargets(includeInterrupted = false).map { it.id })
        val pausedBatch = listOf(summary, child.copy(state = DownloadTaskState.Paused))
            .restoreInterruptedTasks("network", "resume")
        assertEquals(DownloadTaskState.Paused, pausedBatch.first().state)
        assertEquals(emptyList(), pausedBatch.automaticResumeTargets(includeInterrupted = true))
    }

    @Test
    fun historyCapKeepsProtectedTasksBeforeRecentFinishedHistory() {
        val paused = task(id = 1000L, state = DownloadTaskState.Paused)
        val failed = task(id = 1001L, state = DownloadTaskState.Failed)
        val completed = (1L..125L).map { id -> task(id, DownloadTaskState.Completed) }

        val capped = (completed + paused + failed).cappedDownloadTasks()

        assertEquals(120, capped.size)
        assertEquals(listOf(paused.id, failed.id), capped.take(2).map { it.id })
        assertEquals((1L..118L).toList(), capped.drop(2).map { it.id })
    }

    @Test
    fun stopTargetsIncludeUnfinishedBatchAndPreserveSingleTargetFallback() {
        val summary = task(id = 1L, state = DownloadTaskState.Paused, batchKey = "batch", isBatchSummary = true)
        val running = task(id = 2L, state = DownloadTaskState.Running, batchKey = "batch")
        val completed = task(id = 3L, state = DownloadTaskState.Completed, batchKey = "batch")

        assertEquals(setOf(1L, 2L), listOf(summary, running, completed).stopTargetIds(summary.id))
        assertEquals(setOf(1L), listOf(summary.copy(state = DownloadTaskState.Completed), completed).stopTargetIds(summary.id))
        assertEquals(setOf(99L), listOf(summary).stopTargetIds(99L))
    }

    @Test
    fun stoppingKeepsPartialProgressAndAttemptAndClearsNetworkWait() {
        val running = task(1, DownloadTaskState.Running, waitingForUnmetered = true).copy(
            progress = 0.25f,
            downloadedBytes = 250L,
            totalBytes = 1000L,
            attemptCount = 2,
            message = "running",
            createdAtMs = 10L,
            updatedAtMs = 20L,
        )

        assertEquals(
            running.copy(
                state = DownloadTaskState.Paused,
                bytesPerSecond = 0L,
                message = "",
                waitingForUnmetered = false,
                updatedAtMs = 30L,
            ),
            running.stopped(DownloadTaskState.Paused, updatedAtMs = 30L),
        )
    }

    @Test
    fun networkPauseCanBePreservedOrClearedByAnInterruption() {
        val running = task(1, DownloadTaskState.Running)
        val network = running.applyUpdate(
            stoppedDownloadTaskUpdate(DownloadTaskState.Paused, "network", waitingForUnmetered = true),
        )
        val interrupted = stoppedDownloadTaskUpdate(DownloadTaskState.Paused, "paused", waitingForUnmetered = null)
        val manual = stoppedDownloadTaskUpdate(DownloadTaskState.Paused, "paused", waitingForUnmetered = false)

        assertEquals(true, network.waitingForUnmetered)
        assertEquals(true, network.applyUpdate(interrupted).waitingForUnmetered)
        assertEquals(false, running.applyUpdate(interrupted).waitingForUnmetered)
        assertEquals(false, network.applyUpdate(manual).waitingForUnmetered)
    }

    @Test
    fun failureRecordsFinalAttemptAndKeepsPartialProgress() {
        val running = task(1, DownloadTaskState.Running, waitingForUnmetered = true).copy(
            progress = 0.5f,
            downloadedBytes = 500L,
            totalBytes = 1000L,
            attemptCount = 2,
        )

        val failed = running.applyUpdate(
            stoppedDownloadTaskUpdate(DownloadTaskState.Failed, "failed", attemptCount = 3),
            updatedAtMs = 40L,
        )

        assertEquals(
            running.copy(
                state = DownloadTaskState.Failed,
                bytesPerSecond = 0L,
                message = "failed",
                waitingForUnmetered = false,
                attemptCount = 3,
                updatedAtMs = 40L,
            ),
            failed,
        )
    }

    @Test
    fun taskUpdateClampsProgressAndUsesSingleTimestamp() {
        val original = task(id = 1L, state = DownloadTaskState.Queued).copy(
            title = "Original",
            progress = 0.25f,
            updatedAtMs = 10L,
        )

        val updated = original.applyUpdate(
            DownloadTaskUpdate(
                progress = -1f,
                state = DownloadTaskState.Running,
                message = "running",
            ),
            updatedAtMs = 20L,
        )

        assertEquals("Original", updated.title)
        assertEquals(0f, updated.progress)
        assertEquals(DownloadTaskState.Running, updated.state)
        assertEquals("running", updated.message)
        assertEquals(20L, updated.updatedAtMs)
    }

    private fun task(
        id: Long,
        state: DownloadTaskState,
        waitingForUnmetered: Boolean = false,
        batchKey: String = "",
        isBatchSummary: Boolean = false,
    ): DownloadTaskUi {
        return DownloadTaskUi(
            id = id,
            animeId = 10L,
            videoId = id,
            title = "Anime $id",
            episodeTitle = "Episode $id",
            state = state,
            waitingForUnmetered = waitingForUnmetered,
            batchKey = batchKey,
            isBatchSummary = isBatchSummary,
            bytesPerSecond = 100L,
        )
    }
}
