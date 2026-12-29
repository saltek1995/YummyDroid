package me.yummydroid.app

import kotlinx.coroutines.CoroutineScope
import me.yummydroid.app.data.VideoVariant

/** Pin rating trust to the account/session which issued this background load. */
internal suspend fun AnimeDetailsLoadCoordinator.loadNextTitleDetails(
    animeId: Long,
    offlineOnly: Boolean,
    currentState: () -> YummyDroidUiState,
): LoadedAnimeDetails {
    val context = currentState().contentContext()
    return load(animeId, offlineOnly = offlineOnly) {
        context.profileId != null && currentState().contentContext() == context
    }
}

internal fun NextTitlePlaybackCoordinator(
    scope: CoroutineScope,
    currentState: () -> YummyDroidUiState,
    updateState: ((YummyDroidUiState) -> YummyDroidUiState) -> Unit,
    loadAnime: suspend (Long, Boolean) -> LoadedAnimeDetails,
    startPlayback: (LoadedAnimeDetails, VideoVariant) -> Unit,
    onUnavailable: (Long) -> Unit,
) = ClientNextTitle(
    scope, loadAnime, startPlayback, onUnavailable,
    current = { video ->
        val state = currentState()
        if (!state.acceptsPlaybackCompletion(video)) null else CompletedTitle(
            state.route, state.contentContext(), state.details.readyDataOrNull(),
            state.videos.readyListOrEmpty(), state.offlineTitleMode,
        )
    },
    publish = { suggestion -> updateState { it.copy(nextTitleSuggestion = suggestion) } },
)
