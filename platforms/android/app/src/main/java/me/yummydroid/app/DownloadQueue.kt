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
import me.yummydroid.app.data.downloadEpisodeKey
import me.yummydroid.app.data.downloadPlanVoiceKey
import me.yummydroid.app.data.downloadSourceKey
import me.yummydroid.app.data.hasDownloadedQuality
import me.yummydroid.app.data.isCompletedDownload
import me.yummydroid.app.data.isPlaybackOnlySource
import me.yummydroid.app.data.matchingDisplayVoiceTitle
import me.yummydroid.app.data.uiLanguage
import me.yummydroid.app.ui.executionMessage

// DownloadRequestIntentProcessor
internal interface DownloadVideoTaskProcessor {
    suspend fun process(
        taskId: Long,
        detailsTitle: String,
        details: AnimeDetails,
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

internal class DownloadRequestIntentProcessor(
    private val repository: YummyAnimeRepository,
    private val taskRuntime: DownloadTaskRuntime,
    private val videoProcessor: DownloadVideoTaskProcessor,
    private val taskController: DownloadRequestTaskController,
    private val taskQueue: DownloadCenterController,
    private val planStorage: DownloadPlanStorage,
) {
    suspend fun process(intent: Intent) {
        val existingTaskId = intent.getLongExtra(DOWNLOAD_EXTRA_TASK_ID, 0L).takeIf { it > 0L }
        val prepareTaskId = existingTaskId ?: addPreparingTask(intent) ?: return
        val task = taskQueue.task(prepareTaskId) ?: return
        if (!taskController.canStart(prepareTaskId)) return
        markTaskRunning(prepareTaskId)
        runCatching {
            processStartedRequest(task, resuming = existingTaskId != null)
        }.onFailure { throwable ->
            if (throwable is CancellationException) throw throwable
            taskController.handleStartFailure(prepareTaskId, throwable, R.string.ui_download_start_failed)
        }
    }

    private suspend fun processStartedRequest(task: DownloadTaskUi, resuming: Boolean) {
        val taskId = task.id
        val quality = requireNotNull(PreferredQuality.fromName(task.preferredQualityName)) {
            taskRuntime.text(R.string.ui_download_start_failed)
        }
        val plan = if (task.planId.isBlank()) null else {
            requireNotNull(planStorage.read(task.planId)) { taskRuntime.text(R.string.ui_download_plan_failed) }
        }
        val planItem = plan?.let {
            requireNotNull(it.itemFor(task.identity)) {
                taskRuntime.text(R.string.ui_download_plan_failed)
            }
        }
        val (details, allVideos) = if (resuming) {
            repository.refreshDownloadTitle(task.animeId, taskQueue.profileId)
        } else repository.getAnimeWithVideos(task.animeId).value
        if (taskRuntime.handleTaskInterruption(taskId, null, true, true)) return
        require(details.id == task.animeId) { taskRuntime.text(R.string.ui_download_start_failed) }
        val videos = task.identity.requestedVideos(allVideos, planItem)
        val targets = if (plan?.onlyMissing == false) videos else videos.filterNot { it.hasDownloadedQuality(quality) }
        if (targets.isEmpty()) {
            completeWithoutTargets(task, details, videos)
            checkpointPlanItem(task, planItem)
            return
        }
        if (task.videoId == null) {
            processAllTargets(task, details, quality, targets)
        } else {
            val video = targets.single()
            // Older direct requests stored only the ID and group. Keep the resolved
            // identity in the queue before any transfer can be paused.
            taskQueue.updateTask(taskId, DownloadTaskUpdate(
                episodeKey = video.downloadEpisodeKey,
                voiceKey = video.downloadPlanVoiceKey,
                playerId = video.playerId,
                sourceKey = video.downloadSourceKey,
            ))
            videoProcessor.process(
                taskId = taskId,
                detailsTitle = details.title,
                details = details,
                video = video,
                preferredQuality = quality,
            )
            checkpointPlanItem(task, planItem)
            taskController.removeFinishedTask(taskId)
        }
    }

    private fun checkpointPlanItem(task: DownloadTaskUi, item: DownloadPlanItem?) {
        val state = taskQueue.task(task.id)?.state ?: return
        if (taskQueue.retired || item == null || !state.releasesDownload) return
        val saved = planStorage.record(task.planId, item.slot, state) ?: return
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

    private fun addPreparingTask(intent: Intent): Long? {
        val request = intent.downloadTarget() ?: return null
        val quality = PreferredQuality.fromName(request.preferredQualityName) ?: return null
        return taskQueue.addTask(
            DownloadTaskRequest(
                animeId = request.animeId,
                videoId = request.videoId,
                title = taskRuntime.text(R.string.ui_loading),
                episodeTitle = if (request.videoId == null) {
                    taskRuntime.text(R.string.ui_all_episodes)
                } else {
                    taskRuntime.text(R.string.ui_preparing)
                },
                qualityTitle = quality.title,
                groupKey = request.groupKey,
                preferredQualityName = quality.name,
                planId = request.planId,
                episodeKey = request.episodeKey,
                voiceKey = request.voiceKey,
                playerId = request.playerId,
                sourceKey = request.sourceKey,
                batchKey = downloadBatchKey(request.animeId, request.videoId, request.groupKey, quality),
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

    private fun completeWithoutTargets(
        task: DownloadTaskUi,
        details: AnimeDetails,
        videos: List<VideoVariant>,
    ) {
        val taskId = task.id
        if (taskRuntime.handleTaskInterruption(taskId, null, true, true)) return
        val hasVideos = videos.isNotEmpty()
        val alreadyDownloadedSingle = task.videoId != null && hasVideos
        taskQueue.updateTask(
            taskId,
            DownloadTaskUpdate(
                title = details.title,
                episodeTitle = when {
                    alreadyDownloadedSingle -> taskRuntime.episodeTitle(videos.single())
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
        task: DownloadTaskUi,
        details: AnimeDetails,
        quality: PreferredQuality,
        targets: List<VideoVariant>,
    ) {
        taskQueue.removeTask(task.id)
        coroutineScope {
            targets.map { video ->
                launch {
                    val taskId = taskQueue.addTask(
                        DownloadTaskRequest(
                            animeId = details.id,
                            videoId = video.id,
                            title = details.title,
                            episodeTitle = taskRuntime.episodeTitle(video),
                            qualityTitle = video.downloadTaskSubtitle(quality.title),
                            groupKey = video.groupKey,
                            episodeKey = video.downloadEpisodeKey,
                            voiceKey = video.downloadPlanVoiceKey,
                            playerId = video.playerId,
                            sourceKey = video.downloadSourceKey,
                            preferredQualityName = quality.name,
                            batchKey = task.batchKey,
                        ),
                    )
                    videoProcessor.process(
                        taskId = taskId,
                        detailsTitle = details.title,
                        details = details,
                        video = video,
                        preferredQuality = quality,
                    )
                    taskController.removeFinishedTask(taskId)
                }
            }.joinAll()
        }
    }
}

internal fun Intent.downloadTarget(): DownloadTaskIdentity? {
    val animeId = getLongExtra(DOWNLOAD_EXTRA_ANIME_ID, 0L)
    if (animeId <= 0L) return null
    val videoId = getLongExtra(DOWNLOAD_EXTRA_VIDEO_ID, 0L).takeIf { it > 0L }
    val expectedAction = if (videoId == null) DOWNLOAD_ACTION_ANIME else DOWNLOAD_ACTION_VIDEO
    if (action != expectedAction) return null
    return DownloadTaskIdentity(
        animeId = animeId,
        videoId = videoId,
        groupKey = getStringExtra(DOWNLOAD_EXTRA_GROUP_KEY).orEmpty(),
        planId = getStringExtra(DOWNLOAD_EXTRA_PLAN_ID).orEmpty(),
        preferredQualityName = getStringExtra(DOWNLOAD_EXTRA_QUALITY_NAME) ?: return null,
        episodeKey = getStringExtra(DOWNLOAD_EXTRA_EPISODE_KEY).orEmpty(),
        voiceKey = getStringExtra(DOWNLOAD_EXTRA_VOICE_KEY).orEmpty(),
        playerId = if (hasExtra(DOWNLOAD_EXTRA_PLAYER_ID)) getLongExtra(DOWNLOAD_EXTRA_PLAYER_ID, 0L) else null,
        sourceKey = getStringExtra(DOWNLOAD_EXTRA_SOURCE_KEY).orEmpty(),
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

// A refreshed catalogue may contain the same ID under a different title, voice or player.
// Validate the saved ticket before checking for previously downloaded files.
internal fun DownloadTaskIdentity.requestedVideos(
    videos: List<VideoVariant>,
    planItem: DownloadPlanItem? = null,
): List<VideoVariant> {
    val quality = PreferredQuality.fromName(preferredQualityName) ?: return emptyList()
    if (groupKey.isBlank()) return emptyList()
    val selected = when {
        planId.isNotBlank() -> listOfNotNull(planItem?.takeIf {
            it.videoId == videoId && it.qualityName == preferredQualityName
        }?.resolveVideo(videos.filter { it.animeId == animeId }))
        videoId == null -> videos.filter { it.animeId == animeId }.selectDownloadAllTargets(groupKey)
        else -> listOfNotNull(videos.singleOrNull { it.animeId == animeId && it.id == videoId && it.id > 0L })
    }
    val savedSource = sourceKey.ifBlank { planItem?.sourceKeys?.singleOrNull().orEmpty() }
    return selected.filter { video ->
        val sameSource = if (savedSource.isBlank()) video.player.cleanVideoSourceLabel().isNotBlank()
            else video.downloadSourceKey == savedSource
        !video.isPlaybackOnlySource && sameSource && video.groupKey == groupKey && (playerId == null || video.playerId == playerId) &&
            (episodeKey.isBlank() || video.downloadEpisodeKey == episodeKey.removePrefix("index:")) &&
            (voiceKey.isBlank() || video.downloadPlanVoiceKey == voiceKey) &&
            (quality != PreferredQuality.Auto || !video.hasTicketQualityChoice())
    }
}

internal fun VideoVariant.completedDownloadFile(preferredQuality: PreferredQuality): OfflineVideoFile? {
    return offlineFiles.firstOrNull {
        (localPlaybackUrl.isBlank() || it.playbackUrl == localPlaybackUrl) && it.isCompletedDownload(preferredQuality)
    }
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
