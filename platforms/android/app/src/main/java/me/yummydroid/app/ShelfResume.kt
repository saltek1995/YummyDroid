package me.yummydroid.app

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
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
import me.yummydroid.app.data.WatchedPolicy
import me.yummydroid.app.data.toAnimeSummary
import me.yummydroid.app.ui.resolveShelfResume
import me.yummydroid.app.ui.shelfTarget

internal suspend fun resumeShelfEpisode(
    state: StateFlow<YummyDroidUiState>,
    animeId: Long,
    open: (Long) -> Unit,
    play: (VideoVariant, Long) -> Unit,
    unavailable: () -> Unit,
    readProgress: suspend () -> PlaybackProgress?,
) {
    val home = state.value
    val requested = home.resumeRequest(animeId) ?: return
    open(animeId)
    // Opening details pushes Home synchronously. Wait for this opening only,
    // so Back or a manual player launch cannot trigger another playback.
    // The loader may recreate Details, but keeps this opening's back stack.
    val opening = ShelfOpening(AppRoute.Details(animeId), state.value.navigationBackStack, home.contentContext())
    val loaded = state.first { !opening.isCurrent(it) || it.finishedLoadingShelfEpisode() }
    if (!opening.isCurrent(loaded) || loaded.details.readyDataOrNull()?.id != animeId) return
    // A cached details route is displayed before its asynchronous history refresh.
    // Check the same profile's persisted record rather than autoplaying the cached episode.
    val saved = readProgress()
    val details = state.value
    if (!opening.isCurrent(details)) return
    val title = details.details.readyDataOrNull()?.takeIf { it.id == animeId } ?: return
    if (details.cardAnimeMarks[animeId]?.list == UserAnimeListMark.Watched) return unavailable()
    val target = saved.resolveShelfResume(
        requested, title.toAnimeSummary(), details.settings.watchedPolicy, details.animeMark.readyDataOrNull(),
        details.videos.readyListOrEmpty().filter { !details.forcedOfflineMode || it.isOfflineAvailable },
        details.selectedVideoGroup,
    )
    if (target == null) unavailable() else play(target.video, target.positionMs)
}

private fun YummyDroidUiState.resumeRequest(animeId: Long): PlaybackProgress? {
    if (route != AppRoute.Home || homeSection != BrowseSection.Catalog) return null
    if (cardAnimeMarks[animeId]?.list == UserAnimeListMark.Watched) return null
    return shelfResume?.takeIf { it.animeId == animeId && it.hasResumePosition() }
}

private class ShelfOpening(
    val route: AppRoute.Details,
    val stack: List<NavigationEntry>,
    val context: ContentContext,
) {
    fun isCurrent(state: YummyDroidUiState) =
        state.route == route && state.navigationBackStack === stack && state.contentContext() == context
}

private fun YummyDroidUiState.finishedLoadingShelfEpisode() =
    details is LoadState.Error || videos is LoadState.Error || (details is LoadState.Ready && videos is LoadState.Ready)

private data class ShelfRequest(
    val context: ContentContext,
    val revision: Long,
    val watchedPolicy: WatchedPolicy,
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
        contentContext(), revision, settings.watchedPolicy, cardAnimeMarks, historyAnime.readyListOrEmpty(),
        if (forcedOfflineMode) offlineEntries.readyListOrEmpty() else null,
    )
}

internal fun List<PlaybackProgress>.latestUnfinishedAnime(
    marks: Map<Long, UserAnimeMark>,
    downloads: List<OfflineAnimeEntry>? = null,
    policy: WatchedPolicy = WatchedPolicy.Percent(),
    hidden: Map<Long, Long> = emptyMap(),
    readSummary: (Long) -> Anime? = { null },
): PlaybackProgress? {
    val offline = downloads?.associateBy { it.anime.id }
    return latestResumeCandidate(marks, policy, { id ->
        offline?.get(id)?.details?.toAnimeSummary() ?: readSummary(id)
    }, hidden) { progress ->
        if (offline == null) return@latestResumeCandidate true
        val download = offline[progress.animeId] ?: return@latestResumeCandidate false
        progress.shelfTarget(download.videos.filter { it.isOfflineAvailable }) != null
    }
}

// Details history contains one title only. Rebuild the shelf from the same
// persisted records used for playback and avoid scanning them during playback.
internal suspend fun observeShelfResume(
    state: MutableStateFlow<YummyDroidUiState>,
    storage: PlaybackProgressStorage,
    summaries: HistoryAnimeCacheStorage,
    hidden: HomeContinueStorage? = null,
) {
    val requests = combine(state, storage.historyRevisions) { current, revision -> current.shelfRequest(revision) }
    requests.distinctUntilChanged().collectLatest { request ->
        if (request == null) {
            state.update { if (it.shelfResume != null && !it.canShowShelf()) it.copy(shelfResume = null) else it }
            return@collectLatest
        }
        val viewer = request.context.profileId
        val dismissals = hidden?.observe(viewer) ?: flowOf(emptyMap<Long, Long>())
        dismissals.collectLatest { excluded ->
            val progress = withContext(Dispatchers.IO) {
                // Remote history can arrive before its summaries. Re-evaluate when they are published.
                fun summary(id: Long) = summaries.read(id) ?: request.history.firstOrNull { it.id == id }
                val history = storage.readForProfile(viewer)
                val latest = history.latestUnfinishedAnime(request.marks, request.downloads, request.watchedPolicy, excluded, ::summary)
                    ?: return@withContext null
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
}
