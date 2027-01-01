package me.yummydroid.app

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertSame
import kotlin.test.assertTrue
import me.yummydroid.app.data.BrowseFilters
import me.yummydroid.app.data.PlaybackProgress
import me.yummydroid.app.data.PreferredQuality
import me.yummydroid.app.data.UserProfile
import me.yummydroid.app.data.VideoVariant

class AppNavigationReducerTest {
    @Test
    fun cachedRevisitAndRefreshKeepTheSameDataAndVisitThroughBack() {
        val cached = cachedTitleRoute(null, null, listOf(video(animeId = 10)))
        val branch = YummyDroidUiState().screenPath().openTitle(10).openTitle(20).openTitle(10)
        val state = YummyDroidUiState().withDetailsRouteCache(
            AppRoute.Details(10), branch.parents, cached, titleVisit = branch.current.titleVisit,
        )
        assertSame(cached.details, state.details)
        assertEquals(1, state.titleVisit)
        assertEquals(branch.current, state.screenPath().openTitle(10).current)
        val next = state.screenPath().openTitle(30)
        val restored = backNavigationTransition(
            state.copy(route = next.current.route, navigationBackStack = next.parents, titleVisit = next.current.titleVisit),
            { null }, { cached },
        )
        assertEquals(1, restored.state.titleVisit)
        assertEquals(listOf(NavigationEffect.OpenAnime(10)), restored.effects)
        assertSame(cached.details, restored.state.withDetailsRouteCache(
            AppRoute.Details(10), restored.state.navigationBackStack, cached,
        ).details)
    }

    @Test
    fun newSingleAndBatchDownloadsOpenTheQueueAndRetainTheDetailsRoute() {
        val details = YummyDroidUiState(route = AppRoute.Details(10), homeSection = BrowseSection.History)
        for (videoId in listOf(42L, null)) {
            val started = details.withStartedDownload(videoId, "Added")
            assertEquals(AppRoute.Home, started.route)
            assertEquals(BrowseSection.Downloads, started.homeSection)
            assertEquals(details.route, started.navigationBackStack.last().route)
            assertEquals(details.homeSection, started.navigationBackStack.last().homeSection)
            assertTrue(started.offlineDownload.isRunning)
            assertEquals(videoId, started.offlineDownload.videoId)
            assertEquals(1L, started.offlineDownload.startNonce)
            val next = started.withStartedDownload(videoId, "Added")
            assertEquals(started.navigationBackStack, next.navigationBackStack)
            assertEquals(2L, next.offlineDownload.startNonce)
        }
    }

    @Test
    fun returningFromDetailsToHistoryPreservesBothBrowseStates() {
        val catalog = LoadState.Ready(listOf(watchHistoryAnime(1)))
        val state = YummyDroidUiState(
            route = AppRoute.Details(10),
            homeSection = BrowseSection.History,
            searchQuery = "catalog",
            searchResults = catalog,
            searchPaging = PagingUiState(nextOffset = 20),
            filters = BrowseFilters(fromYear = 2020),
            historySearchQuery = "history",
            historyFilters = BrowseFilters(toYear = 2010),
        )
        val restored = restoreTransition(state, navigationEntry(
            route = AppRoute.Home, section = BrowseSection.History,
        )).state
        assertEquals(BrowseSection.History, restored.homeSection)
        assertEquals(state.searchQuery, restored.searchQuery)
        assertEquals(state.filters, restored.filters)
        assertEquals(catalog, restored.searchResults)
        assertEquals(state.searchPaging, restored.searchPaging)
        assertEquals(state.historySearchQuery, restored.historySearchQuery)
        assertEquals(state.historyFilters, restored.historyFilters)
    }

    @Test
    fun historyBackClearsOnlyHistoryQueryAndThenRestoresCatalogSearch() {
        val state = YummyDroidUiState(
            homeSection = BrowseSection.History,
            searchQuery = "catalog",
            historySearchQuery = "history",
            filters = BrowseFilters(fromYear = 2020),
            historyFilters = BrowseFilters(toYear = 2010),
        )
        val cleared = backTransition(state).state
        assertEquals("", cleared.historySearchQuery)
        assertEquals("catalog", cleared.searchQuery)
        assertEquals(BrowseSection.History, cleared.homeSection)
        assertEquals(state.filters, cleared.filters)
        assertEquals(state.historyFilters, cleared.historyFilters)
        val returned = backTransition(cleared).state
        assertEquals(BrowseSection.Catalog, returned.homeSection)
        assertEquals("catalog", returned.searchQuery)
    }

    @Test
    fun rootBackClearsSearchAndRequestsCatalogWithoutChangingSection() {
        val filters = BrowseFilters(fromYear = 2026)
        val state = YummyDroidUiState(
            homeSection = BrowseSection.Catalog,
            searchQuery = "naruto",
            searchResults = LoadState.Ready(emptyList()),
            searchPaging = PagingUiState(canLoadMore = true),
            filters = filters,
        )

        val transition = backTransition(state)

        assertEquals(AppRoute.Home, transition.state.route)
        assertEquals(BrowseSection.Catalog, transition.state.homeSection)
        assertEquals("", transition.state.searchQuery)
        assertEquals(filters, transition.state.filters)
        assertEquals(PagingUiState(canLoadMore = false), transition.state.searchPaging)
        assertTrue(transition.cancelSearchRequests)
        assertEquals(
            listOf(NavigationEffect.EnsureBrowseSection(BrowseSection.Catalog)),
            transition.effects,
        )
    }

    @Test
    fun rootBackMovesEverySecondaryOnlineSectionToCatalog() {
        listOf(
            BrowseSection.Schedule,
            BrowseSection.History,
            BrowseSection.Downloads,
        ).forEach { section ->
            val transition = backTransition(
                YummyDroidUiState(homeSection = section),
            )

            assertEquals(BrowseSection.Catalog, transition.state.homeSection)
            assertFalse(transition.cancelSearchRequests)
            assertEquals(
                listOf(NavigationEffect.EnsureBrowseSection(BrowseSection.Catalog)),
                transition.effects,
            )
        }
    }

    @Test
    fun rootBackKeepsForcedOfflineDownloadsUnchanged() {
        val state = YummyDroidUiState(
            homeSection = BrowseSection.Downloads,
            forcedOfflineMode = true,
        )

        assertEquals(NavigationTransition(state), backTransition(state))
    }

    @Test
    fun rootDetailsBackReturnsHomeAndHonorsForcedOfflineMode() {
        val transition = backTransition(
            YummyDroidUiState(
                route = AppRoute.Details(10),
                homeSection = BrowseSection.History,
                forcedOfflineMode = true,
            ),
        )

        assertEquals(AppRoute.Home, transition.state.route)
        assertEquals(BrowseSection.Downloads, transition.state.homeSection)
        assertEquals(emptyList(), transition.effects)
    }

    @Test
    fun rootPlayerBackDelegatesToOpeningItsAnime() {
        val video = video(animeId = 10)
        val state = YummyDroidUiState(
            route = AppRoute.Player(video = video, animeTitle = "Anime"),
        )

        val transition = backTransition(state)

        assertEquals(state, transition.state)
        assertEquals(listOf(NavigationEffect.OpenAnime(10)), transition.effects)
    }

    @Test
    fun backStackHomeEntryRestoresCachedCatalogWithoutReload() {
        val filters = BrowseFilters(fromYear = 2026)
        val entry = navigationEntry(
            route = AppRoute.Home,
            section = BrowseSection.Catalog,
            filters = filters,
        )
        val cachedCatalog = CatalogRouteCache(
            animes = emptyList(),
            paging = PagingUiState(canLoadMore = false),
        )
        val state = YummyDroidUiState(
            route = AppRoute.Details(20),
            navigationBackStack = listOf(entry),
            filters = BrowseFilters(toYear = 2000),
            featured = LoadState.Loading,
        )

        val transition = backNavigationTransition(
            state = state,
            catalogCacheForEntry = { criteria ->
                cachedCatalog.takeIf { criteria == BrowseCriteria(filters = filters) }
            },
            detailsCacheForAnime = { null },
        )

        assertEquals(AppRoute.Home, transition.state.route)
        assertEquals(filters, transition.state.filters)
        assertEquals(PagingUiState(canLoadMore = false), transition.state.featuredPaging)
        assertTrue(transition.cancelSearchRequests)
        assertEquals(emptyList(), transition.effects)
    }

    @Test
    fun homeSearchEntryRequestsTheRestoredQuery() {
        val filters = BrowseFilters(fromYear = 2026)
        val entry = navigationEntry(
            route = AppRoute.Home,
            section = BrowseSection.Catalog,
            filters = filters,
            searchQuery = "one piece",
        )

        val transition = restoreTransition(
            state = YummyDroidUiState(route = AppRoute.Details(20)),
            entry = entry,
        )

        assertEquals("one piece", transition.state.searchQuery)
        assertIs<LoadState.Loading>(transition.state.searchResults)
        assertEquals(listOf(NavigationEffect.EnsureBrowseSection(BrowseSection.Catalog)), transition.effects)
    }

    @Test
    fun backRestoresSearchResultsAndCursorWithoutReplacingTheUnfilteredCatalog() {
        val saved = navigationEntry(AppRoute.Home, BrowseSection.Catalog, BrowseFilters(), "Saved")
        val page = CatalogRouteCache(emptyList(), PagingUiState(nextOffset = 80, canLoadMore = false))
        val state = YummyDroidUiState(
            route = AppRoute.Details(10), navigationBackStack = listOf(saved), searchQuery = "other",
        )
        val result = backNavigationTransition(state, { criteria -> page.takeIf { criteria == saved.catalogCriteria } }, { null })
        assertEquals("Saved", result.state.searchQuery)
        assertEquals(page.paging, result.state.searchPaging)
        assertEquals(LoadState.Ready(page.animes), result.state.searchResults)
        assertEquals(state.featured, result.state.featured)
        assertTrue(result.effects.isEmpty())
    }

    @Test
    fun restoringReusableSearchClearsOnlyPendingPagingForCatalogAndHistory() {
        val filters = BrowseFilters(fromYear = 2026)
        val results = LoadState.Ready(listOf(watchHistoryAnime(1)))
        listOf(BrowseSection.Catalog, BrowseSection.History).forEach { section ->
            val query = "one piece"
            val state = YummyDroidUiState(
                route = AppRoute.Details(20),
                filters = filters,
                searchQuery = query,
                searchResults = results,
                searchPaging = PagingUiState(isLoadingMore = true, nextOffset = 40),
            )
            val restored = restoreTransition(
                state = state,
                entry = navigationEntry(
                    route = AppRoute.Home,
                    section = section,
                    filters = filters,
                    searchQuery = query,
                ),
            )

            assertTrue(restored.cancelSearchRequests)
            assertEquals(results, restored.state.searchResults)
            assertEquals(false, restored.state.searchPaging.isLoadingMore)
            assertEquals(40, restored.state.searchPaging.nextOffset)
            assertEquals(
                40,
                animePageRequest(restored.state.searchResults, restored.state.searchPaging, reset = false)?.offset,
            )
        }
    }

    @Test
    fun cachedDetailsEntryWaitsForCurrentLocalSnapshotBeforeShowingReadyCard() {
        val entry = navigationEntry(
            route = AppRoute.Details(10),
            section = BrowseSection.History,
            selectedVideoGroup = "CVH|AniDUB",
        )
        val cached = cachedTitleRoute(
            selectedVideoGroup = "CVH|AniDUB",
            progress = playbackProgress(animeId = 10, groupKey = "Alloha|MiraiDUB"),
            videos = listOf(video(animeId = 10, player = "Alloha", dubbing = "MiraiDUB")),
        )

        val transition = restoreTransition(
            state = YummyDroidUiState(route = AppRoute.Details(20)),
            entry = entry,
            cachedDetails = cached,
        )

        assertEquals(AppRoute.Details(10), transition.state.route)
        assertEquals(BrowseSection.History, transition.state.homeSection)
        assertEquals(LoadState.Loading, transition.state.details)
        assertEquals(LoadState.Loading, transition.state.videos)
        assertEquals(listOf(NavigationEffect.OpenAnime(10)), transition.effects)
    }

    @Test
    fun uncachedDetailsEntryStartsOneLoadingTransitionAndKeepsMatchingHistory() {
        val matching = playbackProgress(animeId = 10, groupKey = "CVH|AniDUB")
        val other = playbackProgress(animeId = 20, groupKey = "Kodik|AniLibria")
        val entry = navigationEntry(
            route = AppRoute.Details(10),
            section = BrowseSection.Schedule,
            selectedVideoGroup = "CVH|AniDUB",
        )

        val transition = restoreTransition(
            state = YummyDroidUiState(
                route = AppRoute.Details(20),
                playbackProgress = other,
                playbackHistory = listOf(matching, other),
            ),
            entry = entry,
        )

        assertEquals(AppRoute.Details(10), transition.state.route)
        assertEquals(BrowseSection.Schedule, transition.state.homeSection)
        assertEquals("CVH|AniDUB", transition.state.selectedVideoGroup)
        assertIs<LoadState.Loading>(transition.state.details)
        assertIs<LoadState.Loading>(transition.state.videos)
        assertEquals(null, transition.state.playbackProgress)
        assertEquals(listOf(matching, other), transition.state.playbackHistory)
        assertFalse(transition.state.playbackHistoryLoading)
        assertEquals(listOf(NavigationEffect.LoadAnimeDetails(10)), transition.effects)
    }

    @Test
    fun authenticatedUncachedDetailsEntryLoadsDetailsWithLocalHistory() {
        val entry = navigationEntry(
            route = AppRoute.Details(10),
            section = BrowseSection.Catalog,
        )

        val transition = restoreTransition(
            state = YummyDroidUiState(
                route = AppRoute.Home,
                auth = AuthUiState(profile = profile()),
            ),
            entry = entry,
        )

        assertEquals(AppRoute.Details(10), transition.state.route)
        assertTrue(transition.state.playbackHistoryLoading)
        assertEquals(listOf(NavigationEffect.LoadAnimeDetails(10)), transition.effects)
    }

    @Test
    fun authenticatedCachedDetailsEntryWithoutProgressUsesCachedOpen() {
        val entry = navigationEntry(
            route = AppRoute.Details(10),
            section = BrowseSection.Catalog,
        )
        val cached = cachedTitleRoute(
            selectedVideoGroup = "CVH|AniDUB",
            progress = null,
            videos = listOf(video(animeId = 10)),
        ).copy(context = ContentContext(profileId = profile().id))

        val transition = restoreTransition(
            state = YummyDroidUiState(
                route = AppRoute.Home,
                auth = AuthUiState(profile = profile()),
            ),
            entry = entry,
            cachedDetails = cached,
        )

        assertEquals(AppRoute.Details(10), transition.state.route)
        assertTrue(transition.state.playbackHistoryLoading)
        assertEquals(LoadState.Loading, transition.state.details)
        assertEquals(listOf(NavigationEffect.OpenAnime(10)), transition.effects)
    }

    @Test
    fun backNavigationRejectsDifferentProfileLanguageAndOfflineSnapshots() {
        val entry = navigationEntry(route = AppRoute.Details(10), section = BrowseSection.Catalog)
        val guest = YummyDroidUiState()
        val cached = cachedTitleRoute(selectedVideoGroup = null, progress = null, videos = listOf(video(animeId = 10)))
        val contexts = listOf(
            guest.contentContext().copy(profileId = 42),
            guest.contentContext().copy(offline = true),
            guest.contentContext().copy(sessionRevision = 1),
            guest.contentContext().copy(language = me.yummydroid.app.data.ContentLanguage.entries.first {
                it != guest.settings.contentLanguage
            }),
        )
        contexts.forEach { context ->
            val transition = restoreTransition(state = guest, entry = entry, cachedDetails = cached.copy(context = context))
            assertEquals(listOf(NavigationEffect.LoadAnimeDetails(10)), transition.effects)
            assertEquals(LoadState.Loading, transition.state.details)
        }
    }

    @Test
    fun cachedOfflineBackAfterDownloadRemovalUsesLoadFailureHandling() {
        val state = YummyDroidUiState(forcedOfflineMode = true, offlineEntries = LoadState.Ready(emptyList()))
        val cached = cachedTitleRoute(selectedVideoGroup = null, progress = null, videos = listOf(video(animeId = 10)))
            .copy(context = state.contentContext())
        val transition = restoreTransition(
            state = state,
            entry = navigationEntry(route = AppRoute.Details(10), section = BrowseSection.Downloads),
            cachedDetails = cached,
        )
        assertEquals(listOf(NavigationEffect.LoadAnimeDetails(10)), transition.effects)
    }

    @Test
    fun returningToAPlayerRestoresItsTitleAndEpisodeListWithoutReopeningTheCoveredTitle() {
        val current = video(10)
        val route = AppRoute.Player(current, "First", playWhenReady = false)
        val player = navigationEntry(route, BrowseSection.Catalog, selectedVideoGroup = current.groupKey)
        val cached = cachedTitleRoute(current.groupKey, playbackProgress(10, current.groupKey), listOf(
            current, current.copy(id = 101, episode = "2", index = 2),
        )).copy(details = LoadState.Ready(hostAnimeDetails().copy(id = 10, title = "First")))
        val covered = YummyDroidUiState(
            route = AppRoute.Details(20), navigationBackStack = listOf(player),
            details = LoadState.Ready(hostAnimeDetails().copy(id = 20, title = "Other")),
            videos = LoadState.Ready(listOf(video(20))), savedTitleId = 20,
            playbackProgress = playbackProgress(20, "Other"), playbackHistoryLoading = true,
        )
        val back = backNavigationTransition(covered, { null }, { id -> cached.takeIf { id == 10L } })
        assertEquals(route, back.state.route)
        assertSame(cached.details, back.state.details)
        assertSame(cached.videos, back.state.videos)
        assertEquals(cached.playbackProgress, back.state.playbackProgress)
        assertFalse(back.state.offlineTitleMode)
        assertFalse(back.state.playbackHistoryLoading)
        assertEquals(listOf(NavigationEffect.PlayVideo(route)), back.effects)

        for (invalid in listOf(null, cached.copy(context = ContentContext(profileId = 42)),
            cached.copy(details = LoadState.Ready(hostAnimeDetails().copy(id = 20))))) {
            val state = restoreTransition(covered, player, cachedDetails = invalid).state
            assertEquals(route, state.route)
            assertEquals(null, state.details.readyDataOrNull())
            assertEquals(listOf(current), state.videos.readyListOrEmpty())
            assertEquals(null, state.playbackProgress)
            assertTrue(state.playbackHistory.isEmpty())
            assertFalse(state.playbackHistoryLoading)
            assertEquals(null, state.savedTitleId)
        }
    }

    @Test
    fun aLocalFileKeepsTheOriginalVisitModeWhenReturningThroughAnotherCard() {
        val local = video(10).copy(localPlaybackUrl = "file:///local.mp4", localBytes = 1_000)
        assertTrue(local.isOfflineAvailable)
        val route = AppRoute.Player(local, "Mixed")
        val cache = cachedTitleRoute(local.groupKey, null, listOf(local, video(10).copy(id = 102, episode = "2")))
            .copy(details = LoadState.Ready(hostAnimeDetails(10)))
        val covered = YummyDroidUiState(route = AppRoute.Details(20))
        val online = YummyDroidUiState(route = route)
        val restored = restoreTransition(covered, online.navigationEntry(), cachedDetails = cache).state
        assertSame(cache.videos, restored.videos)
        assertFalse(restored.offlineTitleMode)

        val saved = online.copy(savedTitleId = 10)
        val player = restoreTransition(covered, saved.navigationEntry(), cachedDetails = cache).state
        assertTrue(player.offlineTitleMode)
        assertEquals(listOf(local), player.videos.readyListOrEmpty())
        val entry = saved.copy(route = AppRoute.Details(10)).navigationEntry()
        val title = restoreTransition(covered, entry, cachedDetails = cache)
        assertEquals(10L, title.state.savedTitleId)
        assertEquals(listOf(NavigationEffect.LoadAnimeDetails(10)), title.effects)
    }

    @Test
    fun playerEntryRestoresStateBeforeStartingPlayback() {
        val route = AppRoute.Player(
            video = video(animeId = 10),
            animeTitle = "Anime",
            startPositionMs = 12_000,
            preferredQuality = PreferredQuality.P720,
        )
        val entry = navigationEntry(
            route = route,
            section = BrowseSection.History,
            selectedVideoGroup = "CVH|AniDUB",
        )

        val transition = restoreTransition(
            state = YummyDroidUiState(forcedOfflineMode = true),
            entry = entry,
        )

        assertEquals(route, transition.state.route)
        assertEquals(BrowseSection.Downloads, transition.state.homeSection)
        assertEquals("CVH|AniDUB", transition.state.selectedVideoGroup)
        assertEquals(listOf(NavigationEffect.PlayVideo(route)), transition.effects)
    }

    @Test
    fun preservedHomeSectionSuppressesAutomaticSectionLoading() {
        val entry = navigationEntry(
            route = AppRoute.Home,
            section = BrowseSection.Schedule,
        )

        val transition = restoreTransition(
            state = YummyDroidUiState(
                route = AppRoute.Details(10),
                forcedOfflineMode = true,
            ),
            entry = entry,
            preserveHomeSection = true,
        )

        assertEquals(BrowseSection.Schedule, transition.state.homeSection)
        assertTrue(transition.cancelSearchRequests)
        assertEquals(emptyList(), transition.effects)
    }

    private fun backTransition(state: YummyDroidUiState): NavigationTransition {
        return backNavigationTransition(
            state = state,
            catalogCacheForEntry = { null },
            detailsCacheForAnime = { null },
        )
    }

    private fun restoreTransition(
        state: YummyDroidUiState,
        entry: NavigationEntry,
        cachedCatalog: CatalogRouteCache? = null,
        cachedDetails: DetailsRouteCache? = null,
        preserveHomeSection: Boolean = false,
    ): NavigationTransition {
        return restoreNavigationEntryTransition(
            state = state,
            entry = entry,
            remainingBackStack = emptyList(),
            cachedCatalogForEntry = cachedCatalog,
            cachedDetailsForEntry = cachedDetails,
            preserveHomeSection = preserveHomeSection,
        )
    }

    private fun navigationEntry(
        route: AppRoute,
        section: BrowseSection,
        filters: BrowseFilters = BrowseFilters(),
        searchQuery: String = "",
        selectedVideoGroup: String? = null,
    ): NavigationEntry {
        return NavigationEntry(
            route = route,
            homeSection = section,
            filters = filters,
            searchQuery = searchQuery,
            selectedVideoGroup = selectedVideoGroup,
        )
    }

    private fun video(
        animeId: Long,
        player: String = "CVH",
        dubbing: String = "AniDUB",
    ): VideoVariant {
        return VideoVariant(
            id = animeId * 10,
            animeId = animeId,
            player = player,
            dubbing = dubbing,
            episode = "1",
            url = "https://example.test/$animeId/$player",
            index = 1,
            durationSeconds = null,
            views = 0,
        )
    }

    private fun playbackProgress(animeId: Long, groupKey: String): PlaybackProgress {
        return PlaybackProgress(
            animeId = animeId,
            videoId = animeId * 10,
            animeTitle = "Anime $animeId",
            posterUrl = "",
            groupKey = groupKey,
            episode = "1",
            positionMs = 1_000,
            durationMs = 2_000,
            updatedAtMs = 3_000,
        )
    }

    private fun profile(): UserProfile = UserProfile(id = 42, nickname = "User", avatarUrl = "")
}
