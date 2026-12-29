package me.yummydroid.app

import me.yummydroid.app.data.PlaybackProgress
import me.yummydroid.app.ui.matchesProgressEpisode

public data class WatchHistorySnapshot(
    val latest: List<PlaybackProgress>,
    val startedThrough: Map<Long, Int>,
) {
    val progress: Map<Long, PlaybackProgress> get() = latest.associateBy { it.animeId }
}

// The first source wins ties. Only include independent or approved watches.
// A cached site snapshot must never revive a title the viewer has cleared.
public fun historyEntries(
    primary: Iterable<PlaybackProgress>,
    additional: Iterable<PlaybackProgress>,
): Iterable<PlaybackProgress> =
    (primary.asSequence() + additional.asSequence()).filter { it.animeId > 0L }.asIterable()

public fun mergeWatchHistory(
    local: Iterable<PlaybackProgress>,
    remote: Iterable<PlaybackProgress> = emptyList(),
): WatchHistorySnapshot {
    val entries = historyEntries(local, remote)
    // On a rewatch the most recent position can be several episodes behind the
    // highest broadcast already started. Only the latter suppresses weekly releases.
    return WatchHistorySnapshot(entries.latestHistoryByAnime(), entries.startedEpisodeNumbers())
}

// Playback events update a single title. A rewatch moves its resume position
// without forgetting later episodes already started on the weekly schedule.
fun PlaybackProgress.startedThroughAfter(previous: PlaybackProgress?, known: Int?): Int =
    maxOf(known ?: 0, previous?.episode?.startedEpisodeNumber() ?: 0, episode.startedEpisodeNumber() ?: 0)

fun <T> List<T>.withLatestWatch(entry: T, titleId: (T) -> Long): List<T> =
    (listOf(entry) + this).distinctBy(titleId)

public fun Iterable<PlaybackProgress>.latestHistoryByAnime(): List<PlaybackProgress> =
    asSequence().filter { it.animeId > 0L }.groupingBy { it.animeId }
        .reduce { _, previous, row -> if (row.updatedAtMs > previous.updatedAtMs) row else previous }
        .values.sortedByDescending { it.updatedAtMs }

// The site timestamps both writes and deletes in whole seconds. A reset covers
// that entire second, but cannot hide a later rewatch of the same video.
public fun PlaybackProgress.clearedByHistoryReset(
    resetAtSeconds: Long,
    targetedVideoIds: Set<Long> = emptySet(),
): Boolean = updatedAtMs / 1000 <= resetAtSeconds && (targetedVideoIds.isEmpty() || videoId in targetedVideoIds)

public fun PlaybackProgress.matchesHistoryEpisode(other: PlaybackProgress): Boolean =
    animeId > 0L && animeId == other.animeId &&
        (videoId > 0L && videoId == other.videoId || episode.isNotBlank() && episode.matchesProgressEpisode(other.episode))

fun selectHistoryProgress(
    localHistory: List<PlaybackProgress>,
    remoteHistory: List<PlaybackProgress>,
    remoteFailed: Boolean,
    canUseRemote: Boolean,
): List<PlaybackProgress>? {
    return when {
        canUseRemote && !remoteFailed -> remoteHistory
        localHistory.isNotEmpty() -> localHistory
        remoteHistory.isNotEmpty() -> remoteHistory
        remoteFailed && canUseRemote -> null
        else -> emptyList()
    }
}
