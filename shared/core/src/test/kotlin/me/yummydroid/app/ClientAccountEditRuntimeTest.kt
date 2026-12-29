package me.yummydroid.app

import java.net.SocketException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import me.yummydroid.app.data.OfflineAccountAction
import me.yummydroid.app.data.OfflineAccountAction.Favorite
import me.yummydroid.app.data.OfflineAccountAction.Rating
import me.yummydroid.app.data.OfflineAccountActionQueue
import me.yummydroid.app.data.UserAnimeMark
import me.yummydroid.app.data.sameFieldAs

class ClientAccountEditRuntimeTest {
    private val session = MutableStateFlow<AccountEditSession?>(AccountEditSession(1, 0, online = true))
    private val state = MutableStateFlow(AccountEditState(loading = false))
    private val queue = TestQueue()
    private val applied = mutableListOf<OfflineAccountAction>()

    private fun CoroutineScope.runtime(
        initialRetryMs: Long = 30_000L,
        connected: () -> Boolean = { true },
        awaitDirectEdits: suspend () -> Unit = {},
    ) = ClientAccountEditRuntime(
        scope = this,
        sessions = session,
        currentSession = { session.value },
        edits = { state.value },
        update = { transform -> state.value = transform(state.value) },
        storage = queue,
        connected = connected,
        awaitDirectEdits = awaitDirectEdits,
        applied = { _, action, _ -> applied += action },
        saveFailed = { error("Unexpected storage failure") },
        uiDispatcher = Dispatchers.Unconfined,
        initialRetryMs = initialRetryMs,
    )

    @Test
    fun explicitOfflineTitleQueuesEvenWithConnectivityAndAwaitWritesWaitsForPublication() = runBlocking {
        val runtime = runtime()
        val gate = CompletableDeferred<Unit>()
        queue.beforeRead = { gate.await() }
        val toggle = { id: Long, mark: UserAnimeMark -> Favorite(id, !mark.isFavorite) }
        assertFalse(runtime.deferIfNeeded(10, UserAnimeMark(), create = toggle))
        repeat(2) { assertTrue(runtime.deferIfNeeded(10, UserAnimeMark(), force = true, create = toggle)) }
        val waiting = async(start = CoroutineStart.UNDISPATCHED) { runtime.awaitWrites() }
        assertFalse(waiting.isCompleted)
        gate.complete(Unit)
        withTimeout(3_000) { waiting.await() }
        assertEquals(listOf<OfflineAccountAction>(Favorite(10, false)), state.value.pending)
        assertEquals(state.value.pending, queue.pending(1))
    }

    @Test
    fun guestAndSameProfileWithANewRevisionCannotQueueAStaleTap() = runBlocking {
        val runtime = runtime()
        val gate = CompletableDeferred<Unit>()
        queue.beforeRead = { gate.await() }
        assertTrue(runtime.deferFailure(1, Rating(10, 4), SocketException()))
        session.value = AccountEditSession(1, 1, online = false)
        gate.complete(Unit)
        runtime.awaitWrites()
        assertTrue(queue.pending(1).isEmpty())
        session.value = null
        assertFalse(runtime.deferFailure(1, Rating(10, 3), SocketException()))
        assertFalse(runtime.deferIfNeeded(10, UserAnimeMark(), force = true) { _, _ -> error("Guest edit") })
        assertTrue(state.value.pending.isEmpty())
    }

    @Test
    fun reconnectStartsReplayAndLocalSavesCanFinishBeforeTheNetworkReply() = runBlocking {
        session.value = AccountEditSession(1, 0, online = false)
        val runtime = runtime()
        val gate = CompletableDeferred<Unit>()
        val started = CompletableDeferred<Unit>()
        queue.beforeReplay = {
            started.complete(Unit)
            gate.await()
        }
        val observer = launch { runtime.observe() }
        assertTrue(runtime.deferIfNeeded(10, UserAnimeMark()) { id, _ -> Favorite(id, true) })
        runtime.awaitWrites()
        session.value = AccountEditSession(1, 0, online = true)
        withTimeout(3_000) { started.await() }
        assertTrue(runtime.deferIfNeeded(10, UserAnimeMark()) { id, _ -> Rating(id, 4) })
        withTimeout(3_000) { runtime.awaitWrites() }
        assertEquals(listOf(Favorite(10, true), Rating(10, 4)), state.value.pending)
        assertTrue(state.value.syncing)
        gate.complete(Unit)
        withTimeout(3_000) { state.first { it.pending.isEmpty() && !it.syncing } }
        assertEquals(listOf(Favorite(10, true), Rating(10, 4)), applied)
        observer.cancelAndJoin()
    }

    @Test
    fun losingConnectivityWhileWaitingForDirectEditsPausesUntilTheNetworkReturns() = runBlocking {
        val edit = Rating(10, 4)
        queue.enqueue(1, edit)
        var connected = true
        val waiting = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val runtime = runtime(connected = { connected }) {
            waiting.complete(Unit)
            release.await()
        }
        val observer = launch { runtime.observe() }
        try {
            withTimeout(3_000) { waiting.await() }
            connected = false
            release.complete(Unit)
            withTimeout(3_000) { state.first { !it.syncing } }
            assertFalse(state.value.failed)
            assertEquals(listOf<OfflineAccountAction>(edit), queue.pending(1))
            assertTrue(applied.isEmpty())
            connected = true
            runtime.onNetworkChanged()
            withTimeout(3_000) { state.first { it.pending.isEmpty() && !it.syncing } }
            assertEquals(listOf<OfflineAccountAction>(edit), applied)
        } finally {
            observer.cancelAndJoin()
        }
    }

    @Test
    fun aLongOutageNeedsNoManualRefreshOrNewEditToResume() = runBlocking {
        val rating = Rating(10, 4)
        queue.enqueue(1, rating)
        var calls = 0
        queue.beforeReplay = { queue.waitingForNetwork = ++calls <= 2 }
        val runtime = runtime(initialRetryMs = 10)
        val observer = launch { runtime.observe() }
        try {
            withTimeout(3_000) { state.first { applied.isNotEmpty() && it.pending.isEmpty() && !it.syncing } }
            assertEquals(3, calls)
            assertEquals(listOf<OfflineAccountAction>(rating), applied)
        } finally {
            observer.cancelAndJoin()
        }
    }

    @Test
    fun switchingAccountsCancelsThePendingRetry() = runBlocking {
        queue.enqueue(1, Rating(10, 4))
        var calls = 0
        queue.beforeReplay = { calls++; queue.waitingForNetwork = true }
        val runtime = runtime(initialRetryMs = 30)
        val observer = launch { runtime.observe() }
        try {
            withTimeout(3_000) { state.first { it.failed && !it.syncing } }
            session.value = null
            kotlinx.coroutines.delay(100)
            assertEquals(1, calls)
            assertTrue(applied.isEmpty())
        } finally {
            observer.cancelAndJoin()
        }
    }

    private class TestQueue : OfflineAccountActionQueue {
        override var waitingForNetwork = false
        private val edits = mutableListOf<OfflineAccountAction>()
        var beforeRead: suspend () -> Unit = {}
        var beforeReplay: suspend () -> Unit = {}

        override suspend fun pending(profileId: Long): List<OfflineAccountAction> {
            beforeRead()
            return edits.toList()
        }

        override suspend fun enqueue(profileId: Long, action: OfflineAccountAction): Int {
            edits.removeAll(action::sameFieldAs)
            edits += action
            return edits.size
        }

        override suspend fun flush(
            profileId: Long,
            onApplied: suspend (OfflineAccountAction, UserAnimeMark?) -> Unit,
        ): Int {
            beforeReplay()
            if (waitingForNetwork) return edits.size
            while (edits.isNotEmpty()) onApplied(edits.removeAt(0), null)
            return 0
        }
    }
}
