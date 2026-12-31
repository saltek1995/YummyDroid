package me.yummydroid.app.data

import kotlinx.serialization.Serializable

// Kept separately from the replaceable site snapshot. A null progress denotes an anime reset.
@Serializable
data class PendingPlaybackChange(
    val profileId: Long,
    val animeId: Long,
    val progress: PlaybackProgress?,
    val videoIds: List<Long>,
    val changedAtMs: Long,
    val sent: Boolean = false,
    // Explicit episode edits must not match another voice just because its episode number is equal.
    val targetedVideoIds: List<Long> = emptyList(),
    // A later snapshot may reveal more videos covered by the same reset.
    val acknowledgedVideoIds: List<Long> = emptyList(),
    // A newer site watch supersedes this reset for that video, even on a later stale page.
    val supersededVideoIds: List<Long> = emptyList(),
)

// Older journals recorded only the fact that their then-known targets were sent.
val PendingPlaybackChange.acknowledgedResetIds: Set<Long>
    get() = if (sent && acknowledgedVideoIds.isEmpty()) videoIds.toSet() else acknowledgedVideoIds.toSet()

fun PendingPlaybackChange.markHistorySent(): PendingPlaybackChange =
    if (progress == null) copy(sent = true, acknowledgedVideoIds = videoIds)
    else copy(sent = true)

const val HISTORY_RESET_SLOT = "reset"
const val HISTORY_EPISODES_SLOT = "episodes"

val PendingPlaybackChange.slotKey: String
    get() = progress?.progressSyncKey() ?: if (targetedVideoIds.isEmpty()) HISTORY_RESET_SLOT else HISTORY_EPISODES_SLOT

fun PendingPlaybackChange.sameSlot(other: PendingPlaybackChange): Boolean =
    profileId == other.profileId && animeId == other.animeId && slotKey == other.slotKey

fun historyWrite(
    profileId: Long,
    progress: PlaybackProgress,
    videoIds: List<Long>,
): PendingPlaybackChange = PendingPlaybackChange(
    profileId = profileId,
    animeId = progress.animeId,
    progress = progress,
    videoIds = (videoIds + progress.videoId).filter { it > 0L }.distinct(),
    changedAtMs = progress.updatedAtMs,
)

fun historyReset(
    profileId: Long,
    animeId: Long,
    videoIds: List<Long>,
    pending: List<PendingPlaybackChange>,
    nowMs: Long = System.currentTimeMillis(),
): PendingPlaybackChange {
    // A replacement reset must also reach mirrors that are only in the outgoing journal.
    val targets = buildSet {
        addAll(videoIds)
        for (change in pending) {
            if (change.profileId != profileId || change.animeId != animeId) continue
            if (change.progress != null && change.progress.animeId != animeId) continue
            addAll(change.videoIds)
            addAll(change.targetedVideoIds)
            addAll(change.supersededVideoIds)
            // Read-only watches have no upload targets, but a confirmed reset still covers their video.
            change.progress?.let { add(it.videoId) }
        }
    }.filter { it > 0L }
    return PendingPlaybackChange(profileId, animeId, null, targets, nowMs)
}
