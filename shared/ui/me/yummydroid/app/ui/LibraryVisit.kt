package me.yummydroid.app.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import me.yummydroid.app.CatalogLoad
import me.yummydroid.app.ContentContext
import me.yummydroid.app.LibraryPage
import me.yummydroid.app.LibrarySelection
import me.yummydroid.app.LoadState
import me.yummydroid.app.OfflineLibraryPage
import me.yummydroid.app.PagingUiState
import me.yummydroid.app.data.Anime
import me.yummydroid.app.data.BrowseFilters
import me.yummydroid.app.data.OfflineAccountAction
import me.yummydroid.app.data.RepositoryContent
import me.yummydroid.app.data.UserAnimeMark
import me.yummydroid.app.readyListOrEmpty

/** One mounted grid owns its cursor, including while its visible result is being persisted. */
internal class LibraryVisit(
    val context: ContentContext,
    val selection: LibrarySelection,
    val viewport: LibraryGridViewport,
    pages: LibraryTabPages,
    pending: List<OfflineAccountAction>,
    initial: LibraryPage = pages.cached(selection) ?: LibraryPage(),
) {
    private enum class Operation { Idle, Request, Save }
    private val request = Mutex()
    private var projectionRevision = 0L
    var pages = pages
        private set
    private var operation by mutableStateOf(Operation.Idle)
    val busy get() = operation != Operation.Idle
    val saving get() = operation == Operation.Save
    var page by mutableStateOf(initial)
        private set
    var saved by mutableStateOf<OfflineLibraryPage?>(null)
        private set
    var refreshError by mutableStateOf<String?>(null)
        private set
    val error get() = refreshError ?: (page.items as? LoadState.Error)?.message ?: page.paging.error
    val retryAppend get() = refreshError == null && page.paging.error != null
    val marks get() = page.marks ?: pages.snapshot?.marks
    private var edits = membershipEdits(pending)

    private fun membershipEdits(pending: List<OfflineAccountAction>) =
        pending.filterNot { it is OfflineAccountAction.Rating }

    enum class EditChange { None, Project, Refresh }

    fun editsChanged(pending: List<OfflineAccountAction>): EditChange {
        val next = membershipEdits(pending)
        if (next == edits) return EditChange.None
        edits = next
        return when {
            next.isEmpty() -> EditChange.Refresh
            saved != null -> EditChange.Project
            else -> EditChange.None
        }
    }

    fun paging(enabled: Boolean = true): PagingUiState = when {
        saved != null || refreshError != null -> PagingUiState(canLoadMore = false)
        operation == Operation.Request -> page.paging.copy(isLoadingMore = true, error = null)
        saving || !enabled -> page.paging.copy(canLoadMore = false)
        else -> page.paging
    }

    suspend fun project(
        isCurrent: () -> Boolean = { true },
        read: suspend () -> OfflineLibraryPage,
    ): Boolean = !busy && projectOffline(isCurrent, read)

    private suspend fun projectOffline(
        isCurrent: () -> Boolean,
        read: suspend () -> OfflineLibraryPage,
    ): Boolean {
        val revision = ++projectionRevision
        val copy = read()
        currentCoroutineContext().ensureActive()
        if (revision != projectionRevision || !isCurrent()) return false
        // Local membership must never become the next server cursor or the online index.
        pages.clear()
        saved = copy
        refreshError = null
        page = LibraryPage(
            LoadState.Ready(copy.items), PagingUiState(canLoadMore = false),
            offlineFallback = true, truncated = copy.partial, marks = copy.marks,
        )
        return true
    }

    suspend fun load(
        action: CatalogLoad,
        fetch: suspend (BrowseFilters, Int, Int) -> RepositoryContent<List<Anime>>,
        offlineMessage: String,
        incompleteMessage: String,
        readOffline: suspend () -> OfflineLibraryPage,
        save: suspend (LibraryPage, Map<Long, UserAnimeMark>?) -> Unit,
        isCurrent: () -> Boolean = { true },
        refreshPages: LibraryTabPages = pages,
        onResult: () -> Unit = {},
    ) {
        // Never queue a prefetch behind a write. A refresh may wait for a cancelled visit's IO.
        if (action == CatalogLoad.More) {
            if (!request.tryLock()) return
        } else request.lock()
        try {
            if (!isCurrent() || action == CatalogLoad.More && !paging().canLoadMore) return
            // A pending local read can finish after a successful retry on this same grid.
            projectionRevision++
            val cached = action == CatalogLoad.Enter && page.items is LoadState.Ready
            val replace = action == CatalogLoad.Refresh || saved != null
            if (replace) pages = refreshPages
            operation = Operation.Request
            refreshError = null
            if (context.offline) {
                if (projectOffline(isCurrent, readOffline)) onResult()
                return
            }
            val next = if (cached) page else pages.load(
                selection, page, replace, fetch, offlineMessage, viewport.restoreThrough, isCurrent,
            )
            currentCoroutineContext().ensureActive()
            if (!isCurrent()) return
            val failure = (next.items as? LoadState.Error)?.message ?: next.paging.error
            when {
                next.offlineFallback -> if (!projectOffline(isCurrent, readOffline)) return
                replace && page.items is LoadState.Ready &&
                    (failure != null || viewport.keepMountedPage(page.items.readyListOrEmpty().size, next)) ->
                    refreshError = failure ?: incompleteMessage
                else -> {
                    saved = null
                    page = next
                    if (failure == null && context.profileId != null && !context.offline) operation = Operation.Save
                }
            }
            if (!isCurrent()) return
            // Advance before IO so cancellation during a write cannot replay a consumed request.
            onResult()
            if (saving && isCurrent()) save(page, marks)
        } finally {
            operation = Operation.Idle
            request.unlock()
        }
    }
}
