package me.yummydroid.app

import android.app.Application
import me.yummydroid.app.data.AppSettingsStorage
import me.yummydroid.app.data.PreferredQuality
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
class DownloadTaskInterruptionRuntimeTest {
    @Test fun schedulerStatusReplacesThePreviousMessageAndPreservesSavedBytes() {
        val context = RuntimeEnvironment.getApplication()
        val tasks = DownloadCenterController()
        val runtime = DownloadTaskRuntime(context, AppSettingsStorage(context), {}, tasks)
        val id = tasks.addTask(DownloadTaskRequest(1, 1, "Anime", "Episode"))
        tasks.updateTask(id, DownloadTaskUpdate(downloadedBytes = 123, bytesPerSecond = 50))

        runtime.updateExecutionStatus(id, DownloadExecutionStatus.WaitingForSource(1, 4))
        val waiting = requireNotNull(tasks.task(id))
        assertEquals(DownloadTaskState.Queued, waiting.state)
        assertEquals(runtime.text(R.string.ui_download_source_cooldown, 4L), waiting.message)
        assertEquals(123L, waiting.downloadedBytes)
        assertEquals(0L, waiting.bytesPerSecond)
        runtime.updateExecutionStatus(id, DownloadExecutionStatus.WaitingForSource(1, 4, 403))
        assertEquals("HTTP 403 · " + waiting.message, tasks.task(id)?.message)
        runtime.updateExecutionStatus(id, DownloadExecutionStatus.Running(1))
        assertEquals(runtime.text(R.string.ui_loading), tasks.task(id)?.message)
        runtime.updateExecutionStatus(id, DownloadExecutionStatus.Retrying(1, 503))
        assertEquals(runtime.text(R.string.ui_download_retry_message, 2, 5, "HTTP 503"), tasks.task(id)?.message)
        runtime.updateExecutionStatus(id, DownloadExecutionStatus.Running(2))
        assertEquals(DownloadTaskState.Running, tasks.task(id)?.state)
        assertEquals(2, tasks.task(id)?.attemptCount)
        assertFalse(requireNotNull(tasks.task(id)).message.contains("503"))
    }

    @Test fun terminalHandlersAndLateMetadataFailuresCannotUndoPauseOrCancel() {
        val context = RuntimeEnvironment.getApplication()
        val settings = AppSettingsStorage(context)
        for (cancel in listOf(false, true)) {
            val tasks = DownloadCenterController()
            val runtime = DownloadTaskRuntime(context, settings, {}, tasks)
            val controller = DownloadIntentTaskController(context, settings, runtime, tasks)
            val id = tasks.addTask(DownloadTaskRequest(1, 1, "Anime", "Episode"))
            tasks.updateTask(id, DownloadTaskUpdate(state = DownloadTaskState.Running, downloadedBytes = 123))
            if (cancel) tasks.requestCancel(id) else tasks.requestPause(id)
            val stopped = tasks.task(id)

            runtime.updateExecutionStatus(id, DownloadExecutionStatus.WaitingForSource(1, 4))
            runtime.updateExecutionStatus(id, DownloadExecutionStatus.Running(2))
            runtime.markTaskCompleted(id, cvhSourceVideo(), PreferredQuality.Auto, 1)
            runtime.markTaskFailed(id, "late failure", 1)
            assertEquals(stopped, tasks.task(id))
            assertTrue(tasks.isStopRequested(id))
            assertFalse(tasks.updateTaskIfUnstopped(id, DownloadTaskUpdate(state = DownloadTaskState.Completed)))

            controller.handleStartFailure(id, IllegalStateException("late metadata"), R.string.ui_download_start_failed)
            assertEquals(stopped?.state, tasks.task(id)?.state)
            assertFalse(tasks.task(id)?.waitingForUnmetered ?: true)
            assertFalse(tasks.isStopRequested(id))
        }
    }
}
