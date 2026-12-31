package me.yummydroid.app

import me.yummydroid.app.data.PlaybackHistoryIndex
import me.yummydroid.app.data.PlaybackProgress

private const val WATCH_HISTORY_PAGE_SIZE = 100
private const val WATCH_HISTORY_MAX_OFFSET = 100_000
private const val MAX_HISTORY_PAGES_WITHOUT_NEW_ENTRIES = 2

class IncompleteWatchHistoryException : IllegalStateException("Incomplete watch history")

// The site may identify a watch by title and episode only. A playback source ID
// is optional, including on pages consisting entirely of older episodes.
public suspend fun collectWatchHistoryPages(
    pageSize: Int = WATCH_HISTORY_PAGE_SIZE,
    maxOffset: Int = WATCH_HISTORY_MAX_OFFSET,
    preserveVideoIds: Boolean = false,
    fetchPage: suspend (limit: Int, offset: Int) -> List<PlaybackProgress>,
): List<PlaybackProgress> {
    // Measure progress before folding mirrors into episodes. A whole page of
    // alternate videos can still contain previously unseen deletion targets.
    val rows = linkedSetOf<PlaybackProgress>()
    var pagesWithoutNewEntries = 0
    for (offset in 0..maxOffset step pageSize) {
        val page = fetchPage(pageSize, offset)
        // Even a short page can have a successor. Only an empty page proves completion.
        if (page.isEmpty()) {
            if (preserveVideoIds) return rows.filter { it.animeId > 0L }
            return rows.historyByEpisode()
        }
        pagesWithoutNewEntries = if (rows.addAll(page)) 0 else pagesWithoutNewEntries + 1
        if (pagesWithoutNewEntries >= MAX_HISTORY_PAGES_WITHOUT_NEW_ENTRIES) break
    }
    // A looping mirror or the offset ceiling cannot authorize replacing the cache.
    throw IncompleteWatchHistoryException()
}

internal fun Iterable<PlaybackProgress>.historyByEpisode(): List<PlaybackProgress> =
    PlaybackHistoryIndex().also { it.addAll(this) }.entries.toList()
