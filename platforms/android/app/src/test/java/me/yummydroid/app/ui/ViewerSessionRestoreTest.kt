package me.yummydroid.app.ui

import android.app.Application
import androidx.work.Configuration
import java.io.IOException
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.job
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import me.yummydroid.app.*
import me.yummydroid.app.data.ApiHttpException
import me.yummydroid.app.data.HistoryAnimeCacheStorage
import me.yummydroid.app.data.PlaybackProgressStorage
import me.yummydroid.app.data.SiteHistoryMode
import me.yummydroid.app.data.UserProfile
import me.yummydroid.app.data.YummyAnimeRepository
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode

@RunWith(RobolectricTestRunner::class)
@Config(application = ViewerSessionRestoreTest.SessionApplication::class, sdk = [35])
@ConscryptMode(ConscryptMode.Mode.OFF)
class ViewerSessionRestoreTest {
    // Ending a rejected session cancels the previous viewer's notification work.
    class SessionApplication : Application(), Configuration.Provider {
        override val workManagerConfiguration = Configuration.Builder().build()
    }

    @Test
    fun guestOfflineAndLoadingViewersNeverStartVerification() = withSession {
        runtime.verifyYummyIdSession()
        assertFalse(operations.isActive)
        activateCachedViewer()
        val signedIn = state.value
        state.value = signedIn.copy(forcedOfflineMode = true)
        runtime.verifyYummyIdSession()
        assertFalse(operations.isActive)
        state.value = signedIn.copy(auth = signedIn.auth.copy(loading = true))
        runtime.verifyYummyIdSession()
        assertFalse(operations.isActive)
        assertTrue(paths.isEmpty())
        assertEquals(viewer, auth.readProfile())
    }

    @Test
    fun repeatedForegroundChecksShareOneLookupAndPreserveLocalCounters() = withSession {
        activateCachedViewer()
        val before = state.value
        runtime.verifyYummyIdSession()
        runtime.verifyYummyIdSession()
        awaitRequests()
        assertEquals(listOf("/profile"), paths)
        assertEquals(before, state.value)
        assertEquals(viewer, auth.readProfile())
        assertEquals("fixture", auth.readToken())
    }

    @Test
    fun resourceDenialDuringVerificationDoesNotSignOutTheViewer() = withSession {
        activateCachedViewer()
        profileResponse = { throw ApiHttpException(403, "Restricted") }
        runtime.verifyYummyIdSession()
        awaitRequests()
        assertEquals(listOf("/profile"), paths)
        assertEquals(AuthUiState(viewer), state.value.auth)
        assertEquals(viewer, auth.readProfile())
        assertEquals(0, clearedCaches)
    }

    @Test
    fun rejectionOfAnEarlierLoginCannotRemoveTheReplacementForTheSameViewer() = withSession {
        activateCachedViewer()
        val before = state.value
        profileResponse = {
            auth.saveSession("replacement", viewer)
            throw ApiHttpException(401, "Expired")
        }
        runtime.verifyYummyIdSession()
        awaitRequests()
        assertEquals(listOf("/profile"), paths)
        assertEquals("replacement", auth.readToken())
        assertEquals(before, state.value)
        assertEquals(0, clearedCaches)
    }

    @Test
    fun confirmedForegroundRejectionClearsViewerDataAndReloadsTheVisibleTitleAsGuest() = withSession {
        activateCachedViewer()
        val revision = state.value.contentSessionRevision
        profileResponse = { throw ApiHttpException(401, "Expired") }
        runtime.verifyYummyIdSession()
        awaitRequests()
        assertEquals(listOf("/profile"), paths)
        assertEquals(revision + 1, state.value.contentSessionRevision)
        assertEquals(listOf<Pair<Long?, Long>>(null to 10L), titleLoads)
        assertGuestAfterRejection()
    }

    @Test
    fun staleActivationDuringStartupCannotInterruptRestoringTheCurrentViewer() = withSession {
        auth.saveSession("fixture", viewer)
        profileResponse = { throw IOException("Disconnected") }
        runtime.restoreProfile()
        runtime.activateSession(viewer.copy(id = 7))
        awaitRequests()
        assertEquals(listOf("/profile/token", "/profile"), paths)
        assertEquals(AuthUiState(viewer), state.value.auth)
        assertEquals(viewer.id, progress.viewer.profileId)
    }

    @Test
    fun startingARestoreAfterAnActivationRequestKeepsTheNewerSession() = withSession {
        auth.saveSession("previous", viewer.copy(id = 7))
        runtime.activateSession(viewer.copy(id = 7))
        auth.saveSession("fixture", viewer)
        runtime.restoreProfile()
        awaitRequests()
        assertEquals(viewer.id, state.value.auth.profile?.id)
        assertFalse(state.value.auth.loading)
        assertEquals(viewer.id, progress.viewer.profileId)
        assertEquals(listOf<Pair<Long?, Long>>(viewer.id to 10L), titleLoads)
    }

    @Test
    fun remoteProfileCompletesAnIncompleteCacheAndLoadsTheTitleAsTheRestoredViewer() = withSession {
        auth.saveSession("fixture", viewer.copy(nickname = ""))
        assertNull(auth.readProfile())
        runtime.restoreProfile()
        awaitRequests()
        assertEquals(listOf("/profile/token", "/profile"), paths)
        assertEquals("Remote", state.value.auth.profile?.nickname)
        assertFalse(state.value.auth.loading)
        assertEquals(viewer.id, progress.viewer.profileId)
        assertEquals(listOf<Pair<Long?, Long>>(viewer.id to 10L), titleLoads)
    }

    @Test
    fun startupKeepsTheCachedViewerAfterAnInconclusiveProfileResponse() = withSession {
        auth.saveSession("fixture", viewer)
        profileResponse = { throw IOException("Disconnected") }
        runtime.restoreProfile()
        assertTrue(state.value.auth.loading)
        awaitRequests()
        assertEquals(listOf("/profile/token", "/profile"), paths)
        assertEquals(AuthUiState(viewer), state.value.auth)
        assertEquals(viewer.id, progress.viewer.profileId)
        assertEquals("renewed", auth.readToken())
        assertEquals(0, clearedCaches)
    }

    @Test
    fun startupCannotPublishADifferentAccountFromTheProfileResponse() = withSession {
        auth.saveSession("fixture", viewer)
        profileResponse = { """{"id":84,"nickname":"Different"}""" }
        runtime.restoreProfile()
        awaitRequests()
        assertEquals(listOf("/profile/token", "/profile"), paths)
        assertEquals(listOf(viewer.id to 10L, null to 10L), titleLoads)
        assertGuestAfterRejection()
    }

    @Test
    fun incompleteCachedViewerCannotHideARestoreErrorOrLoseTheRenewedSession() = withSession {
        auth.saveSession("fixture", viewer.copy(nickname = ""))
        assertNull(auth.readProfile())
        profileResponse = { throw IOException("Profile unavailable") }
        runtime.restoreProfile()
        awaitRequests()
        assertEquals(listOf("/profile/token", "/profile"), paths)
        assertEquals(AuthUiState(error = "Profile unavailable"), state.value.auth)
        assertEquals("renewed", auth.readToken())
        assertNull(progress.viewer.profileId)
        assertTrue(titleLoads.isEmpty())
        assertEquals(0, clearedCaches)
    }

    private fun withSession(test: suspend Session.() -> Unit) = runBlocking {
        withTimeout(10_000) { Session(this).test() }
    }

    private class Session(private val scope: CoroutineScope) {
        private val app = RuntimeEnvironment.getApplication()
        val auth = GuiAuditSession.create(app)
        val viewer = UserProfile(42, "Cached", "", unreadNotifications = 3)
        val state = MutableStateFlow(YummyDroidUiState(
            route = AppRoute.Details(10), homeSection = BrowseSection.Downloads,
            details = LoadState.Ready(hostAnimeDetails()),
        ))
        val operations = LatestStateOperationCoordinator()
        val progress = PlaybackProgressStorage(app).apply {
            switchProfile(42)
            check(setHistoryMode(this.viewer, SiteHistoryMode.Disabled))
            switchProfile(null)
        }
        val paths = mutableListOf<String>()
        val titleLoads = mutableListOf<Pair<Long?, Long>>()
        var clearedCaches = 0
        var profileResponse: () -> String = { """{"id":42,"nickname":"Remote"}""" }
        private val repository = YummyAnimeRepository(
            authStorage = auth,
            api = profileNavigationApi { request ->
                val path = request.url.encodedPath
                paths.add(path)
                when (path) {
                    "/profile/token" -> """{"token":"renewed"}"""
                    "/profile" -> profileResponse()
                    else -> error("Unexpected session request: $path")
                }
            },
        )
        private val current = { state.value }
        private val update: ((YummyDroidUiState) -> YummyDroidUiState) -> Unit = { change ->
            state.value = change(state.value)
        }
        private val retry: CaptchaRetry = { _, _ -> false }
        private val ratings = createAnimeRatingCoordinator(app, repository)
        private val delivery = ClientProgressDelivery()
        private val historyOps = LatestStateOperationCoordinator()
        private val history = createWatchHistoryCoordinator(progress, HistoryAnimeCacheStorage(app), repository, delivery)
        private val localSubscriptions = VideoSubscriptionCoordinator(
            fetchSubscriptions = { emptyList() }, fetchVideos = { emptyList() },
            subscribeVideo = { false }, unsubscribeVideo = { false }, deleteSubscription = { false },
        )
        val runtime = AuthStateRuntime(
            app, scope, repository, operations, delivery, historyOps, ratings,
            animeRatingStateRuntime = AnimeRatingStateRuntime(
                scope, ratings, currentState = current, updateState = update, authenticatedDetailsAnimeId = { null },
                cacheDetailsRouteState = {}, requestCaptchaRetry = retry, showErrorNotice = {},
            ),
            videoSubscriptionStateCoordinator = VideoSubscriptionStateCoordinator(
                scope, localSubscriptions, current, update, retry, {}, {}, {}, {},
            ),
            animeMarkCoordinator = AnimeMarkCoordinator(
                scope, current, update, repository.titleMarkActions, { null }, retry, {}, {}, {},
            ),
            playbackHistoryStateRuntime = PlaybackHistoryStateRuntime(
                scope, state, progress, history, delivery, historyOps, ProfilePlaybackHistoryCache(),
                saveProgressToSite = { _, _ -> error("Unexpected progress write") },
                requestCaptchaRetry = retry, isActiveProfile = { state.value.auth.profile?.id == it },
            ),
            profileNotificationStateRuntime = ProfileNotificationStateRuntime(
                scope, createProfileNotificationCoordinator(app, auth, repository), current, update, retry, {},
            ),
            browseContentCoordinator = BrowseContentCoordinator(
                scope, current, update, { error("Unexpected catalog lookup") }, { emptyList() }, { emptyList() },
                history, historyOps, retry, { "Offline" }, { 0L },
            ),
            detailsLoadOperations = LatestStateOperationCoordinator(),
            detailsExtrasOperations = LatestStateOperationCoordinator(),
            commentMutations = SerialStateOperationCoordinator(),
            currentState = current, updateState = update, onViewerChanged = {},
            clearDetailsRouteCache = { clearedCaches++ },
            loadAnimeDetails = { titleLoads.add(state.value.auth.profile?.id to it) },
            loadAnimeExtras = {}, enterLoginAndPasswordMessage = { "Missing input" }, offlineLoginMessage = { "Offline" },
        )

        fun activateCachedViewer() {
            auth.saveSession("fixture", viewer)
            progress.switchProfile(viewer.id)
            state.value = state.value.withSignedInProfile(viewer).copy(historyMode = SiteHistoryMode.Disabled)
        }

        suspend fun awaitRequests() {
            do {
                val pending = scope.coroutineContext.job.children.toList()
                pending.joinAll()
            } while (pending.isNotEmpty())
        }

        fun assertGuestAfterRejection() {
            assertNull(auth.readProfile())
            assertNull(auth.readToken())
            assertNull(progress.viewer.profileId)
            assertEquals(AuthUiState(), state.value.auth)
            assertEquals(AppRoute.Details(10), state.value.route)
            assertEquals(LoadState.Loading, state.value.details)
            assertEquals(1, clearedCaches)
        }
    }
}
