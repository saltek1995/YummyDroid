package me.yummydroid.app

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.SystemClock
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import me.yummydroid.app.data.DownloadSourcePolicy
import me.yummydroid.app.data.DownloadProgressInfo
import me.yummydroid.app.data.AnimeDetails
import me.yummydroid.app.data.AppSettings
import me.yummydroid.app.data.AppSettingsStorage
import me.yummydroid.app.data.PreferredQuality
import me.yummydroid.app.data.VideoVariant
import me.yummydroid.app.data.YummyAnimeRepository
import me.yummydroid.app.data.matchesDownloadSource
import me.yummydroid.app.data.matchingEpisodeKey

// DownloadNetworkPolicy
object DownloadNetworkPolicy {
    fun canDownloadNow(context: Context, settings: AppSettings): Boolean {
        val manager = context.getSystemService(ConnectivityManager::class.java) ?: return false
        val network = manager.activeNetwork ?: return false
        val capabilities = manager.getNetworkCapabilities(network) ?: return false
        if (!capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) return false
        if (settings.allowMeteredDownloads) return true
        return capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
            capabilities.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
    }

}

// Transfer callbacks can run for every buffer. Bound service queries while observing policy changes.
internal class DownloadNetworkChecks(
    private val allowed: () -> Boolean,
    private val clockMs: () -> Long = SystemClock::elapsedRealtime,
) {
    private var checkedAt: Long? = null
    private var latestAllowed = true

    @Synchronized
    fun isAllowed(): Boolean {
        val now = clockMs()
        if (checkedAt == null || now - checkedAt!! >= 250L) {
            latestAllowed = allowed()
            checkedAt = now
        }
        return latestAllowed
    }
}

// DownloadVideoProcessor
internal class DownloadVideoProcessor(
    private val context: Context,
    private val repository: YummyAnimeRepository,
    private val settingsStorage: AppSettingsStorage,
    private val executionLimits: DownloadExecutionLimits,
    private val taskRuntime: DownloadTaskRuntime,
    private val queue: DownloadCenterController,
) : DownloadVideoTaskProcessor {
    override suspend fun process(
        taskId: Long,
        detailsTitle: String,
        details: AnimeDetails,
        video: VideoVariant,
        preferredQuality: PreferredQuality,
        parentTaskId: Long?,
    ) {
        val completed = DownloadService.commands.runVideo(video.id, video.matchingEpisodeKey) {
            processVideo(taskId, detailsTitle, details, video, preferredQuality, parentTaskId)
        }
        if (!completed) {
            taskRuntime.updateInterruptedTask(taskId, DownloadTaskInterruption.Cancelled, waitingForUnmetered = false)
            taskRuntime.notifyChanged()
        }
    }

    private suspend fun processVideo(
        taskId: Long,
        detailsTitle: String,
        details: AnimeDetails,
        video: VideoVariant,
        preferredQuality: PreferredQuality,
        parentTaskId: Long?,
    ) {
        val sources = DownloadRetrySources(listOf(video), video, preferredQuality, DownloadSourcePolicy.ProviderResolver) {
            val (refreshed, videos) = repository.refreshDownloadTitle(details.id, queue.profileId)
            if (refreshed.id == details.id) videos else emptyList()
        }
        fun errorText(failure: Throwable) = failure.downloadHttpStatus()?.let {
            "${taskRuntime.text(R.string.help_download_failed)} (HTTP $it)"
        } ?: failure.message?.takeIf { it.isNotBlank() } ?: taskRuntime.text(R.string.ui_error)
        val outcome = executionLimits.execute(
            shouldStop = { handleCheckpointInterruption(taskId, parentTaskId) || pauseIfNetworkUnavailable(taskId) },
            onStatus = { taskRuntime.updateExecutionStatus(taskId, it) },
        ) { attempt ->
            val candidate = sources.forAttempt(attempt) {
                taskRuntime.isTaskOrParentStopRequested(taskId, parentTaskId)
            }?.selected ?: throw IOException(taskRuntime.text(R.string.ui_no_episodes_to_download))
            if (preferredQuality == PreferredQuality.Auto && candidate.hasTicketQualityChoice()) {
                throw IOException(taskRuntime.text(R.string.ui_no_episodes_to_download))
            }
            taskRuntime.updateAttemptSource(taskId, detailsTitle, candidate, preferredQuality)
            downloadAttempt(taskId, parentTaskId, details, candidate, preferredQuality, attempt)
        } ?: return
        val downloaded = outcome.result.getOrElse {
            taskRuntime.markTaskFailed(taskId, errorText(it), outcome.number)
            return
        }
        taskRuntime.markTaskCompleted(taskId, downloaded, preferredQuality, outcome.number)
        val issue = autoExportDownload(context, queue, taskId, details.id, detailsTitle, downloaded) {
            taskRuntime.episodeTitle(downloaded)
        }
        if (issue != null) {
            queue.updateTaskIfUnstopped(taskId, DownloadTaskUpdate(message = taskRuntime.text(issue)))
        }
    }

    private fun pauseIfNetworkUnavailable(taskId: Long): Boolean {
        val settings = settingsStorage.read()
        if (DownloadNetworkPolicy.canDownloadNow(context, settings)) return false
        taskRuntime.pauseForNetwork(taskId, settings)
        return true
    }

    private suspend fun downloadAttempt(
        taskId: Long,
        parentTaskId: Long?,
        details: AnimeDetails,
        video: VideoVariant,
        preferredQuality: PreferredQuality,
        attempt: Int,
    ): Result<VideoVariant> {
        val operationContext = currentCoroutineContext()
        val networkChecks = DownloadNetworkChecks({ DownloadNetworkPolicy.canDownloadNow(context, settingsStorage.read()) })
        val progressUpdates = DownloadProgressUpdates()
        return runCatching {
            repository.downloadVideo(
                details = details,
                videos = listOf(video),
                video = video,
                preferredQuality = preferredQuality,
                onProgress = { progressVideo, progress ->
                    operationContext.ensureActive()
                    if (taskRuntime.isTaskOrParentStopRequested(taskId, parentTaskId)) {
                        throw IllegalStateException(taskRuntime.text(R.string.ui_download_stopped))
                    }
                    if (!networkChecks.isAllowed()) {
                        throw IllegalStateException(taskRuntime.text(R.string.ui_download_stopped))
                    }
                    if (progressUpdates.shouldPublish(progressVideo.id, progress)) {
                        taskRuntime.updateTaskProgress(taskId, progressVideo, preferredQuality, progress, attempt)
                    }
                },
                isCancelled = {
                    !operationContext.isActive || taskRuntime.isTaskOrParentStopRequested(taskId, parentTaskId) ||
                        !networkChecks.isAllowed()
                },
                deletePartialOnCancel = {
                    taskRuntime.isTaskOrParentCancelRequested(taskId, parentTaskId)
                },
            ).also { downloaded ->
                if (!downloaded.matchesDownloadSource(video) || downloaded.completedDownloadFile(preferredQuality) == null) {
                    throw IOException(taskRuntime.text(R.string.help_download_failed))
                }
            }
        }.onFailure { failure ->
            operationContext.ensureActive()
            if (failure is CancellationException) throw failure
        }
    }

    private fun handleCheckpointInterruption(taskId: Long, parentTaskId: Long?): Boolean {
        return taskRuntime.handleTaskInterruption(
            taskId = taskId,
            parentTaskId = parentTaskId,
            clearStopRequestOnCancel = true,
            clearStopRequestOnPause = true,
            waitingForUnmetered = false,
        )
    }

}

// One gate per attempt: reads and cancellation remain immediate, while queue JSON,
// notifications and UI do not get rebuilt for every 8 KiB of downloaded media.
internal class DownloadProgressUpdates(private val nowMs: () -> Long = SystemClock::elapsedRealtime) {
    private var lastPublishedAtMs = 0L
    private var lastVideoId: Long? = null
    private var lastProgress: DownloadProgressInfo? = null

    fun shouldPublish(videoId: Long, progress: DownloadProgressInfo): Boolean {
        val now = nowMs()
        val previous = lastProgress
        val metadataChanged = videoId != lastVideoId ||
            progress.qualityTitle != previous?.qualityTitle || progress.voiceTitle != previous.voiceTitle
        val completed = progress.fraction >= 1f && (previous?.fraction ?: 0f) < 1f
        if (!metadataChanged && !completed && now - lastPublishedAtMs < 250L) return false
        lastPublishedAtMs = now
        lastVideoId = videoId
        lastProgress = progress
        return true
    }
}
