package me.yummydroid.app.ui

import android.app.Application
import java.io.IOException
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.job
import kotlinx.coroutines.joinAll
import me.yummydroid.app.*
import me.yummydroid.app.data.AnimeRatingSummary
import me.yummydroid.app.data.CaptchaRequiredException
import me.yummydroid.app.data.HistoryAnimeCacheStorage
import me.yummydroid.app.data.PlaybackProgressStorage
import me.yummydroid.app.data.UserProfile
import me.yummydroid.app.data.VideoVariant
import me.yummydroid.app.data.YummyAnimeRepository
import okhttp3.Request
import okio.Buffer
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
@ConscryptMode(ConscryptMode.Mode.OFF)
class ViewerRequestIsolationTest {
    @Test
    fun savedTitleCancelsOnlineExtrasWithoutReplacingTheLocalCard() = withViewer {
        val lookup = CompletableDeferred<Unit>()
        val runtime = details {
            lookup.complete(Unit)
            kotlinx.coroutines.awaitCancellation()
        }
        runtime.loadAnimeExtras(10)
        lookup.await()
        assertIs<LoadState.Loading>(state.value.detailsExtras)
        state.value = state.value.copy(savedTitleId = 10)
        runtime.loadAnimeExtras(10)
        awaitActions()
        assertEquals(LoadState.Ready(AnimeDetailsExtras()), state.value.detailsExtras)
        assertTrue(cachedTitles.isEmpty())
        assertFalse(state.value.forcedOfflineMode)
    }

    @Test
    fun offlineGuestSkipsAllExtrasLookups() = withViewer {
        state.value = state.value.copy(auth = AuthUiState(), forcedOfflineMode = true)
        progress.switchProfile(null)
        details { error("Offline rating lookup") }.loadAnimeExtras(10)
        awaitActions()
        assertEquals(LoadState.Ready(AnimeDetailsExtras()), state.value.detailsExtras)
        assertTrue(lookups.isEmpty())
        assertTrue(requests.isEmpty())
    }

    @Test
    fun viewerRatingAndRecommendationsAreCachedOnlyAfterTheyAreReady() = withViewer {
        details { 8 }.loadAnimeExtras(10)
        assertIs<LoadState.Loading>(state.value.detailsExtras)
        awaitActions()
        val extras = assertNotNull(state.value.detailsExtras.readyDataOrNull())
        assertEquals(8, extras.rating.userRating)
        assertEquals(listOf(11L), extras.recommendations.map { it.id })
        assertEquals(listOf(10L), cachedTitles)
    }

    @Test
    fun ratingFailureKeepsTheTitleAndAllowsAnExtrasRetry() = withViewer {
        var fail = true
        val runtime = details { if (fail) throw IOException("Rating unavailable") else 6 }
        val original = state.value.details
        runtime.loadAnimeExtras(10)
        awaitActions()
        assertEquals(LoadState.Error("Rating unavailable"), state.value.detailsExtras)
        assertEquals(original, state.value.details)
        assertTrue(cachedTitles.isEmpty())
        fail = false
        runtime.loadAnimeExtras(10)
        awaitActions()
        assertEquals(6, state.value.detailsExtras.readyDataOrNull()?.rating?.userRating)
        assertEquals(listOf(10L), cachedTitles)
    }

    @Test
    fun completedLookupCannotReplaceTheNextViewersExtras() = withViewer {
        val next = LoadState.Ready(AnimeDetailsExtras(rating = AnimeRatingSummary(userRating = 2)))
        details {
            state.value = state.value.copy(auth = AuthUiState(UserProfile(9, "Next", "")), detailsExtras = next)
            8
        }.loadAnimeExtras(10)
        awaitActions()
        assertEquals(next, state.value.detailsExtras)
        assertTrue(cachedTitles.isEmpty())
    }

    @Test
    fun offlineEpisodeEditPersistsOnlyTheSelectedVoiceAndClearsItsLastEntry() = withViewer {
        state.value = state.value.copy(forcedOfflineMode = true)
        playback.setEpisodesWatched(listOf(episode), true)
        awaitActions()
        val stored = progress.readForProfile(42, 10).single()
        assertEquals(episode.id, stored.videoId)
        assertEquals(stored.durationMs, stored.positionMs)
        assertEquals(stored, state.value.playbackProgress)
        assertEquals(listOf(stored), cache.historyForAnime(42, 10))
        assertEquals(setOf(101L, 102L), progress.pendingChanges(42).single().targetedVideoIds.toSet())

        playback.setEpisodesWatched(listOf(episode), false)
        awaitActions()
        assertNull(state.value.playbackProgress)
        assertTrue(state.value.playbackHistory.isEmpty())
        assertTrue(progress.readForProfile(42, 10).isEmpty())
        assertTrue(cache.historyForAnime(42, 10).isEmpty())
        assertEquals(listOf(10L), clearedTitles)
        assertTrue(requests.isEmpty())
    }

    @Test
    fun progressActionsIgnoreAnAccountThatNoLongerOwnsTheStore() = withViewer {
        progress.switchProfile(9)
        playback.setEpisodesWatched(listOf(episode), true)
        playback.resetAnimeWatchProgress(10)
        awaitActions()
        assertTrue(progress.pendingChanges().isEmpty())
        assertTrue(clearedTitles.isEmpty())
        assertTrue(requests.isEmpty())
    }

    @Test
    fun resetSendsEveryKnownVideoForThisTitleAndAcknowledgesOnlyAfterSuccess() = withViewer {
        val stored = watchHistoryProgress(10, 104, episode = "2", updatedAtMs = 100)
        progress.replaceAll(listOf(stored))
        state.value = state.value.copy(playbackHistory = listOf(stored), playbackProgress = stored)
        playback.resetAnimeWatchProgress(10)
        awaitActions()
        val delete = requests.single()
        assertEquals("DELETE", delete.method)
        assertTrue(delete.url.encodedPath.endsWith("/video"))
        val body = Buffer()
        assertNotNull(delete.body).writeTo(body)
        assertEquals("""{"video_ids":[101,102,103,104]}""", body.readUtf8())
        assertTrue(assertNotNull(progress.pendingReset(42, 10)).sent)
        assertTrue(progress.readForProfile(42, 10).isEmpty())
        assertNull(state.value.playbackProgress)
        assertTrue(notices.isEmpty())
    }

    @Test
    fun resettingFromHistoryRefreshesTheListAfterTheDeletion() = withViewer {
        state.value = state.value.copy(homeSection = BrowseSection.History)
        respond = { if (it.method == "GET") "[]" else "true" }
        playback.resetAnimeWatchProgress(10)
        awaitActions()
        assertEquals(listOf("DELETE", "GET"), requests.map { it.method })
        assertTrue(requests.last().url.encodedPath.endsWith("/video/watch-history"))
        assertEquals(1L, state.value.historyBrowseRevision)
        assertTrue(state.value.historyAnime.readyListOrEmpty().isEmpty())
        assertTrue(notices.isEmpty())
    }

    @Test
    fun explicitWatchedEditSynchronizesOnlyMatchingMirrors() = withViewer {
        respond = { if (it.method == "GET") "[]" else "true" }
        playback.setEpisodesWatched(listOf(episode), true)
        awaitActions()
        val writes = requests.filter { it.method == "PUT" }
        assertEquals(listOf("101", "102"), writes.map { it.url.pathSegments.last() })
        assertTrue(progress.pendingChanges(42).single().sent)
        assertEquals(episode.id, state.value.playbackProgress?.videoId)
    }

    @Test
    fun failedDeletionStaysPendingAndReportsOnlyToItsOwner() = withViewer {
        respond = { throw IOException("Connection interrupted") }
        playback.resetAnimeWatchProgress(10)
        awaitActions()
        assertEquals(listOf("Connection interrupted"), notices)
        assertFalse(assertNotNull(progress.pendingReset(42, 10)).sent)
        assertEquals(listOf(10L), clearedTitles)
    }

    @Test
    fun lateFailureCannotNotifyANewViewerOrAcknowledgeThePreviousReset() = withViewer {
        respond = {
            progress.switchProfile(9)
            throw IOException("Previous session failed")
        }
        playback.resetAnimeWatchProgress(10)
        awaitActions()
        assertEquals(1, requests.size)
        assertFalse(assertNotNull(progress.pendingReset(42, 10)).sent)
        assertNull(progress.pendingReset(9, 10))
        assertTrue(notices.isEmpty())
    }

    @Test
    fun verificationRetrySendsTheStillPendingResetOnlyOnce() = withViewer {
        respond = { throw CaptchaRequiredException("Verification required") }
        playback.resetAnimeWatchProgress(10)
        awaitActions()
        assertFalse(assertNotNull(progress.pendingReset(42, 10)).sent)
        assertTrue(notices.isEmpty())
        respond = { "true" }
        val retry = assertNotNull(verification)
        retry()
        awaitActions()
        retry()
        awaitActions()
        assertTrue(assertNotNull(progress.pendingReset(42, 10)).sent)
        assertEquals(listOf("DELETE", "DELETE"), requests.map { it.method })
    }

    private fun withViewer(test: suspend Viewer.() -> Unit) = withIsolatedWidgetHistory { Viewer(this).test() }

    private class Viewer(private val scope: CoroutineScope) {
        private val app = RuntimeEnvironment.getApplication()
        private val profile = UserProfile(42, "Viewer", "")
        val episode = VideoVariant(
            id = 101, animeId = 10, player = "CVH", dubbing = "Studio A", episode = "1",
            url = "https://video.test/local", index = 1, durationSeconds = 120, views = 0,
        )
        private val available = listOf(
            episode, episode.copy(id = 102, player = "Mirror"), episode.copy(id = 103, dubbing = "Studio B"),
            episode.copy(id = 201, animeId = 20),
        )
        val state = MutableStateFlow(YummyDroidUiState(
            route = AppRoute.Details(10), auth = AuthUiState(profile),
            details = LoadState.Ready(hostAnimeDetails()), videos = LoadState.Ready(available),
        ))
        val progress = PlaybackProgressStorage(app).apply { switchProfile(profile.id) }
        val cache = ProfilePlaybackHistoryCache()
        val notices = mutableListOf<String>()
        val lookups = mutableListOf<Long>()
        val cachedTitles = mutableListOf<Long>()
        val clearedTitles = mutableListOf<Long>()
        val requests = mutableListOf<Request>()
        var respond: (Request) -> String = { "true" }
        var verification: (suspend () -> Unit)? = null
        private val repository = YummyAnimeRepository(
            api = profileNavigationApi { request ->
                requests.add(request)
                respond(request)
            },
            authStorage = GuiAuditSession.create(app).apply { saveSession("fixture", profile) },
        )
        private val current = { state.value }
        private val update: ((YummyDroidUiState) -> YummyDroidUiState) -> Unit = { state.value = it(state.value) }
        private val active: (Long) -> Boolean = { !state.value.forcedOfflineMode && state.value.auth.profile?.id == it }
        private val retry: CaptchaRetry = { failure, action ->
            if (failure is CaptchaRequiredException) verification = action
            failure is CaptchaRequiredException
        }
        private val storage = HistoryAnimeCacheStorage(app).apply { save(hostAnime(10)) }
        private val delivery = ClientProgressDelivery()
        private val history = createWatchHistoryCoordinator(progress, storage, repository, delivery)
        private val operations = LatestStateOperationCoordinator()
        private val browse = BrowseContentCoordinator(
            scope, current, update, { error("Unexpected catalog lookup") }, { emptyList() }, { emptyList() },
            history, operations, retry, { "Offline" }, { 0L },
        )
        private val marks = AnimeMarkCoordinator(
            scope, current, update, repository.titleMarkActions, { null }, retry, {}, {}, {},
        )

        fun details(rating: suspend () -> Int?) = AnimeDetailsStateRuntime(
            scope, progress,
            createAnimeDetailsLoadCoordinator(repository, createAnimeRatingCoordinator(app, repository), storage, progress),
            AnimeDetailsExtrasCoordinator(
                fetchRecommendations = { lookups.add(it); listOf(hostAnime(11)) },
                fetchRatingSummary = { lookups.add(it); AnimeRatingSummary() },
                resolveEffectiveRating = { _, _, _ -> rating() },
            ),
            marks,
            VideoSubscriptionStateCoordinator(
                scope, createVideoSubscriptionCoordinator(repository), current, update, retry, {}, {}, {}, {},
            ),
            browse, LatestStateOperationCoordinator(), LatestStateOperationCoordinator(),
            SerialStateOperationCoordinator(), repository::addAnimeComment, SerialStateOperationCoordinator(),
            current, update, saveBrowseFilters = { state.value.settings },
            detailsRouteCache = ClientTitleCache { state.value.contentContext() },
            cacheCurrentDetailsRouteState = {}, cacheDetailsRouteState = { cachedTitles.add(it) },
            updateCachedPlaybackProgress = { _, _, _ -> }, restoreNavigationEntry = { _, _, _ -> },
            authenticatedDetailsAnimeId = { null }, requestCaptchaRetry = retry,
            offlineUnavailableMessage = { "Offline" }, showNotice = { notices.add(it) },
        )

        private val session = PlaybackSessionCoordinator(
            scope, PlaybackSourceCoordinator(
                resolveLocalStream = { error("Unexpected playback") },
                resolveBestPlayback = { _, _, _, _ -> error("Unexpected source lookup") },
                couldNotSelectSourceMessage = { "No source" },
            ),
            current, update, { playback, _, _ -> playback }, { "https://site.test" }, { "Offline" }, { "Timeout" }, {},
        )
        val playback = PlaybackActionRuntime(
            scope, repository, session, marks,
            PlaybackHistoryStateRuntime(
                scope, state, progress, history, delivery, operations, cache, repository::saveProfileProgress, retry, active,
            ),
            progress, storage, delivery, cache, browse, current, update,
            updateCachedPlaybackProgress = { _, _ -> }, clearCachedPlaybackProgress = { clearedTitles.add(it) },
            isActiveProfile = active, requestCaptchaRetry = retry, playbackFailureReason = { "Unavailable" },
            openAnime = { _, _ -> error("Unexpected navigation") }, showNotice = { notices.add(it) },
        )

        suspend fun awaitActions() {
            // A successful write can launch a sibling history refresh in the same scope.
            while (true) {
                val actions = scope.coroutineContext.job.children.toList()
                if (actions.isEmpty()) return
                actions.joinAll()
            }
        }
    }
}
