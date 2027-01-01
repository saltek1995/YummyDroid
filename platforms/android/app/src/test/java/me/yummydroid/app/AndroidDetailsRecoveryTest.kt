package me.yummydroid.app

import android.app.Application
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.job
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import me.yummydroid.app.data.Anime
import me.yummydroid.app.data.AnimeDetails
import me.yummydroid.app.data.AnimeRatingSummary
import me.yummydroid.app.data.MarkIntent
import me.yummydroid.app.data.PlaybackProgressStorage
import me.yummydroid.app.data.RepositoryContent
import me.yummydroid.app.data.SimilarTitlesResult
import me.yummydroid.app.data.TitleMarkActions
import me.yummydroid.app.data.UserAnimeListMark
import me.yummydroid.app.data.UserAnimeMark
import me.yummydroid.app.data.UserProfile
import me.yummydroid.app.data.VideoVariant
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class AndroidDetailsRecoveryTest {
    @Test
    fun startingPlaybackDuringTheInitialExtrasLoadKeepsTheResultForBack() = withVisit {
        val source = state.navigationEntry()
        val related = hostAnime(11)
        details.loadAnimeExtras(10)
        extrasStarted.await()
        val player = startPlayback()
        recommendations.complete(listOf(related))
        settle()
        assertSame(player, state.route)
        assertEquals(listOf(related), state.detailsExtras.readyDataOrNull()?.recommendations)
        backToCachedTitle()
        assertEquals(source, state.navigationEntry())
        assertEquals(listOf(related), state.detailsExtras.readyDataOrNull()?.recommendations)
        assertTrue(titleReads.isEmpty())
    }

    @Test
    fun startingPlaybackDuringASimilarRetryDoesNotCacheAPermanentlyLoadingRow() = withVisit {
        val extras = AnimeDetailsExtras(
            similar = SimilarTitlesResult(failed = true), rating = AnimeRatingSummary(userRating = 8),
        )
        state = state.copy(detailsExtras = LoadState.Ready(extras))
        details.retrySimilarTitles()
        extrasStarted.await()
        assertNull(state.detailsExtras.readyDataOrNull()?.similar)
        val player = startPlayback()
        val titles = listOf(hostAnime(12))
        recommendations.complete(titles)
        settle()
        val latest = extras.copy(similar = SimilarTitlesResult(titles))
        assertSame(player, state.route)
        assertEquals(latest, cache[10]?.detailsExtras?.readyDataOrNull())
        backToCachedTitle()
        assertEquals(latest, state.detailsExtras.readyDataOrNull())
        assertTrue(titleReads.isEmpty())
    }

    @Test
    fun aPlayerWithAnotherRetainedTitleRejectsTheOldExtrasAndTheirErrors() {
        for (fail in listOf(false, true)) withVisit {
            val release = CompletableDeferred<Unit>()
            resolveRating = {
                release.await()
                if (fail) error("Previous title")
                7
            }
            details.loadAnimeExtras(10)
            extrasStarted.await()
            startPlayback()
            val replacement = AnimeDetailsExtras(rating = AnimeRatingSummary(userRating = 4))
            state = state.copy(
                details = LoadState.Ready(hostAnimeDetails(20)), detailsExtras = LoadState.Ready(replacement),
            )
            recommendations.complete(listOf(hostAnime(11)))
            release.complete(Unit)
            settle()
            assertSame(replacement, state.detailsExtras.readyDataOrNull())
            assertNull(cache[10])
            assertTrue(notices.isEmpty())
        }
    }

    @Test
    fun leavingForHomeDuringARetryCannotPopulateOrCacheTheHiddenTitle() = withVisit {
        state = state.copy(detailsExtras = LoadState.Ready(AnimeDetailsExtras(similar = SimilarTitlesResult(failed = true))))
        details.retrySimilarTitles()
        extrasStarted.await()
        state = backNavigationTransition(state, { null }, cache::get).state
        assertEquals(AppRoute.Home, state.route)
        val home = state
        recommendations.complete(listOf(hostAnime(11)))
        settle()
        assertSame(home, state)
        assertNull(cache[10])
    }

    @Test
    fun subscriptionConfirmedDuringARefreshDiscardsTheOldVideosAndCachesOnlyTheNewResponse() = withVisit {
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        fetch = {
            if (titleReads.size == 1) {
                started.complete(Unit)
                release.await()
                hostAnimeDetails().copy(title = "Stale") to listOf(episode)
            } else {
                hostAnimeDetails().copy(title = "Updated") to listOf(episode.copy(subscribed = true))
            }
        }
        recommendations.complete(emptyList())
        details.loadAnimeDetails(10)
        started.await()
        subscriptions.toggle(episode, showNotice = true)
        assertTrue(subscriptionConfirmed.await())
        assertTrue(state.videos.readyListOrEmpty().single().subscribed)
        release.complete(Unit)
        settle()
        assertEquals(listOf(10L, 10L), titleReads)
        assertEquals(listOf(episode.id), subscriptionWrites)
        assertEquals(listOf("Updated"), savedSummaries)
        assertFalse("Stale" in publishedTitles)
        assertEquals("Updated", state.details.readyDataOrNull()?.title)
        assertTrue(state.videos.readyListOrEmpty().single().subscribed)
        assertEquals(state.videos, cache[10]?.videos)
    }

    @Test
    fun aFailedRefreshFromAnEarlierSessionCannotReplaceTheSameViewersNewVisit() = withVisit {
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        fetch = {
            started.complete(Unit)
            release.await()
            error("Old session failed")
        }
        details.loadAnimeDetails(10)
        started.await()
        val next = state.copy(contentSessionRevision = state.contentSessionRevision + 1).withContentContextTransition(state)
        state = next.copy(
            detailsContentContext = next.contentContext(),
            details = LoadState.Ready(hostAnimeDetails().copy(title = "Restored")),
        )
        val restored = state
        release.complete(Unit)
        settle()
        assertSame(restored, state)
        assertTrue(notices.isEmpty())
        assertNull(cache[10])
    }

    @Test
    fun aPendingListEditCanUpdateOnlyTheMatchingTitleBehindThePlayer() {
        for (retainedId in listOf(10L, 20L)) withVisit {
            val started = CompletableDeferred<Unit>()
            val reply = CompletableDeferred<UserAnimeMark>()
            writeMark = { id, intent ->
                assertEquals(10L, id)
                assertEquals(MarkIntent.ListMark(UserAnimeListMark.Planned), intent)
                started.complete(Unit)
                reply.await()
            }
            marks.selectListMark(UserAnimeListMark.Planned)
            started.await()
            val player = startPlayback()
            if (retainedId != 10L) {
                state = state.copy(details = LoadState.Ready(hostAnimeDetails(retainedId)), animeMark = LoadState.Ready(null))
            }
            val confirmed = UserAnimeMark(UserAnimeListMark.Planned, isFavorite = true)
            reply.complete(confirmed)
            settle()
            assertSame(player, state.route)
            assertEquals(confirmed.takeIf { retainedId == 10L }, state.animeMark.readyDataOrNull())
            assertTrue(notices.isEmpty())
        }
    }

    @Test
    fun disappearingSavedTitleReturnsToDownloadsWithoutLookingUpTheOnlineTitle() = withVisit {
        val parent = YummyDroidUiState(homeSection = BrowseSection.Downloads).navigationEntry()
        state = state.copy(
            savedTitleId = 10, navigationBackStack = listOf(parent), offlineEntries = LoadState.Ready(emptyList()),
        )
        details.loadAnimeDetails(10)
        settle()
        assertEquals(parent, state.navigationEntry())
        assertTrue(state.navigationBackStack.isEmpty())
        assertNull(state.savedTitleId)
        assertFalse(state.forcedOfflineMode)
        assertEquals(listOf("Offline"), notices)
        assertTrue(titleReads.isEmpty())
    }

    @Test
    fun anOfflineRootWithoutLocalStorageShowsTheUnavailableStateAndNeverUsesTheOnlineLoader() = withVisit {
        state = state.copy(
            auth = AuthUiState(), forcedOfflineMode = true, networkUnavailable = true,
            playbackProgress = watchHistoryProgress(10, episode.id, updatedAtMs = 1),
        )
        details.loadAnimeDetails(10)
        settle()
        assertEquals(AppRoute.Details(10), state.route)
        assertEquals(LoadState.Error("Offline"), state.details)
        assertEquals(LoadState.Error("Offline"), state.videos)
        assertNull(state.playbackProgress)
        assertEquals(AnimeDetailsExtras(), state.detailsExtras.readyDataOrNull())
        assertTrue(titleReads.isEmpty())
        assertTrue(notices.isEmpty())
    }

    private fun withVisit(test: suspend Visit.() -> Unit) = runBlocking {
        withTimeout(10_000) { Visit(this).test() }
    }

    private class Visit(private val scope: CoroutineScope) {
        val episode = planEpisode(101).copy(animeId = 10, url = "")
        private val viewer = UserProfile(42, "Viewer", "")
        var state = YummyDroidUiState(
            auth = AuthUiState(profile = viewer), route = AppRoute.Details(10), titleVisit = 2,
            details = LoadState.Ready(hostAnimeDetails()), videos = LoadState.Ready(listOf(episode)),
            detailsExtras = LoadState.Ready(AnimeDetailsExtras()),
        ).let { it.copy(detailsContentContext = it.contentContext()) }
        val cache = ClientTitleCache<DetailsRouteCache> { state.contentContext() }
        val notices = mutableListOf<String>()
        val publishedTitles = mutableListOf<String>()
        val savedSummaries = mutableListOf<String>()
        val titleReads = mutableListOf<Long>()
        val subscriptionWrites = mutableListOf<Long>()
        val subscriptionConfirmed = CompletableDeferred<Boolean>()
        val extrasStarted = CompletableDeferred<Unit>()
        val recommendations = CompletableDeferred<List<Anime>>()
        var resolveRating: suspend () -> Int? = { null }
        var fetch: suspend () -> Pair<AnimeDetails, List<VideoVariant>> = { error("Unexpected title lookup") }
        var writeMark: suspend (Long, MarkIntent) -> UserAnimeMark = { _, _ -> error("Unexpected mark") }
        private val current = { state }
        private val update: ((YummyDroidUiState) -> YummyDroidUiState) -> Unit = { change ->
            state = change(state)
            state.details.readyDataOrNull()?.let { publishedTitles += it.title }
        }
        private val authenticated = { state.auth.profile?.let { (state.route as? AppRoute.Details)?.animeId } }
        private val retry: CaptchaRetry = { _, _ -> false }
        val marks = AnimeMarkCoordinator(
            scope, current, update, TitleMarkActions({ null }) { id, intent -> writeMark(id, intent) },
            authenticated, retry, ::save, notices::add, { error("Unexpected automatic mark") },
        )
        val subscriptions = VideoSubscriptionStateCoordinator(
            scope, VideoSubscriptionCoordinator(
                fetchSubscriptions = { emptyList() }, fetchVideos = { emptyList() },
                subscribeVideo = { subscriptionWrites += it; true }, unsubscribeVideo = { error("Unexpected unsubscribe") },
                deleteSubscription = { error("Unexpected deletion") },
            ),
            current, update, retry, ::save, {}, { subscriptionConfirmed.complete(it) }, notices::add,
        )
        private val browse = BrowseContentCoordinator(
            scope, current, update, { error("Unexpected catalog lookup") }, { emptyList() }, { emptyList() },
            watchHistoryCoordinator(mutableListOf()), requestCaptchaRetry = retry,
            historyUnavailableMessage = { "Offline" }, monotonicClockMs = { 0L },
        )
        val details = AnimeDetailsStateRuntime(
            scope, PlaybackProgressStorage(RuntimeEnvironment.getApplication()).also { it.switchProfile(viewer.id) },
            AnimeDetailsLoadCoordinator(
                fetchAnimeWithVideos = { titleReads += it; RepositoryContent(fetch()) },
                fetchAnimeWithVideosByAlias = { error("Unexpected alias") },
                resolveEffectiveRating = { _, value, _ -> value }, saveAnimeSummary = { savedSummaries += it.title },
                ioDispatcher = Dispatchers.Unconfined,
            ),
            AnimeDetailsExtrasCoordinator(
                fetchRecommendations = { extrasStarted.complete(Unit); recommendations.await() },
                fetchRatingSummary = { AnimeRatingSummary() }, resolveEffectiveRating = { _, _, _ -> resolveRating() },
            ),
            marks, subscriptions, browse, LatestStateOperationCoordinator(), LatestStateOperationCoordinator(),
            SerialStateOperationCoordinator(), { _, _, _ -> error("Unexpected comment") }, SerialStateOperationCoordinator(),
            current, update, { state.settings }, cache, {}, ::save, { _, _, _ -> },
            restoreNavigationEntry = { entry, stack, preserve ->
                state = restoreNavigationEntryTransition(state, entry, stack, null, null, preserve).state
            },
            authenticatedDetailsAnimeId = authenticated, requestCaptchaRetry = retry,
            offlineUnavailableMessage = { "Offline" }, showNotice = notices::add,
        )

        private fun save(id: Long) {
            state.toDetailsRouteCacheOrNull(id)?.let { cache.save(id, it.context, it) }
        }

        fun startPlayback(): AppRoute.Player {
            val player = AppRoute.Player(episode, "Anime 10", startPositionMs = 32_000L, playWhenReady = false)
            val path = state.screenPath().play(player)
            state = state.copy(route = player, navigationBackStack = path.parents)
            return player
        }

        suspend fun backToCachedTitle() {
            val back = backNavigationTransition(state, { null }, cache::get)
            assertEquals(listOf(NavigationEffect.OpenAnime(10)), back.effects)
            state = back.state
            details.openAnime(10, pushCurrent = false)
            settle()
        }

        suspend fun settle() {
            while (true) {
                val work = scope.coroutineContext.job.children.toList()
                if (work.isEmpty()) return
                work.joinAll()
            }
        }
    }
}
