package me.yummydroid.app

import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import me.yummydroid.app.data.Anime
import me.yummydroid.app.data.AnimeSort
import me.yummydroid.app.data.UserAnimeMark
import me.yummydroid.app.data.BrowseFilters
import me.yummydroid.app.data.OfflineFilterField
import me.yummydroid.app.data.RepositoryContent

private const val LIBRARY_PAGE_SIZE = me.yummydroid.app.data.CatalogPageRequest.DEFAULT_LIMIT

data class LibraryPage(
    val items: LoadState<List<Anime>> = LoadState.Loading,
    val paging: PagingUiState = PagingUiState(),
    val offlineFallback: Boolean = false,
    val truncated: Boolean = false,
    val snapshot: LibraryTitles? = null,
    val marks: Map<Long, UserAnimeMark>? = snapshot?.marks,
) {
    val incomplete: Boolean get() = !offlineFallback && (truncated || snapshot?.partial == true)

    suspend fun loadNext(
        filters: BrowseFilters,
        loadPage: suspend (BrowseFilters, Int, Int) -> RepositoryContent<List<Anime>>,
        offlineMessage: String,
        restoreThrough: Int = 0,
    ): LibraryPage {
        var page = this
        val skippedPages = mutableSetOf<Set<Long>>()
        // Rehydrate just enough rows for the saved grid position after returning from details.
        do {
            currentCoroutineContext().ensureActive()
            val reset = page.items !is LoadState.Ready
            val request = animePageRequest(page.items, page.paging, reset) ?: return page
            val response = try {
                loadPage(filters, request.offset, LIBRARY_PAGE_SIZE)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                currentCoroutineContext().ensureActive()
                return page.failed(failure, offlineMessage)
            }
            currentCoroutineContext().ensureActive()
            // Offline catalog fallback ignores account filters and can contain unrelated downloads.
            if (response.offlineFallback || OfflineFilterField.UserMarks in response.unsupportedOfflineFilters) {
                return page.failed(offlineMessage).copy(offlineFallback = true)
            }
            page = page.merge(filters, request, reset, response, skippedPages)
        } while (page.paging.canLoadMore && (skippedPages.isNotEmpty() || page.items.readyListOrEmpty().size <= restoreThrough))
        return page
    }

    private fun merge(
        filters: BrowseFilters,
        request: AnimePageRequest,
        reset: Boolean,
        response: RepositoryContent<List<Anime>>,
        skippedPages: MutableSet<Set<Long>>,
    ): LibraryPage {
        val existing = items.readyListOrEmpty()
        val merged = mergeAnimePage(existing, response.value, reset, LIBRARY_PAGE_SIZE, response.page)
        // A changing list can put an entire page of duplicates at the cursor. Skip it,
        // but stop if the server cycles through old pages, even in a different order.
        val duplicate = merged.items.size == existing.size
        if (!duplicate) skippedPages.clear()
        val advanced = (merged.paging.nextOffset ?: merged.items.size) > request.offset &&
            (!duplicate || skippedPages.add(response.value.mapTo(hashSetOf(), Anime::id)))
        val more = advanced && merged.paging.canLoadMore
        val index = response.libraryMarks
        return LibraryPage(
            LoadState.Ready(merged.items),
            merged.paging.copy(canLoadMore = more),
            truncated = !advanced && merged.paging.canLoadMore ||
                (!more && (index?.size ?: 0) > merged.items.size),
            snapshot = merged.completeSnapshot(filters, index, more),
            marks = index,
        )
    }

    // Only a complete, default-ranked page set can stand in for every tab.
    // A changing account must never put a removed title in a different list.
    private fun AnimePageMerge.completeSnapshot(
        filters: BrowseFilters,
        index: Map<Long, UserAnimeMark>?,
        more: Boolean,
    ): LibraryTitles? {
        if (index == null || more) return null
        if (filters.sort != AnimeSort.Top || filters.effectiveSortForward != AnimeSort.Top.forward) return null
        if (items.any { it.id !in index }) return null
        return LibraryTitles(items, index)
    }

    private fun failed(failure: Exception, offlineMessage: String): LibraryPage {
        // A validated network can still lose DNS or disconnect before the host reports
        // it. With no downloads, the repository propagates this instead of a fallback.
        val disconnected = generateSequence<Throwable>(failure) { it.cause }.take(12).any {
            it is UnknownHostException || it is SocketException || it is SocketTimeoutException
        }
        if (disconnected) return failed(offlineMessage).copy(offlineFallback = true)
        return failed(failure.message?.takeIf { it.isNotBlank() } ?: offlineMessage)
    }

    private fun failed(message: String): LibraryPage =
        if (items.readyListOrEmpty().isEmpty()) LibraryPage(LoadState.Error(message))
        else copy(paging = animePageFailureState(paging, reset = false, error = message))
}
