package me.yummydroid.app

import me.yummydroid.app.data.PlaybackHistoryIndex
import me.yummydroid.app.data.PlaybackProgress

private const val WATCH_HISTORY_PAGE_SIZE = 100
private const val WATCH_HISTORY_MAX_OFFSET = 100_000
private const val MAX_HISTORY_PAGES_WITHOUT_NEW_ENTRIES = 2

// The site may identify a watch by title and episode only. A playback source ID
// is optional, including on pages consisting entirely of older episodes.
public suspend fun collectWatchHistoryPages(
    pageSize: Int = WATCH_HISTORY_PAGE_SIZE,
    maxOffset: Int = WATCH_HISTORY_MAX_OFFSET,
    fetchPage: suspend (limit: Int, offset: Int) -> List<PlaybackProgress>,
): List<PlaybackProgress> {
    val history = PlaybackHistoryIndex()
    var pagesWithoutNewEntries = 0
    for (offset in 0..maxOffset step pageSize) {
        val page = fetchPage(pageSize, offset)
        if (page.isEmpty()) break
        val before = history.size
        history.addAll(page)
        // Some mirrors repeat the last page instead of returning an empty list.
        pagesWithoutNewEntries = if (history.size == before) pagesWithoutNewEntries + 1 else 0
        if (pagesWithoutNewEntries >= MAX_HISTORY_PAGES_WITHOUT_NEW_ENTRIES) break
    }
    return history.entries.toList()
}
