package me.yummydroid.app

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.yummydroid.app.data.Anime
import me.yummydroid.app.data.AnimePageCursor
import me.yummydroid.app.data.RepositoryContent
import me.yummydroid.app.data.AppSettings
import me.yummydroid.app.data.BrowseFilters
import me.yummydroid.app.data.OfflineAnimeEntry
import me.yummydroid.app.data.ScheduleAnime
import me.yummydroid.app.data.SearchHistoryStorage
import me.yummydroid.app.data.isValidCatalogQuery

// AnimePagingState
data class PagingUiState(
    val isLoadingMore: Boolean = false,
    val canLoadMore: Boolean = true,
    val error: String? = null,
    val nextOffset: Int? = null,
)

internal fun PagingUiState.canRequestAnimePage(reset: Boolean): Boolean {
    return reset || (!isLoadingMore && canLoadMore)
}

internal fun animePageLoadOffset(items: LoadState<List<Anime>>, reset: Boolean): Int {
    return if (reset) 0 else items.readyListOrEmpty().size
}

internal fun animePageLoadingState(reset: Boolean, canLoadMoreOnReset: Boolean = true): PagingUiState {
    return if (reset) {
        PagingUiState(canLoadMore = canLoadMoreOnReset)
    } else {
        PagingUiState(isLoadingMore = true, error = null)
    }
}

internal fun animePageFailureState(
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

internal data class AnimePageMerge(
    val items: List<Anime>,
    val paging: PagingUiState,
)

internal fun mergeAnimePage(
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

// Coalesce rapid tab visits. Explicit refresh and storage changes bypass this window.
private const val OFFLINE_INVENTORY_RECHECK_MS = 5_000L

// BrowseContentCoordinator
internal data class ScheduleLoadPlan(
    val showLoading: Boolean,
)

internal class BrowseContentCoordinator(
    private val scope: CoroutineScope,
    private val currentState: () -> YummyDroidUiState,
    private val updateState: ((YummyDroidUiState) -> YummyDroidUiState) -> Unit,
    private val fetchCatalog: suspend (BrowseFilters, Int, Int) -> RepositoryContent<List<Anime>>,
    private val searchCatalog: suspend (String, BrowseFilters, Int, Int) -> RepositoryContent<List<Anime>>,
    private val fetchSchedule: suspend () -> List<ScheduleAnime>,
    private val fetchOfflineEntries: suspend () -> List<OfflineAnimeEntry>,
    private val isOfflineConnectivityFailure: (Throwable) -> Boolean,
    private val watchHistoryCoordinator: WatchHistoryCoordinator,
    private val historyOperations: LatestStateOperationCoordinator = LatestStateOperationCoordinator(),
    private val requestCaptchaRetry: (Throwable, suspend () -> Unit) -> Boolean,
    private val historyUnavailableMessage: () -> String,
    private val monotonicClockMs: () -> Long,
    private val pageSize: Int = DEFAULT_PAGE_SIZE,
    private val scheduleRefreshIntervalMs: Long = BROWSE_REMOTE_REFRESH_INTERVAL_MS,
    private val onOfflineFiltersUnavailable: (Boolean) -> Unit = {},
    private val onPlaybackHistoryUpdated: () -> Unit = {},
) {
    private val catalogOperations = LatestStateOperationCoordinator()
    private val searchOperations = LatestStateOperationCoordinator()
    private val scheduleOperations = LatestStateOperationCoordinator()
    private val offlineOperations = LatestStateOperationCoordinator()
    private var lastInventoryCheckMs: Long? = null
    private val catalogPageCache = mutableMapOf<BrowseFilters, CatalogRouteCache>()
    private var catalogCacheInitialized = false
    private var scheduleCacheInitialized = false
    private var scheduleLastRemoteCheckAtMs = 0L
    private var cacheContext = currentState().contentContext()

    private fun ensureContentContext() {
        val context = currentState().contentContext()
        if (cacheContext == context) return
        clearBrowseCaches()
        updateState { it.copy(
            featured = LoadState.Loading, featuredPaging = PagingUiState(),
            searchResults = LoadState.Loading, searchPaging = PagingUiState(),
            schedule = LoadState.Loading,
        ) }
    }

    fun loadCatalog(reset: Boolean = true) {
        ensureContentContext()
        val state = currentState()
        val context = state.contentContext()
        val request = animePageRequest(
            items = state.featured,
            paging = state.featuredPaging,
            reset = reset,
        ) ?: return

        if (reset) {
            catalogCacheInitialized = true
            catalogOperations.cancel()
        }
        updateState { it.withCatalogPageLoading(reset = reset, request = request) }
        catalogOperations.launchLatest(scope) { lease ->
            val filters = currentState().filters
            runSuspendCatching { fetchCatalog(filters, request.offset, pageSize) }
                .onSuccess { anime ->
                    if (lease.isCurrent && currentState().contentContext() == context) applyCatalogSuccess(filters, anime, reset)
                }
                .onFailure { throwable ->
                    if (lease.isCurrent && currentState().contentContext() == context) applyCatalogFailure(filters, throwable, reset)
                }
        }
    }

    fun search(query: String, reset: Boolean = true) {
        ensureContentContext()
        val state = currentState()
        val context = state.contentContext()
        val request = searchPageRequest(state, query, reset) ?: return

        if (reset) searchOperations.cancel()
        updateState { it.withSearchPageLoading(reset = reset, request = request) }
        searchOperations.launchLatest(scope) { lease ->
            val filters = currentState().filters
            runSuspendCatching { searchCatalog(query, filters, request.offset, pageSize) }
                .onSuccess { anime -> applySearchSuccess(lease, context, query, filters, reset, anime) }
                .onFailure { throwable -> applySearchFailure(lease, context, query, filters, reset, throwable) }
        }
    }

    fun loadSchedule(force: Boolean = true) {
        ensureContentContext()
        val state = currentState()
        val context = state.contentContext()
        if (state.forcedOfflineMode) {
            scheduleOperations.cancel()
            updateState { it.copy(schedule = LoadState.Ready(emptyList())) }
            return
        }
        val plan = scheduleLoadPlan(
            force = force,
            cacheInitialized = scheduleCacheInitialized,
            hasReadySchedule = state.schedule is LoadState.Ready,
            loadActive = scheduleOperations.isActive,
            refreshDue = scheduleRefreshDue(),
        ) ?: return

        scheduleCacheInitialized = true
        if (plan.showLoading) updateState { it.copy(schedule = LoadState.Loading) }
        scheduleOperations.launchLatest(scope) { lease ->
            scheduleLastRemoteCheckAtMs = monotonicClockMs()
            runSuspendCatching(fetchSchedule)
                .onSuccess { schedule -> applyScheduleSuccess(lease, context, schedule) }
                .onFailure { throwable -> applyScheduleFailure(lease, context, plan, throwable) }
        }
    }

    fun loadHistory(force: Boolean = true) {
        if (force) updateState { it.copy(historyBrowseRevision = it.historyBrowseRevision + 1L) }
        val state = currentState()
        val context = state.contentContext()
        val plan = watchHistoryCoordinator.beginRefresh(
            force = force,
            hasReadyHistory = state.historyAnime is LoadState.Ready,
            canUseRemote = state.canUseRemoteAccountData(),
            loadActive = historyOperations.isActive,
        ) ?: return

        val showCache = plan.showCachedSnapshot && state.historyAnime !is LoadState.Ready
        if (showCache) updateState { it.copy(historyAnime = LoadState.Loading) }
        historyOperations.launchLatest(scope) { lease ->
            val resolution = watchHistoryCoordinator.load(
                plan = plan,
                profileId = state.auth.profile?.id,
                canUseRemote = {
                    lease.isCurrent && currentState().contentContext() == context && currentState().canUseRemoteAccountData()
                },
                onCachedSnapshot = { anime -> if (showCache && anime.isNotEmpty()) publishCachedHistorySnapshot(lease, anime) },
                shouldRetryRemoteFailure = { throwable -> retryHistoryRemoteFailure(lease, throwable) },
                onPlaybackHistoryUpdated = { publishPlaybackHistoryUpdate(lease, context) },
            ) ?: return@launchLatest
            if (!lease.isCurrent) return@launchLatest
            updateState { state -> state.withHistoryResolution(resolution, historyUnavailableMessage) }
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

    fun ensureLoaded(section: BrowseSection) {
        ensureContentContext()
        if (currentState().forcedOfflineMode) {
            ensureOfflineEntriesLoaded()
            return
        }
        when (section) {
            BrowseSection.Catalog -> ensureCatalogLoaded()
            BrowseSection.Schedule -> loadSchedule(force = false)
            BrowseSection.History -> loadHistory(force = false)
            BrowseSection.Downloads -> ensureOfflineEntriesLoaded(recheck = true)
        }
    }

    fun reload() {
        val state = currentState()
        if (state.forcedOfflineMode) {
            updateState(YummyDroidUiState::withOfflineBrowseHome)
            loadOfflineEntries()
            return
        }
        when (state.homeSection) {
            BrowseSection.Catalog -> {
                if (state.searchQuery.isEmpty()) loadCatalog(reset = true) else search(state.searchQuery, reset = true)
            }
            BrowseSection.Schedule -> loadSchedule(force = true)
            BrowseSection.History -> loadHistory(force = true)
            BrowseSection.Downloads -> loadOfflineEntries()
        }
    }

    fun loadMore() {
        val state = currentState()
        if (state.route != AppRoute.Home || state.homeSection != BrowseSection.Catalog) return
        if (state.searchQuery.isEmpty()) loadCatalog(reset = false) else search(state.searchQuery, reset = false)
    }

    fun cancelSearch() {
        searchOperations.cancel()
    }

    fun clearCaches() {
        offlineOperations.cancel()
        lastInventoryCheckMs = null
        clearBrowseCaches()
    }

    // The local inventory is account-independent and can finish during profile restoration.
    private fun clearBrowseCaches() {
        cacheContext = currentState().contentContext()
        catalogOperations.cancel()
        searchOperations.cancel()
        scheduleOperations.cancel()
        historyOperations.cancel()
        catalogPageCache.clear()
        catalogCacheInitialized = false
        scheduleCacheInitialized = false
        scheduleLastRemoteCheckAtMs = 0L
        watchHistoryCoordinator.resetRefreshState()
    }

    fun catalogCache(filters: BrowseFilters): CatalogRouteCache? {
        return catalogPageCache[filters]?.takeIf { it.context == currentState().contentContext() }
    }

    fun invalidateAccountContent() {
        catalogOperations.cancel()
        searchOperations.cancel()
        catalogPageCache.clear()
        catalogCacheInitialized = false
        updateState { it.copy(
            featured = LoadState.Loading, featuredPaging = PagingUiState(),
            searchResults = LoadState.Loading, searchPaging = PagingUiState(),
        ) }
        val state = currentState()
        if (state.route == AppRoute.Home && state.homeSection == BrowseSection.Catalog && !state.forcedOfflineMode) reload()
    }

    fun invalidateAnimeMarks() {
        catalogPageCache.keys.removeAll { it.dependsOnUserMarks }
        val state = currentState()
        if (state.historyFilters.dependsOnUserMarks) {
            updateState { it.copy(historyBrowseRevision = it.historyBrowseRevision + 1L) }
        }
        if (!state.filters.dependsOnUserMarks) return
        catalogOperations.cancel()
        searchOperations.cancel()
        catalogCacheInitialized = false
        updateState { it.copy(
            featured = LoadState.Loading, featuredPaging = PagingUiState(),
            searchResults = LoadState.Loading, searchPaging = PagingUiState(),
        ) }
        if (state.route == AppRoute.Home && state.homeSection == BrowseSection.Catalog && !state.forcedOfflineMode) reload()
    }

    private fun applyCatalogSuccess(filters: BrowseFilters, anime: RepositoryContent<List<Anime>>, reset: Boolean) {
        val forcedOfflineMode = anime.offlineFallback
        val wasOffline = currentState().forcedOfflineMode
        var cacheUpdate: CatalogRouteCache? = null
        updateState { state ->
            val update = reduceCatalogPageSuccess(
                state = state,
                requestedFilters = filters,
                incoming = anime.value,
                reset = reset,
                pageSize = pageSize,
                forcedOfflineMode = forcedOfflineMode,
                cursor = anime.page,
            )
            cacheUpdate = update?.cache
            update?.state ?: state
        }
        cacheUpdate?.let { catalogPageCache[filters] = it }
        if (cacheUpdate != null) {
            if (forcedOfflineMode && !wasOffline) {
                onOfflineFiltersUnavailable(true)
                loadOfflineEntries()
            } else if (reset && anime.unsupportedOfflineFilters.isNotEmpty()) onOfflineFiltersUnavailable(false)
        }
    }

    private fun applyCatalogFailure(filters: BrowseFilters, throwable: Throwable, reset: Boolean) {
        val offlineFailure = isOfflineConnectivityFailure(throwable)
        updateState { state ->
            reduceCatalogPageFailure(
                state = state,
                requestedFilters = filters,
                reset = reset,
                offlineFailure = offlineFailure,
                error = throwable.userMessage(),
            )
        }
        if (offlineFailure) {
            if (currentState().forcedOfflineMode) onOfflineFiltersUnavailable(true)
            loadOfflineEntries()
        }
    }

    private fun searchPageRequest(state: YummyDroidUiState, query: String, reset: Boolean): AnimePageRequest? {
        return animePageRequest(
            items = state.searchResults,
            paging = state.searchPaging,
            reset = reset,
            canLoadMoreOnReset = query.isNotEmpty(),
        )
    }

    private fun applySearchSuccess(
        lease: StateOperationLease,
        context: ContentContext,
        query: String,
        filters: BrowseFilters,
        reset: Boolean,
        anime: RepositoryContent<List<Anime>>,
    ) {
        if (!lease.isCurrent || currentState().contentContext() != context) return
        val forcedOfflineMode = anime.offlineFallback
        val wasOffline = currentState().forcedOfflineMode
        val accepted = currentState().acceptsSearchPage(query, filters)
        updateState { state -> reduceSearchPageSuccess(state, query, filters, anime.value, reset, pageSize, forcedOfflineMode, anime.page) }
        if (!accepted) return
        if (forcedOfflineMode && !wasOffline) {
            onOfflineFiltersUnavailable(true)
            loadOfflineEntries()
        } else if (reset && anime.unsupportedOfflineFilters.isNotEmpty()) onOfflineFiltersUnavailable(false)
    }

    private fun applySearchFailure(
        lease: StateOperationLease,
        context: ContentContext,
        query: String,
        filters: BrowseFilters,
        reset: Boolean,
        throwable: Throwable,
    ) {
        if (!lease.isCurrent || currentState().contentContext() != context) return
        updateState { state -> reduceSearchPageFailure(state, query, filters, reset, throwable.userMessage()) }
    }

    private fun applyScheduleSuccess(lease: StateOperationLease, context: ContentContext, schedule: List<ScheduleAnime>) {
        if (lease.isCurrent && currentState().contentContext() == context) updateState { it.copy(schedule = LoadState.Ready(schedule)) }
    }

    private fun applyScheduleFailure(lease: StateOperationLease, context: ContentContext, plan: ScheduleLoadPlan, throwable: Throwable) {
        if (!lease.isCurrent || currentState().contentContext() != context) return
        updateState { current ->
            if (!plan.showLoading && current.schedule is LoadState.Ready) current
            else current.copy(schedule = LoadState.Error(throwable.userMessage()))
        }
    }

    private fun publishCachedHistorySnapshot(lease: StateOperationLease, anime: List<Anime>) {
        if (lease.isCurrent) updateState { it.copy(historyAnime = LoadState.Ready(anime)) }
    }

    private fun retryHistoryRemoteFailure(lease: StateOperationLease, throwable: Throwable): Boolean {
        return lease.isCurrent && requestCaptchaRetry(throwable) { loadHistory(force = true) }.also { retrying ->
            // The challenge can be dismissed. There is no active history request until retry.
            if (retrying) updateState { state ->
                if (state.historyAnime is LoadState.Ready) state
                else state.copy(historyAnime = LoadState.Error(historyUnavailableMessage()))
            }
        }
    }

    private fun publishPlaybackHistoryUpdate(lease: StateOperationLease, context: ContentContext) {
        if (lease.isCurrent && currentState().contentContext() == context) onPlaybackHistoryUpdated()
    }

    private fun ensureOfflineEntriesLoaded(recheck: Boolean = false) {
        if (offlineOperations.isActive) return
        val checked = lastInventoryCheckMs
        val due = recheck && (checked == null || monotonicClockMs() - checked >= OFFLINE_INVENTORY_RECHECK_MS)
        if (due || currentState().offlineEntries !is LoadState.Ready) loadOfflineEntries()
    }

    private fun ensureCatalogLoaded() {
        val query = currentState().searchQuery
        if (query.isEmpty()) {
            if (!catalogCacheInitialized || (currentState().featured == LoadState.Loading && !catalogOperations.isActive)) loadCatalog(reset = true)
        } else if (!catalogCacheInitialized || (currentState().searchResults == LoadState.Loading && !searchOperations.isActive)) {
            search(query, reset = true)
        }
    }

    private fun scheduleRefreshDue(): Boolean {
        return scheduleLastRemoteCheckAtMs == 0L ||
            monotonicClockMs() - scheduleLastRemoteCheckAtMs >= scheduleRefreshIntervalMs
    }

    private suspend fun <T> runSuspendCatching(block: suspend () -> T): Result<T> {
        return try {
            Result.success(block())
        } catch (throwable: Throwable) {
            if (throwable is CancellationException) throw throwable
            Result.failure(throwable)
        }
    }

    private companion object {
        const val DEFAULT_PAGE_SIZE = 36
    }
}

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
    private var searchDebounceJob: Job? = null
    private val searchHistoryOperations = SerialStateOperationCoordinator()

    fun restoreSearchHistory() {
        searchHistoryOperations.launch(scope) {
            val history = withContext(Dispatchers.IO) { searchHistoryStorage.read() }
            updateState { it.copy(searchHistory = history) }
        }
    }

    fun updateSearchQuery(query: String) {
        updateSearchQuery(query, submitImmediately = false)
    }

    private fun updateSearchQuery(query: String, submitImmediately: Boolean) {
        if (currentState().homeSection == BrowseSection.History && currentState().route == AppRoute.Home) {
            updateState { it.copy(historySearchQuery = query) }
            return
        }
        if (currentState().forcedOfflineMode) {
            showNotice(offlineUnavailableMessage())
            return
        }
        if (!isValidCatalogQuery(query)) return
        updateState { current ->
            current.copy(
                route = AppRoute.Home,
                navigationBackStack = current.navigationStackAfterOptionalPush(current.shouldPushHomeMutation()),
                homeSection = BrowseSection.Catalog,
                searchQuery = query,
                searchResults = if (query.isEmpty()) LoadState.Ready(emptyList()) else LoadState.Loading,
                searchPaging = PagingUiState(canLoadMore = query.isNotEmpty()),
            )
        }

        searchDebounceJob?.cancel()
        browseContentCoordinator.cancelSearch()
        if (query.isEmpty()) {
            // Filters may have changed while searching; the previous featured
            // page can belong to a different filter combination.
            browseContentCoordinator.loadCatalog(reset = true)
            return
        }

        if (submitImmediately) {
            browseContentCoordinator.search(query, reset = true)
        } else {
            searchDebounceJob = scope.launchAfterSearchDebounce {
                browseContentCoordinator.search(query, reset = true)
            }
        }
    }

    fun submitSearchQuery(query: String) {
        updateSearchQuery(query, submitImmediately = true)
        recordSearchHistory(query)
    }

    fun selectSearchHistoryQuery(query: String) {
        val normalizedQuery = query.trim()
        if (normalizedQuery.isBlank()) return
        submitSearchQuery(normalizedQuery)
    }

    fun updateFilters(filters: BrowseFilters) {
        if (currentState().homeSection == BrowseSection.History && currentState().route == AppRoute.Home) {
            updateState { it.copy(historyFilters = filters, homeFocusResetNonce = it.homeFocusResetNonce + 1L) }
            return
        }
        if (currentState().forcedOfflineMode) {
            showNotice(offlineUnavailableMessage())
            return
        }
        applyBrowseFilters(filters)
    }

    fun resetFilters() {
        if (currentState().homeSection == BrowseSection.History && currentState().route == AppRoute.Home) {
            updateFilters(BrowseFilters())
            return
        }
        applyBrowseFilters(BrowseFilters())
    }

    fun cancelSearchRequests() {
        searchDebounceJob?.cancel()
        browseContentCoordinator.cancelSearch()
    }

    fun openLibraryFilter() {
        if (currentState().forcedOfflineMode) {
            showNotice(offlineUnavailableMessage())
            return
        }
        if (currentState().auth.profile == null) return
        val filters = BrowseFilters(userMarks = ALL_USER_MARK_FILTERS)
        val updatedSettings = saveBrowseFilters(filters)
        updateState { state ->
            state.withCatalogFilters(
                filters = filters,
                settings = updatedSettings,
                navigationBackStack = state.navigationStackAfterOptionalPush(state.shouldPushHomeMutation()),
            )
        }
        browseContentCoordinator.loadCatalog(reset = true)
    }

    fun editSearchHistory(query: String, catalog: Boolean, restoreAt: Int?) {
        if (!catalog) {
            updateState { state ->
                val entries = state.historySearchHistory.filterNot { it.equals(query, ignoreCase = true) }.toMutableList()
                if (restoreAt != null) entries.add(restoreAt.coerceIn(0, entries.size), query)
                state.copy(historySearchHistory = entries.take(8))
            }
            return
        }
        searchHistoryOperations.launch(scope) {
            val history = withContext(Dispatchers.IO) {
                if (restoreAt != null) searchHistoryStorage.add(query, restoreAt) else searchHistoryStorage.remove(query)
            }
            updateState { it.copy(searchHistory = history) }
        }
    }

    private fun recordSearchHistory(query: String) {
        if (currentState().homeSection == BrowseSection.History && currentState().route == AppRoute.Home) {
            val normalized = query.trim()
            if (normalized.isNotBlank()) updateState { state ->
                state.copy(historySearchHistory = (listOf(normalized) + state.historySearchHistory)
                    .distinctBy { it.lowercase(java.util.Locale.ROOT) }.take(8))
            }
            return
        }
        if (currentState().forcedOfflineMode) return
        searchHistoryOperations.launch(scope) {
            val history = withContext(Dispatchers.IO) { searchHistoryStorage.add(query) }
            updateState { it.copy(searchHistory = history) }
        }
    }

    private fun applyBrowseFilters(filters: BrowseFilters) {
        val updatedSettings = saveBrowseFilters(filters)
        updateState { state ->
            state.copy(
                filters = filters,
                settings = updatedSettings,
                route = AppRoute.Home,
                navigationBackStack = state.navigationStackAfterOptionalPush(state.shouldPushHomeMutation()),
                homeSection = BrowseSection.Catalog,
                homeFocusResetNonce = state.homeFocusResetNonce + 1L,
            )
        }
        browseContentCoordinator.reload()
    }

    private fun CoroutineScope.launchAfterSearchDebounce(block: suspend () -> Unit): Job {
        return launch {
            delay(SEARCH_DEBOUNCE_MS)
            block()
        }
    }

    private companion object {
        const val SEARCH_DEBOUNCE_MS = 350L
        val ALL_USER_MARK_FILTERS = setOf("0", "1", "2", "3", "4", "5")
    }
}

internal fun scheduleLoadPlan(
    force: Boolean,
    cacheInitialized: Boolean,
    hasReadySchedule: Boolean,
    loadActive: Boolean,
    refreshDue: Boolean,
): ScheduleLoadPlan? {
    if (loadActive && !force) return null
    val showLoading = scheduleLoadingRequired(force, cacheInitialized, hasReadySchedule)
    if (showLoading) return ScheduleLoadPlan(showLoading = true)
    return ScheduleLoadPlan(showLoading = false).takeIf { refreshDue }
}

private fun scheduleLoadingRequired(
    force: Boolean,
    cacheInitialized: Boolean,
    hasReadySchedule: Boolean,
): Boolean = force || !cacheInitialized || !hasReadySchedule

private fun YummyDroidUiState.canUseRemoteAccountData(): Boolean {
    return !forcedOfflineMode && auth.profile != null
}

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
        is WatchHistoryResolution.Ready -> copy(historyAnime = LoadState.Ready(resolution.anime), historyProgress = resolution.progress)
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

// BrowsePagingReducer
internal data class AnimePageRequest(
    val offset: Int,
    val loadingPaging: PagingUiState,
)

internal data class CatalogPageUpdate(
    val state: YummyDroidUiState,
    val cache: CatalogRouteCache,
)

internal fun animePageRequest(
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
        ).copy(nextOffset = if (reset) null else paging.nextOffset),
    )
}

internal fun YummyDroidUiState.withCatalogPageLoading(
    reset: Boolean,
    request: AnimePageRequest,
): YummyDroidUiState {
    return if (reset) {
        copy(
            featured = LoadState.Loading,
            featuredPaging = request.loadingPaging,
        )
    } else {
        copy(featuredPaging = request.loadingPaging)
    }
}

internal fun YummyDroidUiState.withSearchPageLoading(
    reset: Boolean,
    request: AnimePageRequest,
): YummyDroidUiState {
    return if (reset) {
        copy(
            searchResults = LoadState.Loading,
            searchPaging = request.loadingPaging,
        )
    } else {
        copy(searchPaging = request.loadingPaging)
    }
}

internal fun reduceCatalogPageSuccess(
    state: YummyDroidUiState,
    requestedFilters: BrowseFilters,
    incoming: List<Anime>,
    reset: Boolean,
    pageSize: Int,
    forcedOfflineMode: Boolean,
    cursor: AnimePageCursor? = null,
): CatalogPageUpdate? {
    if (!state.acceptsCatalogPage(requestedFilters, allowInactiveCatalog = forcedOfflineMode)) return null

    val page = mergeAnimePage(
        existing = state.featured.readyListOrEmpty(),
        incoming = incoming,
        reset = reset,
        pageSize = pageSize,
        cursor = cursor,
    )
    val cache = CatalogRouteCache(
        animes = page.items,
        paging = page.paging,
        context = state.contentContext().copy(offline = state.forcedOfflineMode || forcedOfflineMode),
    )
    return CatalogPageUpdate(
        state = state.copy(
            featured = LoadState.Ready(page.items),
            forcedOfflineMode = state.forcedOfflineMode || forcedOfflineMode,
            homeSection = if (forcedOfflineMode) BrowseSection.Downloads else state.homeSection,
            searchQuery = if (forcedOfflineMode) "" else state.searchQuery,
            searchResults = if (forcedOfflineMode) LoadState.Ready(emptyList()) else state.searchResults,
            searchPaging = if (forcedOfflineMode) PagingUiState(canLoadMore = false) else state.searchPaging,
            featuredPaging = page.paging,
        ),
        cache = cache,
    )
}

internal fun reduceCatalogPageFailure(
    state: YummyDroidUiState,
    requestedFilters: BrowseFilters,
    reset: Boolean,
    offlineFailure: Boolean,
    error: String,
): YummyDroidUiState {
    if (!state.acceptsCatalogPage(requestedFilters, allowInactiveCatalog = offlineFailure)) return state
    if (reset && offlineFailure) {
        return state.copy(
            featured = LoadState.Ready(emptyList()),
            forcedOfflineMode = true,
            homeSection = BrowseSection.Downloads,
            searchQuery = "",
            searchResults = LoadState.Ready(emptyList()),
            searchPaging = PagingUiState(canLoadMore = false),
            featuredPaging = PagingUiState(canLoadMore = false),
        )
    }
    if (reset) {
        return state.copy(
            featured = LoadState.Error(error),
            featuredPaging = animePageFailureState(
                currentPaging = state.featuredPaging,
                reset = true,
                error = error,
            ),
        )
    }
    return state.copy(
        featuredPaging = animePageFailureState(
            currentPaging = state.featuredPaging,
            reset = false,
            error = error,
        ),
    )
}

internal fun reduceSearchPageSuccess(
    state: YummyDroidUiState,
    query: String,
    requestedFilters: BrowseFilters,
    incoming: List<Anime>,
    reset: Boolean,
    pageSize: Int,
    forcedOfflineMode: Boolean,
    cursor: AnimePageCursor? = null,
): YummyDroidUiState {
    if (!state.acceptsSearchPage(query, requestedFilters)) return state
    val page = mergeAnimePage(
        existing = state.searchResults.readyListOrEmpty(),
        incoming = incoming,
        reset = reset,
        pageSize = pageSize,
        cursor = cursor,
    )
    return state.copy(
        searchResults = LoadState.Ready(page.items),
        forcedOfflineMode = state.forcedOfflineMode || forcedOfflineMode,
        searchPaging = page.paging,
    )
}

internal fun reduceSearchPageFailure(
    state: YummyDroidUiState,
    query: String,
    requestedFilters: BrowseFilters,
    reset: Boolean,
    error: String,
): YummyDroidUiState {
    if (!state.acceptsSearchPage(query, requestedFilters)) return state
    return if (reset) {
        state.copy(
            searchResults = LoadState.Error(error),
            searchPaging = animePageFailureState(
                currentPaging = state.searchPaging,
                reset = true,
                error = error,
            ),
        )
    } else {
        state.copy(
            searchPaging = animePageFailureState(
                currentPaging = state.searchPaging,
                reset = false,
                error = error,
            ),
        )
    }
}

private fun YummyDroidUiState.acceptsCatalogPage(
    requestedFilters: BrowseFilters,
    allowInactiveCatalog: Boolean,
): Boolean {
    if (filters != requestedFilters) return false
    // Normal completions update retained content even while another section or Details is visible.
    if (!allowInactiveCatalog) return true
    // Entering offline mode may redirect Home; it must not interrupt an unrelated route/search.
    if (route != AppRoute.Home) return false
    if (searchQuery.isNotEmpty()) return false
    return homeSection == BrowseSection.Catalog || allowInactiveCatalog
}

private fun YummyDroidUiState.acceptsSearchPage(
    query: String,
    requestedFilters: BrowseFilters,
): Boolean {
    return searchQuery == query && filters == requestedFilters
}
