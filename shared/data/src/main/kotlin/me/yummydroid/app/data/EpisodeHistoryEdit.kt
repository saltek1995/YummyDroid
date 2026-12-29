package me.yummydroid.app.data

data class EpisodeHistoryEdit(
    val history: List<PlaybackProgress>,
    val pending: List<PendingPlaybackChange>,
)

/** Applies one explicit episode watch/undo action for a single viewer and title. */
fun editEpisodeHistory(
    profileId: Long,
    history: List<PlaybackProgress>,
    pending: List<PendingPlaybackChange>,
    episodes: Map<PlaybackProgress, List<Long>>,
    watched: Boolean,
    nowMs: Long,
): EpisodeHistoryEdit? {
    val selected = episodes.keys.toList()
    val animeId = selected.firstOrNull()?.animeId ?: return null
    if (profileId <= 0L || animeId <= 0L || selected.any { it.animeId != animeId || it.videoId <= 0L } ||
        history.any { it.animeId != animeId } || pending.any { it.profileId != profileId || it.animeId != animeId }) {
        return null
    }

    val targets = episodes.flatMapTo(mutableSetOf()) { (entry, mirrors) -> mirrors + entry.videoId }
        .filterTo(mutableSetOf()) { it > 0L }
    if (targets.isEmpty()) return null
    val selectedKeys = selected.mapTo(mutableSetOf()) { it.progressSyncKey() }
    fun matches(entry: PlaybackProgress) = entry.videoId in targets || entry.progressSyncKey() in selectedKeys

    val resets = pending.filter { it.progress == null }
    val previousReset = resets.maxByOrNull { it.changedAtMs }?.let { latest ->
        latest.copy(
            videoIds = resets.flatMapTo(mutableSetOf()) { it.videoIds }.filter { it > 0L },
            targetedVideoIds = resets.flatMapTo(mutableSetOf()) { it.targetedVideoIds }.filter { it > 0L },
        )
    }
    val current = pending.filter { it.progress != null }.distinctByLatestSlot()
    val replaced = current.filter { it.progress?.let(::matches) == true }
    val remaining = current.filterNot { it in replaced }
    val removed = history.filter(::matches)
    val updated = if (watched) (history.filterNot(::matches) + selected).distinctLatestByEpisode() else history.filterNot(::matches)

    val deleted = previousReset?.targetedVideoIds.orEmpty().toMutableSet()
    val writes = if (watched) {
        deleted.removeAll(targets)
        episodes.map { (entry, mirrors) ->
            historyWrite(profileId, entry, mirrors).let { it.copy(targetedVideoIds = it.videoIds) }
        }.distinctByLatestSlot()
    } else {
        deleted += targets
        removed.mapTo(deleted) { it.videoId }
        replaced.flatMapTo(deleted) { it.videoIds + it.targetedVideoIds }
        deleted.removeAll { it <= 0L }
        emptyList()
    }
    val reset = when {
        !watched && deleted.isNotEmpty() -> PendingPlaybackChange(
            profileId, animeId, null, deleted.toList(), nowMs, targetedVideoIds = deleted.toList(),
        )
        watched && previousReset?.targetedVideoIds?.isEmpty() == true -> previousReset
        watched && previousReset != null && deleted.isNotEmpty() ->
            previousReset.copy(videoIds = deleted.toList(), targetedVideoIds = deleted.toList())
        else -> null
    }
    return EpisodeHistoryEdit(updated, (remaining + writes + listOfNotNull(reset)).distinctByLatestSlot())
}

private fun List<PendingPlaybackChange>.distinctByLatestSlot(): List<PendingPlaybackChange> =
    groupingBy { it.slotKey }.reduce { _, latest, entry ->
        if (entry.changedAtMs > latest.changedAtMs) entry else latest
    }.values.toList()
