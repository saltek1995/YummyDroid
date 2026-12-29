package me.yummydroid.app

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.job
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import me.yummydroid.app.data.CaptchaRequiredException
import me.yummydroid.app.data.MarkIntent
import me.yummydroid.app.data.TitleCommit
import me.yummydroid.app.data.TitleMarkActions
import me.yummydroid.app.data.UserAnimeListMark
import me.yummydroid.app.data.UserAnimeMark

enum class ClientTitleMarkPhase { Loading, Loaded, Reconciled, Pending, Committed, Settled }

class ClientTitleMarkUpdate<Owner : Any> internal constructor(
    val owner: Owner,
    val animeId: Long,
    val phase: ClientTitleMarkPhase,
    val projected: LoadState<UserAnimeMark?>,
    val confirmed: LoadState<UserAnimeMark?>,
    val failure: Throwable?,
    val automatic: Boolean,
    val retry: (suspend () -> Unit)?,
) {
    fun requestVerification(request: CaptchaRetry?): Boolean {
        val challenge = failure as? CaptchaRequiredException ?: return false
        val resume = retry ?: return false
        return request?.invoke(challenge, resume) == true
    }

    // An index reconciliation originates in the cards. Never echo it as a new local edit.
    val updatesCards get() = phase != ClientTitleMarkPhase.Loading && phase != ClientTitleMarkPhase.Reconciled
}

/**
 * Confined to the client's UI dispatcher. Reads and writes share a FIFO, while
 * taps update the projection immediately. A title record belongs to exactly
 * one login, even if the same account signs back in after clear().
 */
class ClientTitleMarkController<Owner : Any>(
    private val actions: TitleMarkActions,
    private val currentOwner: () -> Owner?,
    private val errorMessage: (Throwable) -> String,
    private val online: () -> Boolean = { true },
    private val initial: (Long) -> LoadState<UserAnimeMark?> = { LoadState.Loading },
    private val invalidate: (Long) -> Unit = {},
    private val defer: (Owner, Long, MarkIntent, Throwable?) -> Boolean = { _, _, _, _ -> false },
    private val publish: (ClientTitleMarkUpdate<Owner>) -> Unit,
) {
    private val operations = Mutex()
    private val titles = mutableMapOf<Long, Title>()
    private var owner: Owner? = null
    private var read: Read? = null
    private var writing: Job? = null

    private class Read(val id: Long, val job: Job)
    private class Edit(val intent: MarkIntent, val automatic: Boolean)

    private inner class Title(val id: Long, val viewer: Owner) {
        var confirmed = initial(id)
        val pending = mutableListOf<Edit>()
        val current get() = titles[id] === this && currentOwner() == viewer
        val projected get() = if (pending.isEmpty()) confirmed else
            LoadState.Ready(pending.fold(confirmed.readyDataOrNull() ?: UserAnimeMark()) { mark, edit ->
                edit.intent.applyTo(mark)
            })

        fun emit(
            phase: ClientTitleMarkPhase,
            failure: Throwable? = null,
            edit: Edit? = null,
            visible: LoadState<UserAnimeMark?> = projected,
        ) {
            if (!current) return
            val retry: (suspend () -> Unit)? = if (phase == ClientTitleMarkPhase.Settled &&
                failure != null && edit != null && !edit.automatic
            ) {
                { change(edit.intent) }
            } else null
            publish(ClientTitleMarkUpdate(viewer, id, phase, visible, confirmed, failure, edit?.automatic == true, retry))
        }

        suspend fun change(intent: MarkIntent, automatic: Boolean = false) {
            if (!current || !online()) return
            if (read?.id == id) cancelLoad()
            val edit = Edit(intent, automatic)
            pending += edit
            invalidate(id)
            emit(ClientTitleMarkPhase.Pending, edit = edit)
            try {
                operations.withLock {
                    if (!current) return@withLock
                    coroutineScope {
                        writing = coroutineContext.job
                        try {
                            perform(edit)
                        } finally {
                            writing = null
                        }
                    }
                }
            } finally {
                // Cancellation can happen while waiting for the preceding write.
                if (pending.remove(edit) && current) {
                    invalidate(id)
                    emit(ClientTitleMarkPhase.Settled)
                }
            }
        }

        private suspend fun perform(edit: Edit) {
            val intent = edit.intent
            fun superseded() = !edit.automatic && pending.any {
                it !== edit && !it.automatic && it.intent::class == intent::class
            }
            var failure: Throwable? = null
            val connected = online()
            val committed = try {
                if (connected) commit(edit) else null
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (cause: Exception) {
                failure = cause
                null
            }
            currentCoroutineContext().ensureActive()
            if (!current) return
            val phase = if (committed != null) {
                confirmed = LoadState.Ready(committed.value)
                if (!superseded()) failure = committed.refreshFailure
                ClientTitleMarkPhase.Committed
            } else {
                if ((!connected || failure != null) && !edit.automatic &&
                    (superseded() || defer(viewer, id, intent, failure))
                ) failure = null
                if (failure != null && confirmed is LoadState.Loading) confirmed = LoadState.Error(errorMessage(failure))
                ClientTitleMarkPhase.Settled
            }
            pending.remove(edit)
            invalidate(id)
            emit(phase, failure, edit)
        }

        private suspend fun commit(edit: Edit): TitleCommit<UserAnimeMark>? {
            if (edit.automatic) {
                if (confirmed !is LoadState.Ready) {
                    val existing = actions.load(id)
                    currentCoroutineContext().ensureActive()
                    if (!current) return null
                    confirmed = LoadState.Ready(existing)
                }
                if (!online() || !edit.intent.changes(confirmed.readyDataOrNull())) return null
            }
            // A manual command can still be necessary after an earlier ambiguous failure.
            return actions.commit(id, confirmed.readyDataOrNull(), edit.intent)
        }
    }

    private fun title(id: Long): Title? {
        val viewer = currentOwner() ?: return null
        if (owner != viewer) {
            clear()
            owner = viewer
        }
        return titles.getOrPut(id) { Title(id, viewer) }
    }

    fun clear() {
        owner = null
        val ids = titles.keys.toList()
        titles.clear()
        cancelLoad()
        writing?.cancel()
        ids.forEach(invalidate)
    }

    fun cancelLoad() {
        val request = read
        read = null
        request?.job?.cancel()
    }

    fun hasPendingMutation(animeId: Long) = titles[animeId]?.pending?.isNotEmpty() == true

    suspend fun awaitPendingMutations() {
        if (titles.values.any { it.pending.isNotEmpty() }) operations.withLock { }
    }

    fun acceptExternalMark(viewer: Owner, animeId: Long, mark: UserAnimeMark) {
        if (currentOwner() != viewer) return
        val title = title(animeId) ?: return
        if (read?.id == animeId) cancelLoad()
        invalidate(animeId)
        title.confirmed = LoadState.Ready(mark)
        title.emit(ClientTitleMarkPhase.Loaded)
    }

    /** Only full, accepted library snapshots can remove a mark by omission. */
    fun reconcileIndex(viewer: Owner, marks: Map<Long, UserAnimeMark>, newer: Set<Long>) {
        if (owner != viewer || currentOwner() != viewer) return
        for (title in titles.values.toList()) {
            if (title.id in newer || title.pending.isNotEmpty() || !title.current) continue
            val next = LoadState.Ready(marks[title.id] ?: UserAnimeMark())
            if (title.confirmed == next) continue
            if (read?.id == title.id) cancelLoad()
            invalidate(title.id)
            title.confirmed = next
            title.emit(ClientTitleMarkPhase.Reconciled)
        }
    }

    suspend fun load(animeId: Long): Boolean {
        cancelLoad()
        val title = title(animeId)?.takeIf { online() } ?: return false
        coroutineScope {
            val request = Read(animeId, coroutineContext.job)
            read = request
            fun accepts() = read === request && title.current && online()
            title.emit(ClientTitleMarkPhase.Loading)
            try {
                operations.withLock {
                    if (!accepts()) return@withLock
                    var failure: Throwable? = null
                    val result = try {
                        LoadState.Ready(actions.load(animeId))
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (cause: Exception) {
                        ensureActive()
                        if (!accepts()) return@withLock
                        failure = cause
                        LoadState.Error(errorMessage(cause))
                    }
                    ensureActive()
                    if (accepts()) {
                        if (failure == null || title.confirmed !is LoadState.Ready) title.confirmed = result
                        title.emit(ClientTitleMarkPhase.Loaded, failure, visible = result)
                    }
                }
            } finally {
                if (read === request) read = null
            }
        }
        return true
    }

    /** An explicit choice requires a loaded value. A toggle resolves against all queued taps. */
    suspend fun select(animeId: Long, intent: MarkIntent) {
        val title = title(animeId) ?: return
        val current = title.projected as? LoadState.Ready ?: return
        if (intent.changes(current.data ?: UserAnimeMark())) title.change(intent)
    }

    suspend fun toggleFavorite(animeId: Long) {
        val title = title(animeId) ?: return
        title.change(MarkIntent.Favorite(title.projected.readyDataOrNull()?.isFavorite != true))
    }

    suspend fun automatic(animeId: Long, intent: MarkIntent.ListMark) {
        val title = title(animeId) ?: return
        if (title.pending.any { !it.automatic && it.intent is MarkIntent.ListMark }) return
        if (intent.changes(title.projected.readyDataOrNull())) title.change(intent, automatic = true)
    }
}
