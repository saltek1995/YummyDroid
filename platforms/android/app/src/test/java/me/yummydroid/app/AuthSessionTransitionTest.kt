package me.yummydroid.app

import android.app.Application
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.job
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.runBlocking
import me.yummydroid.app.data.AuthStorage
import me.yummydroid.app.data.CaptchaRequiredException
import me.yummydroid.app.data.HistoryAnimeCacheStorage
import me.yummydroid.app.data.PlaybackProgressStorage
import me.yummydroid.app.data.UserProfile
import me.yummydroid.app.data.YummyAnimeRepository
import me.yummydroid.app.ui.profileNavigationApi
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class AuthSessionTransitionTest {
    @Test
    fun duplicateSubmitAndOfflineFailureLeaveThePreviousViewerInPlace() = runBlocking {
        val session = Session(this)
        val previous = session.state.value.withSignedInProfile(UserProfile(42, "Previous", ""))
        session.state.value = previous
        session.runtime.login("  ", "example")
        assertEquals("Missing credentials", session.state.value.auth.error)
        session.runtime.login("next", "example", remember = true)
        session.runtime.login("", "")
        assertEquals(previous.auth.copy(loading = true), session.state.value.auth)
        session.awaitAuth()
        assertEquals(previous.copy(auth = previous.auth.copy(error = "Offline")), session.state.value)
    }

    @Test
    fun dismissingAQueuedSignInPreventsALateFailureFromOpeningTheGuestForm() = runBlocking {
        val session = Session(this)
        session.runtime.login("guest", "example")
        assertTrue(session.state.value.auth.loading)
        session.runtime.cancelLogin()
        session.awaitAuth()
        assertEquals(AuthUiState(), session.state.value.auth)
        assertEquals(0L, session.state.value.contentSessionRevision)
    }

    @Test
    fun staleAccountSelectionCannotCancelAPendingLoginAndLeaveTheFormBusy() = runBlocking {
        val session = Session(this)
        session.runtime.login("next", "example")
        session.runtime.activateSession(UserProfile(7, "Old", ""))
        session.awaitAuth()
        assertEquals(AuthUiState(error = "Offline"), session.state.value.auth)
        session.runtime.login("", "")
        assertEquals("Missing credentials", session.state.value.auth.error)
    }

    @Test
    fun staleActivationAndBackgroundRejectionDoNotReplaceTheCurrentViewer() = runBlocking {
        val session = Session(this)
        val active = session.state.value.withSignedInProfile(UserProfile(42, "Current", ""))
        session.state.value = active
        session.runtime.activateSession(UserProfile(7, "Old", ""))
        session.awaitAuth()
        session.runtime.onBackgroundSessionRejected(7)
        assertEquals(active, session.state.value)
    }

    @Test
    fun cancellingVerificationDropsTheOldDraftAndTheNextAnswerResumesOnlyOnce() = runBlocking {
        val session = Session(this)
        val challenge = CaptchaRequiredException("Verification")
        val resumed = mutableListOf<String>()
        assertTrue(session.runtime.requestScreenVerification(challenge) { resumed += "old" })
        val first = session.state.value.auth.captchaRequestNonce
        assertTrue(first > 0)
        assertFalse(session.runtime.requestCaptchaRetry(challenge) { resumed += "background" })
        session.runtime.cancelCaptchaChallenge(" ")
        session.runtime.submitCaptchaResponse("late")
        assertEquals(AuthUiState(), session.state.value.auth)
        assertTrue(session.runtime.requestScreenVerification(challenge) { resumed += "current" })
        assertTrue(session.state.value.auth.captchaRequestNonce > first)
        session.runtime.submitCaptchaResponse("answer")
        session.runtime.submitCaptchaResponse("duplicate")
        assertEquals(listOf("current"), resumed)
        assertEquals(0L, session.state.value.auth.captchaRequestNonce)
    }

    @Test
    fun guestDetailsRequireSignInAndOfflineViewerCannotWriteToTheSite() = runBlocking {
        val session = Session(this)
        session.state.value = YummyDroidUiState(route = AppRoute.Details(12))
        assertNull(session.runtime.authenticatedDetailsAnimeIdOrNull())
        assertEquals(AUTH_REQUIRED_ERROR_KEY, session.state.value.auth.error)
        session.state.value = session.state.value.withSignedInProfile(UserProfile(42, "Viewer", ""))
        assertEquals(12L, session.runtime.authenticatedDetailsAnimeIdOrNull())
        assertTrue(session.runtime.isActiveProfile(42))
        session.state.value = session.state.value.copy(forcedOfflineMode = true)
        assertFalse(session.runtime.isActiveProfile(42))
    }

    private class Session(private val scope: CoroutineScope) {
        val state = MutableStateFlow(YummyDroidUiState())
        private val app = RuntimeEnvironment.getApplication()
        private val auth = AuthStorage(app)
        private val repository = YummyAnimeRepository(
            api = profileNavigationApi { error("Unexpected network request") },
            authStorage = auth,
            isNetworkAvailable = { false },
        )
        private val current = { state.value }
        private val update: ((YummyDroidUiState) -> YummyDroidUiState) -> Unit = { state.value = it(state.value) }
        private val retry: CaptchaRetry = { _, _ -> false }
        private val operations = LatestStateOperationCoordinator()
        private val delivery = ClientProgressDelivery()
        private val historyOperations = LatestStateOperationCoordinator()
        private val progress = PlaybackProgressStorage(app)
        private val history = createWatchHistoryCoordinator(progress, HistoryAnimeCacheStorage(app), repository, delivery)
        private val ratings = createAnimeRatingCoordinator(app, repository)
        private val ratingState = AnimeRatingStateRuntime(
            scope, ratings, currentState = current, updateState = update, authenticatedDetailsAnimeId = { null },
            cacheDetailsRouteState = {}, requestCaptchaRetry = retry, showErrorNotice = {},
        )
        private val subscriptions = VideoSubscriptionStateCoordinator(
            scope, createVideoSubscriptionCoordinator(repository), current, update, retry, {}, {}, {}, {},
        )
        private val marks = AnimeMarkCoordinator(
            scope, current, update, repository.titleMarkActions, { null }, retry, {}, {}, {},
        )
        private val historyState = PlaybackHistoryStateRuntime(
            scope, state, progress, history, delivery, historyOperations, ProfilePlaybackHistoryCache(),
            saveProgressToSite = { _, _ -> error("Unexpected history write") },
            requestCaptchaRetry = retry, isActiveProfile = { false },
        )
        private val notifications = ProfileNotificationStateRuntime(
            scope, createProfileNotificationCoordinator(app, auth, repository), current, update, retry, {},
        )
        private val browse = BrowseContentCoordinator(
            scope, current, update, { error("Unexpected catalog request") }, { emptyList() }, { emptyList() },
            history, historyOperations, retry, { "Unavailable" }, { 0L },
        )
        val runtime = AuthStateRuntime(
            app, scope, repository, operations, delivery, historyOperations, ratings, ratingState, subscriptions,
            marks, historyState, notifications, browse, LatestStateOperationCoordinator(), LatestStateOperationCoordinator(),
            SerialStateOperationCoordinator(), current, update,
            onViewerChanged = { error("Unexpected viewer change") }, clearDetailsRouteCache = {},
            loadAnimeDetails = {}, loadAnimeExtras = {},
            enterLoginAndPasswordMessage = { "Missing credentials" }, offlineLoginMessage = { "Offline" },
        )

        suspend fun awaitAuth() {
            do {
                val pending = scope.coroutineContext.job.children.toList()
                pending.joinAll()
            } while (pending.isNotEmpty())
        }
    }
}
