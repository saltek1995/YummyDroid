package me.yummydroid.app.ui

import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import me.yummydroid.app.DownloadExecutionStatus
import me.yummydroid.app.DownloadTaskState
import me.yummydroid.app.data.ContentLanguage
import me.yummydroid.app.data.DownloadSourceCoolingDown
import me.yummydroid.app.data.TransientDownloadFailure
import me.yummydroid.app.data.VideoVariant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DesktopDownloadStatusTest {
    @get:Rule val folder = TemporaryFolder()
    private val video = VideoVariant(
        id = 1, animeId = 32, episode = "1", index = 1, player = "Player", dubbing = "Voice",
        url = "https://media.example.test/1.mp4?token=private", durationSeconds = null, views = 0,
    )

    @Test
    fun sourceWaitAfterPartialTransferIsVisibleAndPauseCancelsIt() = runBlocking {
        withTimeout(5_000) {
            var requests = 0
            val queue = fixtureDownloads(this, folder.root) { _, _, _, _, report ->
                requests++
                report(120, 400)
                throw DownloadSourceCoolingDown(System.currentTimeMillis() + 270_000L, 403)
            }
            assertTrue(queue.enqueue(video))
            val task = queue.tasks.single()
            while (task.executionStatus !is DownloadExecutionStatus.WaitingForSource) yield()
            task.report(399, 400)
            assertEquals(DownloadQueueState.Queued, task.queueState)
            assertEquals(120L to 400L, task.progress)
            assertEquals(DownloadExecutionStatus.WaitingForSource(1, 5, 403), task.executionStatus)
            assertTrue(requireNotNull(task.executionMessage(ContentLanguage.Russian)).contains("HTTP 403"))
            assertTrue(requireNotNull(task.executionMessage(ContentLanguage.English)).contains("5 min"))
            assertEquals(DownloadQueueAction.Pause, task.queueState.primaryAction)

            queue.pause(task)
            task.job.join()
            task.updateExecutionStatus(DownloadExecutionStatus.Running(1))
            assertEquals(DownloadQueueState.Paused, task.queueState)
            assertNull(task.executionStatus)
            assertEquals(1, requests)
        }
    }

    @Test
    fun retryBackoffDoesNotExposeTheTransferAddressOrSurviveAViewerChange() = runBlocking {
        withTimeout(5_000) {
            val queue = fixtureDownloads(this, folder.root) { item, _, _, _, _ ->
                throw TransientDownloadFailure("Failed to fetch ${item.url}", 503)
            }
            assertTrue(queue.enqueue(video))
            val task = queue.tasks.single()
            while (task.executionStatus !is DownloadExecutionStatus.Retrying) yield()
            assertEquals(DownloadQueueState.Queued, task.queueState)
            assertEquals("Retry 2 of 5: HTTP 503", task.executionMessage(ContentLanguage.English))
            queue.switchViewer(42)
            task.job.join()
            assertTrue(task.paused)
            assertNull(task.executionStatus)
            assertTrue(queue.tasks.isEmpty())
        }
    }

    @Test
    fun preparationAndProgressReplaceAttemptMessagesAndCannotOverrideAStoppedTask() {
        val task = DesktopDownloads.Task(video)
        task.updateExecutionStatus(DownloadExecutionStatus.Running(2))
        assertEquals("Retry 2 of 5", task.executionMessage(ContentLanguage.English))
        task.report(123, 0)
        assertTrue(task.preparing)
        assertNull(task.executionStatus)
        task.updateExecutionStatus(DownloadExecutionStatus.WaitingForSource(2, 1))
        assertFalse(task.preparing)
        task.updateExecutionStatus(DownloadExecutionStatus.Running(2))
        assertFalse(task.preparing)
        task.report(154, 456)
        assertNull(task.executionStatus)
        task.stop(DownloadTaskState.Failed, TransientDownloadFailure("failed", 503))
        task.updateExecutionStatus(DownloadExecutionStatus.Retrying(2, 503))
        assertNull(task.executionStatus)
        assertEquals(503, task.httpStatus)
        assertEquals(DownloadQueueState.Failed, task.queueState)
    }
}
