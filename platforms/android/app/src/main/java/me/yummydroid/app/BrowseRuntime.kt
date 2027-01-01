package me.yummydroid.app

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import me.yummydroid.app.data.Anime
import me.yummydroid.app.data.CatalogPageRequest
import me.yummydroid.app.data.RepositoryContent
import me.yummydroid.app.data.AppSettings
import me.yummydroid.app.data.BrowseFilters
import me.yummydroid.app.data.OfflineAnimeEntry
import me.yummydroid.app.data.ScheduleAnime
import me.yummydroid.app.data.SearchHistoryStorage

// Coalesce rapid tab visits. Explicit refresh and storage changes bypass this window.
private const val OFFLINE_INVENTORY_RECHECK_MS = 5_000L

internal class BrowseContentCoordinator(
    private val scope: CoroutineScope,
    private val currentState: () -> YummyDroidUiState,
    private val updateState: ((YummyDroidUiState) -> YummyDroidUiState) -> Unit,
    private val fetchPage: suspend (CatalogPageRequest) -> RepositoryContent<List<Anime>>,
    fetchSchedule: suspend () -> List<ScheduleAnime>,
    private val fetchOfflineEntries: suspend () -> List<OfflineAnimeEntry>,
    private val watchHistoryCoordinator: WatchHistoryCoordinator,
    private val historyOperations: LatestStateOperationCoordinator = LatestStateOperationCoordinator(),
    private val requestCaptchaRetry: (Throwable, suspend () -> Unit) -> Boolean,
    private val historyUnavailableMessage: () -> String,
    private val monotonicClockMs: () -> Long,
    scheduleRefreshIntervalMs: Long = BROWSE_REMOTE_REFRESH_INTERVAL_MS,
    private val onCatalogNotice: (CatalogNotice) -> Unit = {},
    private val onPlaybackHistoryUpdated: () -> Unit = {},
    scheduleMarks: ClientCardMarks? = null,
) {
    private val scheduleLoader = ClientScheduleLoader(
        scope, { currentState().contentContext() }, monotonicClockMs, fetchSchedule, scheduleRefreshIntervalMs, scheduleMarks,
    )
    private val offlineOperations = LatestStateOperationCoordinator()
    private var lastInventoryCheckMs: Long? = null
    private var cacheContext = currentState().contentContext()

    private fun ensureContentContext() {
        val context = currentState().contentContext()
        if (cacheContext == context) return
        clearBrowseCaches()
        updateState { it.copy(
            featured = LoadState.Loading, featuredPaging = PagingUiState(),
            searchResults = LoadState.Loading, searchPaging = PagingUiState(),
            schedule = LoadState.Loading, scheduleRefreshing = false, scheduleRefreshError = null,
        ) }
    }

    private val pages = ClientCatalogLoader(
        scope = scope,
        current = { currentState().catalogView() },
        fetch = fetchPage,
        pending = { search, page -> updateState { it.withCatalogPage(search, page) } },
        publish = { search, update, page ->
            var accepted = false
            updateState { current ->
                accepted = current.contentContext() == page.context && current.catalogCriteria(search) == page.criteria
                if (!accepted) return@updateState current
                current.withCatalogPage(search, update.page)
            }
            accepted
        },
        viewport = { Unit },
        restore = { search, mounted ->
            val saved = mounted.page
            updateState { state -> state.withCatalogPage(search, AnimePageState(LoadState.Ready(saved.animes), saved.paging)) }
        },
        resetPages = { catalog, search ->
            updateState { it.withCatalogPage(false, catalog).withCatalogPage(true, search) }
        },
        afterPublish = { update ->
            update.notice?.let(onCatalogNotice)
            if (update.cache?.paging?.savedTitles == true) ensureOfflineEntriesLoaded(recheck = true)
        },
    )

    private fun YummyDroidUiState.catalogCriteria(search: Boolean) =
        BrowseCriteria(if (search) searchQuery else "", filters)

    private fun loadPage(action: CatalogLoad) {
        ensureContentContext()
        val state = currentState()
        val paging = if (state.searchQuery.isEmpty()) state.featuredPaging else state.searchPaging
        // The grid suppresses edge requests on failure. Only the Retry button
        // can send a paging action while that error is visible.
        if (action == CatalogLoad.More && paging.error != null) pages.retry() else pages.load(action)
    }

    private fun YummyDroidUiState.withCatalogPage(search: Boolean, page: AnimePageState) =
        if (search) copy(searchResults = page.items, searchPaging = page.paging)
        else copy(featured = page.items, featuredPaging = page.paging)

    fun loadSchedule(force: Boolean = true) {
        ensureContentContext()
        val state = currentState()
        val owner = state.contentContext()
        scheduleLoader.load(force, state.schedule is LoadState.Ready, Throwable::userMessage) { update ->
            updateState { current ->
                if (current.contentContext() != owner) current else current.copy(
                    schedule = update.replacement ?: current.schedule,
                    scheduleRefreshing = update.refreshing,
                    scheduleRefreshError = update.refreshError,
                )
            }
        }
    }

    fun cancelHistoryRequests() = watchHistoryCoordinator.refreshState.cancel(historyOperations)

    fun loadHistory(force: Boolean = true) {
        val state = currentState()
        val context = state.contentContext()
        val ready = state.historyAnime is LoadState.Ready
        watchHistoryCoordinator.refreshState.request(
            scope, historyOperations,
            mode = if (force) HistoryRefreshMode.Replace else HistoryRefreshMode.Automatic,
            ready = ready,
            current = { currentState().contentContext() == context },
            canReceive = { currentState().canReceiveSiteHistory },
            onStart = { showCache -> startHistoryRefresh(context, force, showCache) },
        ) { visit ->
            val lease = visit.lease
            val resolution = watchHistoryCoordinator.load(
                plan = visit.plan,
                profileId = context.profileId,
                startRemote = visit::startRemote,
                canUseRemote = { visit.canReceive },
                onCachedSnapshot = { anime ->
                    if (!ready && anime.isNotEmpty()) updateHistoryIfCurrent(lease, context) {
                        it.copy(historyAnime = LoadState.Ready(anime))
                    }
                },
                shouldRetryRemoteFailure = { throwable -> retryHistoryRemoteFailure(lease, context, throwable) },
                onPlaybackHistoryUpdated = { if (lease.isCurrent) onPlaybackHistoryUpdated() },
            ) ?: return@request
            updateHistoryIfCurrent(lease, context) { it.withHistoryResolution(resolution, historyUnavailableMessage) }
        }
    }

    private fun startHistoryRefresh(context: ContentContext, force: Boolean, showCache: Boolean) {
        if (!force && !showCache) return
        updateState { current ->
            if (current.contentContext() != context) current else current.copy(
                historyBrowseRevision = if (force) current.historyBrowseRevision + 1L else current.historyBrowseRevision,
                historyAnime = if (showCache) LoadState.Loading else current.historyAnime,
            )
        }
    }

    fun loadOfflineEntries() {
        updateState { if (it.offlineEntries is LoadState.Ready) it else it.copy(offlineEntries = LoadState.Loading) }
        offlineOperations.launchLatest(scope) { lease ->
            runSuspendCatching(fetchOfflineEntries)
                .onSuccess { entries ->
                    if (lease.isCurrent) {
                        lastInventoryCheckMs = monotonicClockMs()
                        updateState { it.copy(offlineEntries = LoadState.Ready(entries)) }
                    }
                }
                .onFailure { throwable ->
                    if (lease.isCurrent) updateState {
                        it.copy(offlineEntries = LoadState.Error(throwable.userMessage()))
                    }
                }
        }
    }

    private val home = ClientHomeContent(
        catalog = { loadPage(it) },
        schedule = ::loadSchedule,
        history = ::loadHistory,
        downloads = { force, recheck ->
            if (force) loadOfflineEntries() else ensureOfflineEntriesLoaded(recheck)
        },
        offlineHome = { updateState(YummyDroidUiState::withOfflineBrowseHome) },
    )

    fun ensureLoaded(section: BrowseSection) {
        ensureContentContext()
        home.enter(section, currentState().forcedOfflineMode)
    }

    fun reload() {
        val state = currentState()
        home.refresh(state.homeSection, state.forcedOfflineMode)
    }

    fun loadMore() {
        val state = currentState()
        home.more(state.homeSection, state.route == AppRoute.Home, state.forcedOfflineMode)
    }

    fun cancelSearch() = pages.cancelSearch()

    fun clearCaches() {
        offlineOperations.cancel()
        lastInventoryCheckMs = null
        clearBrowseCaches()
        updateState { it.copy(scheduleRefreshing = false, scheduleRefreshError = null) }
    }

    // The local inventory is account-independent and can finish during profile restoration.
    private fun clearBrowseCaches() {
        cacheContext = currentState().contentContext()
        pages.clear()
        scheduleLoader.clear()
        cancelHistoryRequests()
    }

    fun catalogCache(criteria: BrowseCriteria): CatalogRouteCache? =
        pages.cache.find(criteria, currentState().contentContext())?.page

    fun invalidateAccountContent() {
        ensureContentContext()
        pages.invalidateAccountContent()
    }

    fun invalidateAnimeMarks() {
        ensureContentContext()
        pages.invalidateMarks()
        val state = currentState()
        if (state.historyFilters.dependsOnUserMarks) {
            updateState { it.copy(historyBrowseRevision = it.historyBrowseRevision + 1L) }
        }
    }

    fun finishAccountReplay() {
        pages.finishAccountReplay()
    }

    private fun updateHistoryIfCurrent(
        lease: StateOperationLease,
        context: ContentContext,
        transform: (YummyDroidUiState) -> YummyDroidUiState,
    ) {
        if (!lease.isCurrent || currentState().contentContext() != context) return
        updateState { state ->
            if (lease.isCurrent && state.contentContext() == context) transform(state) else state
        }
    }

    private fun retryHistoryRemoteFailure(
        lease: StateOperationLease,
        context: ContentContext,
        throwable: Throwable,
    ): Boolean {
        if (!lease.isCurrent || currentState().contentContext() != context) return true
        return requestCaptchaRetry(throwable) {
            if (lease.isCurrent && currentState().contentContext() == context) loadHistory(force = true)
        }.also { retrying ->
            // The challenge can be dismissed. There is no active history request until retry.
            if (retrying) updateHistoryIfCurrent(lease, context) { state ->
                if (state.historyAnime is LoadState.Ready) state
                else state.copy(historyAnime = LoadState.Error(historyUnavailableMessage()))
            }
        }
    }

    private fun ensureOfflineEntriesLoaded(recheck: Boolean = false) {
        if (offlineOperations.isActive) return
        val checked = lastInventoryCheckMs
        val due = recheck && (checked == null || monotonicClockMs() - checked >= OFFLINE_INVENTORY_RECHECK_MS)
        if (due || currentState().offlineEntries !is LoadState.Ready) loadOfflineEntries()
    }

    private suspend fun <T> runSuspendCatching(block: suspend () -> T): Result<T> {
        return try {
            Result.success(block())
        } catch (throwable: Throwable) {
            if (throwable is CancellationException) throw throwable
            Result.failure(throwable)
        }
    }

}

// Clear the old search before the new profile's first catalog request, including Back destinations.
internal fun YummyDroidUiState.withBrowseProfileTransition(
    previous: YummyDroidUiState,
    storage: SearchHistoryStorage,
): YummyDroidUiState {
    val profileId = auth.profile?.id
    if (profileId == previous.auth.profile?.id && contentSessionRevision == previous.contentSessionRevision) return this
    val restored = ClientBrowseState().restore(storage, profileId, settings.savedBrowseFilters)
    val catalog = restored.catalog.filters
    return copy(
        filters = catalog,
        searchQuery = "",
        searchHistory = emptyList(),
        searchResults = LoadState.Ready(emptyList()),
        searchPaging = PagingUiState(canLoadMore = false),
        historySearchQuery = "",
        historySearchHistory = emptyList(),
        historyFilters = restored.history.filters,
        historyBrowseResult = null,
        navigationBackStack = navigationBackStack.map { it.copy(searchQuery = "", filters = catalog) },
    )
}

private fun YummyDroidUiState.searchOwner(): SearchOwner? =
    if (auth.profile == null && auth.loading) null else SearchOwner(auth.profile?.id, contentSessionRevision)

internal fun YummyDroidUiState.browseState(section: BrowseSection = homeSection) = ClientBrowseState(
    section,
    BrowseCriteria(searchQuery, filters),
    BrowseCriteria(historySearchQuery, historyFilters),
)

internal fun YummyDroidUiState.browseControls(section: BrowseSection = homeSection): BrowseControls =
    browseState(section).controls(route == AppRoute.Home, RecentQueries(searchHistory, historySearchHistory))

private fun YummyDroidUiState.browseLocation() = BrowseLocation(
    state = browseState(),
    atHome = route == AppRoute.Home,
    owner = searchOwner(),
    offline = forcedOfflineMode,
)

// BrowseActionRuntime
internal class BrowseActionRuntime(
    private val scope: CoroutineScope,
    private val searchHistoryStorage: SearchHistoryStorage,
    private val currentState: () -> YummyDroidUiState,
    private val updateState: ((YummyDroidUiState) -> YummyDroidUiState) -> Unit,
    private val browseContentCoordinator: BrowseContentCoordinator,
    private val saveBrowseFilters: (BrowseFilters) -> AppSettings,
    private val offlineUnavailableMessage: () -> String,
    private val showNotice: (String) -> Unit,
) {
    private val session = ClientBrowseSession(
        scope = scope,
        storage = searchHistoryStorage,
        location = { currentState().browseLocation() },
        showHistory = { criteria, filtersChanged ->
            updateState { state ->
                state.copy(
                    historySearchQuery = criteria.query,
                    historyFilters = criteria.filters,
                    homeFocusResetNonce = state.homeFocusResetNonce + if (filtersChanged) 1L else 0L,
                )
            }
        },
        showCatalog = { criteria, filtersChanged ->
            val saved = if (filtersChanged) saveBrowseFilters(criteria.filters) else null
            updateState { state ->
                val home = state.withBrowseSection(BrowseSection.Catalog)
                home.copy(
                    filters = criteria.filters,
                    settings = saved ?: home.settings,
                    searchQuery = criteria.query,
                    searchResults = if (criteria.query.isEmpty()) LoadState.Ready(emptyList()) else LoadState.Loading,
                    searchPaging = PagingUiState(canLoadMore = criteria.query.isNotEmpty()),
                    homeFocusResetNonce = home.homeFocusResetNonce + if (filtersChanged) 1L else 0L,
                )
            }
        },
        requestCatalog = {
            if (currentState().forcedOfflineMode) browseContentCoordinator.reload()
            else browseContentCoordinator.ensureLoaded(BrowseSection.Catalog)
        },
        cancelCatalogSearch = browseContentCoordinator::cancelSearch,
        showOffline = { showNotice(offlineUnavailableMessage()) },
        updateRecents = { owner, transform ->
            updateState { state ->
                if (state.searchOwner() != owner) return@updateState state
                val next = transform(RecentQueries(state.searchHistory, state.historySearchHistory))
                state.copy(searchHistory = next.catalog, historySearchHistory = next.history)
            }
        },
    )

    suspend fun observeSearchProfile(state: StateFlow<YummyDroidUiState>) {
        state.map { it.searchOwner() }.distinctUntilChanged().collect { owner ->
            if (owner != null) session.restoreRecents(owner)
        }
    }

    fun selectBrowseSection(section: BrowseSection) {
        session.select(section) { destination ->
            updateState { it.selectBrowseDestination(destination) }
            browseContentCoordinator.ensureLoaded(destination)
        }
    }

    fun updateSearchQuery(query: String) = session.search(query, submit = false)
    fun submitSearchQuery(query: String) = session.search(query, submit = true)
    fun selectSearchHistoryQuery(query: String) {
        query.trim().takeIf(String::isNotBlank)?.let(::submitSearchQuery)
    }

    fun updateFilters(filters: BrowseFilters) = session.filters(filters)
    fun resetFilters() = session.filters(BrowseFilters(), reset = true)
    fun cancelSearchRequests() = session.cancelSearch()
    fun editSearchHistory(query: String, catalog: Boolean, restoreAt: Int?) =
        session.editRecent(query, catalog, restoreAt)
}

internal val YummyDroidUiState.canReceiveSiteHistory: Boolean
    get() = !forcedOfflineMode && auth.profile != null && historyMode.receive

internal val YummyDroidUiState.canSendSiteProgress: Boolean
    get() = canReceiveSiteHistory && historyMode.send

private fun YummyDroidUiState.withHistoryResolution(
    resolution: WatchHistoryResolution,
    unavailableMessage: () -> String,
): YummyDroidUiState {
    return when (resolution) {
        is WatchHistoryResolution.Failed -> copy(
            historyAnime = LoadState.Error(
                resolution.cause.userMessage().ifBlank(unavailableMessage),
            ),
        )
        is WatchHistoryResolution.Ready -> copy(
            historyAnime = LoadState.Ready(resolution.anime), historyProgress = resolution.progress,
            historyStartedThrough = resolution.startedThrough,
        )
    }
}

private fun YummyDroidUiState.withOfflineBrowseHome(): YummyDroidUiState {
    return copy(
        route = AppRoute.Home,
        homeSection = BrowseSection.Downloads,
        searchQuery = "",
        searchResults = LoadState.Ready(emptyList()),
        searchPaging = PagingUiState(canLoadMore = false),
    )
}
