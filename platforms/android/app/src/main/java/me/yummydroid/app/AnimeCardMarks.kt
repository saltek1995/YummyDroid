package me.yummydroid.app

import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import me.yummydroid.app.data.UserAnimeMark

private fun YummyDroidUiState.marksViewer() =
    CardMarksViewer(auth.profile?.id, contentSessionRevision, forcedOfflineMode, auth.loading)

internal fun androidCardMarks(
    currentState: () -> YummyDroidUiState,
    updateState: ((YummyDroidUiState) -> YummyDroidUiState) -> Unit,
    fetchMarks: suspend (Long) -> Map<Long, UserAnimeMark>,
    onLoadFailure: (Throwable) -> Unit = {},
    readCachedMarks: suspend (Long) -> Map<Long, UserAnimeMark>? = { null },
    saveCachedMarks: ((Long, Map<Long, UserAnimeMark>) -> Unit)? = null,
    onIndexAccepted: (Long, Map<Long, UserAnimeMark>, Set<Long>) -> Unit = { _, _, _ -> },
) = ClientCardMarks(
    onIndexAccepted = onIndexAccepted,
    viewer = { currentState().marksViewer() },
    onSnapshot = { snapshot ->
        updateState { state ->
            state.copy(
                cardAnimeMarks = snapshot.marks,
                cardAnimeMarksReady = snapshot.ready,
                cardAnimeMarksComplete = snapshot.complete,
            )
        }
    },
    fetchMarks = fetchMarks,
    onLoadFailure = onLoadFailure,
    readCachedMarks = readCachedMarks,
    saveCachedMarks = saveCachedMarks,
)

internal suspend fun observeAnimeCardMarks(state: StateFlow<YummyDroidUiState>, coordinator: ClientCardMarks) =
    coordinator.observe(state.map { it.marksViewer() })

/** Presentation waits for the initial mark snapshot; the original content keeps loading in parallel. */
internal fun YummyDroidUiState.withReadyCardMarks(): YummyDroidUiState {
    if (cardAnimeMarksReady || (auth.profile == null && !auth.loading)) return this
    return copy(
        featured = LoadState.Loading,
        searchResults = LoadState.Loading,
        historyAnime = LoadState.Loading,
        schedule = LoadState.Loading,
        details = LoadState.Loading,
    )
}
