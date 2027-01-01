package me.yummydroid.app

import android.content.Context
import java.io.File
import me.yummydroid.app.data.Anime
import me.yummydroid.app.data.AnimeContentCacheStorage
import me.yummydroid.app.data.BrowseFilters
import me.yummydroid.app.data.HistoryAnimeCacheStorage
import me.yummydroid.app.data.PlaybackProgress
import me.yummydroid.app.data.PlaybackProgressStorage
import me.yummydroid.app.data.toAnimeSummary

internal fun Context.librarySectionCache() = LibrarySectionCache(File(cacheDir, "library_sections"))

internal fun YummyDroidUiState.readOfflineLibrary(
    app: Context,
    section: LibrarySection,
    filters: BrowseFilters?,
): OfflineLibraryPage {
    val context = contentContext()
    val cache = app.librarySectionCache()
    val snapshot = if (filters != null) cache.read(context, section) else null
    val playback = PlaybackProgressStorage(app)
    val progress = playback.readForProfile(context.profileId)
    // readForProfile already applies queued resets to the stored episodes. Do not revive
    // their older UI copies when opening the dialog while history is still refreshing.
    val resets = if (filters == null && context.profileId != null && historyAnime.readyListOrEmpty().isNotEmpty()) {
        playback.pendingChanges(context.profileId).filter { it.progress == null }.mapTo(hashSetOf()) { it.animeId }
    } else emptySet()
    val summaries = HistoryAnimeCacheStorage(app)
    return offlineLibrary(section, filters, snapshot, progress, resets) { missing ->
        val found = summaries.readMany(missing).toMutableMap()
        found.putAll(cache.readOtherSections(context, section, missing - found.keys))
        recoverPendingSummaries(app, context, missing, found)
        found
    }
}

// An offline change can refer to a recently opened title absent from every list.
// Limit detail-cache probes to pending changes, never the entire membership set.
private fun YummyDroidUiState.recoverPendingSummaries(
    app: Context,
    context: ContentContext,
    missing: Set<Long>,
    found: MutableMap<Long, Anime>,
) {
    val pending = accountEdits.pending.map { it.animeId }.distinct().filter { it in missing && it !in found }
    if (pending.isEmpty()) return
    val detailsCache = AnimeContentCacheStorage(app)
    for (id in pending) {
        val details = detailsCache.readAnimeWithVideos(context.language, context.profileId, id)?.details
        if (details?.id == id) found[id] = details.toAnimeSummary()
    }
}

internal fun YummyDroidUiState.offlineLibrary(
    section: LibrarySection,
    filters: BrowseFilters?,
    snapshot: LibrarySnapshot?,
    storedProgress: List<PlaybackProgress>,
    resetIds: Set<Long> = emptySet(),
    readSummaries: (Set<Long>) -> Map<Long, Anime> = { emptyMap() },
): OfflineLibraryPage {
    val history = historyAnime.readyListOrEmpty().filterNot { it.id in resetIds }
    val historyIds = history.mapTo(hashSetOf(), Anime::id)
    return recoverOfflineLibrary(
        context = contentContext(),
        section = section,
        filters = filters,
        snapshot = snapshot,
        viewerMarks = CardMarksSnapshot(cardAnimeMarks, complete = cardAnimeMarksComplete),
        pending = accountEdits.pending,
        history = history,
        progress = storedProgress + historyProgress.values.filter { it.animeId in historyIds },
        metadata = sequence {
            details.readyDataOrNull()?.toAnimeSummary()?.let { yield(it) }
            offlineEntries.readyListOrEmpty().forEach { yield(it.anime) }
            yieldAll(featured.readyListOrEmpty())
            yieldAll(searchResults.readyListOrEmpty())
        },
        readSummaries = readSummaries,
    )
}
