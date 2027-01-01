package me.yummydroid.app

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import me.yummydroid.app.data.OfflineAccountAction
import me.yummydroid.app.data.OfflineAccountActionQueue
import me.yummydroid.app.data.UserAnimeMark
import me.yummydroid.app.data.canDeferAccountEdit
import me.yummydroid.app.data.overlayMark
import me.yummydroid.app.data.sameFieldAs

data class AccountEditState(
    val pending: List<OfflineAccountAction> = emptyList(),
    val loading: Boolean = true,
    val syncing: Boolean = false,
    val failed: Boolean = false,
) {
    val canRetry: Boolean get() = !loading && !syncing && (failed || pending.isNotEmpty())
}

val AccountEditState.blocksLibraryImport: Boolean
    get() = loading || syncing || failed || pending.isNotEmpty()

data class AccountEditSession(val owner: Long, val revision: Long, val online: Boolean)

// Reads and edits share a lock. Network requests never hold it, so a newer tap can supersede an in-flight write.
class ClientAccountEditRuntime(
    private val scope: CoroutineScope,
    private val sessions: Flow<AccountEditSession?>,
    private val currentSession: () -> AccountEditSession?,
    private val edits: () -> AccountEditState,
    private val update: ((AccountEditState) -> AccountEditState) -> Unit,
    private val storage: OfflineAccountActionQueue,
    private val connected: () -> Boolean,
    private val applied: suspend (Long, OfflineAccountAction, UserAnimeMark?) -> Unit,
    private val saveFailed: () -> Unit,
    private val awaitDirectEdits: suspend () -> Unit = {},
    private val uiDispatcher: CoroutineDispatcher = Dispatchers.Main.immediate,
    private val onReplayFinished: () -> Unit = {},
    private val initialRetryMs: Long = 30_000L,
) {
    private val lock = Mutex()
    private val requests = MutableStateFlow(0L)
    private var disconnected = false

    private fun AccountEditSession.isCurrent(): Boolean {
        val current = currentSession()
        return current?.owner == owner && current.revision == revision
    }

    suspend fun observe() {
        sessions.distinctUntilChanged().collectLatest { session ->
            if (session == null) return@collectLatest
            var retryMs = initialRetryMs
            requests.collect { request ->
                var replaying = false
                try {
                    if (!readyForReplay(session)) return@collect
                    replaying = true
                    if (!replay(session)) return@collect
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    publish(session) { it.copy(loading = false, failed = true, syncing = false) }
                } finally {
                    if (replaying) onReplayFinished()
                }

                retryMs = if (replaying) awaitRetry(session, request, retryMs) else initialRetryMs
            }
        }
    }

    private suspend fun readyForReplay(session: AccountEditSession): Boolean {
        val pending = lock.withLock { refresh(session) }
        if (!session.online || pending.isEmpty() || session != currentSession()) return false
        disconnected = !connected()
        return !disconnected
    }

    private suspend fun replay(session: AccountEditSession): Boolean {
        publish(session) { it.copy(syncing = true, failed = false) }
        // New taps now enter the queue. Let earlier direct writes settle without holding its lock.
        awaitDirectEdits()
        if (session != currentSession()) return false
        // A brief outage can start while waiting, before the application enters offline mode.
        disconnected = !connected()
        if (disconnected) {
            publish(session) { it.copy(syncing = false) }
            return false
        }
        storage.flush(session.owner) { action, confirmed ->
            withContext(uiDispatcher) {
                lock.withLock {
                    if (!session.isCurrent()) return@withLock
                    applied(session.owner, action, confirmed)
                    publish(session) { it.copy(pending = it.pending - action) }
                }
            }
        }
        lock.withLock { refresh(session, attempted = true) }
        return true
    }

    // Network events and manual refresh interrupt the wait. Hosts without a
    // connectivity callback also recover after a prolonged outage.
    private suspend fun awaitRetry(session: AccountEditSession, request: Long, retryMs: Long): Long {
        if (!storage.waitingForNetwork || edits().pending.isEmpty()) return initialRetryMs
        val interrupted = withTimeoutOrNull(retryMs) { requests.first { it != request } }
        if (interrupted != null || currentSession() != session || !edits().canRetry) return initialRetryMs
        retry()
        return (retryMs * 2).coerceAtMost(300_000L)
    }

    fun retry() = requests.update { it + 1 }

    // A short outage can end before the app enters offline mode, without a session change.
    fun onNetworkChanged() {
        val wasDisconnected = disconnected
        disconnected = !connected()
        if (!wasDisconnected || disconnected) return
        val current = edits()
        if (currentSession()?.online == true && (current.failed || current.pending.isNotEmpty())) retry()
    }

    private suspend fun refresh(session: AccountEditSession, attempted: Boolean = false): List<OfflineAccountAction> {
        val actions = storage.pending(session.owner)
        publish(session) { AccountEditState(actions, loading = false, failed = attempted && actions.isNotEmpty()) }
        return actions
    }

    private fun publish(session: AccountEditSession, change: (AccountEditState) -> AccountEditState) {
        update { if (session.isCurrent()) change(it) else it }
    }

    private val AccountEditState.readyForDirectEdit: Boolean
        get() = !loading && !syncing && !failed && pending.isEmpty()

    private fun AccountEditState.canSendNow() = readyForDirectEdit && !lock.isLocked && connected()

    fun deferIfNeeded(
        id: Long,
        baseline: UserAnimeMark,
        force: Boolean = false,
        create: (Long, UserAnimeMark) -> OfflineAccountAction,
    ): Boolean {
        val session = currentSession() ?: return false
        val current = edits()
        if (!force && session.online && current.canSendNow()) return false
        enqueue(session) { pending -> create(id, pending.overlayMark(id, baseline) ?: UserAnimeMark()) }
        return true
    }

    fun deferFailure(owner: Long, action: OfflineAccountAction, error: Throwable?): Boolean {
        val session = currentSession()?.takeIf { it.owner == owner } ?: return false
        if (error != null && !error.canDeferAccountEdit(connected())) return false
        // A tap made after the network went down takes precedence over an older failed request.
        if (edits().pending.any(action::sameFieldAs)) return true
        enqueue(session) { pending -> action.takeUnless { pending.any(action::sameFieldAs) } }
        return true
    }

    /** Wait for local saves requested so far, without waiting for a replay or a network response. */
    suspend fun awaitWrites() {
        lock.withLock { }
    }

    private fun enqueue(session: AccountEditSession, create: (List<OfflineAccountAction>) -> OfflineAccountAction?) {
        // Join the mutex queue before returning so an immediate awaitWrites() cannot overtake this edit.
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                lock.withLock {
                    currentCoroutineContext().ensureActive()
                    if (!session.isCurrent()) return@launch
                    val pending = storage.pending(session.owner)
                    if (!session.isCurrent()) return@launch
                    val edit = create(pending) ?: return@launch
                    storage.enqueue(session.owner, edit)
                    val updated = storage.pending(session.owner)
                    publish(session) { it.copy(pending = updated, loading = false, failed = false) }
                }
                if (currentSession() == session.copy(online = true)) retry()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                if (session.isCurrent()) saveFailed()
            }
        }
    }
}
