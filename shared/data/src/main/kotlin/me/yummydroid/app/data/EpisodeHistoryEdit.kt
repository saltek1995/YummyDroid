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
    val animeId = selected.singleTitleId() ?: return null
    if (profileId <= 0L) return null
    if (history.any { it.animeId != animeId }) return null
    if (pending.any { it.profileId != profileId || it.animeId != animeId }) return null

    val targets = episodes.flatMapTo(mutableSetOf()) { (entry, mirrors) -> mirrors + entry.videoId }
        .filterTo(mutableSetOf()) { it > 0L }
    if (targets.isEmpty()) return null
    val selectedKeys = selected.mapTo(mutableSetOf()) { it.progressSyncKey() }
    fun matches(entry: PlaybackProgress) = entry.videoId in targets || entry.progressSyncKey() in selectedKeys

    // Episode edits have their own journal slot. Narrowing a title reset to
    // these IDs would let older, as yet undiscovered videos reappear.
    val (titleResets, resets) = pending.filter { it.progress == null }.partition { it.targetedVideoIds.isEmpty() }
    val current = pending.filter { it.progress != null }.distinctByLatestSlot()
    val (replaced, remaining) = current.partition { it.progress?.let(::matches) == true }
    val (removed, retained) = history.partition(::matches)
    val deleted = resets.flatMapTo(mutableSetOf()) { it.targetedVideoIds }.apply { removeAll { it <= 0L } }
    if (watched) {
        deleted.removeAll(targets)
        val writes = episodes.map { (entry, mirrors) ->
            historyWrite(profileId, entry, mirrors).let { it.copy(targetedVideoIds = it.videoIds) }
        }
        val reset = resets.retainResetTargets(deleted)
        return EpisodeHistoryEdit(
            (retained + selected).distinctLatestByEpisode(),
            (remaining + writes + titleResets + listOfNotNull(reset)).distinctByLatestSlot(),
        )
    }

    deleted += targets
    removed.mapTo(deleted) { it.videoId }
    replaced.flatMapTo(deleted) { it.videoIds + it.targetedVideoIds }
    deleted.removeAll { it <= 0L }
    val reset = PendingPlaybackChange(
        profileId, animeId, null, deleted.toList(), nowMs, targetedVideoIds = deleted.toList(),
    )
    return EpisodeHistoryEdit(retained, (remaining + titleResets + reset).distinctByLatestSlot())
}

private fun List<PlaybackProgress>.singleTitleId(): Long? {
    val id = firstOrNull()?.animeId ?: return null
    if (id <= 0L || any { it.animeId != id || it.videoId <= 0L }) return null
    return id
}

private fun List<PendingPlaybackChange>.retainResetTargets(deleted: Set<Long>): PendingPlaybackChange? {
    if (deleted.isEmpty()) return null
    val delivery = mutableMapOf<Long, Boolean>()
    for (previous in sortedBy { it.changedAtMs }) {
        val acknowledged = previous.acknowledgedResetIds
        for (id in previous.videoIds) if (id in deleted) delivery[id] = id in acknowledged
    }
    return maxBy { it.changedAtMs }.copy(
        videoIds = delivery.keys.toList(), targetedVideoIds = deleted.toList(),
        acknowledgedVideoIds = delivery.filterValues { it }.keys.toList(), sent = delivery.values.all { it },
        supersededVideoIds = flatMapTo(mutableSetOf()) { it.supersededVideoIds }.filter { it in deleted },
    )
}

private fun List<PendingPlaybackChange>.distinctByLatestSlot(): List<PendingPlaybackChange> =
    groupingBy { it.slotKey }.reduce { _, latest, entry ->
        if (entry.changedAtMs > latest.changedAtMs) entry else latest
    }.values.toList()
