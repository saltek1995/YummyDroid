package me.yummydroid.app

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import me.yummydroid.app.data.Anime
import me.yummydroid.app.data.BrowseFilters
import me.yummydroid.app.data.AnimeSort

data class HistoryBrowseRequest(
    val context: ContentContext,
    val anime: LoadState<List<Anime>>,
    val query: String,
    val filters: BrowseFilters,
    val revision: Long,
)

data class HistoryBrowseResult(val request: HistoryBrowseRequest, val content: LoadState<List<Anime>>)

internal val BrowseFilters.preservesHistoryOrder: Boolean
    get() = !sortExplicitlySelected && sort == AnimeSort.Top && effectiveSortForward == AnimeSort.Top.forward

internal val YummyDroidUiState.historyBrowseActive: Boolean
    get() = historySearchQuery.isNotBlank() || historyFilters != BrowseFilters()

internal fun YummyDroidUiState.historyBrowseRequest() = HistoryBrowseRequest(
    contentContext(), historyAnime, historySearchQuery, historyFilters, historyBrowseRevision,
)

private fun HistoryBrowseRequest.sameCriteria(other: HistoryBrowseRequest): Boolean =
    context == other.context && query == other.query && filters == other.filters

internal val YummyDroidUiState.visibleHistoryAnime: LoadState<List<Anime>>
    get() {
        if (!historyBrowseActive || historyAnime !is LoadState.Ready) return historyAnime
        val previous = historyBrowseResult ?: return LoadState.Loading
        val request = historyBrowseRequest()
        if (previous.request == request) return previous.content
        if (!previous.request.sameCriteria(request)) return LoadState.Loading
        val ready = previous.content as? LoadState.Ready ?: return LoadState.Loading
        if (previous.request.anime == historyAnime) return ready
        val ids = historyAnime.data.mapTo(hashSetOf()) { it.id }
        return LoadState.Ready(ready.data.filter { it.id in ids })
    }

internal suspend fun observeHistoryBrowse(
    state: StateFlow<YummyDroidUiState>,
    updateState: ((YummyDroidUiState) -> YummyDroidUiState) -> Unit,
    filter: suspend (Set<Long>, String, BrowseFilters) -> List<Anime>,
) {
    state.map { it.historyBrowseRequest() }.distinctUntilChanged().collectLatest { request ->
        if (request.query.isBlank() && request.filters == BrowseFilters()) return@collectLatest
        val anime = (request.anime as? LoadState.Ready)?.data ?: return@collectLatest
        val content: LoadState<List<Anime>> = try {
            // Typing only cancels history filtering, never catalog requests.
            if (state.value.historyBrowseResult?.request?.sameCriteria(request) != true) delay(250)
            val ids = anime.map { it.id }.toSet()
            val filtered = if (ids.isEmpty()) emptyList() else filter(ids, request.query, request.filters)
            val matching = filtered.filter { it.id in ids }.distinctBy { it.id }
            val ordered = if (!request.filters.preservesHistoryOrder) matching else {
                val byId = matching.associateBy { it.id }
                anime.mapNotNull { byId[it.id] }
            }
            LoadState.Ready(ordered)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Throwable) {
            LoadState.Error(failure.userMessage())
        }
        updateState { current ->
            if (current.historyBrowseRequest() == request) {
                current.copy(historyBrowseResult = HistoryBrowseResult(request, content))
            } else current
        }
    }
}
