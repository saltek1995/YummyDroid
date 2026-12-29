package me.yummydroid.app

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import me.yummydroid.app.data.AnimeSort
import me.yummydroid.app.data.AppSettings
import me.yummydroid.app.data.BrowseFilters
import me.yummydroid.app.data.OfflineAnimeEntry
import me.yummydroid.app.data.PreferredQuality
import me.yummydroid.app.data.RepositoryContent
import me.yummydroid.app.data.SearchHistoryStorage
import me.yummydroid.app.data.UserProfile
import org.robolectric.RuntimeEnvironment
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(application = android.app.Application::class, sdk = [35])
class BrowseActionRuntimeTest {
    @Test
    fun profileSearchAndWatchHistoryAreSeparateAndNeverInheritGuestEntries() {
        val storage = SearchHistoryStorage(RuntimeEnvironment.getApplication())
        storage.add("Guest title")
        storage.add("Guest history", catalog = false)
        assertTrue(storage.read(11).isEmpty())
        assertTrue(storage.read(11, catalog = false).isEmpty())
        storage.add("  First   profile  ", profileId = 11)
        storage.add("X", profileId = 11)
        storage.add("X", profileId = 11, catalog = false)
        storage.add("Second profile", profileId = 12)
        storage.remove("first profile", profileId = 12)
        val reopened = SearchHistoryStorage(RuntimeEnvironment.getApplication())
        assertEquals(listOf("First profile"), reopened.read(11))
        assertEquals(listOf("X"), reopened.read(11, catalog = false))
        assertEquals(listOf("Second profile"), reopened.read(12))
        assertEquals(listOf("Guest title"), reopened.read())
        assertEquals(listOf("Guest history"), reopened.read(catalog = false))
    }

    @Test
    fun profileSwitchScrubsQueriesFromBackStackAndRestoresIndependentFilters() {
        val storage = SearchHistoryStorage(RuntimeEnvironment.getApplication())
        val guest = BrowseFilters(genres = setOf("guest"))
        val catalog = BrowseFilters(userMarks = setOf("0"))
        val history = BrowseFilters(
            sort = AnimeSort.Title, sortForward = true, sortExplicitlySelected = true, unfinishedOnly = true,
        )
        storage.saveFilters(11, catalog.copy(unfinishedOnly = true))
        storage.saveFilters(11, history, catalog = false)
        val previous = YummyDroidUiState(
            auth = AuthUiState(profile = UserProfile(12, "Previous", "")),
            settings = AppSettings(savedBrowseFilters = guest),
            searchQuery = "Private title",
            searchHistory = listOf("Private title"),
            historySearchQuery = "Private history",
            historySearchHistory = listOf("Private history"),
            filters = filteredBrowseState(),
            historyFilters = filteredBrowseState(),
            navigationBackStack = listOf(
                NavigationEntry(AppRoute.Home, BrowseSection.Catalog, filteredBrowseState(), "Back query", null),
            ),
        )
        val next = previous.withSignedInProfile(UserProfile(11, "Next", ""))
            .withContentContextTransition(previous).withBrowseProfileTransition(previous, storage)
        assertEquals(catalog, next.filters)
        assertEquals(history, next.historyFilters)
        assertTrue(next.searchQuery.isEmpty() && next.historySearchQuery.isEmpty())
        assertTrue(next.searchHistory.isEmpty() && next.historySearchHistory.isEmpty())
        assertTrue(next.navigationBackStack.all { it.searchQuery.isEmpty() && it.filters == catalog })
        val signedOut = next.withEndedProfileSession(next.settings).withBrowseProfileTransition(next, storage)
        assertEquals(guest, signedOut.filters)
        assertEquals(BrowseFilters(), signedOut.historyFilters)
        assertEquals(catalog, storage.readFilters(11))
    }

    @Test
    fun startupWaitsForIdentityAndDelayedSearchCannotRunAgainstAnotherProfile() = runBlocking {
        val storage = SearchHistoryStorage(RuntimeEnvironment.getApplication())
        storage.add("Guest")
        storage.add("First", profileId = 11)
        storage.add("Watched", profileId = 11, catalog = false)
        storage.add("Second", profileId = 12)
        val state = StateHolder(YummyDroidUiState(auth = AuthUiState(loading = true)))
        val requests = mutableListOf<Pair<String, BrowseFilters>>()
        val scope = CoroutineScope(coroutineContext + SupervisorJob())
        try {
            val submitted = CompletableDeferred<Pair<String, BrowseFilters>>()
            val runtime = actionRuntime(scope, state, submitted, requests, { error("Unexpected filter update") })
            scope.launch(start = CoroutineStart.UNDISPATCHED) { runtime.observeSearchProfile(state.stream) }
            assertTrue(state.value.searchHistory.isEmpty())
            fun switchTo(id: Long) {
                val old = state.value
                state.value = old.withSignedInProfile(UserProfile(id, "User", ""))
                    .withContentContextTransition(old).withBrowseProfileTransition(old, storage)
            }
            switchTo(11)
            withTimeout(5_000) { state.stream.first { it.searchHistory == listOf("First") } }
            assertEquals(listOf("Watched"), state.value.historySearchHistory)
            runtime.submitSearchQuery("Submitted")
            withTimeout(5_000) { submitted.await() }
            runtime.updateSearchQuery("Delayed")
            switchTo(12)
            withTimeout(5_000) { state.stream.first { it.searchHistory == listOf("Second") } }
            delay(450)
            assertEquals(listOf("Submitted"), requests.map { it.first })
            assertEquals(listOf("Submitted", "First"), storage.read(11))
            assertEquals(listOf("Second"), state.value.searchHistory)
            assertTrue(state.value.historySearchHistory.isEmpty())
            assertEquals(listOf("Guest"), storage.read())
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun explicitSubmissionStartsLatestSearchImmediatelyAndCancelsPendingDebounce() = runBlocking {
        val filters = filteredBrowseState()
        val state = StateHolder(YummyDroidUiState(homeSection = BrowseSection.Schedule, filters = filters))
        val requests = mutableListOf<Pair<String, BrowseFilters>>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val runtime = actionRuntime(scope, state, CompletableDeferred(), requests,
                saveBrowseFilters = { error("Search must not save filters") })
            runtime.updateSearchQuery("pending")
            runtime.submitSearchQuery("latest")
            assertEquals("latest", state.value.searchQuery)
            assertEquals(BrowseSection.Catalog, state.value.homeSection)
            assertEquals(listOf("latest" to filters), requests)
            delay(450)
            assertEquals(listOf("latest" to filters), requests)
        } finally { scope.cancel() }
    }

    @Test
    fun queryEditsPreserveFiltersAndSettingsThroughDebouncedSearch() = runBlocking {
        val filters = filteredBrowseState()
        val settings = AppSettings(defaultQuality = PreferredQuality.P720, savedBrowseFilters = filters)
        val state = StateHolder(YummyDroidUiState(filters = filters, settings = settings))
        val capturedRequest = CompletableDeferred<Pair<String, BrowseFilters>>()
        val searchRequests = mutableListOf<Pair<String, BrowseFilters>>()
        var saveBrowseFiltersCalls = 0
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val runtime = actionRuntime(scope, state, capturedRequest, searchRequests,
                saveBrowseFilters = { saveBrowseFiltersCalls += 1; settings })

            runtime.updateSearchQuery("m")
            runtime.updateSearchQuery("mo")

            assertEquals("mo" to filters, withTimeout(2_000) { capturedRequest.await() })
            assertEquals(filters, state.value.filters)
            assertEquals(settings, state.value.settings)
            assertEquals(settings.savedBrowseFilters, state.value.settings.savedBrowseFilters)
            assertEquals(0, saveBrowseFiltersCalls)
            assertEquals(listOf("mo" to filters), searchRequests)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun clearingSearchReloadsCatalogWithTheCurrentFilters() = runBlocking {
        val filters = filteredBrowseState()
        val settings = AppSettings(savedBrowseFilters = filters)
        val state = StateHolder(YummyDroidUiState(searchQuery = "old", filters = filters, settings = settings))
        val catalogRequests = mutableListOf<BrowseFilters>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val runtime = actionRuntime(scope, state, CompletableDeferred(), mutableListOf(),
                saveBrowseFilters = { error("Search must not save filters") }, catalogRequests = catalogRequests)
            runtime.updateSearchQuery("")
            assertEquals(listOf(filters), catalogRequests)
            assertEquals(filters, state.value.filters)
            assertEquals("", state.value.searchQuery)
        } finally { scope.cancel() }
    }

    @Test
    fun editingAndClearingExistingQueryKeepsFiltersAndCancelsPendingSearch() = runBlocking {
        val filters = filteredBrowseState()
        val settings = AppSettings(defaultQuality = PreferredQuality.P720, savedBrowseFilters = filters)
        val state = StateHolder(YummyDroidUiState(searchQuery = "old", filters = filters, settings = settings))
        val capturedRequest = CompletableDeferred<Pair<String, BrowseFilters>>()
        val searchRequests = mutableListOf<Pair<String, BrowseFilters>>()
        var saveBrowseFiltersCalls = 0
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val runtime = actionRuntime(scope, state, capturedRequest, searchRequests,
                saveBrowseFilters = { saveBrowseFiltersCalls += 1; settings })

            runtime.updateSearchQuery("edited")
            runtime.updateSearchQuery("latest")

            assertEquals("latest" to filters, withTimeout(2_000) { capturedRequest.await() })
            runtime.updateSearchQuery("pending")
            runtime.updateSearchQuery("")
            delay(450)

            assertEquals("", state.value.searchQuery)
            assertEquals(filters, state.value.filters)
            assertEquals(settings, state.value.settings)
            assertEquals(0, saveBrowseFiltersCalls)
            assertFalse(state.value.searchPaging.canLoadMore)
            assertEquals(listOf("latest" to filters), searchRequests)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun undoRestoresPreviousPositionForBothHistoryAndCatalog() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val original = listOf("Bleach", "Naruto", "One Piece")
        val state = StateHolder(YummyDroidUiState(homeSection = BrowseSection.History, historySearchHistory = original))
        try {
            val runtime = actionRuntime(scope, state, CompletableDeferred(), mutableListOf(), { error("Unexpected filter update") })
            runtime.editSearchHistory("Naruto", catalog = false, restoreAt = null)
            assertEquals(listOf("Bleach", "One Piece"), state.value.historySearchHistory)
            runtime.editSearchHistory("Naruto", catalog = false, restoreAt = 1)
            assertEquals(original, state.value.historySearchHistory)

            val storage = SearchHistoryStorage(RuntimeEnvironment.getApplication())
            original.reversed().forEach { storage.add(it) }
            storage.remove("Naruto")
            storage.add("Naruto", 1)
            storage.add(" K ")
            assertEquals(original, SearchHistoryStorage(RuntimeEnvironment.getApplication()).read())
        } finally {
            scope.cancel()
        }
    }

    private fun actionRuntime(
        scope: CoroutineScope,
        state: StateHolder,
        capturedRequest: CompletableDeferred<Pair<String, BrowseFilters>>,
        searchRequests: MutableList<Pair<String, BrowseFilters>>,
        saveBrowseFilters: (BrowseFilters) -> AppSettings,
        catalogRequests: MutableList<BrowseFilters> = mutableListOf(),
    ): BrowseActionRuntime {
        val coordinator = BrowseContentCoordinator(
            scope = scope,
            currentState = { state.value },
            updateState = { transform -> state.value = transform(state.value) },
            fetchPage = { request ->
                val query = request.query
                if (query == null) catalogRequests += request.filters else {
                    searchRequests += query to request.filters
                    capturedRequest.complete(query to request.filters)
                }
                RepositoryContent(emptyList())
            },
            fetchSchedule = { emptyList() },
            fetchOfflineEntries = { emptyList<OfflineAnimeEntry>() },
            watchHistoryCoordinator = historyCoordinator(),
            requestCaptchaRetry = { _, _ -> false },
            historyUnavailableMessage = { "History unavailable" },
            monotonicClockMs = { 1_000L },
        )
        return BrowseActionRuntime(
            scope = scope,
            searchHistoryStorage = SearchHistoryStorage(RuntimeEnvironment.getApplication()),
            currentState = { state.value },
            updateState = { transform -> state.value = transform(state.value) },
            browseContentCoordinator = coordinator,
            saveBrowseFilters = saveBrowseFilters,
            offlineUnavailableMessage = { "Offline unavailable" },
            showNotice = {},
        )
    }

    private fun historyCoordinator(): WatchHistoryCoordinator {
        return WatchHistoryCoordinator(
            readProgress = { emptyList() },
            saveProgressIfNewer = {},
            readCachedAnime = { emptyMap() },
            saveCachedAnime = {},
            fetchHistoryPage = { _, _ -> emptyList() },
            fetchAnimeSummary = { error("Unused") },
            ioDispatcher = Dispatchers.Unconfined,
        )
    }

    private fun filteredBrowseState(): BrowseFilters = BrowseFilters(
        sort = AnimeSort.Id,
        sortForward = true,
        statuses = setOf("released"),
        genres = setOf("action", "fantasy"),
    )

    private class StateHolder(initial: YummyDroidUiState) {
        val stream = MutableStateFlow(initial)
        var value: YummyDroidUiState
            get() = stream.value
            set(value) { stream.value = value }
    }
}
