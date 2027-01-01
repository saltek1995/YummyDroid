package me.yummydroid.app

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.job
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import me.yummydroid.app.data.Anime
import me.yummydroid.app.data.RepositoryContent
import me.yummydroid.app.data.BrowseFilters
import me.yummydroid.app.data.OfflineAnimeEntry
import me.yummydroid.app.data.ScheduleAnime
import me.yummydroid.app.data.UserProfile
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class BrowseContentCoordinatorTest {
    @Test
    fun historyReadCompletingAfterSwitchOrLogoutCannotPublishCachedOrFinalTitles() = runBlocking {
        val first = UserProfile(1, "First", "")
        for (next in listOf(UserProfile(2, "Second", ""), null, first)) {
            val state = StateHolder(YummyDroidUiState(auth = AuthUiState(profile = first), historyAnime = LoadState.Loading))
            val progress = watchHistoryProgress(10, 100, updatedAtMs = 100)
            val restored = YummyDroidUiState(auth = AuthUiState(profile = next), contentSessionRevision = 1)
            var reads = 0
            val history = WatchHistoryCoordinator(
                readProgress = {
                    if (++reads > 1) assertEquals(restored, state.value, "The cached snapshot crossed sessions")
                    listOf(progress)
                },
                saveProgressIfNewer = {},
                readCachedAnime = {
                    if (reads == 1) state.value = restored
                    mapOf(10L to anime(10))
                },
                saveCachedAnime = {},
                fetchHistoryPage = { _, _ -> error("The old account should not refresh") },
                fetchAnimeSummary = { anime(it) },
                ioDispatcher = Dispatchers.Unconfined,
            )
            coordinator(this, state, history = history).loadHistory()
            coroutineContext.job.children.toList().joinAll()
            assertEquals(restored, state.value, "The final snapshot crossed sessions")
        }
    }

    @Test
    fun historyCaptchaCannotRetryAfterCancellationOrSessionChange() = runBlocking {
        val first = UserProfile(1, "First", "")
        val state = StateHolder(YummyDroidUiState(auth = AuthUiState(profile = first)))
        var fetches = 0
        var retry: (suspend () -> Unit)? = null
        val history = watchHistoryCoordinator(mutableListOf(), fetchHistoryPage = { _, _ ->
            fetches++
            error("Challenge")
        })
        val coordinator = coordinator(this, state, history = history, captcha = { _, action -> retry = action; true })
        coordinator.loadHistory()
        coroutineContext.job.children.toList().joinAll()
        checkNotNull(retry).invoke()
        coroutineContext.job.children.toList().joinAll()
        assertEquals(2, fetches)
        coordinator.cancelHistoryRequests()
        checkNotNull(retry).invoke()
        coroutineContext.job.children.toList().joinAll()
        assertEquals(2, fetches)
        coordinator.loadHistory()
        coroutineContext.job.children.toList().joinAll()
        assertEquals(3, fetches)
        state.value = state.value.copy(contentSessionRevision = 1)
        val before = state.value
        checkNotNull(retry).invoke()
        coroutineContext.job.children.toList().joinAll()
        assertEquals(3, fetches)
        assertEquals(before, state.value)
    }

    @Test
    fun failedInventoryIsRetriedOnTheNextVisitEvenInsideTheReuseWindow() = runBlocking {
        val state = StateHolder(YummyDroidUiState(homeSection = BrowseSection.Downloads))
        var calls = 0
        val coordinator = coordinator(this, state, monotonicClockMs = { 100L }, fetchOfflineEntries = {
            if (++calls == 2) throw java.io.IOException("storage unavailable")
            emptyList()
        })
        coordinator.ensureLoaded(BrowseSection.Downloads)
        yield()
        assertIs<LoadState.Ready<*>>(state.value.offlineEntries)
        coordinator.reload()
        yield()
        assertEquals("storage unavailable", assertIs<LoadState.Error>(state.value.offlineEntries).message)
        coordinator.ensureLoaded(BrowseSection.Downloads)
        yield()
        assertEquals(LoadState.Ready(emptyList<OfflineAnimeEntry>()), state.value.offlineEntries)
        coordinator.ensureLoaded(BrowseSection.Downloads)
        yield()
        assertEquals(3, calls)
    }

    @Test
    fun rapidDownloadsVisitsReuseInventoryButRefreshAndStorageChangesStillWin() = runBlocking {
        val state = StateHolder(YummyDroidUiState(homeSection = BrowseSection.Downloads))
        val pending = CompletableDeferred<List<OfflineAnimeEntry>>()
        var calls = 0
        var now = 0L
        val coordinator = coordinator(this, state, monotonicClockMs = { now }, fetchOfflineEntries = {
            if (++calls == 1) pending.await() else emptyList()
        })
        coordinator.ensureLoaded(BrowseSection.Downloads)
        yield()
        coordinator.ensureLoaded(BrowseSection.Downloads)
        yield()
        assertEquals(1, calls)
        pending.complete(emptyList())
        yield()
        now = 1_000L
        coordinator.ensureLoaded(BrowseSection.Downloads)
        yield()
        assertEquals(1, calls)
        coordinator.reload()
        yield()
        assertEquals(2, calls)
        coordinator.loadOfflineEntries()
        yield()
        assertEquals(3, calls)
        now += 5_000L
        coordinator.ensureLoaded(BrowseSection.Downloads)
        yield()
        assertEquals(4, calls)
    }

    @Test
    fun offlineStartupReusesInventoryAcrossProfileRestorationAndSectionChanges() = runBlocking {
        val state = StateHolder(YummyDroidUiState(forcedOfflineMode = true, homeSection = BrowseSection.Downloads))
        val pending = CompletableDeferred<List<OfflineAnimeEntry>>()
        var calls = 0
        val coordinator = coordinator(
            this, state,
            fetchCatalog = { _, _, _ -> error("Offline startup must not fetch the catalog") },
            fetchOfflineEntries = {
                calls++
                pending.await()
            },
        )
        coordinator.loadOfflineEntries()
        yield()
        val previous = state.value
        val profile = me.yummydroid.app.data.UserProfile(7L, "profile", "")
        state.value = previous.copy(auth = AuthUiState(profile = profile)).withContentContextTransition(previous)
        coordinator.ensureLoaded(BrowseSection.Downloads)
        coordinator.ensureLoaded(BrowseSection.Catalog)
        yield()
        pending.complete(emptyList())
        yield()
        assertIs<LoadState.Ready<*>>(state.value.offlineEntries)
        coordinator.ensureLoaded(BrowseSection.Downloads)
        yield()
        assertEquals(1, calls)

        coordinator.reload()
        yield()
        assertEquals(2, calls)
    }

    @Test
    fun storageChangeDuringStartupReplacesPendingInventory() = runBlocking {
        val state = StateHolder(YummyDroidUiState(forcedOfflineMode = true))
        val pending = CompletableDeferred<List<OfflineAnimeEntry>>()
        var calls = 0
        val coordinator = coordinator(this, state, fetchOfflineEntries = {
            if (++calls == 1) pending.await() else emptyList()
        })
        coordinator.loadOfflineEntries()
        yield()
        coordinator.loadOfflineEntries()
        yield()
        pending.complete(emptyList())
        yield()
        assertIs<LoadState.Ready<*>>(state.value.offlineEntries)
        assertEquals(2, calls)
    }

    @Test
    fun markChangesPreserveUnfilteredPagesAndPendingRequests() = runBlocking {
        val pending = CompletableDeferred<List<Anime>>()
        val state = StateHolder(YummyDroidUiState(
            searchResults = LoadState.Ready(listOf(anime(8))),
            searchPaging = PagingUiState(nextOffset = 25),
        ))
        val coordinator = coordinator(this, state, fetchCatalog = { _, _, _ -> pending.await() })
        coordinator.ensureLoaded(BrowseSection.Catalog)
        yield()
        coordinator.invalidateAnimeMarks()
        pending.complete(listOf(anime(1)))
        yield()
        assertEquals(listOf(1L), state.value.featured.readyListOrEmpty().map { it.id })
        val cache = coordinator.catalogCache(BrowseCriteria())
        coordinator.invalidateAnimeMarks()
        assertEquals(cache, coordinator.catalogCache(BrowseCriteria()))
        assertEquals(listOf(8L), state.value.searchResults.readyListOrEmpty().map { it.id })
        assertEquals(25, state.value.searchPaging.nextOffset)
    }

    @Test
    fun markChangesInvalidateIncludedAndExcludedMarkFiltersOnly() = runBlocking {
        for (filters in listOf(BrowseFilters(userMarks = setOf("0")), BrowseFilters(excludedUserMarks = setOf("4")))) {
            val history = LoadState.Ready(listOf(anime(9)))
            val state = StateHolder(YummyDroidUiState(filters = filters, historyAnime = history, historyFilters = filters))
            var calls = 0
            val coordinator = coordinator(this, state, fetchCatalog = { _, _, _ -> listOf(anime((++calls).toLong())) })
            coordinator.ensureLoaded(BrowseSection.Catalog)
            yield()
            coordinator.invalidateAnimeMarks()
            yield()
            assertEquals(2, calls)
            assertEquals(listOf(2L), state.value.featured.readyListOrEmpty().map { it.id })
            assertEquals(history, state.value.historyAnime)
            assertEquals(1L, state.value.historyBrowseRevision)
        }
    }

    @Test
    fun replayCancelsStalePagesAndRefreshesTheVisibleCatalogOnce() = runBlocking {
        val filters = BrowseFilters(userMarks = setOf("0"))
        val state = StateHolder(YummyDroidUiState(
            auth = AuthUiState(profile = UserProfile(7L, "profile", "")),
            filters = filters,
        ))
        val stale = CompletableDeferred<List<Anime>>()
        val refreshed = CompletableDeferred<List<Anime>>()
        val offsets = mutableListOf<Int>()
        val coordinator = coordinator(this, state, fetchCatalog = { _, offset, _ ->
            offsets += offset
            when (offsets.size) {
                1 -> (1L..36L).map(::anime)
                2 -> kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) { stale.await() }
                else -> refreshed.await()
            }
        })
        coordinator.ensureLoaded(BrowseSection.Catalog)
        yield()
        val ready = state.value.featured
        coordinator.loadMore()
        yield()
        state.value = state.value.copy(accountEdits = AccountEditState(syncing = true))
        repeat(3) {
            coordinator.invalidateAnimeMarks()
            coordinator.invalidateAccountContent()
            coordinator.ensureLoaded(BrowseSection.Catalog)
            coordinator.loadMore()
            yield()
        }
        stale.complete(listOf(anime(99)))
        yield()
        assertNull(coordinator.catalogCache(BrowseCriteria(filters = filters)))
        assertEquals(ready, state.value.featured)
        assertEquals(listOf(0, 36), offsets)
        state.value = state.value.copy(accountEdits = AccountEditState(loading = false))
        coordinator.finishAccountReplay()
        coordinator.finishAccountReplay()
        coordinator.loadMore()
        yield()
        assertEquals(ready, state.value.featured)
        refreshed.complete(listOf(anime(42)))
        yield()
        assertEquals(listOf(0, 36, 0), offsets)
        assertEquals(listOf(42L), state.value.featured.readyListOrEmpty().map(Anime::id))
    }

    @Test
    fun replayKeepsSearchVisibleAndRefreshesAfterPartialFailure() = runBlocking {
        val ready = LoadState.Ready(listOf(anime(1)))
        val state = StateHolder(YummyDroidUiState(
            auth = AuthUiState(profile = UserProfile(7L, "profile", "")),
            accountEdits = AccountEditState(syncing = true),
            filters = BrowseFilters(excludedUserMarks = setOf("4")),
            searchQuery = "query",
            searchResults = ready,
        ))
        val result = CompletableDeferred<List<Anime>>()
        val queries = mutableListOf<String>()
        val coordinator = coordinator(this, state,
            fetchCatalog = { _, _, _ -> error("Featured page must load only on demand") },
            searchCatalog = { query, _, _, _ -> queries += query; result.await() },
        )
        repeat(3) { coordinator.invalidateAnimeMarks() }
        yield()
        assertEquals(ready, state.value.searchResults)
        assertEquals(emptyList(), queries)
        state.value = state.value.copy(accountEdits = AccountEditState(loading = false, failed = true))
        coordinator.finishAccountReplay()
        yield()
        coordinator.ensureLoaded(BrowseSection.Catalog)
        yield()
        assertEquals(ready, state.value.searchResults)
        result.complete(listOf(anime(2)))
        yield()
        assertEquals(listOf("query"), queries)
        assertEquals(listOf(2L), state.value.searchResults.readyListOrEmpty().map(Anime::id))
    }

    @Test
    fun completedReplayCannotReloadAnotherSessionOrAnInactiveCatalog() = runBlocking {
        for (changeSession in listOf(false, true)) {
            val state = StateHolder(YummyDroidUiState(
                auth = AuthUiState(profile = UserProfile(7L, "profile", "")),
                accountEdits = AccountEditState(syncing = true),
                featured = LoadState.Ready(listOf(anime(1))),
            ))
            var requests = 0
            val coordinator = coordinator(this, state, fetchCatalog = { _, _, _ -> requests++; listOf(anime(2)) })
            coordinator.invalidateAccountContent()
            val old = state.value
            state.value = if (changeSession) old.copy(contentSessionRevision = 1L).withContentContextTransition(old)
                else old.copy(route = AppRoute.Details(1))
            coordinator.finishAccountReplay()
            yield()
            assertEquals(0, requests)
            assertIs<LoadState.Loading>(state.value.featured)
            state.value = state.value.copy(route = AppRoute.Home, accountEdits = AccountEditState(loading = false))
            coordinator.ensureLoaded(BrowseSection.Catalog)
            yield()
            assertEquals(1, requests)
            assertEquals(listOf(2L), state.value.featured.readyListOrEmpty().map(Anime::id))
        }
    }

    @Test
    fun loginDuringCatalogRefreshLoadsTheNewSessionEvenForTheSameProfile() = runBlocking {
        val profile = UserProfile(7L, "profile", "")
        for (prior in listOf(null, profile)) {
            assertCatalogAfterLogin(profile, prior, alreadyLoaded = false)
            assertCatalogAfterLogin(profile, prior, alreadyLoaded = true)
        }
    }

    private suspend fun CoroutineScope.assertCatalogAfterLogin(
        profile: UserProfile,
        prior: UserProfile?,
        alreadyLoaded: Boolean,
    ) {
        val stale = CompletableDeferred<List<Anime>>()
        val state = StateHolder(YummyDroidUiState(auth = AuthUiState(profile = prior)))
        var calls = 0
        val coordinator = coordinator(this, state, fetchCatalog = { _, _, _ ->
            if (++calls == 1) {
                if (alreadyLoaded) listOf(anime(1)) else stale.await()
            } else listOf(anime(2))
        })
        coordinator.invalidateAccountContent()
        yield()
        val previous = state.value
        state.value = previous.withSignedInProfile(profile).withContentContextTransition(previous)
        state.value.ensureRestoredVisibleContent(previous.contentContext(), coordinator::ensureLoaded) {
            error("Login on Home must stay on Home")
        }
        yield()
        stale.complete(listOf(anime(1)))
        yield()
        assertEquals(2, calls)
        assertEquals(listOf(2L), state.value.featured.readyListOrEmpty().map { it.id })
        assertEquals(state.value.contentContext(), coordinator.catalogCache(BrowseCriteria(filters = state.value.filters))?.context)
    }

    @Test
    fun restoringProfileRestartsCatalogWithoutChangingTabsRegardlessOfFirstResponseTiming() = runBlocking {
        for (firstResponseAlreadyLoaded in listOf(false, true)) {
            val pendingGuestResponse = CompletableDeferred<List<Anime>>()
            val state = StateHolder(YummyDroidUiState())
            var calls = 0
            val coordinator = coordinator(this, state, fetchCatalog = { _, _, _ ->
                if (++calls == 1) {
                    if (firstResponseAlreadyLoaded) listOf(anime(1)) else pendingGuestResponse.await()
                } else listOf(anime(2))
            })
            coordinator.ensureLoaded(BrowseSection.Catalog)
            yield()
            val previous = state.value
            val profile = me.yummydroid.app.data.UserProfile(7L, "profile", "")
            state.value = previous.copy(auth = AuthUiState(profile = profile, loading = true))
                .withContentContextTransition(previous)
            // AuthStateRuntime now calls this after applying the cached/server profile.
            coordinator.ensureLoaded(state.value.homeSection)
            yield()
            pendingGuestResponse.complete(listOf(anime(1)))
            yield()
            assertEquals(AppRoute.Home, state.value.route)
            assertEquals(BrowseSection.Catalog, state.value.homeSection)
            assertEquals(listOf(2L), state.value.featured.readyListOrEmpty().map { it.id })
            assertEquals(7L, coordinator.catalogCache(BrowseCriteria(filters = state.value.filters))?.context?.profileId)
            assertEquals(2, calls)

            val cachedState = state.value
            state.value = cachedState.copy(auth = AuthUiState(profile = profile.copy(nickname = "verified")))
                .withContentContextTransition(cachedState)
            coordinator.ensureLoaded(state.value.homeSection)
            yield()
            assertEquals(2, calls) // Server verification must not reload the same account's catalog.
        }
    }

    @Test
    fun guestProfileVerificationKeepsInitialCatalogRequest() = runBlocking {
        val response = CompletableDeferred<List<Anime>>()
        val state = StateHolder(YummyDroidUiState())
        var calls = 0
        val coordinator = coordinator(this, state, fetchCatalog = { _, _, _ -> calls++; response.await() })
        coordinator.ensureLoaded(BrowseSection.Catalog)
        yield()
        coordinator.ensureLoaded(state.value.homeSection)
        coordinator.ensureLoaded(state.value.homeSection)
        response.complete(listOf(anime(1)))
        yield()
        assertEquals(1, calls)
        assertEquals(listOf(1L), state.value.featured.readyListOrEmpty().map { it.id })
    }

    @Test
    fun initialCatalogCompletionIsRetainedAfterLeavingCatalog() = runBlocking {
        for (section in listOf(BrowseSection.Schedule, BrowseSection.Downloads)) for (local in listOf(true, false)) {
            val response = CompletableDeferred<List<Anime>>()
            val state = StateHolder(YummyDroidUiState())
            var calls = 0
            val notices = mutableListOf<CatalogNotice>()
            val coordinator = coordinator(this, state, fetchCatalog = { _, _, _ ->
                calls += 1
                response.await()
            }, offlineFallback = { local }, onCatalogNotice = notices::add)

            coordinator.ensureLoaded(BrowseSection.Catalog)
            yield()
            state.value = state.value.copy(homeSection = section)
            response.complete(listOf(anime(1)))
            yield()
            coordinator.ensureLoaded(BrowseSection.Catalog)
            yield()

            assertEquals(section, state.value.homeSection)
            assertFalse(state.value.forcedOfflineMode)
            assertTrue(notices.isEmpty())
            assertEquals(local, state.value.featuredPaging.savedTitles)
            assertEquals(listOf(1L), state.value.featured.readyListOrEmpty().map(Anime::id))
            assertEquals(1, calls)
        }
    }

    @Test
    fun languageChangeRejectsLateCatalogAndScheduleAndResetsLoadedFlags() = runBlocking {
        val catalogResponse = CompletableDeferred<List<Anime>>()
        val scheduleResponse = CompletableDeferred<List<ScheduleAnime>>()
        val state = StateHolder(YummyDroidUiState())
        var catalogCalls = 0
        var scheduleCalls = 0
        val coordinator = coordinator(this, state,
            fetchCatalog = { _, _, _ -> if (++catalogCalls == 1) catalogResponse.await() else listOf(anime(2)) },
            fetchSchedule = { if (++scheduleCalls == 1) scheduleResponse.await() else listOf(scheduleAnime(2)) },
        )
        coordinator.ensureLoaded(BrowseSection.Catalog)
        coordinator.loadSchedule()
        yield()
        state.value = state.value.copy(settings = state.value.settings.copy(
            contentLanguage = me.yummydroid.app.data.ContentLanguage.entries.first { it != state.value.settings.contentLanguage },
        ))
        catalogResponse.complete(listOf(anime(1)))
        scheduleResponse.complete(listOf(scheduleAnime(1)))
        yield()
        assertIs<LoadState.Loading>(state.value.featured)
        assertIs<LoadState.Loading>(state.value.schedule)
        assertNull(coordinator.catalogCache(BrowseCriteria(filters = state.value.filters)))
        coordinator.ensureLoaded(BrowseSection.Catalog)
        coordinator.ensureLoaded(BrowseSection.Schedule)
        yield()
        assertEquals(listOf(2L), state.value.featured.readyListOrEmpty().map { it.id })
        assertEquals(listOf(2L), state.value.schedule.readyScheduleIds())
        assertEquals(2, catalogCalls)
        assertEquals(2, scheduleCalls)
    }

    @Test
    fun completedCatalogCacheCannotCrossLanguageOrOfflineContexts() = runBlocking {
        val state = StateHolder(YummyDroidUiState())
        var calls = 0
        val coordinator = coordinator(this, state, fetchCatalog = { _, _, _ -> listOf(anime((++calls).toLong())) })
        coordinator.ensureLoaded(BrowseSection.Catalog)
        yield()
        assertEquals(listOf(1L), coordinator.catalogCache(BrowseCriteria(filters = state.value.filters))?.animes?.map { it.id })
        state.value = state.value.copy(forcedOfflineMode = true)
        assertNull(coordinator.catalogCache(BrowseCriteria(filters = state.value.filters)))
        coordinator.ensureLoaded(BrowseSection.Downloads)
        state.value = state.value.copy(forcedOfflineMode = false)
        coordinator.ensureLoaded(BrowseSection.Catalog)
        yield()
        assertEquals(listOf(2L), state.value.featured.readyListOrEmpty().map { it.id })
    }

    @Test
    fun invalidatedSearchCannotBeReusedOnBackOrMarkFeaturedLoaded() = runBlocking {
        val state = StateHolder(YummyDroidUiState(route = AppRoute.Details(10), searchQuery = "query", searchResults = LoadState.Ready(listOf(anime(1)))))
        var catalogCalls = 0
        val coordinator = coordinator(this, state, fetchCatalog = { _, _, _ -> catalogCalls++; listOf(anime(2)) })
        coordinator.invalidateAccountContent()
        assertIs<LoadState.Loading>(state.value.searchResults)
        state.value = state.value.copy(route = AppRoute.Home)
        coordinator.ensureLoaded(BrowseSection.Catalog)
        yield()
        assertEquals(0, catalogCalls)
        state.value = state.value.copy(searchQuery = "")
        coordinator.ensureLoaded(BrowseSection.Catalog)
        yield()
        assertEquals(1, catalogCalls)
        assertEquals(listOf(2L), state.value.featured.readyListOrEmpty().map { it.id })
    }

    @Test
    fun localSearchKeepsQueryAndUnderlyingCatalogAndContinuesWithSavedTitles() = runBlocking {
        val state = StateHolder(YummyDroidUiState(searchQuery = "query", featured = LoadState.Ready(listOf(anime(1)))))
        val notices = mutableListOf<CatalogNotice>()
        val requests = mutableListOf<Pair<Int, Boolean>>()
        var offlineLoads = 0
        val coordinator = coordinator(this, state, offlineFallback = { requests.size == 1 },
            fetchOfflineEntries = { offlineLoads++; emptyList() }, onCatalogNotice = notices::add,
            searchCatalog = { term, filters, offset, limit ->
                assertEquals("query", term)
                requests += offset to filters.offlineOnly
                if (offset == 0) List(limit) { anime(100L + it) } else listOf(anime(200))
            })
        coordinator.ensureLoaded(BrowseSection.Catalog)
        yield()
        coordinator.loadMore()
        yield()
        assertEquals(listOf(0 to false, 36 to true), requests)
        assertEquals(listOf(CatalogNotice.SavedTitles), notices)
        assertEquals(1, offlineLoads)
        assertEquals("query", state.value.searchQuery)
        assertEquals(BrowseSection.Catalog, state.value.homeSection)
        assertFalse(state.value.forcedOfflineMode)
        assertEquals(listOf(anime(1)), state.value.featured.readyListOrEmpty())
        assertEquals(37, state.value.searchResults.readyListOrEmpty().size)
        assertTrue(state.value.searchPaging.savedTitles)
        assertFalse(state.value.searchPaging.canLoadMore)
        assertEquals(state.value.searchPaging, coordinator.catalogCache(BrowseCriteria("query"))?.paging)
    }

    @Test
    fun mutationInvalidatesSuspendedResponseAndReloadsWhenReturningHome() = runBlocking {
        val response = CompletableDeferred<List<Anime>>()
        val state = StateHolder(YummyDroidUiState())
        var calls = 0
        val coordinator = coordinator(this, state, fetchCatalog = { _, _, _ ->
            calls += 1
            if (calls == 1) kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) { response.await() }
            else listOf(anime(2))
        })
        coordinator.ensureLoaded(BrowseSection.Catalog)
        yield()
        state.value = state.value.copy(route = AppRoute.Details(10))
        coordinator.invalidateAccountContent()
        response.complete(listOf(anime(1)))
        yield()
        assertNull(coordinator.catalogCache(BrowseCriteria()))
        assertIs<LoadState.Loading>(state.value.featured)
        state.value = state.value.copy(route = AppRoute.Home)
        coordinator.ensureLoaded(BrowseSection.Catalog)
        yield()
        assertEquals(listOf(2L), state.value.featured.readyListOrEmpty().map { it.id })
        assertEquals(2, calls)
    }

    @Test
    fun localCatalogReusesItsPageUntilRefreshRetriesTheSite() = runBlocking {
        val state = StateHolder(YummyDroidUiState())
        var calls = 0
        val coordinator = coordinator(
            scope = this, state = state, offlineFallback = { calls == 1 },
            fetchCatalog = { _, _, _ -> listOf(anime((++calls).toLong())) },
        )
        coordinator.ensureLoaded(BrowseSection.Catalog)
        yield()
        assertFalse(state.value.forcedOfflineMode)
        assertEquals(BrowseSection.Catalog, state.value.homeSection)
        assertTrue(state.value.featuredPaging.savedTitles)
        assertEquals(listOf(anime(1)), coordinator.catalogCache(BrowseCriteria())?.animes)
        coordinator.ensureLoaded(BrowseSection.Catalog)
        yield()
        assertEquals(1, calls)
        coordinator.reload()
        yield()
        assertEquals(2, calls)
        assertFalse(state.value.featuredPaging.savedTitles)
        assertEquals(listOf(2L), state.value.featured.readyListOrEmpty().map(Anime::id))
    }

    @Test
    fun catalogSuccessUpdatesStateAndRouteCacheFromOneResult() = runBlocking {
        val state = StateHolder(
            YummyDroidUiState(featured = LoadState.Ready(emptyList())),
        )
        val requests = mutableListOf<Triple<BrowseFilters, Int, Int>>()
        val coordinator = coordinator(
            scope = this,
            state = state,
            fetchCatalog = { filters, offset, limit ->
                requests += Triple(filters, offset, limit)
                listOf(anime(1))
            },
        )

        coordinator.ensureLoaded(BrowseSection.Catalog)
        yield()

        assertEquals(listOf(1L), state.value.featured.readyListOrEmpty().map(Anime::id))
        assertEquals(listOf(Triple(BrowseFilters(), 0, 36)), requests)
        assertEquals(
            state.value.featured.readyListOrEmpty(),
            coordinator.catalogCache(BrowseCriteria())?.animes,
        )
    }

    @Test
    fun catalogResultIsIgnoredAfterRequestFiltersBecomeStale() = runBlocking {
        val requestedFilters = BrowseFilters(fromYear = 2026)
        val changedFilters = BrowseFilters(fromYear = 2025)
        val state = StateHolder(
            YummyDroidUiState(
                featured = LoadState.Ready(emptyList()),
                filters = requestedFilters,
            ),
        )
        val coordinator = coordinator(
            scope = this,
            state = state,
            fetchCatalog = { _, _, _ ->
                state.value = state.value.copy(filters = changedFilters)
                listOf(anime(1))
            },
        )

        coordinator.ensureLoaded(BrowseSection.Catalog)
        yield()

        assertEquals(changedFilters, state.value.filters)
        assertEquals(emptyList(), state.value.featured.readyListOrEmpty())
        assertNull(coordinator.catalogCache(BrowseCriteria(filters = requestedFilters)))
    }

    @Test
    fun isolatedConnectivityFailureKeepsCatalogAndOffersRetryWithoutLoadingDownloads() = runBlocking {
        val state = StateHolder(
            YummyDroidUiState(featured = LoadState.Ready(emptyList())),
        )
        var offlineLoads = 0
        val coordinator = coordinator(
            scope = this,
            state = state,
            fetchCatalog = { _, _, _ -> throw java.net.UnknownHostException("offline") },
            fetchOfflineEntries = {
                offlineLoads += 1
                emptyList()
            },
        )

        coordinator.ensureLoaded(BrowseSection.Catalog)
        yield()
        yield()

        assertFalse(state.value.forcedOfflineMode)
        assertEquals(BrowseSection.Catalog, state.value.homeSection)
        assertEquals("offline", assertIs<LoadState.Error>(state.value.featured).message)
        assertEquals(0, offlineLoads)
    }

    @Test
    fun scheduleUsesOneRefreshClockAndKeepsReadyDataDuringTimedRefresh() = runBlocking {
        var nowMs = 1_000L
        var requests = 0
        val state = StateHolder(YummyDroidUiState())
        val coordinator = coordinator(
            scope = this,
            state = state,
            fetchSchedule = {
                requests += 1
                listOf(scheduleAnime(requests.toLong()))
            },
            monotonicClockMs = { nowMs },
            scheduleRefreshIntervalMs = 60_000L,
        )

        coordinator.loadSchedule(force = false)
        yield()
        coordinator.loadSchedule(force = false)
        yield()

        assertEquals(1, requests)
        assertEquals(listOf(1L), state.value.schedule.readyScheduleIds())

        nowMs += 60_001L
        coordinator.loadSchedule(force = false)
        assertIs<LoadState.Ready<List<ScheduleAnime>>>(state.value.schedule)
        yield()

        assertEquals(2, requests)
        assertEquals(listOf(2L), state.value.schedule.readyScheduleIds())
    }

    @Test
    fun manualRefreshRetainsTheScheduleAndRetryReplacesItAfterRemoteCacheInvalidation() = runBlocking {
        val state = StateHolder(YummyDroidUiState(homeSection = BrowseSection.Schedule))
        var calls = 0
        val coordinator = coordinator(this, state, fetchSchedule = {
            if (++calls == 2) error("offline")
            listOf(scheduleAnime(calls.toLong()))
        })
        fun refresh() {
            coordinator.clearCaches()
            state.value = state.value.forManualBrowseRefresh()
            coordinator.reload()
        }
        coordinator.ensureLoaded(BrowseSection.Schedule)
        assertIs<LoadState.Loading>(state.value.schedule)
        assertFalse(state.value.scheduleRefreshing)
        yield()
        val ready = state.value.schedule
        assertEquals(listOf(1L), ready.readyScheduleIds())
        refresh()
        assertTrue(state.value.scheduleRefreshing)
        assertNull(state.value.scheduleRefreshError)
        assertSame(ready, state.value.schedule)
        yield()
        assertFalse(state.value.scheduleRefreshing)
        assertEquals("offline", state.value.scheduleRefreshError)
        assertSame(ready, state.value.schedule)
        refresh()
        assertTrue(state.value.scheduleRefreshing)
        assertNull(state.value.scheduleRefreshError)
        assertSame(ready, state.value.schedule)
        yield()
        assertEquals(listOf(3L), state.value.schedule.readyScheduleIds())
        assertFalse(state.value.scheduleRefreshing)
        assertNull(state.value.scheduleRefreshError)
    }

    @Test
    fun timedFailureIsSilentAndChangingContextDiscardsRetainedFeedbackAndRows() = runBlocking {
        val ready = LoadState.Ready(listOf(scheduleAnime(1)))
        val state = StateHolder(YummyDroidUiState(homeSection = BrowseSection.Schedule, schedule = ready))
        val coordinator = coordinator(this, state, fetchSchedule = { error("offline") })
        coordinator.ensureLoaded(BrowseSection.Schedule)
        yield()
        assertSame(ready, state.value.schedule)
        assertFalse(state.value.scheduleRefreshing)
        assertNull(state.value.scheduleRefreshError)
        coordinator.reload()
        val pending = state.value
        assertTrue(pending.scheduleRefreshing)
        yield()
        val failed = state.value
        assertEquals("offline", failed.scheduleRefreshError)
        for (old in listOf(pending, failed)) {
            for (change in listOf(
                old.copy(contentSessionRevision = old.contentSessionRevision + 1),
                old.copy(forcedOfflineMode = true),
                old.copy(settings = old.settings.copy(
                    contentLanguage = me.yummydroid.app.data.ContentLanguage.entries.first { it != old.settings.contentLanguage },
                )),
            )) {
                val changed = change.withContentContextTransition(old)
                assertIs<LoadState.Loading>(changed.schedule)
                assertFalse(changed.scheduleRefreshing)
                assertNull(changed.scheduleRefreshError)
            }
        }
    }

    @Test
    fun manualCacheResetPreservesOnlyTheActiveCatalogOrSearchAndItsCommittedCursor() {
        val page = LoadState.Ready(listOf(anime(1)))
        val search = LoadState.Ready(listOf(anime(2)))
        val base = YummyDroidUiState(
            featured = page, featuredPaging = PagingUiState(nextOffset = 40, isLoadingMore = true),
            searchResults = search, searchPaging = PagingUiState(nextOffset = 80, error = "old", retainedRefresh = true),
            schedule = LoadState.Ready(listOf(scheduleAnime(3))), scheduleRefreshError = "old",
        )
        val catalog = base.forManualBrowseRefresh()
        assertSame(page, catalog.featured)
        assertEquals(PagingUiState(nextOffset = 40), catalog.featuredPaging)
        assertIs<LoadState.Loading>(catalog.searchResults)
        assertIs<LoadState.Loading>(catalog.schedule)
        assertNull(catalog.scheduleRefreshError)
        val results = base.copy(searchQuery = "query").forManualBrowseRefresh()
        assertSame(search, results.searchResults)
        assertEquals(PagingUiState(nextOffset = 80), results.searchPaging)
        assertIs<LoadState.Loading>(results.featured)
        val title = base.copy(route = AppRoute.Details(1)).forManualBrowseRefresh()
        assertIs<LoadState.Loading>(title.featured)
        assertIs<LoadState.Loading>(title.searchResults)
        assertIs<LoadState.Loading>(title.schedule)
    }

    @Test
    fun newerCatalogResetCancelsOlderRequestWithoutLateOverwrite() = runBlocking {
        val firstResult = CompletableDeferred<List<Anime>>()
        var requests = 0
        val state = StateHolder(
            YummyDroidUiState(featured = LoadState.Ready(emptyList())),
        )
        val coordinator = coordinator(
            scope = this,
            state = state,
            fetchCatalog = { _, _, _ ->
                requests += 1
                if (requests == 1) firstResult.await() else listOf(anime(2))
            },
        )

        coordinator.ensureLoaded(BrowseSection.Catalog)
        yield()
        coordinator.reload()
        yield()
        firstResult.complete(listOf(anime(1)))
        yield()

        assertEquals(2, requests)
        assertEquals(listOf(2L), state.value.featured.readyListOrEmpty().map(Anime::id))
    }

    private fun coordinator(
        scope: CoroutineScope,
        state: StateHolder,
        fetchCatalog: suspend (BrowseFilters, Int, Int) -> List<Anime> = { _, _, _ -> emptyList() },
        offlineFallback: () -> Boolean = { false },
        fetchSchedule: suspend () -> List<ScheduleAnime> = { emptyList() },
        fetchOfflineEntries: suspend () -> List<OfflineAnimeEntry> = { emptyList() },
        monotonicClockMs: () -> Long = { 1_000L },
        scheduleRefreshIntervalMs: Long = BROWSE_REMOTE_REFRESH_INTERVAL_MS,
        history: WatchHistoryCoordinator = historyCoordinator(),
        captcha: (Throwable, suspend () -> Unit) -> Boolean = { _, _ -> false },
        onCatalogNotice: (CatalogNotice) -> Unit = {},
        searchCatalog: suspend (String, BrowseFilters, Int, Int) -> List<Anime> = { _, _, _, _ -> emptyList() },
    ): BrowseContentCoordinator {
        return BrowseContentCoordinator(
            scope = scope,
            currentState = { state.value },
            updateState = { transform -> state.value = transform(state.value) },
            fetchPage = { (query, filters, offset, limit) ->
                val titles = if (query == null) fetchCatalog(filters, offset, limit)
                    else searchCatalog(query, filters, offset, limit)
                RepositoryContent(titles, offlineFallback())
            },
            fetchSchedule = fetchSchedule,
            fetchOfflineEntries = fetchOfflineEntries,
            watchHistoryCoordinator = history,
            requestCaptchaRetry = captcha,
            historyUnavailableMessage = { "History unavailable" },
            monotonicClockMs = monotonicClockMs,
            scheduleRefreshIntervalMs = scheduleRefreshIntervalMs,
            onCatalogNotice = onCatalogNotice,
        )
    }

    private fun historyCoordinator(): WatchHistoryCoordinator {
        return WatchHistoryCoordinator(
            readProgress = { emptyList() },
            saveProgressIfNewer = {},
            readCachedAnime = { emptyMap() },
            saveCachedAnime = {},
            fetchHistoryPage = { _, _ -> emptyList() },
            fetchAnimeSummary = { anime(it) },
            ioDispatcher = Dispatchers.Unconfined,
        )
    }

    private fun anime(id: Long): Anime = hostAnime(id)

    private fun scheduleAnime(id: Long): ScheduleAnime {
        return ScheduleAnime(
            anime = anime(id),
            airedEpisodes = 1,
            totalEpisodes = 1,
            previousEpisodeAtSeconds = 0,
            nextEpisodeAtSeconds = 0,
        )
    }

    private fun LoadState<List<ScheduleAnime>>.readyScheduleIds(): List<Long> {
        return (this as LoadState.Ready).data.map { it.anime.id }
    }

    private class StateHolder(var value: YummyDroidUiState)
}
