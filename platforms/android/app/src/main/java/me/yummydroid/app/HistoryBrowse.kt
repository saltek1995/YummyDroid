package me.yummydroid.app

import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import me.yummydroid.app.data.Anime
import me.yummydroid.app.data.BrowseFilters

internal fun YummyDroidUiState.historyBrowseRequest() = contentContext().historyRequest(
    historyAnime, historySearchQuery, historyFilters, historyBrowseRevision,
)

internal val YummyDroidUiState.visibleHistoryAnime: LoadState<List<Anime>>
    get() = historyBrowseRequest().visibleHistory(
        historyBrowseResult, historyFilters.unfinishedOnly, cardAnimeMarks, settings.watchedPolicy,
    ) { historyProgress }

internal suspend fun observeHistoryBrowse(
    state: StateFlow<YummyDroidUiState>,
    updateState: ((YummyDroidUiState) -> YummyDroidUiState) -> Unit,
    filter: suspend (Set<Long>, String, BrowseFilters) -> List<Anime>,
    marks: ClientCardMarks? = null,
    notice: (String) -> Unit = {},
) = coroutineScope {
    val session = ClientHistoryBrowse(
        scope = this, initial = state.value.historyBrowseResult,
        marks = marks, marksComplete = { state.value.cardAnimeMarksComplete }, notice = notice,
        onResult = { result ->
            updateState { current ->
                if (current.historyBrowseRequest() == result.request) current.copy(historyBrowseResult = result)
                else current
            }
        },
    )
    state.map { it.historyBrowseRequest() to it.historyFilters.unfinishedOnly }
        .distinctUntilChanged().collect { (input, unfinished) -> session.update(input, unfinished, filter) }
}
