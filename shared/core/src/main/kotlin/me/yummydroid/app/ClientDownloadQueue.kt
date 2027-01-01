package me.yummydroid.app

import kotlinx.serialization.Serializable
import me.yummydroid.app.data.PreferredQuality
import me.yummydroid.app.data.VideoVariant
import me.yummydroid.app.data.downloadEpisodeKey
import me.yummydroid.app.data.downloadPlanVoiceKey
import me.yummydroid.app.ui.DownloadQueueState

// A resumed transfer must still refer to the same file, even inside a saved plan.
data class DownloadTaskIdentity(
    val animeId: Long,
    val videoId: Long?,
    val groupKey: String = "",
    val planId: String = "",
    val preferredQualityName: String = PreferredQuality.Auto.name,
    val episodeKey: String = "",
    val voiceKey: String = "",
    val playerId: Long? = null,
    val sourceKey: String = "",
) {
    fun matches(existing: DownloadTaskIdentity): Boolean =
        animeId == existing.animeId && planId == existing.planId && videoId == existing.videoId &&
            groupKey == existing.groupKey && preferredQualityName == existing.preferredQualityName &&
            matchesSource(existing) && matchesEpisode(existing)

    // Older entries may have only part of the source and episode identity.
    private fun matchesSource(existing: DownloadTaskIdentity) =
        (sourceKey.isBlank() || existing.sourceKey.isBlank() || sourceKey == existing.sourceKey) &&
            (playerId == null || existing.playerId == null || playerId == existing.playerId)

    private fun matchesEpisode(existing: DownloadTaskIdentity) =
        (episodeKey.isBlank() || existing.episodeKey.isBlank() ||
            episodeKey.removePrefix("index:") == existing.episodeKey.removePrefix("index:")) &&
            (voiceKey.isBlank() || existing.voiceKey.isBlank() || voiceKey == existing.voiceKey)
}

interface DownloadQueueEntry {
    val identity: DownloadTaskIdentity
    val queueState: DownloadQueueState
}

fun Iterable<DownloadQueueEntry>.queuedVideoIds(animeId: Long, resumingPlanId: String? = null): Set<Long> =
    mapNotNullTo(mutableSetOf()) { entry ->
        val task = entry.unfinishedTask(animeId) ?: return@mapNotNullTo null
        if (resumingPlanId.isNullOrBlank() || task.planId != resumingPlanId) task.videoId else null
    }

private fun DownloadQueueEntry.unfinishedTask(animeId: Long): DownloadTaskIdentity? =
    identity.takeIf { queueState.isUnfinished && it.animeId == animeId }

private fun DownloadQueueEntry.reservedSlot(animeId: Long, resumingPlanId: String?): DownloadPlanSlot? {
    val task = unfinishedTask(animeId) ?: return null
    if (!resumingPlanId.isNullOrBlank() && task.planId == resumingPlanId) return null
    if (task.episodeKey.isBlank() || task.voiceKey.isBlank()) return null
    return DownloadPlanSlot(task.episodeKey.removePrefix("index:"), task.voiceKey)
}

// A refreshed catalogue may no longer contain the reserved provider ID.
fun Iterable<DownloadQueueEntry>.reservedDownloadIds(
    animeId: Long,
    videos: List<VideoVariant>,
    resumingPlanId: String? = null,
): Set<Long> {
    val ids = queuedVideoIds(animeId, resumingPlanId).toMutableSet()
    val positions = mapNotNullTo(mutableSetOf()) { it.reservedSlot(animeId, resumingPlanId) }
    if (positions.isNotEmpty()) videos.forEach { video ->
        if (video.animeId == animeId && DownloadPlanSlot(video.downloadEpisodeKey, video.downloadPlanVoiceKey) in positions) {
            ids += video.id
        }
    }
    return ids
}

sealed interface DownloadAdmission<out T> {
    data object New : DownloadAdmission<Nothing>
    data class Keep<T>(val existing: T) : DownloadAdmission<T>
    data class Resume<T>(val existing: T, val redundant: List<T>) : DownloadAdmission<T>
}

// Inspect one viewer's queue while the host holds its admission lock.
// An active writer always wins, even if an older paused duplicate appears first.
fun <T : DownloadQueueEntry> Iterable<T>.admitDownload(
    requested: DownloadTaskIdentity,
    resumeStopped: Boolean,
): DownloadAdmission<T> {
    var stopped: T? = null
    val redundant = mutableListOf<T>()
    for (entry in this) {
        val state = entry.queueState
        if (!state.isUnfinished || !requested.matches(entry.identity)) continue
        if (state.isActive || !resumeStopped) return DownloadAdmission.Keep(entry)
        if (stopped == null) stopped = entry else redundant += entry
    }
    return if (stopped == null) DownloadAdmission.New else DownloadAdmission.Resume(stopped, redundant)
}

// Enum names and constructor defaults are part of the persisted queue format.
enum class DownloadTaskState(val queueState: DownloadQueueState) {
    Queued(DownloadQueueState.Queued),
    Running(DownloadQueueState.Running),
    Paused(DownloadQueueState.Paused),
    Interrupted(DownloadQueueState.Paused),
    Added(DownloadQueueState.Closed),
    Completed(DownloadQueueState.Completed),
    Failed(DownloadQueueState.Failed),
    Cancelled(DownloadQueueState.Closed),
}

@Serializable
data class DownloadTaskUi(
    val id: Long,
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
    val progress: Float = 0f,
    val downloadedBytes: Long = 0L,
    val totalBytes: Long = -1L,
    val bytesPerSecond: Long = 0L,
    val state: DownloadTaskState = DownloadTaskState.Queued,
    val message: String = "",
    val waitingForUnmetered: Boolean = false,
    val attemptCount: Int = 0,
    val createdAtMs: Long = System.currentTimeMillis(),
    val updatedAtMs: Long = System.currentTimeMillis(),
    val episodeKey: String = "",
    val voiceKey: String = "",
    val playerId: Long? = null,
    val sourceKey: String = "",
) : DownloadQueueEntry {
    override val identity: DownloadTaskIdentity
        get() = DownloadTaskIdentity(
            animeId, videoId, groupKey, planId, preferredQualityName, episodeKey, voiceKey, playerId, sourceKey,
        )

    override val queueState: DownloadQueueState
        get() = state.queueState

    val isActive: Boolean
        get() = queueState.isActive

    val canResume: Boolean
        get() = queueState.canResume

    val isWaiting: Boolean
        get() = queueState == DownloadQueueState.Paused

    val isUnfinished: Boolean
        get() = queueState.isUnfinished
}

data class DownloadQueueSnapshot(
    val tasks: List<DownloadTaskUi> = emptyList(),
    val profileId: Long? = null,
) {
    val activeTasks: List<DownloadTaskUi>
        get() = tasks.filter { it.isActive }

    fun queuedVideoIds(animeId: Long, viewerId: Long?, videos: List<VideoVariant> = emptyList()): Set<Long> =
        if (profileId == viewerId) tasks.reservedDownloadIds(animeId, videos) else emptySet()
}
