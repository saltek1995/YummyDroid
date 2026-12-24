package me.yummydroid.app

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import me.yummydroid.app.data.Anime
import me.yummydroid.app.data.HistoryAnimeCacheStorage
import me.yummydroid.app.data.OfflineAnimeEntry
import me.yummydroid.app.data.PlaybackProgress
import me.yummydroid.app.data.PlaybackProgressStorage
import me.yummydroid.app.data.UserAnimeListMark
import me.yummydroid.app.data.UserAnimeMark
import me.yummydroid.app.data.VideoVariant
import me.yummydroid.app.data.offlineStatusKey
import me.yummydroid.app.data.toAnimeSummary
import me.yummydroid.app.ui.matchesProgressEpisode
import me.yummydroid.app.ui.resolveLatestResumeTarget

internal suspend fun resumeShelfEpisode(
    state: StateFlow<YummyDroidUiState>,
    animeId: Long,
    open: (Long) -> Unit,
    play: (VideoVariant, Long) -> Unit,
    unavailable: () -> Unit,
    readProgress: suspend () -> PlaybackProgress?,
) {
    val home = state.value
    if (home.route != AppRoute.Home || home.homeSection != BrowseSection.Catalog) return
    val requested = home.shelfResume?.takeIf { it.animeId == animeId && it.hasResumePosition() } ?: return
    if (home.cardAnimeMarks[animeId]?.list == UserAnimeListMark.Watched) return
    open(animeId)
    // Opening details pushes Home synchronously. Wait for this opening only,
    // so Back or a manual player launch cannot trigger another playback.
    val expectedRoute = AppRoute.Details(animeId)
    // The loader may recreate Details, but keeps this opening's back stack.
    val openingStack = state.value.navigationBackStack
    fun YummyDroidUiState.isCurrent() = route == expectedRoute && navigationBackStack === openingStack &&
        contentContext() == home.contentContext()
    val loaded = state.first {
        !it.isCurrent() || it.details is LoadState.Error || it.videos is LoadState.Error ||
            (it.details is LoadState.Ready && it.videos is LoadState.Ready)
    }
    if (!loaded.isCurrent() || loaded.details.readyDataOrNull()?.id != animeId) return
    // A cached details route is displayed before its asynchronous history refresh.
    // Check the same profile's persisted record rather than autoplaying the cached episode.
    val saved = readProgress()
    val details = state.value
    if (!details.isCurrent()) return
    val title = details.details.readyDataOrNull()?.takeIf { it.id == animeId } ?: return
    if (details.cardAnimeMarks[animeId]?.list == UserAnimeListMark.Watched ||
        details.animeMark.readyDataOrNull()?.list == UserAnimeListMark.Watched
    ) return unavailable()
    val progress = saved?.takeIf {
        it.animeId == animeId && it.matchesShelfEpisode(requested) && it.canResume { title.toAnimeSummary() }
    } ?: return unavailable()
    val playable = details.videos.readyListOrEmpty().filter {
        it.animeId == animeId && (!details.forcedOfflineMode || it.isOfflineAvailable)
    }
    val target = listOf(progress).resolveLatestResumeTarget(playable, details.selectedVideoGroup)
    if (target == null) unavailable() else play(target.video, target.positionMs)
}

private fun PlaybackProgress.matchesShelfEpisode(requested: PlaybackProgress): Boolean =
    if (requested.episode.isBlank()) requested.videoId > 0 && requested.videoId == videoId
    else episode.matchesProgressEpisode(requested.episode)

private fun PlaybackProgress.hasResumePosition(): Boolean =
    positionMs > 0L && (durationMs <= 0L || positionMs < durationMs)

private inline fun PlaybackProgress.canResume(summary: () -> Anime?): Boolean {
    if (!hasResumePosition()) return false
    if (durationMs <= 0L || finaleThresholdDeltaMs <= 0) return true
    // The last available dub or download is not necessarily the series finale.
    val anime = summary() ?: return true
    if (anime.id != animeId || anime.status.offlineStatusKey() != "released") return true
    if (anime.episodeCount > 0 && anime.episodeAired > 0 && anime.episodeCount != anime.episodeAired) return true
    val finale = maxOf(anime.episodeCount, anime.episodeAired)
    return finale <= 0 || !episode.matchesProgressEpisode(finale.toString())
}

private data class ShelfRequest(
    val context: ContentContext,
    val revision: Long,
    val marks: Map<Long, UserAnimeMark>,
    val history: List<Anime>,
    val downloads: List<OfflineAnimeEntry>?,
)

// The pager keeps Catalog alive during a tab change. Removing its header mid-scroll
// also moves every visible poster and forces a history read on the return trip.
private fun YummyDroidUiState.canShowShelf() =
    route == AppRoute.Home && (!forcedOfflineMode || homeSection == BrowseSection.Catalog) &&
        (auth.profile == null || cardAnimeMarksReady)

private fun YummyDroidUiState.shelfRequest(revision: Long): ShelfRequest? {
    if (!canShowShelf()) return null
    return ShelfRequest(
        contentContext(), revision, cardAnimeMarks, historyAnime.readyListOrEmpty(),
        if (forcedOfflineMode) offlineEntries.readyListOrEmpty() else null,
    )
}

internal fun List<PlaybackProgress>.latestUnfinishedAnime(
    marks: Map<Long, UserAnimeMark>,
    downloads: List<OfflineAnimeEntry>? = null,
    readSummary: (Long) -> Anime? = { null },
): PlaybackProgress? {
    val offline = downloads?.associateBy { it.anime.id }
    // Reduce first: an incomplete early episode must not win after the finale was watched.
    return latestHistoryByAnime().firstOrNull { progress ->
        val id = progress.animeId
        if (marks[id]?.list == UserAnimeListMark.Watched) return@firstOrNull false
        val download = offline?.get(id)
        if (offline != null && download == null) return@firstOrNull false
        if (!progress.canResume { download?.details?.toAnimeSummary() ?: readSummary(id) }) return@firstOrNull false
        download == null || listOf(progress).resolveLatestResumeTarget(download.videos.filter { it.isOfflineAvailable }) != null
    }
}

// Details history contains one title only. Rebuild the shelf from the same
// persisted records used for playback and avoid scanning them during playback.
internal suspend fun observeShelfResume(
    state: MutableStateFlow<YummyDroidUiState>,
    storage: PlaybackProgressStorage,
    summaries: HistoryAnimeCacheStorage,
) {
    val requests = combine(state, storage.historyRevisions) { current, revision -> current.shelfRequest(revision) }
    requests.distinctUntilChanged().collectLatest { request ->
        if (request == null) {
            state.update { if (it.shelfResume != null && !it.canShowShelf()) it.copy(shelfResume = null) else it }
            return@collectLatest
        }
        val progress = withContext(Dispatchers.IO) {
            // Remote history can arrive before its summaries. Re-evaluate when they are published.
            fun summary(id: Long) = summaries.read(id) ?: request.history.firstOrNull { it.id == id }
            val latest = storage.readForProfile(request.context.profileId)
                .latestUnfinishedAnime(request.marks, request.downloads, ::summary) ?: return@withContext null
            if (latest.animeTitle.isNotBlank() && latest.posterUrl.isNotBlank()) return@withContext latest
            val summary = summary(latest.animeId) ?: return@withContext latest
            latest.copy(
                animeTitle = latest.animeTitle.ifBlank { summary.title },
                posterUrl = latest.posterUrl.ifBlank { summary.posterUrl },
            )
        }
        storage.withHistoryRevision(request.revision) {
            state.update { current ->
                if (current.shelfRequest(request.revision) == request && current.shelfResume != progress
                ) current.copy(shelfResume = progress) else current
            }
        }
    }
}
