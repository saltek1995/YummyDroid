package me.yummydroid.app.ui

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import me.yummydroid.app.DownloadTaskState
import me.yummydroid.app.DownloadTaskUi

class DownloadScreensTest {
    @Test
    fun detailMessagesHideDuplicatesButKeepErrorsAndWaitingReasons() {
        val running = task(1, DownloadTaskState.Running)
        for (message in listOf("", "  ", "Downloading", running.episodeTitle)) {
            assertNull(running.copy(message = message).detailMessage("Downloading", "Downloading plan"))
        }
        val plan = running.copy(isBatchSummary = true, message = "Downloading plan")
        assertNull(plan.detailMessage("Downloading", "Downloading plan"))
        assertEquals("Downloading plan", running.copy(message = plan.message).detailMessage("Downloading", plan.message))
        for (state in listOf(DownloadTaskState.Running, DownloadTaskState.Paused, DownloadTaskState.Failed)) {
            for (message in listOf("Waiting for Wi-Fi", "Source paused for 5 minutes", "Connection failed")) {
                assertEquals(message, running.copy(state = state, message = message).detailMessage("Downloading", plan.message))
            }
        }
        assertEquals(plan.message, plan.copy(state = DownloadTaskState.Paused).detailMessage("Paused", plan.message))
    }

    @Test
    fun modelPreservesSectionOrderAndFiltersQueueStates() {
        val plan = task(1, DownloadTaskState.Completed, isBatchSummary = true)
        val running = task(2, DownloadTaskState.Running)
        val paused = task(3, DownloadTaskState.Paused)
        val failed = task(4, DownloadTaskState.Failed)
        val completed = task(5, DownloadTaskState.Completed)
        val cancelled = task(6, DownloadTaskState.Cancelled)

        val model = buildDownloadScreenModel(
            tasks = listOf(running, completed, plan, paused, cancelled, failed),
            offlineAnimeIds = listOf(10L),
        )

        assertEquals(listOf(plan), model.planTasks)
        assertEquals(listOf(running, paused, failed), model.queueTasks)
        assertEquals(listOf(plan, running, paused, failed), model.visibleTasks)
        assertFalse(model.isEmpty)
    }

    @Test
    fun focusIndexesIncludeEveryVisibleSectionHeader() {
        val model = buildDownloadScreenModel(
            tasks = listOf(
                task(1, DownloadTaskState.Completed, isBatchSummary = true),
                task(2, DownloadTaskState.Paused, isBatchSummary = true),
                task(3, DownloadTaskState.Running),
            ),
            offlineAnimeIds = listOf(10L, 11L),
        )

        assertEquals(
            mapOf(
                "task:1" to 1,
                "task:2" to 2,
                "task:3" to 4,
                "offline:10" to 6,
                "offline:11" to 7,
            ),
            model.listIndexesByFocusKey,
        )
        assertEquals("task:3", model.focusKeysByListIndex[4])
        assertEquals("offline:10", model.focusKeysByListIndex[6])
    }

    @Test
    fun offlineErrorRowShiftsFocusWithoutChangingTheSelectedTask() {
        val tasks = listOf(
            task(11, DownloadTaskState.Completed, isBatchSummary = true),
            task(12, DownloadTaskState.Interrupted),
            task(13, DownloadTaskState.Failed),
        )
        val previous = buildDownloadScreenModel(tasks, emptyList())
        val error = buildDownloadScreenModel(tasks, emptyList(), hasOfflineError = true)

        assertEquals(previous.focusKeys, error.focusKeys)
        assertNull(error.focusKeysByListIndex[0])
        assertEquals(mapOf("task:11" to 2, "task:12" to 4, "task:13" to 5), error.listIndexesByFocusKey)
        assertEquals("task:12", error.activeFocusKey("task:12"))
        assertEquals("task:12", error.focusKeysByListIndex[4])
        assertEquals("task:12", previous.focusKeysByListIndex[3])
    }

    @Test
    fun focusFallsBackOnlyWhenPreviousTargetDisappears() {
        val model = buildDownloadScreenModel(
            tasks = listOf(task(3, DownloadTaskState.Running)),
            offlineAnimeIds = listOf(10L),
        )

        assertEquals("offline:10", model.activeFocusKey("offline:10"))
        assertEquals("task:3", model.activeFocusKey("task:99"))
        assertEquals("task:3", model.activeFocusKey(null))
        assertNull(buildDownloadScreenModel(emptyList(), emptyList()).activeFocusKey(null))
    }

    @Test
    fun clearHistoryPolicyMatchesExistingTaskRules() {
        assertFalse(buildDownloadScreenModel(emptyList(), emptyList()).canClearHistory)
        assertFalse(
            buildDownloadScreenModel(
                listOf(task(1, DownloadTaskState.Running), task(2, DownloadTaskState.Paused)),
                emptyList(),
            ).canClearHistory,
        )
        assertTrue(
            buildDownloadScreenModel(
                listOf(task(1, DownloadTaskState.Completed)),
                emptyList(),
            ).canClearHistory,
        )
        assertTrue(
            buildDownloadScreenModel(
                listOf(task(1, DownloadTaskState.Failed)),
                emptyList(),
            ).canClearHistory,
        )
    }

    @Test
    fun androidStatesMapToQueueActionsWithoutLosingInterruptedOrTerminalStates() {
        assertEquals(DownloadQueueState.Queued, DownloadTaskState.Queued.queueState)
        assertEquals(DownloadQueueState.Running, DownloadTaskState.Running.queueState)
        assertEquals(DownloadQueueState.Paused, DownloadTaskState.Paused.queueState)
        assertEquals(DownloadQueueState.Paused, DownloadTaskState.Interrupted.queueState)
        assertEquals(DownloadQueueState.Failed, DownloadTaskState.Failed.queueState)
        assertEquals(DownloadQueueState.Closed, DownloadTaskState.Added.queueState)
        assertEquals(DownloadQueueState.Completed, DownloadTaskState.Completed.queueState)
        assertEquals(DownloadQueueState.Closed, DownloadTaskState.Cancelled.queueState)
    }

    @Test
    fun unknownSizeStartsIndeterminateUnlessTheRowRepresentsABatch() {
        val running = task(1, DownloadTaskState.Running)
        assertNull(running.downloadTransferStatus()?.percent)
        assertEquals(0, running.copy(isBatchSummary = true).downloadTransferStatus()?.percent)
        assertEquals(99, running.copy(progress = 0.999f).downloadTransferStatus()?.percent)
        assertEquals(100, running.copy(state = DownloadTaskState.Completed).downloadTransferStatus()?.percent)
    }

    @Test
    fun transferStatusKeepsExistingVisibilityAndBounds() {
        assertNull(
            task(
                id = 1,
                state = DownloadTaskState.Added,
                progress = 0.5f,
                downloadedBytes = 200L,
            ).downloadTransferStatus(),
        )
        assertEquals(
            DownloadTransferStatus(
                percent = 20,
                downloadedBytes = 200L,
                totalBytes = 1_000L,
                bytesPerSecond = 50L,
            ),
            task(
                id = 1,
                state = DownloadTaskState.Running,
                progress = 1.5f,
                downloadedBytes = 200L,
                totalBytes = 1_000L,
                bytesPerSecond = 50L,
            ).downloadTransferStatus(),
        )
        assertEquals(
            DownloadTransferStatus(
                percent = 33,
                downloadedBytes = 200L,
                totalBytes = null,
                bytesPerSecond = null,
            ),
            task(
                id = 1,
                state = DownloadTaskState.Paused,
                progress = 0.333f,
                downloadedBytes = 200L,
                totalBytes = -1L,
                bytesPerSecond = 50L,
            ).downloadTransferStatus(),
        )
    }

    private fun task(
        id: Long,
        state: DownloadTaskState,
        isBatchSummary: Boolean = false,
        progress: Float = 0f,
        downloadedBytes: Long = 0L,
        totalBytes: Long = -1L,
        bytesPerSecond: Long = 0L,
    ): DownloadTaskUi {
        return DownloadTaskUi(
            id = id,
            animeId = id * 10,
            videoId = id,
            title = "Task $id",
            episodeTitle = "Episode $id",
            state = state,
            isBatchSummary = isBatchSummary,
            progress = progress,
            downloadedBytes = downloadedBytes,
            totalBytes = totalBytes,
            bytesPerSecond = bytesPerSecond,
            createdAtMs = 0L,
            updatedAtMs = 0L,
        )
    }
}
