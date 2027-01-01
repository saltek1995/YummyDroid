package me.yummydroid.app

import me.yummydroid.app.data.hasSameVoiceAs
import me.yummydroid.app.data.isSameEpisodeAs
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import me.yummydroid.app.data.PendingPlaybackChange
import me.yummydroid.app.data.PlaybackProgress
import me.yummydroid.app.data.VideoVariant
import me.yummydroid.app.data.acknowledgedResetIds

fun resetVideoIds(
    animeId: Long,
    videos: List<VideoVariant>,
    history: List<PlaybackProgress>,
    stored: List<Long>,
): List<Long> = buildSet {
    for (video in videos) if (video.animeId == animeId) add(video.id)
    for (entry in history) if (entry.animeId == animeId) add(entry.videoId)
    addAll(stored)
}.filter { it > 0L }

private fun PendingPlaybackChange.unsentResetIds(): List<Long> {
    if (sent || progress != null || targetedVideoIds.isNotEmpty()) return emptyList()
    if (profileId <= 0L || animeId <= 0L) return emptyList()
    val acknowledged = acknowledgedResetIds
    return videoIds.filter { it > 0L && it !in acknowledged }.distinct()
}

/** Send the journal's complete title reset. The store marks only that exact record as sent. */
suspend fun sendHistoryReset(
    reset: PendingPlaybackChange,
    current: () -> Boolean,
    delete: suspend (Long, List<Long>) -> Boolean,
    markSent: suspend (PendingPlaybackChange) -> Unit,
): Boolean {
    val ids = reset.unsentResetIds()
    // A later refresh can discover targets missing from local history.
    if (ids.isEmpty() || !current()) return false
    currentCoroutineContext().ensureActive()
    if (!delete(reset.profileId, ids)) return false
    currentCoroutineContext().ensureActive()
    if (!current()) return false
    markSent(reset)
    return true
}

/** A positive site id identifies a playable mirror. Never cross an episode,
 * translation or title boundary, even if a provider reuses a group name. */
fun PlaybackProgress.sitePositions(video: VideoVariant, available: List<VideoVariant>): List<PlaybackProgress> {
    if (animeId != video.animeId || videoId != video.id) return emptyList()
    return (available.asSequence() + video)
        .filter { it.animeId == animeId && it.id > 0L && it.isSameEpisodeAs(video) && it.hasSameVoiceAs(video) }
        .distinctBy { it.id }
        .map { copy(videoId = it.id, groupKey = it.groupKey, episode = it.episode.ifBlank { episode }) }
        .toList()
}

enum class PositionDelivery { Skipped, Failed, Sent }

private fun PendingPlaybackChange.validPosition(): PlaybackProgress? {
    val sample = progress ?: return null
    if (profileId <= 0L || animeId <= 0L || animeId != sample.animeId) return null
    if (sample.videoId <= 0L || sample.durationMs <= 0L) return null
    return sample
}

private fun PendingPlaybackChange.hasAutomaticTargets(): Boolean =
    !sent && targetedVideoIds.isEmpty() && videoIds.isNotEmpty() && videoIds.all { it > 0L }

private fun PendingPlaybackChange.blocksPosition(change: PendingPlaybackChange): Boolean =
    profileId == change.profileId && animeId == change.animeId && progress == null && !sent &&
        (targetedVideoIds.isEmpty() || targetedVideoIds.any { it in change.videoIds })

/**
 * Use only mirrors authorized when this position was saved. Look up the exact
 * record and any conflicting reset again after each network call. The store
 * must compare the original record once more when it marks it sent.
 */
suspend fun sendPendingPosition(
    change: PendingPlaybackChange,
    current: (Long) -> Boolean,
    pending: suspend () -> List<PendingPlaybackChange>,
    send: suspend (PlaybackProgress) -> Boolean,
    markSent: suspend (PendingPlaybackChange) -> Boolean,
): PositionDelivery {
    val sample = change.validPosition() ?: return PositionDelivery.Skipped
    val owner = change.profileId
    if (!change.hasAutomaticTargets()) return PositionDelivery.Skipped

    suspend fun stillPending(): Boolean {
        currentCoroutineContext().ensureActive()
        if (!current(owner)) return false
        val journal = pending()
        currentCoroutineContext().ensureActive()
        return current(owner) && change in journal && journal.none { it.blocksPosition(change) }
    }

    for (id in change.videoIds.distinct()) {
        if (!stillPending()) return PositionDelivery.Skipped
        val saved = send(sample.copy(videoId = id))
        currentCoroutineContext().ensureActive()
        if (!saved) return PositionDelivery.Failed
    }
    if (!stillPending()) return PositionDelivery.Skipped
    return if (markSent(change)) PositionDelivery.Sent else PositionDelivery.Skipped
}
