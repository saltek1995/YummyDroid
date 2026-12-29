package me.yummydroid.app

import me.yummydroid.app.data.OfflineTitle
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import me.yummydroid.app.data.AnimeDetails
import me.yummydroid.app.data.BrowseFilters
import me.yummydroid.app.data.PlaybackProgress
import me.yummydroid.app.data.RatingDetails
import me.yummydroid.app.data.VideoVariant
import me.yummydroid.app.data.OfflineAnimeEntry
import me.yummydroid.app.data.toAnimeSummary

class AnimeDetailsLoadStateTest {
    @Test
    fun unrelatedOfflineUpdatesDoNotRescanEpisodesButSelectionAndDownloadsAreRevalidated() {
        val local = video().copy(localPlaybackUrl = "file:///episode.mp4")
        var reads = 0
        val episodes = object : AbstractList<VideoVariant>() {
            override val size = 10_000
            override fun get(index: Int): VideoVariant {
                reads++
                return local
            }
        }
        val initial = YummyDroidUiState(
            forcedOfflineMode = true,
            videos = LoadState.Ready(episodes),
            selectedVideoGroup = local.groupKey,
        ).withOfflineDetailsState()
        reads = 0
        val updated = initial.copy(homeFocusResetNonce = initial.homeFocusResetNonce + 1)
        assertSame(updated, updated.withOfflineDetailsState(initial))
        assertEquals(0, reads)
        val loading = updated.copy(playbackHistoryLoading = true, detailsExtras = LoadState.Loading)
            .withOfflineDetailsState(updated)
        assertIs<LoadState.Ready<*>>(loading.detailsExtras)
        assertEquals(false, loading.playbackHistoryLoading)
        assertEquals(0, reads)
        val invalid = updated.copy(selectedVideoGroup = "removed").withOfflineDetailsState(updated)
        assertEquals(local.groupKey, invalid.selectedVideoGroup)
        val removed = updated.copy(videos = LoadState.Ready(listOf(video()))).withOfflineDetailsState(updated)
        assertNull(removed.selectedVideoGroup)
    }

    @Test
    fun aliasResolutionKeepsBackNavigationToDifferentTitles() {
        val home = YummyDroidUiState().navigationEntry()
        val otherTitle = home.copy(route = AppRoute.Details(20))
        val currentTitle = home.copy(route = AppRoute.Details(10))
        val state = YummyDroidUiState(
            route = AppRoute.Details(0),
            navigationBackStack = listOf(home, otherTitle, currentTitle),
        )

        val resolved = state.withLoadedAnimeDetails(0, result())

        assertEquals(AppRoute.Details(10), resolved.route)
        assertEquals(listOf(home, otherTitle), resolved.navigationBackStack)
    }

    @Test
    fun restoredProfileReloadsVisibleDetailsBeforeOrAfterOldResponse() = runBlocking {
        for (oldAlreadyLoaded in listOf(false, true)) {
            val profile = me.yummydroid.app.data.UserProfile(176, "cached", "")
            var state = YummyDroidUiState(route = AppRoute.Details(10), auth = AuthUiState(profile = profile))
            val operations = LatestStateOperationCoordinator()
            val oldResponse = CompletableDeferred<Unit>()
            var calls = 0
            fun load(id: Long) {
                val context = state.contentContext()
                val call = ++calls
                operations.launchLatest(this) { lease ->
                    if (call == 1) withContext(NonCancellable) { oldResponse.await() }
                    if (lease.isCurrent && state.contentContext() == context) {
                        state = state.withLoadedAnimeDetails(id, result())
                    }
                }
            }
            load(10)
            yield()
            if (oldAlreadyLoaded) {
                oldResponse.complete(Unit)
                yield()
                assertIs<LoadState.Ready<*>>(state.details)
            }
            val previous = state
            state = state.copy(auth = AuthUiState(profile = profile.copy(id = 211)))
                .withContentContextTransition(previous)
            state.ensureRestoredVisibleContent(previous.contentContext(), { error("Not on Home") }, ::load)
            assertEquals(2, calls)
            oldResponse.complete(Unit)
            repeat(5) { yield() }
            assertIs<LoadState.Ready<*>>(state.details)
            assertEquals(211L, state.detailsContentContext?.profileId)
            assertEquals(AppRoute.Details(10), state.route)

            val verified = state
            state = state.copy(auth = AuthUiState(profile = profile.copy(id = 211, nickname = "verified")))
                .withContentContextTransition(verified)
            state.ensureRestoredVisibleContent(verified.contentContext(), { error("Not on Home") }, ::load)
            assertEquals(2, calls)
        }
    }

    @Test
    fun sameProfileVerificationKeepsPendingDetailsRequestAndNavigationAwayStaysAway() = runBlocking {
        for (navigateAway in listOf(false, true)) {
            val profile = me.yummydroid.app.data.UserProfile(176, "cached", "")
            var state = YummyDroidUiState(route = AppRoute.Details(10), auth = AuthUiState(profile = profile))
            val operations = LatestStateOperationCoordinator()
            val response = CompletableDeferred<Unit>()
            val context = state.contentContext()
            val pending = operations.launchLatest(this) { lease ->
                response.await()
                if (lease.isCurrent && state.contentContext() == context) state = state.withLoadedAnimeDetails(10, result())
            }
            yield()
            if (navigateAway) state = state.copy(route = AppRoute.Home)
            val previous = state
            state = state.copy(auth = AuthUiState(profile = profile.copy(id = if (navigateAway) 211 else 176, nickname = "verified")))
                .withContentContextTransition(previous)
            var browseCalls = 0
            state.ensureRestoredVisibleContent(previous.contentContext(), { browseCalls++ }, { error("Must not start Details") })
            response.complete(Unit)
            pending.join()
            assertEquals(if (navigateAway) AppRoute.Home else AppRoute.Details(10), state.route)
            assertEquals(if (navigateAway) 1 else 0, browseCalls)
            if (!navigateAway) assertIs<LoadState.Ready<*>>(state.details)
        }
    }

    @Test
    fun retainedDetailsCannotBeRecachedAfterLogoutOrLanguageChange() {
        val profile = me.yummydroid.app.data.UserProfile(42, "User", "")
        val initial = YummyDroidUiState(route = AppRoute.Details(10), auth = AuthUiState(profile = profile))
        val loaded = initial.withLoadedAnimeDetails(10, result()).copy(
            detailsExtras = LoadState.Ready(AnimeDetailsExtras()), animeMark = LoadState.Ready(null),
            route = AppRoute.Home,
        )
        assertTrue(loaded.toDetailsRouteCacheOrNull(10) != null)
        val loggedOut = loaded.withEndedProfileSession(loaded.settings)
        assertNull(loggedOut.toDetailsRouteCacheOrNull(10))
        assertIs<LoadState.Loading>(loggedOut.details)
        val changedLanguage = loaded.copy(settings = loaded.settings.copy(
            contentLanguage = me.yummydroid.app.data.ContentLanguage.entries.first { it != loaded.settings.contentLanguage },
        ))
        assertNull(changedLanguage.toDetailsRouteCacheOrNull(10))
        assertIs<LoadState.Loading>(changedLanguage.withContentContextTransition(loaded).details)
        val newSession = loaded.copy(contentSessionRevision = loaded.contentSessionRevision + 1)
        assertNull(newSession.toDetailsRouteCacheOrNull(10))
    }

    @Test
    fun networkChangesPreserveLocalEpisodesOnlyForTheCurrentViewerAndTitle() {
        val file = video().copy(localPlaybackUrl = "file:///episode.mp4", localBytes = 500_000)
        val title = AppRoute.Details(10)
        val state = YummyDroidUiState(route = title)
            .withLoadedAnimeDetails(10, result(offlineMode = true).copy(videos = listOf(file)))
        for (route in listOf(title, AppRoute.Player(file, "Title", playWhenReady = false))) {
            val before = state.copy(route = route)
            val offline = before.copy(forcedOfflineMode = true).withContentContextTransition(before)
            val restored = offline.copy(forcedOfflineMode = false).withContentContextTransition(offline)
            for (current in listOf(offline, restored)) {
                assertEquals(route, current.route)
                assertEquals(current.contentContext(), current.detailsContentContext)
                assertEquals(10L, current.details.readyDataOrNull()?.id)
                assertEquals(listOf(file), current.videos.readyListOrEmpty())
                assertTrue(current.offlineTitleMode)
            }
            val switched = offline.copy(contentSessionRevision = 1).withContentContextTransition(offline)
            assertIs<LoadState.Loading>(switched.videos)
        }
    }

    @Test
    fun forcedOfflineLoadCannotRestoreAfterRecovery() {
        val initial = YummyDroidUiState(route = AppRoute.Details(10), forcedOfflineMode = true)
        val offline = initial.withLoadedAnimeDetails(10, result(offlineMode = true))
            .withContentContextTransition(initial)
        assertIs<LoadState.Ready<*>>(offline.details)
        assertTrue(offline.toDetailsRouteCacheOrNull(10) != null)
        val home = offline.copy(route = AppRoute.Home)
        val recovered = home.copy(forcedOfflineMode = false).withContentContextTransition(home)
        assertNull(recovered.toDetailsRouteCacheOrNull(10))
        assertIs<LoadState.Loading>(recovered.videos)
        assertIs<LoadState.Loading>(recovered.detailsExtras)
    }

    @Test
    fun localFallbackFollowsAliasAndPlayerButDoesNotReplaceTheOnlineCatalogOrHistory() {
        val local = video().copy(localPlaybackUrl = "file:///episode.mp4", localBytes = 500_000)
        val info = details().copy(posterUrl = "https://example.test/a.jpg", screenshots = listOf("file:///still.jpg"))
        val fallback = result(offlineMode = true).copy(
            details = info, videos = listOf(local, video().copy(id = 2), local.copy(animeId = 20)),
        )
        for (section in listOf(BrowseSection.Catalog, BrowseSection.History)) {
            val home = YummyDroidUiState(homeSection = section, searchQuery = "title", historySearchQuery = "watched")
            val state = home.copy(route = AppRoute.Details(0), navigationBackStack = listOf(home.navigationEntry()))
                .withLoadedAnimeDetails(0, fallback).withContentContextTransition(home)
            assertEquals(10L, state.savedTitleId)
            assertEquals(home.contentContext(), state.detailsContentContext)
            assertTrue(state.offlineTitleMode && !state.forcedOfflineMode)
            assertEquals(listOf(local), state.videos.readyListOrEmpty())
            assertEquals("", state.details.readyDataOrNull()?.posterUrl)
            assertEquals(listOf("file:///still.jpg"), state.details.readyDataOrNull()?.screenshots)
            assertNull(state.toDetailsRouteCacheOrNull(10))
            val player = state.copy(
                route = AppRoute.Player(local, info.title),
                navigationBackStack = state.navigationBackStack + state.navigationEntry(),
            )
            assertTrue(player.offlineTitleMode)
            val returned = backNavigationTransition(player, { null }, { null }).state
            assertEquals(AppRoute.Details(10), returned.route)
            assertTrue(returned.offlineTitleMode)
            val restored = backNavigationTransition(returned, { null }, { null }).state
            assertEquals(AppRoute.Home, restored.route)
            assertEquals(section, restored.homeSection)
            assertEquals(home.contentContext(), restored.contentContext())
            assertNull(restored.savedTitleId)
            assertTrue(!restored.offlineTitleMode)
            if (section == BrowseSection.Catalog) assertEquals(home.searchQuery, restored.searchQuery)
            else assertEquals(home.historySearchQuery, restored.historySearchQuery)
            val newSession = state.copy(contentSessionRevision = 1L).withContentContextTransition(state)
            assertNull(newSession.savedTitleId)
            assertIs<LoadState.Loading>(newSession.videos)
        }
    }

    @Test
    fun savedTitleOnlyUsesCommittedVariantsAndBackLeavesCatalogOnline() {
        val home = YummyDroidUiState(homeSection = BrowseSection.Downloads)
        val info = details().copy(posterUrl = "https://example.test/a.jpg", screenshots = listOf("https://example.test/a.png"))
        val local = video().copy(localPlaybackUrl = "file:///episode.mp4", localBytes = 500_000)
        val title = OfflineTitle(info.toAnimeSummary(), listOf(local, video().copy(id = 2, episode = "2")))
        val state = home.copy(
            route = AppRoute.Details(10), navigationBackStack = listOf(home.navigationEntry()), savedTitleId = 10,
        ).withLoadedAnimeDetails(10, title.prepareSavedTitle(info))
        assertTrue(state.offlineTitleMode)
        assertEquals(home.contentContext(), state.contentContext())
        assertNull(state.toDetailsRouteCacheOrNull(10))
        assertEquals(listOf(1L), state.videos.readyDataOrNull()?.map { it.id })
        assertEquals("", state.details.readyDataOrNull()?.posterUrl)
        assertTrue(state.details.readyDataOrNull()!!.screenshots.isEmpty())
        val player = state.copy(
            route = AppRoute.Player(local, info.title),
            navigationBackStack = state.navigationBackStack + state.navigationEntry(),
        )
        val onlineCache = home.copy(
            details = LoadState.Ready(info), videos = LoadState.Ready(listOf(video())),
            detailsExtras = LoadState.Ready(AnimeDetailsExtras()), animeMark = LoadState.Ready(null),
        ).toDetailsRouteCacheOrNull(10)
        val returned = backNavigationTransition(player, { null }, { onlineCache })
        assertEquals(AppRoute.Details(10), returned.state.route)
        assertTrue(returned.state.offlineTitleMode)
        assertEquals(listOf(NavigationEffect.LoadAnimeDetails(10)), returned.effects)
        val restored = backNavigationTransition(returned.state, { null }, { null }).state
        assertEquals(AppRoute.Home, restored.route)
        assertEquals(BrowseSection.Downloads, restored.homeSection)
        assertNull(restored.savedTitleId)
        assertTrue(!restored.offlineTitleMode)
    }

    @Test
    fun incompleteDetailsSnapshotsCannotRestoreAbandonedLoadingOperations() {
        val settled = YummyDroidUiState(
            details = LoadState.Ready(details()), videos = LoadState.Ready(listOf(video())),
            detailsExtras = LoadState.Ready(AnimeDetailsExtras()), animeMark = LoadState.Ready(null),
        )
        assertSame<LoadState<AnimeDetails>?>(settled.details, settled.toDetailsRouteCacheOrNull(10)?.details)
        assertNull(settled.toDetailsRouteCacheOrNull(20))
        assertNull(settled.copy(videos = LoadState.Loading).toDetailsRouteCacheOrNull(10))
        assertNull(settled.copy(detailsExtras = LoadState.Loading).toDetailsRouteCacheOrNull(10))
        assertNull(settled.copy(animeMark = LoadState.Loading).toDetailsRouteCacheOrNull(10))
        assertIs<LoadState.Error>(settled.copy(detailsExtras = LoadState.Error("failed"))
            .toDetailsRouteCacheOrNull(10)?.detailsExtras)
    }

    @Test
    fun cachedAndInFlightDetailsCannotExitOfflineModeOrRestoreRemoteErrors() {
        val online = video()
        val local = online.copy(id = 2, dubbing = "Downloaded", localPlaybackUrl = "file:///one.mp4")
        val cache = DetailsRouteCache(
            context = ContentContext(offline = true),
            details = LoadState.Ready(details()), videos = LoadState.Ready(listOf(online, local)),
            detailsExtras = LoadState.Error("DNS error"), animeMark = LoadState.Error("DNS error"),
            selectedVideoGroup = online.groupKey, playbackProgress = null, playbackHistory = emptyList(),
        )
        val state = YummyDroidUiState(forcedOfflineMode = true).withDetailsRouteCache(AppRoute.Details(10), emptyList(), cache)
        assertTrue(state.forcedOfflineMode)
        assertEquals(local.groupKey, state.selectedVideoGroup)
        assertIs<LoadState.Ready<AnimeDetailsExtras>>(state.detailsExtras)
        assertIs<LoadState.Ready<*>>(state.animeMark)
        val loaded = state.withLoadedAnimeDetails(10, LoadedAnimeDetails(details(), listOf(online, local), false, online.groupKey))
        assertTrue(loaded.forcedOfflineMode)
        assertEquals(local.groupKey, loaded.selectedVideoGroup)
    }

    @Test
    fun localSnapshotUpdatesEachEpisodeAndReconcilesRestoredCardsWithoutChangingSelection() {
        val first = video(subscribed = true)
        val second = first.copy(id = 2, episode = "2", index = 2)
        val initial = YummyDroidUiState(
            route = AppRoute.Details(10),
            details = LoadState.Ready(details()),
            videos = LoadState.Ready(listOf(first, second)),
            selectedVideoGroup = first.groupKey,
            playbackProgress = progress(),
        )
        fun entries(vararg videos: VideoVariant) = LoadState.Ready(listOf(
            OfflineAnimeEntry(details().toAnimeSummary(), details(), videos.toList(), 1L),
        ))
        val localFirst = first.copy(localPlaybackUrl = "file:///episode1.mp4")
        val one = initial.copy(offlineEntries = entries(localFirst)).withCurrentOfflineVideos(initial)
        assertEquals(listOf(true, false), one.videos.readyListOrEmpty().map { it.isOfflineAvailable })
        val localSecond = second.copy(localPlaybackUrl = "file:///episode2.mp4")
        val two = one.copy(offlineEntries = entries(localFirst, localSecond)).withCurrentOfflineVideos(one)
        assertEquals(listOf(true, true), two.videos.readyListOrEmpty().map { it.isOfflineAvailable })
        val restored = two.copy(videos = initial.videos).withCurrentOfflineVideos(two)
        assertEquals(two.videos, restored.videos)
        assertEquals(initial.selectedVideoGroup, restored.selectedVideoGroup)
        assertEquals(initial.playbackProgress, restored.playbackProgress)
        assertEquals(true, restored.videos.readyListOrEmpty().first().subscribed)
        val deleted = restored.copy(offlineEntries = entries(localSecond)).withCurrentOfflineVideos(restored)
        assertEquals(listOf(false, true), deleted.videos.readyListOrEmpty().map { it.isOfflineAvailable })
        val cleared = deleted.copy(offlineEntries = LoadState.Ready(emptyList())).withCurrentOfflineVideos(deleted)
        assertEquals(listOf(false, false), cleared.videos.readyListOrEmpty().map { it.isOfflineAvailable })
        assertSame(cleared, cleared.withCurrentOfflineVideos(cleared))
        val loading = two.copy(offlineEntries = LoadState.Loading)
        assertSame(loading, loading.withCurrentOfflineVideos(two))
    }

    @Test
    fun successfulEmptyHistoryClearsProgressWhileFailedRefreshRetainsIt() {
        val saved = progress()
        val state = YummyDroidUiState(
            route = AppRoute.Details(10),
            details = LoadState.Ready(details()),
            playbackProgress = saved,
            playbackHistory = listOf(saved),
            playbackHistoryLoading = true,
        )
        val authoritative = state.withRefreshedPlaybackHistory(10, null, emptyList(), null, null)
        assertNull(authoritative.playbackProgress)
        assertEquals(emptyList(), authoritative.playbackHistory)
        assertEquals(false, authoritative.playbackHistoryLoading)

        val fallback = state.withRefreshedPlaybackHistory(10, null, emptyList(), null, null, retainMissingProgress = true)
        assertEquals(saved, fallback.playbackProgress)
        assertEquals(listOf(saved), fallback.playbackHistory)
        assertEquals(false, fallback.playbackHistoryLoading)
    }

    @Test
    fun delayedHistoryRefreshCannotSelectAnOlderVoiceAfterManualSelection() {
        val before = video()
        val selected = before.copy(id = 2, dubbing = "New voice")
        val state = YummyDroidUiState(
            route = AppRoute.Details(10),
            videos = LoadState.Ready(listOf(before, selected)),
            selectedVideoGroup = selected.groupKey,
        )
        val saved = progress().copy(groupKey = before.groupKey)
        val refreshed = state.withRefreshedPlaybackHistory(10, saved, listOf(saved), null, before.groupKey)
        assertEquals(selected.groupKey, refreshed.selectedVideoGroup)
        assertSame(state, state.withRefreshedPlaybackHistory(20, null, emptyList(), null, null))
    }

    @Test
    fun localProgressUpdatesCurrentEpisodeAndRetainsOtherEpisodes() {
        val previous = progress().copy(episode = "2", videoId = 2)
        val latest = progress().copy(positionMs = 12_000, updatedAtMs = 999_999)
        val state = YummyDroidUiState(
            route = AppRoute.Details(10),
            details = LoadState.Ready(details()),
            playbackProgress = previous,
            playbackHistory = listOf(previous),
            historyAnime = LoadState.Ready(emptyList()),
        )

        val updated = state.withLocalPlaybackProgress(latest, null)

        assertEquals(latest, updated.playbackProgress)
        assertEquals(setOf(previous, latest), updated.playbackHistory.toSet())
        assertEquals(listOf(10L), updated.historyAnime.readyListOrEmpty().map { it.id })
        assertEquals(listOf(previous), state.playbackHistory)
        assertEquals(updated, state.withLocalPlaybackProgress(latest, null))
    }

    @Test
    fun delayedProgressForAnotherAnimeCannotReplaceTheCurrentDetailsHistory() {
        val current = progress()
        val state = YummyDroidUiState(
            route = AppRoute.Details(10),
            details = LoadState.Ready(details()),
            playbackProgress = current,
            playbackHistory = listOf(current),
            historyAnime = LoadState.Ready(emptyList()),
        )
        val other = current.copy(animeId = 20, videoId = 200)

        val updated = state.withLocalPlaybackProgress(other, null)

        assertEquals(current, updated.playbackProgress)
        assertEquals(listOf(current), updated.playbackHistory)
        assertEquals(listOf(other), state.playbackHistoryWith(other))
        assertEquals(listOf(20L), updated.historyAnime.readyListOrEmpty().map { it.id })
        assertSame(state, state.withStoredPlaybackHistory(20, listOf(other)))
    }

    @Test
    fun progressPublicationNeverChangesTheActivePlayerState() {
        val state = YummyDroidUiState(
            route = AppRoute.Player(video(), "Anime 10"),
            details = LoadState.Ready(details()),
        )
        assertSame(state, state.withLocalPlaybackProgress(progress(), null))
        assertSame(state, state.withStoredPlaybackHistory(10, listOf(progress())))
        assertSame(state, state.withRefreshedPlaybackHistory(10, progress(), listOf(progress()), null, null))
    }

    @Test
    fun onlineSuccessPublishesLoadedDataWithoutReplacingExtrasOrMarkState() {
        val extras = LoadState.Error("keep extras")
        val mark = LoadState.Error("keep mark")
        val state = YummyDroidUiState(
            route = AppRoute.Details(10),
            detailsExtras = extras,
            animeMark = mark,
            forcedOfflineMode = false,
            playbackProgress = progress(),
            playbackHistory = listOf(progress()),
        )
        val loaded = result(offlineMode = false)

        val updated = state.withLoadedAnimeDetails(animeId = 10, loaded = loaded)

        assertEquals(loaded.details, updated.details.readyDataOrNull())
        assertEquals(loaded.videos, updated.videos.readyListOrEmpty())
        assertEquals(loaded.selectedVideoGroup, updated.selectedVideoGroup)
        assertEquals(state.playbackProgress, updated.playbackProgress)
        assertEquals(state.playbackHistory, updated.playbackHistory)
        assertSame(extras, updated.detailsExtras)
        assertSame(mark, updated.animeMark)
        assertEquals(false, updated.forcedOfflineMode)
    }

    @Test
    fun restoredSelectionTakesPriorityOverOlderPlaybackProgress() {
        val oldVideo = video().copy(dubbing = "Old voice")
        val restoredVideo = video().copy(id = 2, player = "Kodik", dubbing = "Restored voice")
        val state = YummyDroidUiState(
            route = AppRoute.Details(10),
            playbackProgress = progress().copy(groupKey = oldVideo.groupKey),
        )
        val loaded = LoadedAnimeDetails(
            details = details(),
            videos = listOf(oldVideo, restoredVideo),
            offlineMode = false,
            selectedVideoGroup = restoredVideo.groupKey,
            restoredVideoGroup = restoredVideo.groupKey,
        )

        val updated = state.withLoadedAnimeDetails(animeId = 10, loaded = loaded)

        assertEquals(restoredVideo.groupKey, updated.selectedVideoGroup)
    }

    @Test
    fun playbackProgressRemainsFallbackWithoutPersistedSelection() {
        val progressVideo = video().copy(dubbing = "Previous voice")
        val defaultVideo = video().copy(id = 2, player = "Kodik", dubbing = "Default voice")
        val state = YummyDroidUiState(
            route = AppRoute.Details(10),
            playbackProgress = progress().copy(groupKey = progressVideo.groupKey),
        )
        val loaded = LoadedAnimeDetails(
            details = details(),
            videos = listOf(progressVideo, defaultVideo),
            offlineMode = false,
            selectedVideoGroup = defaultVideo.groupKey,
        )

        val updated = state.withLoadedAnimeDetails(animeId = 10, loaded = loaded)

        assertEquals(progressVideo.groupKey, updated.selectedVideoGroup)
    }

    @Test
    fun historicalVoiceUsesPreferredProviderOnInitialLoad() {
        val historical = video().copy(player = "Alloha", dubbing = "Previous voice")
        val preferred = historical.copy(id = 2, player = "CVH")
        val otherVoice = historical.copy(id = 3, player = "CVH", dubbing = "Other voice")
        val state = YummyDroidUiState(route = AppRoute.Details(10),
            playbackProgress = progress().copy(groupKey = historical.groupKey))
        val loaded = LoadedAnimeDetails(details(), listOf(otherVoice, historical, preferred),
            false, otherVoice.groupKey)
        assertEquals(preferred.groupKey, state.withLoadedAnimeDetails(10, loaded).selectedVideoGroup)
        val offlineLoaded = loaded.copy(offlineMode = true,
            videos = listOf(otherVoice.copy(localPlaybackUrl = "file:///other.mp4"),
                historical.copy(localPlaybackUrl = "file:///previous.mp4"), preferred))
        assertEquals(historical.groupKey, state.withLoadedAnimeDetails(10, offlineLoaded).selectedVideoGroup)
    }

    @Test
    fun offlineSuccessClearsOnlineOnlyExtrasAndAnimeMark() {
        val state = YummyDroidUiState(
            route = AppRoute.Details(10),
            detailsExtras = LoadState.Error("old"),
            animeMark = LoadState.Error("old"),
        )

        val updated = state.withLoadedAnimeDetails(10, result(offlineMode = true))

        assertEquals(AnimeDetailsExtras(), updated.detailsExtras.readyDataOrNull())
        assertNull(updated.animeMark.readyDataOrNull())
        assertTrue(updated.offlineTitleMode && !updated.forcedOfflineMode)
        val back = backNavigationTransition(updated, { null }, { null }).state
        assertEquals(AppRoute.Home, back.route)
        assertNull(back.savedTitleId)
        assertEquals(state.homeSection, back.homeSection)
    }

    @Test
    fun staleSuccessCannotMutateAnotherRoute() {
        val state = YummyDroidUiState(route = AppRoute.Details(20))

        assertSame(state, state.withLoadedAnimeDetails(10, result()))
    }

    @Test
    fun aliasSuccessReplacesProvisionalRouteWithCanonicalAnimeId() {
        val state = YummyDroidUiState(route = AppRoute.Details(0))

        val updated = state.withLoadedAnimeDetails(0, result())

        assertEquals(AppRoute.Details(10), updated.route)
    }

    @Test
    fun extrasLoadingDoesNotMixProfileSubscriptionStateIntoDetails() {
        val loaded = AnimeDetailsExtras()
        val state = YummyDroidUiState(
            route = AppRoute.Details(10),
            details = LoadState.Ready(details()),
            videos = LoadState.Ready(listOf(video(subscribed = true))),
            globalSubscriptions = SubscriptionInboxState(),
        )

        val updated = state.withLoadedAnimeDetailsExtras(10, loaded)

        assertSame(loaded, updated.detailsExtras.readyDataOrNull())
        assertEquals(true, updated.videos.readyListOrEmpty().single().subscribed)
    }

    @Test
    fun offlineFailureRestoresPreviousNavigationEntryWhenAvailable() {
        val previous = navigationEntry(AppRoute.Home)
        val state = YummyDroidUiState(
            route = AppRoute.Details(10),
            navigationBackStack = listOf(previous),
        )

        val plan = state.screenPath().titleLoadFailure(10, java.net.UnknownHostException())
        val restore = assertIs<TitleLoadFailure.RestorePrevious>(plan)
        assertEquals(previous, restore.entry)
        assertEquals(emptyList(), restore.remainingBackStack)
    }

    @Test
    fun rootOfflineFailurePublishesOfflineSpecificState() {
        val history = listOf(progress())
        val state = YummyDroidUiState(
            route = AppRoute.Details(10),
            forcedOfflineMode = true,
            playbackProgress = progress(),
            playbackHistory = history,
        )

        val plan = state.screenPath().titleLoadFailure(10, java.io.IOException(), state.offlineTitleMode)
        val retry = assertIs<TitleLoadFailure.Retry>(plan)
        val published = state.withFailedAnimeDetails(10, retry.offlineUnavailable, "offline")

        assertEquals(LoadState.Error("offline"), published.details)
        assertEquals(LoadState.Error("offline"), published.videos)
        assertEquals(AnimeDetailsExtras(), published.detailsExtras.readyDataOrNull())
        assertNull(published.animeMark.readyDataOrNull())
        assertNull(published.playbackProgress)
        assertEquals(history, published.playbackHistory)
        assertEquals(true, published.forcedOfflineMode)
    }

    @Test
    fun genericFailurePublishesSharedErrorWithoutChangingConnectivity() {
        val state = YummyDroidUiState(
            route = AppRoute.Details(10),
            forcedOfflineMode = true,
            playbackProgress = progress(),
        )

        val plan = state.screenPath().titleLoadFailure(10, java.io.IOException())
        val retry = assertIs<TitleLoadFailure.Retry>(plan)
        val published = state.withFailedAnimeDetails(10, retry.offlineUnavailable, "server")

        assertEquals(LoadState.Error("server"), published.details)
        assertEquals(LoadState.Error("server"), published.videos)
        assertEquals(LoadState.Error("server"), published.detailsExtras)
        assertNull(published.animeMark.readyDataOrNull())
        assertNull(published.playbackProgress)
        assertEquals(true, published.forcedOfflineMode)
    }

    @Test
    fun staleFailureIsIgnored() {
        val state = YummyDroidUiState(route = AppRoute.Details(20))
        val plan = state.screenPath().titleLoadFailure(10, java.net.SocketException())
        assertIs<TitleLoadFailure.Ignore>(plan)
        assertSame(state, state.withFailedAnimeDetails(10, true, "offline"))
    }

    private fun result(offlineMode: Boolean = false): LoadedAnimeDetails {
        return LoadedAnimeDetails(
            details = details(),
            videos = listOf(video()),
            offlineMode = offlineMode,
            selectedVideoGroup = "CVH|Voice",
        )
    }

    private fun navigationEntry(route: AppRoute): NavigationEntry {
        return NavigationEntry(
            route = route,
            homeSection = BrowseSection.Catalog,
            filters = BrowseFilters(),
            searchQuery = "",
            selectedVideoGroup = null,
        )
    }

    private fun details(): AnimeDetails {
        return AnimeDetails(
            id = 10,
            title = "Anime 10",
            otherTitles = emptyList(),
            description = "",
            posterUrl = "",
            backdropUrl = null,
            year = 2026,
            rating = null,
            views = 0,
            status = "",
            type = "",
            minAge = "",
            genreTags = emptyList(),
            genres = emptyList(),
            episodeSummary = "",
            episodeAired = 0,
            episodeCount = 0,
            nextEpisodeText = "",
            durationSeconds = 0,
            ratingDetails = RatingDetails(),
            studios = emptyList(),
            creators = emptyList(),
            original = "",
            commentsCount = 0,
            listsCount = 0,
            translations = emptyList(),
            relatedAnime = emptyList(),
            screenshots = emptyList(),
            blockedIn = emptyList(),
        )
    }

    private fun video(subscribed: Boolean = false): VideoVariant {
        return VideoVariant(
            id = 1,
            animeId = 10,
            player = "CVH",
            dubbing = "Voice",
            episode = "1",
            url = "https://example.test/1",
            index = 1,
            durationSeconds = null,
            views = 0,
            subscribed = subscribed,
        )
    }

    private fun progress(): PlaybackProgress {
        return PlaybackProgress(
            animeId = 10,
            videoId = 1,
            animeTitle = "Anime 10",
            posterUrl = "",
            groupKey = "CVH|Voice",
            episode = "1",
            positionMs = 1_000,
            durationMs = 2_000,
            updatedAtMs = 3_000,
        )
    }
}
