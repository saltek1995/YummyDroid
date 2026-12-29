package me.yummydroid.app

import java.io.IOException
import java.net.SocketException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import me.yummydroid.app.data.ApiHttpException
import me.yummydroid.app.data.CaptchaRequiredException
import me.yummydroid.app.data.CommittedMutationRefreshException
import me.yummydroid.app.data.MarkIntent
import me.yummydroid.app.data.OfflineAccountAction
import me.yummydroid.app.data.OfflineAccountAction.Favorite
import me.yummydroid.app.data.OfflineAccountAction.Rating
import me.yummydroid.app.data.OfflineAccountActionQueue
import me.yummydroid.app.data.TitleMarkActions
import me.yummydroid.app.data.UserAnimeMark
import me.yummydroid.app.data.UserProfile
import me.yummydroid.app.data.sameFieldAs

class AccountEditRuntimeTest {
    private val profile = UserProfile(1, "Alice", "")
    private val offline = YummyDroidUiState(
        route = AppRoute.Details(10),
        auth = AuthUiState(profile = profile),
        forcedOfflineMode = true,
        cardAnimeRatings = mapOf(10L to 9),
    )
    private val state = MutableStateFlow(offline)
    private val queue = TestQueue()
    private val applied = mutableListOf<OfflineAccountAction>()
    private var finishedReplays = 0
    private var connected = false

    private fun CoroutineScope.runtime(awaitDirectEdits: suspend () -> Unit = {}) = AccountEditRuntime(
        scope = this,
        state = state,
        update = { transform -> state.value = transform(state.value) },
        storage = queue,
        connected = { connected },
        applied = { owner, action, _ ->
            assertEquals(state.value.auth.profile?.id, owner)
            applied += action
        },
        saveFailed = { error("Unexpected storage failure") },
        awaitDirectEdits = awaitDirectEdits,
        uiDispatcher = Dispatchers.Unconfined,
        onReplayFinished = { finishedReplays++ },
    )

    private suspend fun awaitEdits(predicate: (AccountEditState) -> Boolean) = withTimeout(3_000) {
        state.first { predicate(it.accountEdits) }.accountEdits
    }

    @Test
    fun offlineTapsSurviveRestartAndOnlyTheUnconfirmedTailCanBeRetried() = runBlocking {
        val first = runtime()
        val observer = launch { first.observe() }
        awaitEdits { !it.loading }
        repeat(2) { assertTrue(first.deferIfNeeded { id, mark -> Favorite(id, !mark.isFavorite) }) }
        assertTrue(first.deferIfNeeded { id, _ -> Rating(id, null) })
        val edits = awaitEdits { it.pending.size == 2 }
        assertEquals(listOf(Favorite(10, false), Rating(10, null)), edits.pending)
        assertTrue(state.value.withAccountEdits().cardAnimeRatings.containsKey(10L))
        assertNull(state.value.withAccountEdits().cardAnimeRatings[10L])
        assertEquals(0, queue.attempts)
        observer.cancelAndJoin()

        state.value = offline.copy(forcedOfflineMode = false, networkUnavailable = false)
        connected = true
        queue.failOn = Rating(10, null)
        val restarted = runtime()
        val newObserver = launch { restarted.observe() }
        val failed = awaitEdits { it.failed }
        assertEquals(listOf<OfflineAccountAction>(Rating(10, null)), failed.pending)
        assertTrue(failed.canRetry)
        assertEquals(listOf<OfflineAccountAction>(Favorite(10, false)), applied)
        assertEquals(1, finishedReplays)

        queue.failOn = null
        restarted.retry()
        val done = awaitEdits { it.pending.isEmpty() && !it.syncing && !it.loading }
        assertFalse(done.canRetry)
        assertEquals(edits.pending, applied)
        assertEquals(2, finishedReplays)
        assertTrue(queue.pending(profile.id).isEmpty())
        assertFalse(restarted.deferIfNeeded { id, _ -> Rating(id, 8) })
        newObserver.cancelAndJoin()
    }

    @Test
    fun delayedNetworkFailureCannotReplaceANewerOfflineEditOrQueueServerRejections() = runBlocking {
        val runtime = runtime()
        val older = Favorite(10, true)
        assertTrue(runtime.deferIfNeeded { id, _ -> Favorite(id, false) })
        assertTrue(runtime.deferFailure(profile.id, older, SocketException("Connection reset")))
        assertFalse(runtime.deferFailure(2, older, SocketException()))
        assertFalse(runtime.deferFailure(profile.id, older, ApiHttpException(403, "Rejected")))
        assertFalse(runtime.deferFailure(profile.id, older, CaptchaRequiredException("Captcha")))
        assertFalse(runtime.deferFailure(profile.id, older, CancellationException()))
        assertFalse(runtime.deferFailure(profile.id, older, IOException(CommittedMutationRefreshException(SocketException()))))
        yield()
        assertEquals(listOf<OfflineAccountAction>(Favorite(10, false)), queue.pending(profile.id))
        connected = true
        assertTrue(runtime.deferFailure(profile.id, Rating(10, 4), IOException(SocketException("Connection reset"))))
        assertEquals(Rating(10, 4), awaitEdits { it.pending.size == 2 }.pending.last())
    }

    @Test
    fun oldConfirmationCannotUpdateANewSessionEvenForTheSameProfileId() = runBlocking {
        queue.enqueue(profile.id, Rating(10, 8))
        state.value = offline.copy(forcedOfflineMode = false, networkUnavailable = false)
        connected = true
        queue.beforeConfirmation = {
            state.value = state.value.copy(contentSessionRevision = 1, accountEdits = AccountEditState())
        }
        val runtime = runtime()
        val observer = launch { runtime.observe() }
        withTimeout(3_000) {
            state.first { it.contentSessionRevision == 1L && !it.accountEdits.loading }
        }
        assertTrue(applied.isEmpty())
        assertTrue(state.value.accountEdits.pending.isEmpty())
        observer.cancelAndJoin()
    }

    @Test
    fun briefDisconnectRetriesOnRestorationWithoutAnOfflineModeTransition() = runBlocking {
        state.value = offline.copy(forcedOfflineMode = false, networkUnavailable = false)
        queue.enqueue(profile.id, Favorite(10, true))
        val runtime = runtime()
        val observer = launch { runtime.observe() }
        awaitEdits { it.canRetry }
        assertEquals(0, queue.attempts)
        connected = true
        runtime.onNetworkChanged()
        awaitEdits { it.pending.isEmpty() && !it.syncing }
        assertEquals(listOf<OfflineAccountAction>(Favorite(10, true)), applied)
        assertEquals(1, queue.attempts)
        observer.cancelAndJoin()
    }

    @Test
    fun replayWaitsForEarlierDirectWritesAndAcceptsLaterTapsWhileWaiting() = runBlocking {
        val direct = SerialStateOperationCoordinator()
        val release = CompletableDeferred<Unit>()
        val runtime = runtime(direct::awaitPending)
        connected = true
        state.value = offline.copy(forcedOfflineMode = false, networkUnavailable = false)
        direct.launch(this) {
            release.await()
            assertTrue(runtime.deferFailure(profile.id, Favorite(10, true), SocketException()))
        }
        queue.enqueue(profile.id, Favorite(10, false))
        val observer = launch { runtime.observe() }
        awaitEdits { it.syncing }
        assertEquals(0, queue.attempts)
        assertTrue(runtime.deferIfNeeded { id, _ -> Rating(id, 4) })
        awaitEdits { it.syncing && it.pending.size == 2 }
        release.complete(Unit)
        awaitEdits { it.pending.isEmpty() && !it.syncing }
        assertEquals(listOf(Favorite(10, false), Rating(10, 4)), applied)
        assertEquals(1, queue.attempts)
        assertEquals(1, finishedReplays)
        observer.cancelAndJoin()
    }

    @Test
    fun lostConnectionBetweenRapidTapsDefersOnlyTheLatestIntent() = runBlocking {
        state.value = offline.copy(forcedOfflineMode = false, networkUnavailable = false)
        val firstStarted = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val writes = mutableListOf<Boolean>()
        val runtime = runtime()
        val coordinator = AnimeMarkCoordinator(
            scope = this,
            currentState = { state.value },
            updateState = { transform -> state.value = transform(state.value) },
            marks = TitleMarkActions({ error("Unexpected read") }) { _, intent ->
                writes += (intent as MarkIntent.Favorite).value
                firstStarted.complete(Unit)
                release.await()
                throw SocketException("Connection reset")
            },
            authenticatedDetailsAnimeId = { 10L },
            requestCaptchaRetry = { _, _ -> false },
            cacheDetailsRouteState = {},
            onMutationFailure = { error(it) },
            onAutoMarkFailure = { throw it },
            deferFailure = runtime::deferFailure,
        )
        coordinator.toggleFavorite()
        withTimeout(3_000) { firstStarted.await() }
        coordinator.toggleFavorite()
        state.value = state.value.copy(forcedOfflineMode = true, networkUnavailable = true)
        release.complete(Unit)
        awaitEdits { it.pending.isNotEmpty() }
        assertEquals(listOf(true), writes)
        assertEquals(listOf<OfflineAccountAction>(Favorite(10, false)), queue.pending(profile.id))
    }

    private class TestQueue : OfflineAccountActionQueue {
        private val edits = mutableListOf<OfflineAccountAction>()
        var failOn: OfflineAccountAction? = null
        var attempts = 0
        var beforeConfirmation: () -> Unit = {}

        override suspend fun pending(profileId: Long) = edits.toList()

        override suspend fun enqueue(profileId: Long, action: OfflineAccountAction): Int {
            edits.removeAll(action::sameFieldAs)
            edits += action
            return edits.size
        }

        override suspend fun flush(
            profileId: Long,
            onApplied: suspend (OfflineAccountAction, UserAnimeMark?) -> Unit,
        ): Int {
            attempts++
            while (edits.isNotEmpty() && edits.first() != failOn) {
                val action = edits.removeAt(0)
                beforeConfirmation()
                onApplied(action, null)
            }
            return edits.size
        }
    }
}
