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

    // Episode edits have their own journal slot. Narrowing a title reset to
    // these IDs would let older, as yet undiscovered videos reappear.
    val (titleResets, resets) = pending.filter { it.progress == null }.partition { it.targetedVideoIds.isEmpty() }
    val current = pending.filter { it.progress != null }.distinctByLatestSlot()
    val replaced = current.filter { it.progress?.let(::matches) == true }
    val remaining = current.filterNot { it in replaced }
    val removed = history.filter(::matches)
    val updated = if (watched) (history.filterNot(::matches) + selected).distinctLatestByEpisode() else history.filterNot(::matches)

    val deleted = resets.flatMapTo(mutableSetOf()) { it.targetedVideoIds }.apply { removeAll { it <= 0L } }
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
        watched && deleted.isNotEmpty() -> {
            val delivery = mutableMapOf<Long, Boolean>()
            for (previous in resets.sortedBy { it.changedAtMs }) {
                val acknowledged = previous.acknowledgedResetIds
                for (id in previous.videoIds) if (id in deleted) delivery[id] = id in acknowledged
            }
            resets.maxBy { it.changedAtMs }.copy(
                videoIds = delivery.keys.toList(), targetedVideoIds = deleted.toList(),
                acknowledgedVideoIds = delivery.filterValues { it }.keys.toList(), sent = delivery.values.all { it },
                supersededVideoIds = resets.flatMapTo(mutableSetOf()) { it.supersededVideoIds }.filter { it in deleted },
            )
        }
        else -> null
    }
    return EpisodeHistoryEdit(updated, (remaining + writes + titleResets + listOfNotNull(reset)).distinctByLatestSlot())
}

private fun List<PendingPlaybackChange>.distinctByLatestSlot(): List<PendingPlaybackChange> =
    groupingBy { it.slotKey }.reduce { _, latest, entry ->
        if (entry.changedAtMs > latest.changedAtMs) entry else latest
    }.values.toList()
