package me.yummydroid.app

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import me.yummydroid.app.data.Anime
import me.yummydroid.app.data.AnimePageCursor
import me.yummydroid.app.data.CatalogPageRequest
import me.yummydroid.app.data.RepositoryContent

fun BrowseCriteria.catalogRequest(offset: Int) = CatalogPageRequest(
    query.trim().ifEmpty { null }, filters, offset, CatalogPageRequest.DEFAULT_LIMIT,
)

/** The live page may have newer ratings than the snapshot taken when the request started. */
data class CatalogPageTarget(
    val context: ContentContext,
    val criteria: BrowseCriteria,
    val items: LoadState<List<Anime>>,
    val visible: Boolean = true,
)

enum class CatalogNotice { SavedTitles, UnsupportedFilters }

data class CatalogPageUpdate(
    val page: AnimePageState,
    val cache: CatalogRouteCache?,
    val notice: CatalogNotice? = null,
)

/** One request, publication and retry policy for both catalog and search. */
class ClientCatalogPage private constructor(
    val criteria: BrowseCriteria,
    val context: ContentContext,
    val request: CatalogPageRequest,
    val pending: AnimePageState,
    val reset: Boolean,
) {
    companion object {
        fun start(
            criteria: BrowseCriteria,
            context: ContentContext,
            previous: AnimePageState,
            reset: Boolean,
            keepReady: Boolean = true,
        ): ClientCatalogPage? {
            val replace = reset || previous.paging.retryRefresh
            val cursor = animePageRequest(previous.items, previous.paging, replace) ?: return null
            val page = criteria.catalogRequest(cursor.offset)
            val request = if (!replace && previous.paging.savedTitles) {
                page.copy(filters = page.filters.copy(offlineOnly = true))
            } else page
            return ClientCatalogPage(
                criteria, context, request,
                previous.loading(cursor, replace, keepReady || (!reset && previous.paging.retryRefresh)), replace,
            )
        }
    }

    private fun CatalogPageTarget.matches() = context == this@ClientCatalogPage.context &&
        criteria == this@ClientCatalogPage.criteria

    suspend fun resolve(
        current: () -> CatalogPageTarget?,
        load: suspend (CatalogPageRequest) -> RepositoryContent<List<Anime>>,
    ): CatalogPageUpdate? {
        currentCoroutineContext().ensureActive()
        if (current()?.matches() != true) return null
        val response = try {
            Result.success(load(request))
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            Result.failure(failure)
        }
        currentCoroutineContext().ensureActive()
        val target = current()?.takeIf { it.matches() } ?: return null
        return resolveResponse(target, response)
    }

    private fun resolveResponse(
        target: CatalogPageTarget,
        response: Result<RepositoryContent<List<Anime>>>,
    ): CatalogPageUpdate? {
        val latest = if (pending.items is LoadState.Ready) pending.copy(items = target.items) else pending
        val content = response.getOrNull() ?: return latest.failed(response.exceptionOrNull())
        val fallback = content.offlineFallback && !request.filters.offlineOnly
        // A failed site request may seed a new list from downloads. Never replace
        // a retained list or append downloaded titles at a site cursor.
        val canSeedFromDownloads = reset && !latest.paging.retainedRefresh && content.value.isNotEmpty()
        if (fallback && !canSeedFromDownloads) return latest.failed(null)
        return latest.loaded(content, fallback, target.visible)
    }

    private fun AnimePageState.failed(failure: Throwable?): CatalogPageUpdate? {
        val error = failure?.message?.takeIf { it.isNotBlank() } ?: "Не удалось загрузить данные."
        val stopped = complete(AnimePageResult.Failure(error), reset, isCurrent = true) ?: return null
        return CatalogPageUpdate(stopped, cache = null)
    }

    private fun AnimePageState.loaded(
        content: RepositoryContent<List<Anime>>,
        fallback: Boolean,
        visible: Boolean,
    ): CatalogPageUpdate? {
        val result = AnimePageResult.Success(content.value, request.limit, content.page)
        val merged = complete(result, reset, isCurrent = true) ?: return null
        val page = if (fallback || request.filters.offlineOnly) {
            merged.copy(paging = merged.paging.copy(savedTitles = true))
        } else merged
        val cache = CatalogRouteCache(page.items.readyListOrEmpty(), page.paging, context)
        val notice = when {
            !reset || !visible -> null
            content.unsupportedOfflineFilters.isNotEmpty() -> CatalogNotice.UnsupportedFilters
            fallback -> CatalogNotice.SavedTitles
            else -> null
        }
        return CatalogPageUpdate(page, cache, notice)
    }
}

// AnimePagingState
data class PagingUiState(
    val isLoadingMore: Boolean = false,
    val canLoadMore: Boolean = true,
    val error: String? = null,
    val nextOffset: Int? = null,
    val retainedRefresh: Boolean = false,
    val savedTitles: Boolean = false,
) {
    val retryRefresh: Boolean get() = retainedRefresh && error != null
}

sealed interface AnimePageResult {
    data class Success(
        val incoming: List<Anime>,
        val pageSize: Int,
        val cursor: AnimePageCursor? = null,
    ) : AnimePageResult

    data class Failure(val error: String) : AnimePageResult
}

data class AnimePageState(
    val items: LoadState<List<Anime>>,
    val paging: PagingUiState,
) {
    val error: String? get() = (items as? LoadState.Error)?.message ?: paging.error

    fun loading(request: AnimePageRequest, reset: Boolean, keepReady: Boolean = false): AnimePageState {
        if (!reset) return copy(paging = request.loadingPaging)
        if (!keepReady || items.readyListOrEmpty().isEmpty()) {
            return AnimePageState(LoadState.Loading, request.loadingPaging)
        }
        // A visible list may still have a cursor, but only a refresh can replace it.
        return copy(paging = paging.copy(isLoadingMore = false, error = null, retainedRefresh = true))
    }

    /** A stale result must not publish a page, cache entry or error. */
    fun complete(result: AnimePageResult, reset: Boolean, isCurrent: Boolean): AnimePageState? {
        if (!isCurrent) return null
        return when (result) {
            is AnimePageResult.Success -> {
                val page = mergeAnimePage(items.readyListOrEmpty(), result.incoming, reset, result.pageSize, result.cursor)
                AnimePageState(LoadState.Ready(page.items), page.paging)
            }
            is AnimePageResult.Failure -> {
                if (reset && paging.retainedRefresh) return copy(paging = paging.copy(error = result.error))
                AnimePageState(
                    items = if (reset) LoadState.Error(result.error) else items,
                    paging = animePageFailureState(paging, reset, result.error),
                )
            }
        }
    }
}

fun animePageLoadOffset(items: LoadState<List<Anime>>, reset: Boolean): Int {
    return if (reset) 0 else items.readyListOrEmpty().size
}

data class AnimePageRequest(
    val offset: Int,
    val loadingPaging: PagingUiState,
)

fun animePageRequest(
    items: LoadState<List<Anime>>,
    paging: PagingUiState,
    reset: Boolean,
    canLoadMoreOnReset: Boolean = true,
): AnimePageRequest? {
    if (!paging.canRequestAnimePage(reset)) return null
    return AnimePageRequest(
        offset = if (reset) 0 else paging.nextOffset ?: animePageLoadOffset(items, reset),
        loadingPaging = animePageLoadingState(
            reset = reset,
            canLoadMoreOnReset = canLoadMoreOnReset,
        ).copy(nextOffset = if (reset) null else paging.nextOffset, savedTitles = !reset && paging.savedTitles),
    )
}

fun PagingUiState.canRequestAnimePage(reset: Boolean): Boolean {
    return reset || (!retainedRefresh && !isLoadingMore && canLoadMore)
}

fun animePageLoadingState(reset: Boolean, canLoadMoreOnReset: Boolean = true): PagingUiState {
    return if (reset) {
        PagingUiState(canLoadMore = canLoadMoreOnReset)
    } else {
        PagingUiState(isLoadingMore = true, error = null)
    }
}

fun animePageFailureState(
    currentPaging: PagingUiState,
    reset: Boolean,
    error: String,
): PagingUiState {
    return if (reset) {
        PagingUiState(canLoadMore = true)
    } else {
        currentPaging.copy(
            isLoadingMore = false,
            canLoadMore = true,
            error = error,
        )
    }
}

data class AnimePageMerge(
    val items: List<Anime>,
    val paging: PagingUiState,
)

fun mergeAnimePage(
    existing: List<Anime>,
    incoming: List<Anime>,
    reset: Boolean,
    pageSize: Int,
    cursor: AnimePageCursor? = null,
): AnimePageMerge {
    val base = if (reset) emptyList() else existing
    val merged = (base + incoming).distinctBy { it.id }
    return AnimePageMerge(
        items = merged,
        paging = PagingUiState(
            isLoadingMore = false,
            canLoadMore = cursor?.canLoadMore ?: (incoming.size >= pageSize && merged.size > base.size),
            nextOffset = cursor?.nextOffset,
        ),
    )
}
