package me.yummydroid.app.data

// Preserve the first row on ties, including when a mirror repeats a page.
class PlaybackHistoryIndex(private val replaceTimeTies: Boolean = false) {
    private val byEpisode = linkedMapOf<String, PlaybackProgress>()

    val size: Int get() = byEpisode.size
    val entries: Collection<PlaybackProgress> get() = byEpisode.values

    fun addAll(rows: Iterable<PlaybackProgress>) {
        for (row in rows) {
            if (row.animeId <= 0L) continue
            val key = row.progressSyncKey()
            val previous = byEpisode[key]
            val replace = when {
                previous == null -> true
                replaceTimeTies -> row.updatedAtMs >= previous.updatedAtMs
                else -> row.updatedAtMs > previous.updatedAtMs
            }
            if (replace) byEpisode[key] = row
        }
    }
}

val playbackHistoryOrder =
    compareBy<PlaybackProgress> { it.episode.toDoubleOrNull() ?: Double.MAX_VALUE }.thenBy { it.videoId }

fun Iterable<PlaybackProgress>.distinctLatestByEpisode(): List<PlaybackProgress> {
    val history = PlaybackHistoryIndex()
    history.addAll(this)
    return history.entries.sortedWith(playbackHistoryOrder)
}

fun PlaybackProgress.normalizedForHistory(): PlaybackProgress {
    val duration = durationMs.coerceAtLeast(0L)
    val position = positionMs.coerceIn(0L, duration.takeIf { it > 0L } ?: Long.MAX_VALUE)
    return if (position == positionMs && duration == durationMs) this
    else copy(positionMs = position, durationMs = duration)
}

// Apply per title so ordering of ties cannot depend on the presence of unrelated titles.
fun List<PlaybackProgress>.normalizedHistoryByTitle(): Map<Long, List<PlaybackProgress>> =
    filter { it.animeId > 0L }.groupBy { it.animeId }
        .mapValues { (_, entries) -> entries.normalizedEpisodeHistory() }

fun List<PlaybackProgress>.normalizedEpisodeHistory(): List<PlaybackProgress> {
    val normalized = map { it.normalizedForHistory() }
    val index = PlaybackHistoryIndex(replaceTimeTies = true)
    index.addAll(normalized)
    val result = index.entries.sortedWith(playbackHistoryOrder)
    // Stable ordering of equal episode/video keys can depend on intermediate winners.
    // Preserve that rare legacy case in memory, without repeated preference IO.
    if ((1 until result.size).any { playbackHistoryOrder.compare(result[it - 1], result[it]) == 0 }) {
        return normalized.fold(emptyList()) { accumulated, progress ->
            accumulated.recordingEpisode(progress)
        }
    }
    return result
}

class RecordedPlayback(val progress: PlaybackProgress, val change: PendingPlaybackChange?)

// Same-millisecond player events are ordered by arrival, unlike overlapping pages from the site.
fun List<PlaybackProgress>.recordingEpisode(sample: PlaybackProgress): List<PlaybackProgress> {
    val index = PlaybackHistoryIndex(replaceTimeTies = true)
    index.addAll(this)
    index.addAll(listOf(sample))
    return index.entries.sortedWith(playbackHistoryOrder)
}

// A delayed callback must never replace a newer watch or its original consent.
fun PlaybackProgress.recordForHistory(
    viewer: Long?,
    mode: SiteHistoryMode,
    mirrors: List<Long>,
    existing: Iterable<PlaybackProgress>,
    pending: PendingPlaybackChange?,
): RecordedPlayback? {
    if (animeId <= 0L || viewer != null && viewer < 0L) return null
    if (existing.any { it.updatedAtMs > updatedAtMs && it.sameProgressEpisodeAs(this) }) return null
    if (pending != null && pending.changedAtMs > updatedAtMs) return null
    val sample = normalizedForHistory()
    val change = viewer?.takeIf { it > 0L }?.let { mode.position(it, sample, mirrors) }
    return RecordedPlayback(sample, change)
}

/** The snapshot belongs to one viewer. Guests have no journal, even when reading an account cache in the background. */
fun Iterable<PlaybackProgress>.withPendingHistory(
    profileId: Long?,
    changes: List<PendingPlaybackChange>,
    animeId: Long? = null,
): List<PlaybackProgress> {
    if (profileId != null && profileId <= 0L) return emptyList()
    val owned = changes.filter { it.belongsToHistory(profileId, animeId) }
    val resets = owned.filter { it.progress == null }.groupBy { it.animeId }
    val visible = buildList {
        for (entry in this@withPendingHistory) {
            if (entry.isVisibleInHistory(animeId, resets)) add(entry.normalizedForHistory())
        }
        // A reset retires older writes atomically. Surviving edits can include a same-millisecond rewatch.
        for (change in owned) change.progress?.let { add(it.normalizedForHistory()) }
    }
    return visible.distinctLatestByEpisode()
}

private fun PendingPlaybackChange.belongsToHistory(viewer: Long?, title: Long?): Boolean =
    profileId == viewer && animeId > 0L && (title == null || animeId == title) &&
        (progress == null || progress.animeId == animeId)

private fun PlaybackProgress.isVisibleInHistory(
    title: Long?, resets: Map<Long, List<PendingPlaybackChange>>,
): Boolean {
    if (animeId <= 0L || title != null && animeId != title) return false
    return resets[animeId].orEmpty().none { reset ->
        updatedAtMs <= reset.changedAtMs &&
            (reset.targetedVideoIds.isEmpty() || videoId in reset.targetedVideoIds)
    }
}
