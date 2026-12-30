package me.yummydroid.app

import me.yummydroid.app.data.PreferredQuality

private const val DOWNLOAD_TASK_HISTORY_LIMIT = 120

data class DownloadTaskRequest(
    val animeId: Long,
    val videoId: Long?,
    val title: String,
    val episodeTitle: String,
    val qualityTitle: String = PreferredQuality.Auto.title,
    val groupKey: String = "",
    val preferredQualityName: String = PreferredQuality.Auto.name,
    val planId: String = "",
    val batchKey: String = "",
    val batchTotal: Int = 0,
    val batchCompleted: Int = 0,
    val isBatchSummary: Boolean = false,
    val existingTaskId: Long? = null,
    val episodeKey: String = "",
    val voiceKey: String = "",
    val playerId: Long? = null,
    val sourceKey: String = "",
) {
    val identity: DownloadTaskIdentity
        get() = DownloadTaskIdentity(
            animeId = animeId,
            videoId = videoId,
            playerId = playerId,
            sourceKey = sourceKey,
            groupKey = groupKey,
            planId = planId,
            preferredQualityName = preferredQualityName,
            episodeKey = episodeKey,
            voiceKey = voiceKey,
        )

    fun createTask(id: Long): DownloadTaskUi {
        return DownloadTaskUi(
            id = id,
            animeId = animeId,
            videoId = videoId,
            playerId = playerId,
            sourceKey = sourceKey,
            title = title,
            episodeTitle = episodeTitle,
            qualityTitle = qualityTitle,
            groupKey = groupKey,
            preferredQualityName = preferredQualityName,
            planId = planId,
            batchKey = batchKey,
            batchTotal = batchTotal,
            batchCompleted = batchCompleted,
            isBatchSummary = isBatchSummary,
            episodeKey = episodeKey,
            voiceKey = voiceKey,
        )
    }

    fun metadataUpdate(): DownloadTaskUpdate {
        return DownloadTaskUpdate(
            videoId = videoId,
            playerId = playerId,
            sourceKey = sourceKey.takeIf { it.isNotBlank() },
            episodeKey = episodeKey.takeIf { it.isNotBlank() },
            voiceKey = voiceKey.takeIf { it.isNotBlank() },
            title = title,
            episodeTitle = episodeTitle,
            qualityTitle = qualityTitle,
            groupKey = groupKey,
            preferredQualityName = preferredQualityName,
            planId = planId,
            batchKey = batchKey,
            batchTotal = batchTotal,
            batchCompleted = batchCompleted,
            isBatchSummary = isBatchSummary,
        )
    }
}

data class DownloadTaskUpdate(
    val videoId: Long? = null,
    val episodeKey: String? = null,
    val title: String? = null,
    val episodeTitle: String? = null,
    val qualityTitle: String? = null,
    val groupKey: String? = null,
    val preferredQualityName: String? = null,
    val planId: String? = null,
    val batchKey: String? = null,
    val batchTotal: Int? = null,
    val batchCompleted: Int? = null,
    val isBatchSummary: Boolean? = null,
    val progress: Float? = null,
    val downloadedBytes: Long? = null,
    val totalBytes: Long? = null,
    val bytesPerSecond: Long? = null,
    val state: DownloadTaskState? = null,
    val message: String? = null,
    val waitingForUnmetered: Boolean? = null,
    val attemptCount: Int? = null,
    val voiceKey: String? = null,
    val playerId: Long? = null,
    val sourceKey: String? = null,
)

fun DownloadTaskUi.applyUpdate(
    update: DownloadTaskUpdate,
    updatedAtMs: Long = System.currentTimeMillis(),
): DownloadTaskUi {
    return copy(
        videoId = update.videoId ?: videoId,
        playerId = update.playerId ?: playerId,
        sourceKey = update.sourceKey ?: sourceKey,
        episodeKey = update.episodeKey ?: episodeKey,
        voiceKey = update.voiceKey ?: voiceKey,
        title = update.title ?: title,
        episodeTitle = update.episodeTitle ?: episodeTitle,
        qualityTitle = update.qualityTitle ?: qualityTitle,
        groupKey = update.groupKey ?: groupKey,
        preferredQualityName = update.preferredQualityName ?: preferredQualityName,
        planId = update.planId ?: planId,
        batchKey = update.batchKey ?: batchKey,
        batchTotal = update.batchTotal ?: batchTotal,
        batchCompleted = update.batchCompleted ?: batchCompleted,
        isBatchSummary = update.isBatchSummary ?: isBatchSummary,
        progress = update.progress?.coerceIn(0f, 1f) ?: progress,
        downloadedBytes = update.downloadedBytes ?: downloadedBytes,
        totalBytes = update.totalBytes ?: totalBytes,
        bytesPerSecond = update.bytesPerSecond ?: bytesPerSecond,
        state = update.state ?: state,
        message = update.message ?: message,
        waitingForUnmetered = update.waitingForUnmetered ?: waitingForUnmetered,
        attemptCount = update.attemptCount ?: attemptCount,
        updatedAtMs = updatedAtMs,
    )
}

enum class DownloadPauseReason { User, ViewerChange }

fun DownloadTaskUi.shouldPause(reason: DownloadPauseReason): Boolean =
    isActive || (reason == DownloadPauseReason.ViewerChange && shouldResumeAutomatically(includeInterrupted = true))

// A stale pause on a summary must not reach its children. Cancellation keeps
// the original single-target fallback, including for a finished summary.
fun List<DownloadTaskUi>.stopTargetIds(id: Long, pauseReason: DownloadPauseReason? = null): Set<Long> {
    val task = firstOrNull { it.id == id }
    if (pauseReason != null && task?.shouldPause(pauseReason) != true) return emptySet()
    if (task == null || !task.isBatchSummary || task.batchKey.isBlank()) return setOf(id)
    val batchIds = asSequence()
        .filter { it.batchKey == task.batchKey }
        .filter { if (pauseReason == null) !it.state.releasesDownload else it.shouldPause(pauseReason) }
        .mapTo(mutableSetOf()) { it.id }
    return batchIds.takeIf { it.size > 1 } ?: setOf(id)
}

fun stoppedDownloadTaskUpdate(
    state: DownloadTaskState,
    message: String = "",
    waitingForUnmetered: Boolean? = false,
    attemptCount: Int? = null,
) = DownloadTaskUpdate(
    state = state,
    bytesPerSecond = 0L,
    message = message,
    waitingForUnmetered = waitingForUnmetered,
    attemptCount = attemptCount,
)

fun DownloadTaskUi.stopped(
    state: DownloadTaskState,
    message: String = "",
    updatedAtMs: Long = System.currentTimeMillis(),
) = applyUpdate(stoppedDownloadTaskUpdate(state, message), updatedAtMs)

fun List<DownloadTaskUi>.updateTaskStates(
    ids: Set<Long>,
    state: DownloadTaskState,
    message: String,
    updatedAtMs: Long = System.currentTimeMillis(),
): List<DownloadTaskUi> {
    if (ids.isEmpty()) return this
    return map { task ->
        if (task.id in ids) {
            task.stopped(state, message, updatedAtMs)
        } else {
            task
        }
    }
}

fun List<DownloadTaskUi>.restoreInterruptedTasks(
    waitingForNetworkMessage: String,
    waitingToResumeMessage: String,
): List<DownloadTaskUi> {
    val manuallyPausedBatches = filter { it.state == DownloadTaskState.Paused && !it.waitingForUnmetered }
        .mapNotNullTo(mutableSetOf()) { it.batchKey.takeIf(String::isNotBlank) }
    return map { task ->
        task.restored(
            manuallyPaused = task.batchKey in manuallyPausedBatches,
            message = if (task.waitingForUnmetered) waitingForNetworkMessage else waitingToResumeMessage,
        )
    }.cappedDownloadTasks()
}

// Only work positively known to have been running can resume automatically.
// A legacy ticket without that information is imported as a manual pause.
fun DownloadTaskUi.restored(manuallyPaused: Boolean = false, message: String = ""): DownloadTaskUi {
    if (!isActive) return this
    return copy(
        state = if (manuallyPaused) DownloadTaskState.Paused else DownloadTaskState.Interrupted,
        bytesPerSecond = 0L,
        waitingForUnmetered = waitingForUnmetered && !manuallyPaused,
        message = message,
    )
}

fun DownloadTaskUi.shouldResumeAutomatically(includeInterrupted: Boolean) =
    (includeInterrupted && state == DownloadTaskState.Interrupted) ||
        (state == DownloadTaskState.Paused && waitingForUnmetered)

fun List<DownloadTaskUi>.automaticResumeTargets(includeInterrupted: Boolean): List<DownloadTaskUi> {
    val ownedBatches = filter { it.isBatchSummary && it.isUnfinished }
        .mapNotNullTo(mutableSetOf()) { it.batchKey.takeIf(String::isNotBlank) }
    return filter { task ->
        task.shouldResumeAutomatically(includeInterrupted) && (task.isBatchSummary || task.batchKey !in ownedBatches)
    }
}

fun List<DownloadTaskUi>.cappedDownloadTasks(): List<DownloadTaskUi> {
    if (size <= DOWNLOAD_TASK_HISTORY_LIMIT) return this
    val protectedTasks = filter { it.isProtectedFromHistoryEviction }
    val protectedIds = protectedTasks.mapTo(mutableSetOf()) { it.id }
    val historyLimit = (DOWNLOAD_TASK_HISTORY_LIMIT - protectedTasks.size).coerceAtLeast(0)
    val history = filterNot { it.id in protectedIds }.take(historyLimit)
    return (protectedTasks + history).distinctBy { it.id }
}

private val DownloadTaskUi.isProtectedFromHistoryEviction: Boolean
    get() = isUnfinished || (isBatchSummary && state != DownloadTaskState.Cancelled)
