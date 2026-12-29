package me.yummydroid.app

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import me.yummydroid.app.data.CommunityVoteState
import me.yummydroid.app.data.CommunityVoteSync
import me.yummydroid.app.data.UserProfile
import me.yummydroid.app.data.VoteKind
import me.yummydroid.app.data.VoteTarget

class CommunityVoteRuntimeTest {
    private val alice = UserProfile(1, "Alice", "")
    private val bob = UserProfile(2, "Bob", "")
    private val ui = MutableStateFlow(YummyDroidUiState(auth = AuthUiState(profile = alice)))
    private val visible = MutableStateFlow(true)
    private val queued = mapOf(VoteTarget(VoteKind.Comment, 9) to -1)
    private val restores = Channel<Long?>(Channel.UNLIMITED)
    private val attempts = Channel<Long>(Channel.UNLIMITED)
    private val delays = Channel<Long>(Channel.UNLIMITED)
    private val resume = Channel<Unit>(Channel.UNLIMITED)
    private var online = false
    private var onFlush: suspend () -> Unit = {}
    private val votes = object : CommunityVoteSync {
        override val state = MutableStateFlow(CommunityVoteState())
        override suspend fun restore(profileId: Long?) {
            state.value = CommunityVoteState(profileId, if (profileId == alice.id) queued else emptyMap())
            restores.send(profileId)
        }
        override suspend fun flush(profileId: Long) {
            attempts.send(profileId)
            onFlush()
        }
    }

    private fun runtime() = CommunityVoteRuntime(
        ui, visible, votes, { online }, { error("Unexpected storage failure") },
        waitToRetry = { millis ->
            delays.send(millis)
            resume.receive()
        },
    )

    @Test
    fun onlyAVisibleOnlineViewerCanReplayAndAnAccountSwitchCancelsInFlightWork() = runBlocking {
        val cancelled = CompletableDeferred<Unit>()
        onFlush = { try { awaitCancellation() } finally { cancelled.complete(Unit) } }
        val runtime = runtime()
        val observer = launch { runtime.observe() }
        try {
            withTimeout(3_000) {
                assertEquals(1L, restores.receive())
                assertTrue(attempts.tryReceive().isFailure)
                online = true
                runtime.onNetworkChanged()
                assertEquals(1L, restores.receive())
                assertEquals(1L, attempts.receive())
                ui.value = ui.value.copy(auth = AuthUiState(profile = bob), contentSessionRevision = 2)
                cancelled.await()
                assertEquals(2L, restores.receive())
                assertTrue(votes.state.value.pending.isEmpty())
                visible.value = false
                assertEquals(2L, restores.receive())
                ui.value = ui.value.copy(auth = AuthUiState(profile = alice), contentSessionRevision = 3)
                assertEquals(1L, restores.receive())
                assertTrue(attempts.tryReceive().isFailure)
                visible.value = true
                assertEquals(1L, attempts.receive())
            }
        } finally {
            observer.cancelAndJoin()
        }
    }

    @Test
    fun timeoutsBackOffWithoutNetworkEventsAndForegroundTransitionsRetryImmediately() = runBlocking {
        online = true
        ui.value = ui.value.copy(forcedOfflineMode = true)
        val runtime = runtime()
        val observer = launch { runtime.observe() }
        try {
            withTimeout(3_000) {
                assertEquals(1L, restores.receive())
                assertTrue(attempts.tryReceive().isFailure)
                ui.value = ui.value.copy(forcedOfflineMode = false)
                assertEquals(1L, restores.receive())
                assertEquals(1L, attempts.receive())
                assertEquals(15_000L, delays.receive())
                resume.send(Unit)
                assertEquals(1L, attempts.receive())
                assertEquals(30_000L, delays.receive())
                visible.value = false
                assertEquals(1L, restores.receive())
                visible.value = true
                assertEquals(1L, attempts.receive())
                assertEquals(15_000L, delays.receive())
            }
        } finally {
            observer.cancelAndJoin()
        }
    }
}
