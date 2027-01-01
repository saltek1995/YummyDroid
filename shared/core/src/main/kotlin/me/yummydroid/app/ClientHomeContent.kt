package me.yummydroid.app

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import me.yummydroid.app.data.Anime
import me.yummydroid.app.data.CatalogPageRequest
import me.yummydroid.app.data.RepositoryContent

enum class CatalogLoad { Enter, Refresh, More }

/** A host with one mounted grid supplies only its current page. Hosts that also
 * keep the underlying catalog mounted can accept its result during a search. */
data class ClientCatalogView(
    val context: ContentContext,
    val criteria: BrowseCriteria,
    val catalog: AnimePageState,
    val search: AnimePageState? = null,
    val visible: Boolean = true,
    val replaying: Boolean = false,
) {
    val searching get() = criteria.query.isNotEmpty()
    val page get() = if (searching && search != null) search else catalog

    fun showsSavedTitle(id: Long): Boolean =
        visible && page.paging.savedTitles && page.items.readyListOrEmpty().any { it.id == id }

    // A single mounted grid holds either the catalog or its search results. A retained
    // catalog behind a search is reusable only when the host still has both pages.
    fun restoreHome(
        entry: NavigationEntry, cached: CatalogRouteCache?, preserveSection: Boolean = false,
    ): HomeRouteRestorePlan = entry.restoreBrowse(
        context = context,
        active = criteria,
        catalogReady = (search != null || !searching) && catalog.items is LoadState.Ready,
        searchReady = searching && page.items is LoadState.Ready,
        cached = cached,
        preserveSection = preserveSection,
    )

    internal fun target(forSearch: Boolean) = CatalogPageTarget(
        context, if (forSearch || search == null) criteria else criteria.copy(query = ""),
        if (forSearch && search != null) search.items else catalog.items,
        visible = visible && forSearch == searching,
    )
}

/** The two visible result slots have independent lifetimes. Typing a search must
 * not evict the catalog which Back will reveal when the query is cleared. */
class ClientCatalogLoader<V>(
    private val scope: CoroutineScope,
    private val current: () -> ClientCatalogView,
    private val fetch: suspend (CatalogPageRequest) -> RepositoryContent<List<Anime>>,
    private val pending: (search: Boolean, page: AnimePageState) -> Unit,
    private val publish: (search: Boolean, update: CatalogPageUpdate, page: ClientCatalogPage) -> Boolean,
    private val viewport: () -> V,
    private val restore: (search: Boolean, mounted: MountedCatalog<V>) -> Unit,
    private val resetPages: (catalog: AnimePageState, search: AnimePageState) -> Unit = { _, _ -> },
    private val afterPublish: (CatalogPageUpdate) -> Unit = {},
    private val finished: () -> Unit = {},
) {
    private inner class Slot {
        val operations = LatestStateOperationCoordinator(serializeExecution = false)
        var owner: Pair<ContentContext, BrowseCriteria>? = null

        fun invalidate() {
            operations.cancel()
            owner = null
        }

        fun invalidateMarks() {
            if (owner?.second?.filters?.dependsOnUserMarks == true) invalidate()
        }

        fun restoreOnEnter(view: ClientCatalogView, target: Pair<ContentContext, BrowseCriteria>): Boolean {
            if (owner == target && (operations.isActive || view.page.items !is LoadState.Loading)) return true
            val mounted = cache.find(view.criteria, view.context) ?: return false
            operations.cancel()
            owner = target
            restore(view.searching, mounted)
            return true
        }

        fun canLoadMore(view: ClientCatalogView, target: Pair<ContentContext, BrowseCriteria>, retry: Boolean): Boolean {
            if (!view.visible || view.page.items !is LoadState.Ready) return false
            if (owner == target && operations.isActive) return false
            // Navigation can mount a cached parent directly, without an Enter.
            if (owner != null && owner != target && cache.find(view.criteria, view.context) == null) return false
            return retry == (view.page.paging.error != null)
        }
    }

    private val catalog = Slot()
    private val search = Slot()
    private var pendingReplay: ContentContext? = null
    val cache = ClientCatalogCache<V>()

    fun cancelSearch() = search.operations.cancel()

    fun clear() {
        pendingReplay = null
        catalog.invalidate()
        search.invalidate()
        cache.clear()
    }

    fun invalidateMarks(): Job? = invalidate(marksOnly = true)

    fun invalidateAccountContent(): Job? = invalidate(marksOnly = false)

    private fun invalidate(marksOnly: Boolean): Job? {
        // Revoke the read lease on every write, even if the replacement GET
        // will wait for several more account edits.
        if (marksOnly) cache.invalidateMarks() else cache.clear()
        val view = current()
        if (marksOnly && !view.criteria.filters.dependsOnUserMarks) {
            catalog.invalidateMarks()
            search.invalidateMarks()
            return null
        }
        catalog.invalidate()
        search.invalidate()
        return refreshAfterInvalidation(view)
    }

    private fun refreshAfterInvalidation(view: ClientCatalogView): Job? {
        val defer = view.visible && view.replaying && view.context.profileId != null
        if (defer && pendingReplay == view.context) return null
        pendingReplay = view.context.takeIf { defer }
        reset(view, retainVisible = defer)
        return if (!defer && view.visible) load(CatalogLoad.Refresh) else null
    }

    private fun reset(view: ClientCatalogView, retainVisible: Boolean) {
        val empty = AnimePageState(LoadState.Loading, PagingUiState())
        val retained = if (retainVisible && view.page.items is LoadState.Ready) {
            AnimePageState(view.page.items, PagingUiState(canLoadMore = false, savedTitles = view.page.paging.savedTitles))
        } else empty
        if (view.searching) resetPages(empty, retained) else resetPages(retained, empty)
    }

    fun finishAccountReplay(): Job? {
        val owner = pendingReplay ?: return null
        pendingReplay = null
        val view = current()
        if (owner != view.context) return null
        if (view.visible) return load(CatalogLoad.Refresh)
        reset(view, retainVisible = false)
        return null
    }

    fun retry(): Job? = load(CatalogLoad.More, retry = true)

    fun load(action: CatalogLoad): Job? = load(action, retry = false)

    private fun load(action: CatalogLoad, retry: Boolean): Job? {
        val view = current()
        if (pendingReplay == view.context && action != CatalogLoad.Refresh) return null
        pendingReplay = null
        val criteria = view.criteria
        val previous = view.page
        val searching = view.searching
        val slot = if (searching) search else catalog
        val owner = view.context to criteria
        if (action == CatalogLoad.Enter && slot.restoreOnEnter(view, owner)) return null
        if (action == CatalogLoad.More && !slot.canLoadMore(view, owner, retry)) return null
        val page = ClientCatalogPage.start(
            criteria, view.context, previous, reset = action != CatalogLoad.More,
            keepReady = action != CatalogLoad.Enter,
        ) ?: return null
        slot.owner = owner
        pending(searching, page.pending)
        return launch(slot, page, searching)
    }

    private fun launch(slot: Slot, page: ClientCatalogPage, searching: Boolean): Job {
        return slot.operations.launchLatest(scope) { lease ->
            try {
                val update = page.resolve(
                    { if (lease.isCurrent) current().target(searching) else null }, fetch,
                ) ?: return@launchLatest
                if (!lease.isCurrent || !publish(searching, update, page)) return@launchLatest
                update.snapshot(page.context)?.let { cache.save(page.criteria, it, viewport()) }
                afterPublish(update)
            } finally {
                if (lease.isCurrent && currentCoroutineContext().isActive) finished()
            }
        }
    }
}

/** Only primary sections participate. A nested shelf, title or player consumes its
 * own commands before they reach the home screen. */
class ClientHomeContent(
    private val catalog: (CatalogLoad) -> Unit,
    private val schedule: (force: Boolean) -> Unit,
    private val history: (force: Boolean) -> Unit,
    private val downloads: (force: Boolean, recheck: Boolean) -> Unit,
    private val offlineHome: () -> Unit = {},
) {
    fun enter(section: BrowseSection, offline: Boolean = false) = show(section, offline, force = false)
    fun refresh(section: BrowseSection, offline: Boolean = false) = show(section, offline, force = true)

    private fun show(section: BrowseSection, offline: Boolean, force: Boolean) {
        if (offline && force) offlineHome()
        when (if (offline) BrowseSection.Downloads else section) {
            BrowseSection.Catalog -> catalog(if (force) CatalogLoad.Refresh else CatalogLoad.Enter)
            BrowseSection.Schedule -> schedule(force)
            BrowseSection.History -> history(force)
            BrowseSection.Downloads -> downloads(force, !offline)
        }
    }

    fun more(section: BrowseSection, atHome: Boolean, offline: Boolean = false) {
        if (atHome && !offline && section == BrowseSection.Catalog) catalog(CatalogLoad.More)
    }
}
