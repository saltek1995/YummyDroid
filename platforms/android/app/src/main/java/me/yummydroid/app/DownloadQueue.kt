package me.yummydroid.app

import android.content.Context
import android.content.Intent
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import me.yummydroid.app.data.AnimeDetails
import me.yummydroid.app.data.AppSettings
import me.yummydroid.app.data.AppSettingsStorage
import me.yummydroid.app.data.DownloadProgressInfo
import me.yummydroid.app.data.OfflineVideoFile
import me.yummydroid.app.data.PreferredQuality
import me.yummydroid.app.data.VideoVariant
import me.yummydroid.app.data.YummyAnimeRepository
import me.yummydroid.app.data.cleanVideoSourceLabel
import me.yummydroid.app.data.downloadVoiceSlotKey
import me.yummydroid.app.data.hasDownloadedQuality
import me.yummydroid.app.data.isCompletedDownload
import me.yummydroid.app.data.matchingDisplayVoiceTitle
import me.yummydroid.app.data.uiLanguage
import me.yummydroid.app.ui.executionMessage

// DownloadRequestIntentProcessor
internal interface DownloadVideoTaskProcessor {
    suspend fun process(
        taskId: Long,
        detailsTitle: String,
        details: AnimeDetails,
        videos: List<VideoVariant>,
        video: VideoVariant,
        preferredQuality: PreferredQuality,
        parentTaskId: Long? = null,
    )
}

internal interface DownloadRequestTaskController {
    fun canStart(taskId: Long): Boolean
    fun removeFinishedTask(taskId: Long)
    fun handleStartFailure(taskId: Long, throwable: Throwable, fallbackMessageRes: Int)
}

private data class DownloadIntentRequest(
    val animeId: Long,
    val existingTaskId: Long?,
    val requestedVideoId: Long?,
    val preferredGroupKey: String,
    val preferredPlanId: String,
    val preferredQuality: PreferredQuality,
    val batchKey: String,
)

internal class DownloadRequestIntentProcessor(
    private val repository: YummyAnimeRepository,
    private val taskRuntime: DownloadTaskRuntime,
    private val videoProcessor: DownloadVideoTaskProcessor,
    private val taskController: DownloadRequestTaskController,
    private val taskQueue: DownloadCenterController,
    private val planStorage: DownloadPlanStorage,
) {
    suspend fun process(intent: Intent) {
        val request = intent.toDownloadIntentRequest(taskQueue) ?: return
        val prepareTaskId = addPreparingTask(request)
        if (!taskController.canStart(prepareTaskId)) return
        markTaskRunning(prepareTaskId)
        runCatching {
            processStartedRequest(prepareTaskId, request)
        }.onFailure { throwable ->
            if (throwable is CancellationException) throw throwable
            taskController.handleStartFailure(prepareTaskId, throwable, R.string.ui_download_start_failed)
        }
    }

    private suspend fun processStartedRequest(taskId: Long, request: DownloadIntentRequest) {
        val (details, allVideos) = if (request.existingTaskId != null) {
            repository.refreshDownloadTitle(request.animeId, taskQueue.profileId)
        } else repository.getAnimeWithVideos(request.animeId).value
        if (taskRuntime.handleTaskInterruption(taskId, null, true, true)) return
        val planItem = request.savedPlanItem()
        val videos = planItem?.sourceCandidates(allVideos) ?: allVideos
        val resumedRequest = planItem?.resolveVideo(videos)?.let { request.copy(requestedVideoId = it.id) } ?: request
        val targets = resumedRequest.resolveTargets(videos)
        if (targets.isEmpty()) {
            completeWithoutTargets(taskId, resumedRequest, details, videos)
            checkpointPlanItem(taskId, request, planItem)
            return
        }
        if (request.requestedVideoId == null) {
            processAllTargets(taskId, request, details, videos, targets)
        } else {
            videoProcessor.process(
                taskId = taskId,
                detailsTitle = details.title,
                details = details,
                videos = videos,
                video = targets.first(),
                preferredQuality = request.preferredQuality,
            )
            checkpointPlanItem(taskId, request, planItem)
            taskController.removeFinishedTask(taskId)
        }
    }

    private fun checkpointPlanItem(taskId: Long, request: DownloadIntentRequest, item: DownloadPlanItem?) {
        val state = taskQueue.task(taskId)?.state ?: return
        if (taskQueue.retired || item == null || !state.releasesDownload) return
        val saved = planStorage.record(request.preferredPlanId, item.slot, state) ?: return
        val summary = taskQueue.state.value.tasks.firstOrNull {
            it.isBatchSummary && it.planId == saved.id && it.animeId == saved.animeId && it.isUnfinished
        } ?: return
        val status = saved.pendingProgress().status.value
        val accepted = taskQueue.updateTaskIfUnstopped(summary.id, DownloadTaskUpdate(
            batchCompleted = status.completed,
            batchTotal = status.total,
            progress = status.fraction,
            state = status.state.takeIf { it.releasesDownload },
            episodeTitle = taskRuntime.text(R.string.ui_download_notification_progress, status.completed, status.total),
            message = if (status.state.releasesDownload) taskRuntime.planResultMessage(status) else null,
        ))
        if (accepted && status.state.releasesDownload) planStorage.delete(saved.id)
    }

    private fun DownloadIntentRequest.savedPlanItem(): DownloadPlanItem? {
        if (preferredPlanId.isBlank()) return null
        val task = existingTaskId?.let(taskQueue::task)
        val plan = planStorage.read(preferredPlanId)
        val identity = task?.identity ?: DownloadTaskIdentity(animeId, requestedVideoId, planId = preferredPlanId)
        return requireNotNull(plan?.itemFor(identity)) { taskRuntime.text(R.string.ui_download_start_failed) }
    }

    private fun addPreparingTask(request: DownloadIntentRequest): Long {
        return taskQueue.addTask(
            DownloadTaskRequest(
                animeId = request.animeId,
                videoId = request.requestedVideoId,
                title = taskRuntime.text(R.string.ui_loading),
                episodeTitle = if (request.requestedVideoId == null) {
                    taskRuntime.text(R.string.ui_all_episodes)
                } else {
                    taskRuntime.text(R.string.ui_preparing)
                },
                qualityTitle = request.preferredQuality.title,
                groupKey = request.preferredGroupKey,
                preferredQualityName = request.preferredQuality.name,
                planId = request.preferredPlanId,
                batchKey = request.batchKey,
                existingTaskId = request.existingTaskId,
                batchTotal = request.existingTaskId?.let(taskQueue::task)?.batchTotal ?: 0,
                batchCompleted = request.existingTaskId?.let(taskQueue::task)?.batchCompleted ?: 0,
            ),
        )
    }

    private fun markTaskRunning(taskId: Long) {
        taskQueue.updateTask(
            taskId,
            DownloadTaskUpdate(
                state = DownloadTaskState.Running,
                message = taskRuntime.text(R.string.ui_preparing),
                waitingForUnmetered = false,
            ),
        )
        taskRuntime.notifyChanged()
    }

    private fun DownloadIntentRequest.resolveTargets(videos: List<VideoVariant>): List<VideoVariant> {
        return if (requestedVideoId != null) {
            videos
                .firstOrNull { it.id == requestedVideoId }
                ?.takeUnless { videos.hasDownloadedRequestedSlot(it, preferredQuality) }
                ?.let(::listOf)
                .orEmpty()
        } else {
            videos.selectDownloadAllTargets(preferredGroupKey)
                .filterNot { videos.hasDownloadedRequestedSlot(it, preferredQuality) }
        }
    }

    private fun completeWithoutTargets(
        taskId: Long,
        request: DownloadIntentRequest,
        details: AnimeDetails,
        videos: List<VideoVariant>,
    ) {
        if (taskRuntime.handleTaskInterruption(taskId, null, true, true)) return
        val hasVideos = videos.containsDownloadTarget(request.requestedVideoId)
        val alreadyDownloadedSingle = request.requestedVideoId != null && hasVideos
        taskQueue.updateTask(
            taskId,
            DownloadTaskUpdate(
                title = details.title,
                episodeTitle = when {
                    alreadyDownloadedSingle -> videos.firstOrNull { it.id == request.requestedVideoId }?.let(taskRuntime::episodeTitle)
                        ?: taskRuntime.text(R.string.ui_episode)
                    hasVideos -> taskRuntime.text(R.string.ui_all_episodes)
                    else -> taskRuntime.text(R.string.ui_no_episodes)
                },
                progress = if (hasVideos) 1f else 0f,
                state = if (hasVideos) DownloadTaskState.Completed else DownloadTaskState.Failed,
                message = when {
                    alreadyDownloadedSingle -> taskRuntime.text(R.string.ui_episode_already_downloaded)
                    hasVideos -> taskRuntime.text(R.string.ui_all_available_episodes_are_already_downloaded)
                    else -> taskRuntime.text(R.string.ui_no_episodes_to_download)
                },
                waitingForUnmetered = false,
                bytesPerSecond = 0L,
            ),
        )
        taskRuntime.notifyChanged()
    }

    private suspend fun processAllTargets(
        prepareTaskId: Long,
        request: DownloadIntentRequest,
        details: AnimeDetails,
        videos: List<VideoVariant>,
        targets: List<VideoVariant>,
    ) {
        taskQueue.removeTask(prepareTaskId)
        coroutineScope {
            targets.map { video ->
                launch {
                    val taskId = taskQueue.addTask(
                        DownloadTaskRequest(
                            animeId = details.id,
                            videoId = video.id,
                            title = details.title,
                            episodeTitle = taskRuntime.episodeTitle(video),
                            qualityTitle = video.downloadTaskSubtitle(request.preferredQuality.title),
                            groupKey = request.preferredGroupKey,
                            preferredQualityName = request.preferredQuality.name,
                            batchKey = request.batchKey,
                        ),
                    )
                    videoProcessor.process(
                        taskId = taskId,
                        detailsTitle = details.title,
                        details = details,
                        videos = videos,
                        video = video,
                        preferredQuality = request.preferredQuality,
                    )
                    taskController.removeFinishedTask(taskId)
                }
            }.joinAll()
        }
    }
}

private fun Intent.toDownloadIntentRequest(taskQueue: DownloadTaskQueue): DownloadIntentRequest? {
    val animeId = getLongExtra(DOWNLOAD_EXTRA_ANIME_ID, 0L)
    if (animeId <= 0L) return null
    val existingTaskId = getLongExtra(DOWNLOAD_EXTRA_TASK_ID, 0L).takeIf { it > 0L }
    val requestedVideoId = getLongExtra(DOWNLOAD_EXTRA_VIDEO_ID, 0L).takeIf { it > 0L }
    val preferredGroupKey = getStringExtra(DOWNLOAD_EXTRA_GROUP_KEY).orEmpty()
    val preferredQuality = getStringExtra(DOWNLOAD_EXTRA_QUALITY_NAME)
        ?.let(PreferredQuality::fromName)
        ?: PreferredQuality.Auto
    val batchKey = existingTaskId
        ?.let(taskQueue::task)
        ?.batchKey
        ?.takeIf(String::isNotBlank)
        ?: downloadBatchKey(animeId, requestedVideoId, preferredGroupKey, preferredQuality)
    return DownloadIntentRequest(
        animeId = animeId,
        existingTaskId = existingTaskId,
        requestedVideoId = requestedVideoId,
        preferredGroupKey = preferredGroupKey,
        preferredPlanId = getStringExtra(DOWNLOAD_EXTRA_PLAN_ID).orEmpty(),
        preferredQuality = preferredQuality,
        batchKey = batchKey,
    )
}

internal fun downloadBatchKey(
    animeId: Long,
    videoId: Long?,
    groupKey: String,
    quality: PreferredQuality,
): String {
    return listOf(
        animeId.toString(),
        videoId?.toString() ?: "all",
        groupKey,
        quality.name,
        System.currentTimeMillis().toString(),
    ).joinToString(":")
}

internal fun List<VideoVariant>.containsDownloadTarget(requestedVideoId: Long?): Boolean {
    return if (requestedVideoId == null) isNotEmpty() else any { it.id == requestedVideoId }
}

internal fun List<VideoVariant>.hasDownloadedRequestedSlot(
    video: VideoVariant,
    preferredQuality: PreferredQuality,
): Boolean {
    val key = video.downloadVoiceSlotKey
    return any { candidate ->
        candidate.downloadVoiceSlotKey == key && candidate.hasDownloadedQuality(preferredQuality)
    }
}

internal fun VideoVariant.completedDownloadFile(preferredQuality: PreferredQuality): OfflineVideoFile? {
    return offlineFiles.firstOrNull { it.isCompletedDownload(preferredQuality) }
        ?: offlineFiles.firstOrNull()
}

// DownloadTaskControlPolicy
internal data class DownloadTaskInterruptionHandling(
    val interruption: DownloadTaskInterruption,
    val clearStopRequest: Boolean,
    val waitingForUnmetered: Boolean?,
)

internal fun resolveDownloadTaskInterruption(
    taskCancelRequested: Boolean,
    parentCancelRequested: Boolean,
    taskPauseRequested: Boolean,
    parentPauseRequested: Boolean,
): DownloadTaskInterruption? = when {
    taskCancelRequested || parentCancelRequested -> DownloadTaskInterruption.Cancelled
    taskPauseRequested || parentPauseRequested -> DownloadTaskInterruption.Paused
    else -> null
}

internal fun resolveDownloadTaskInterruptionHandling(
    taskCancelRequested: Boolean,
    parentCancelRequested: Boolean,
    taskPauseRequested: Boolean,
    parentPauseRequested: Boolean,
    clearStopRequestOnCancel: Boolean,
    clearStopRequestOnPause: Boolean,
    waitingForUnmetered: Boolean? = null,
): DownloadTaskInterruptionHandling? {
    val interruption = resolveDownloadTaskInterruption(
        taskCancelRequested = taskCancelRequested,
        parentCancelRequested = parentCancelRequested,
        taskPauseRequested = taskPauseRequested,
        parentPauseRequested = parentPauseRequested,
    ) ?: return null
    return DownloadTaskInterruptionHandling(
        interruption = interruption,
        clearStopRequest = when (interruption) {
            DownloadTaskInterruption.Cancelled -> clearStopRequestOnCancel
            DownloadTaskInterruption.Paused -> clearStopRequestOnPause
        },
        waitingForUnmetered = waitingForUnmetered,
    )
}

@get:androidx.annotation.StringRes
internal val DownloadTaskState.titleRes: Int
    get() = when (this) {
        DownloadTaskState.Queued -> R.string.ui_queued
        DownloadTaskState.Running -> R.string.ui_loading
        DownloadTaskState.Paused -> R.string.ui_paused
        DownloadTaskState.Interrupted -> R.string.ui_waiting_to_resume
        DownloadTaskState.Added -> R.string.ui_added
        DownloadTaskState.Completed -> R.string.ui_downloaded_bc4f6a
        DownloadTaskState.Failed -> R.string.ui_error
        DownloadTaskState.Cancelled -> R.string.ui_cancelled
    }

// DownloadTaskRuntime
internal interface DownloadTaskStore {
    fun updateTask(id: Long, update: DownloadTaskUpdate)
    fun isCancelRequested(id: Long): Boolean
    fun isPauseRequested(id: Long): Boolean
    fun isStopRequested(id: Long): Boolean
    fun clearStopRequest(id: Long)
}

internal interface DownloadTaskQueue : DownloadTaskStore {
    fun addTask(request: DownloadTaskRequest): Long
    fun removeTask(id: Long)
    fun task(id: Long): DownloadTaskUi?
}

internal class DownloadTaskRuntime(
    private val context: Context,
    private val settingsStorage: AppSettingsStorage,
    private val updateNotification: () -> Unit,
    private val taskStore: DownloadTaskStore,
) {
    fun text(resId: Int, vararg formatArgs: Any): String {
        val language = settingsStorage.read().uiLanguage
        return if (formatArgs.isEmpty()) {
            context.localizedString(resId, language)
        } else {
            context.localizedString(resId, language, *formatArgs)
        }
    }

    fun notifyChanged() = updateNotification()

    fun episodeTitle(video: VideoVariant): String = video.episodeTitle(text(R.string.ui_episode))

    fun updateExecutionStatus(taskId: Long, status: DownloadExecutionStatus) {
        val message = status.executionMessage { id, args -> text(id, *args) }
        taskStore.updateTask(taskId, status.taskUpdate(message))
        notifyChanged()
    }

    fun updateAttemptSource(
        taskId: Long,
        detailsTitle: String,
        video: VideoVariant,
        preferredQuality: PreferredQuality,
    ) {
        taskStore.updateTask(
            taskId,
            DownloadTaskUpdate(
                title = detailsTitle,
                episodeTitle = episodeTitle(video),
                qualityTitle = video.downloadTaskSubtitle(preferredQuality.title),
            ),
        )
        notifyChanged()
    }

    fun updateTaskProgress(
        taskId: Long,
        video: VideoVariant,
        preferredQuality: PreferredQuality,
        progress: DownloadProgressInfo,
        attempt: Int,
    ) {
        val taskSubtitle = video.downloadTaskSubtitle(
            quality = progress.qualityTitle.ifBlank { preferredQuality.title },
            voice = progress.voiceTitle,
        )
        taskStore.updateTask(
            taskId,
            DownloadTaskUpdate(
                progress = progress.fraction.coerceIn(0f, 1f),
                downloadedBytes = progress.downloadedBytes,
                totalBytes = progress.totalBytes,
                bytesPerSecond = progress.bytesPerSecond,
                qualityTitle = taskSubtitle,
                message = text(R.string.ui_loading),
                waitingForUnmetered = false,
                attemptCount = attempt,
            ),
        )
        notifyChanged()
    }

    fun markTaskCompleted(
        taskId: Long,
        downloaded: VideoVariant,
        preferredQuality: PreferredQuality,
        attempt: Int,
    ) {
        val completedFile = downloaded.completedDownloadFile(preferredQuality)
        val completedBytes = completedFile?.bytes?.coerceAtLeast(0L) ?: 0L
        taskStore.updateTask(
            taskId,
            DownloadTaskUpdate(
                progress = 1f,
                downloadedBytes = completedBytes,
                totalBytes = completedBytes,
                bytesPerSecond = 0L,
                episodeTitle = episodeTitle(downloaded),
                qualityTitle = downloaded.downloadTaskSubtitle(
                    quality = completedFile?.qualityTitle?.takeIf { it.isNotBlank() } ?: preferredQuality.title,
                    voice = completedFile?.voiceTitle.orEmpty(),
                ),
                state = DownloadTaskState.Completed,
                message = text(R.string.ui_downloaded_bc4f6a),
                waitingForUnmetered = false,
                attemptCount = attempt,
            ),
        )
        notifyChanged()
    }

    fun markTaskFailed(taskId: Long, errorMessage: String, attempt: Int) {
        taskStore.updateTask(
            taskId,
            stoppedDownloadTaskUpdate(
                state = DownloadTaskState.Failed,
                message = errorMessage,
                attemptCount = attempt,
            ),
        )
        notifyChanged()
    }

    fun isTaskOrParentStopRequested(taskId: Long, parentTaskId: Long?): Boolean {
        return taskStore.isStopRequested(taskId) ||
            parentTaskId?.let(taskStore::isStopRequested) == true
    }

    fun isTaskOrParentCancelRequested(taskId: Long, parentTaskId: Long?): Boolean {
        return taskStore.isCancelRequested(taskId) ||
            parentTaskId?.let(taskStore::isCancelRequested) == true
    }

    fun handleTaskInterruption(
        taskId: Long,
        parentTaskId: Long?,
        clearStopRequestOnCancel: Boolean,
        clearStopRequestOnPause: Boolean,
        waitingForUnmetered: Boolean? = null,
    ): Boolean {
        val handling = taskInterruptionHandling(
            taskId = taskId,
            parentTaskId = parentTaskId,
            clearStopRequestOnCancel = clearStopRequestOnCancel,
            clearStopRequestOnPause = clearStopRequestOnPause,
            waitingForUnmetered = waitingForUnmetered,
        ) ?: return false
        updateInterruptedTask(taskId, handling.interruption, handling.waitingForUnmetered)
        if (handling.clearStopRequest) {
            clearStopRequest(taskId)
        }
        notifyChanged()
        return true
    }

    fun taskInterruption(taskId: Long, parentTaskId: Long?): DownloadTaskInterruption? {
        return resolveDownloadTaskInterruption(
            taskCancelRequested = taskStore.isCancelRequested(taskId),
            parentCancelRequested = parentTaskId?.let(taskStore::isCancelRequested) == true,
            taskPauseRequested = taskStore.isPauseRequested(taskId),
            parentPauseRequested = parentTaskId?.let(taskStore::isPauseRequested) == true,
        )
    }

    fun pauseForNetwork(taskId: Long, settings: AppSettings) {
        taskStore.updateTask(
            taskId,
            stoppedDownloadTaskUpdate(
                state = DownloadTaskState.Paused,
                message = networkWaitingMessage(settings),
                waitingForUnmetered = true,
            ),
        )
        notifyChanged()
    }

    fun updateInterruptedTask(
        taskId: Long,
        interruption: DownloadTaskInterruption,
        waitingForUnmetered: Boolean? = null,
    ) {
        val state = when (interruption) {
            DownloadTaskInterruption.Cancelled -> DownloadTaskState.Cancelled
            DownloadTaskInterruption.Paused -> DownloadTaskState.Paused
        }
        val message = when (interruption) {
            DownloadTaskInterruption.Cancelled -> text(R.string.ui_cancelled)
            DownloadTaskInterruption.Paused -> text(R.string.ui_paused)
        }
        taskStore.updateTask(
            taskId,
            stoppedDownloadTaskUpdate(
                state = state,
                message = message,
                waitingForUnmetered = waitingForUnmetered,
            ),
        )
    }

    private fun taskInterruptionHandling(
        taskId: Long,
        parentTaskId: Long?,
        clearStopRequestOnCancel: Boolean,
        clearStopRequestOnPause: Boolean,
        waitingForUnmetered: Boolean?,
    ): DownloadTaskInterruptionHandling? {
        return resolveDownloadTaskInterruptionHandling(
            taskCancelRequested = taskStore.isCancelRequested(taskId),
            parentCancelRequested = parentTaskId?.let(taskStore::isCancelRequested) == true,
            taskPauseRequested = taskStore.isPauseRequested(taskId),
            parentPauseRequested = parentTaskId?.let(taskStore::isPauseRequested) == true,
            clearStopRequestOnCancel = clearStopRequestOnCancel,
            clearStopRequestOnPause = clearStopRequestOnPause,
            waitingForUnmetered = waitingForUnmetered,
        )
    }

    fun clearStopRequest(taskId: Long) {
        taskStore.clearStopRequest(taskId)
    }

    private fun networkWaitingMessage(settings: AppSettings): String {
        val messageResId = if (settings.allowMeteredDownloads) {
            R.string.ui_download_network_waiting
        } else {
            R.string.ui_download_network_waiting_unmetered
        }
        return context.localizedString(messageResId, settings.uiLanguage)
    }
}

internal fun VideoVariant.downloadTaskSubtitle(
    quality: String,
    voice: String = "",
): String {
    val voiceTitle = voice.ifBlank { matchingDisplayVoiceTitle }.ifBlank { "Voice" }
    val sourceTitle = player.cleanVideoSourceLabel().ifBlank { player }.ifBlank { "Source" }
    val qualityTitle = quality.ifBlank { "Auto" }
    return listOf(voiceTitle, sourceTitle, qualityTitle)
        .filter(String::isNotBlank)
        .joinToString(" \u2022 ")
}
