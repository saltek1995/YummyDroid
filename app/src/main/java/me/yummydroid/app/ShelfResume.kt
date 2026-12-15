package me.yummydroid.app

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import me.yummydroid.app.data.HistoryAnimeCacheStorage
import me.yummydroid.app.data.PlaybackProgress
import me.yummydroid.app.data.PlaybackProgressStorage
import me.yummydroid.app.data.VideoVariant
import me.yummydroid.app.ui.resolveLatestResumeTarget

internal suspend fun resumeShelfEpisode(
    state: StateFlow<YummyDroidUiState>,
    animeId: Long,
    open: (Long) -> Unit,
    play: (VideoVariant, Long) -> Unit,
    unavailable: () -> Unit,
) {
    val home = state.value
    if (home.route != AppRoute.Home || home.homeSection != BrowseSection.Catalog) return
    val requested = home.shelfResume?.takeIf { it.animeId == animeId } ?: return
    open(animeId)
    // Opening details pushes Home synchronously. Wait for this opening only,
    // so Back or a manual player launch cannot trigger another playback.
    val expectedRoute = AppRoute.Details(animeId)
    // The loader may recreate Details, but keeps this opening's back stack.
    val openingStack = state.value.navigationBackStack
    fun YummyDroidUiState.isCurrent() = route == expectedRoute && navigationBackStack === openingStack &&
        auth.profile?.id == home.auth.profile?.id && contentSessionRevision == home.contentSessionRevision
    val details = state.first {
        !it.isCurrent() || it.details is LoadState.Error || it.videos is LoadState.Error ||
            (it.details is LoadState.Ready && it.videos is LoadState.Ready)
    }
    if (!details.isCurrent() || details.details.readyDataOrNull()?.id != animeId) return
    // Both cached and fresh details publish a new history snapshot with the videos.
    val progress = details.playbackProgress?.takeIf {
        it.animeId == animeId && it.episode == requested.episode && it.canResume()
    } ?: return unavailable()
    val playable = details.videos.readyListOrEmpty().filter {
        it.animeId == animeId && (!details.forcedOfflineMode || it.isOfflineAvailable)
    }
    val target = listOf(progress).resolveLatestResumeTarget(playable, details.selectedVideoGroup)
    if (target == null) unavailable() else play(target.video, target.positionMs)
}

private fun PlaybackProgress.canResume() =
    positionMs > 0L && (durationMs <= 0L || positionMs < durationMs)

// Details history contains one title only. Rebuild the shelf from the same
// persisted records used for playback and avoid scanning them during playback.
internal suspend fun observeShelfResume(
    state: MutableStateFlow<YummyDroidUiState>,
    storage: PlaybackProgressStorage,
    summaries: HistoryAnimeCacheStorage,
) {
    combine(state, storage.historyRevisions) { current, revision ->
        if (current.route == AppRoute.Home && current.homeSection == BrowseSection.Catalog) {
            current.contentContext() to revision
        } else null
    }.distinctUntilChanged().collectLatest { request ->
        val (context, revision) = request ?: return@collectLatest
        val progress = withContext(Dispatchers.IO) {
            val latest = storage.readForProfile(context.profileId).latestHistoryByAnime().firstOrNull { it.canResume() } ?: return@withContext null
            if (latest.animeTitle.isNotBlank() && latest.posterUrl.isNotBlank()) return@withContext latest
            val summary = summaries.read(latest.animeId) ?: return@withContext latest
            latest.copy(
                animeTitle = latest.animeTitle.ifBlank { summary.title },
                posterUrl = latest.posterUrl.ifBlank { summary.posterUrl },
            )
        }
        storage.withHistoryRevision(revision) {
            state.update { current ->
                if (current.contentContext() == context && current.route == AppRoute.Home &&
                    current.homeSection == BrowseSection.Catalog && current.shelfResume != progress
                ) current.copy(shelfResume = progress) else current
            }
        }
    }
}