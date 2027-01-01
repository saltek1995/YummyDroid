package me.yummydroid.app

import me.yummydroid.app.data.PreferredQuality

private const val DOWNLOAD_TASK_HISTORY_LIMIT = 120

// Both a new request and a partial update supply task metadata. A missing
// field in an update leaves the value from the saved queue intact.
private interface DownloadTaskMetadata {
    val videoId: Long?
    val playerId: Long?
    val sourceKey: String?
    val episodeKey: String?
    val voiceKey: String?
    val title: String?
    val episodeTitle: String?
    val qualityTitle: String?
    val groupKey: String?
    val preferredQualityName: String?
    val planId: String?
    val batchKey: String?
    val batchTotal: Int?
    val batchCompleted: Int?
    val isBatchSummary: Boolean?
}

data class DownloadTaskRequest(
    val animeId: Long,
    override val videoId: Long?,
    override val title: String,
    override val episodeTitle: String,
    override val qualityTitle: String = PreferredQuality.Auto.title,
    override val groupKey: String = "",
    override val preferredQualityName: String = PreferredQuality.Auto.name,
    override val planId: String = "",
    override val batchKey: String = "",
    override val batchTotal: Int = 0,
    override val batchCompleted: Int = 0,
    override val isBatchSummary: Boolean = false,
    val existingTaskId: Long? = null,
    override val episodeKey: String = "",
    override val voiceKey: String = "",
    override val playerId: Long? = null,
    override val sourceKey: String = "",
) : DownloadTaskMetadata {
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
        val task = DownloadTaskUi(id, animeId, videoId, title, episodeTitle)
        return task.withChanges(this, task.updatedAtMs)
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
    override val videoId: Long? = null,
    override val episodeKey: String? = null,
    override val title: String? = null,
    override val episodeTitle: String? = null,
    override val qualityTitle: String? = null,
    override val groupKey: String? = null,
    override val preferredQualityName: String? = null,
    override val planId: String? = null,
    override val batchKey: String? = null,
    override val batchTotal: Int? = null,
    override val batchCompleted: Int? = null,
    override val isBatchSummary: Boolean? = null,
    val progress: Float? = null,
    val downloadedBytes: Long? = null,
    val totalBytes: Long? = null,
    val bytesPerSecond: Long? = null,
    val state: DownloadTaskState? = null,
    val message: String? = null,
    val waitingForUnmetered: Boolean? = null,
    val attemptCount: Int? = null,
    override val voiceKey: String? = null,
    override val playerId: Long? = null,
    override val sourceKey: String? = null,
) : DownloadTaskMetadata

fun DownloadTaskUi.applyUpdate(
    update: DownloadTaskUpdate,
    updatedAtMs: Long = System.currentTimeMillis(),
): DownloadTaskUi = withChanges(update, updatedAtMs)

private fun DownloadTaskUi.withChanges(
    metadata: DownloadTaskMetadata,
    updatedAtMs: Long,
): DownloadTaskUi {
    val transfer = metadata as? DownloadTaskUpdate
    return copy(
        videoId = metadata.videoId ?: videoId,
        playerId = metadata.playerId ?: playerId,
        sourceKey = metadata.sourceKey ?: sourceKey,
        episodeKey = metadata.episodeKey ?: episodeKey,
        voiceKey = metadata.voiceKey ?: voiceKey,
        title = metadata.title ?: title,
        episodeTitle = metadata.episodeTitle ?: episodeTitle,
        qualityTitle = metadata.qualityTitle ?: qualityTitle,
        groupKey = metadata.groupKey ?: groupKey,
        preferredQualityName = metadata.preferredQualityName ?: preferredQualityName,
        planId = metadata.planId ?: planId,
        batchKey = metadata.batchKey ?: batchKey,
        batchTotal = metadata.batchTotal ?: batchTotal,
        batchCompleted = metadata.batchCompleted ?: batchCompleted,
        isBatchSummary = metadata.isBatchSummary ?: isBatchSummary,
        progress = transfer?.progress?.coerceIn(0f, 1f) ?: progress,
        downloadedBytes = transfer?.downloadedBytes ?: downloadedBytes,
        totalBytes = transfer?.totalBytes ?: totalBytes,
        bytesPerSecond = transfer?.bytesPerSecond ?: bytesPerSecond,
        state = transfer?.state ?: state,
        message = transfer?.message ?: message,
        waitingForUnmetered = transfer?.waitingForUnmetered ?: waitingForUnmetered,
        attemptCount = transfer?.attemptCount ?: attemptCount,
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
