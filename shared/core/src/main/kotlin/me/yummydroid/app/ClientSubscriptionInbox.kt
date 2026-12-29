package me.yummydroid.app

import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.EmptyCoroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import me.yummydroid.app.data.CaptchaRequiredException
import me.yummydroid.app.data.VideoSubscription
import me.yummydroid.app.data.VideoVariant

/** UI-dispatcher operations for the current viewer. The host owns the session and its scope. */
class ClientSubscriptionInbox(
    private val subscriptions: VideoSubscriptionCoordinator,
    private val viewer: () -> Long?,
    private val state: () -> SubscriptionInboxState,
    private val publish: (SubscriptionInboxState) -> Unit,
    private val loadError: (Throwable) -> String,
    private val onRemoved: (SubscriptionInboxState, VideoSubscription, Long) -> Unit,
    private val onRemoveFailure: (Throwable, suspend () -> Unit) -> Unit,
    private val onLoadFailure: (Throwable, suspend () -> Unit) -> Unit = { _, _ -> },
    private val videos: () -> List<VideoVariant> = { emptyList() },
    private val removalContext: CoroutineContext = EmptyCoroutineContext,
    private val mutations: SerialStateOperationCoordinator = SerialStateOperationCoordinator(),
) {
    private val refreshes = LatestStateOperationCoordinator()
    private var session = 0L
    private var beforeRefresh: Pair<Long, SubscriptionInboxState>? = null

    fun cancel() {
        session++
        refreshes.cancel()
        mutations.cancel()
        val current = state()
        if (current.removing) publish(current.copy(removing = false))
        if (current.load == LoadState.Loading) beforeRefresh?.takeIf { it.first == viewer() }?.let { publish(it.second) }
        beforeRefresh = null
    }

    fun refresh(scope: CoroutineScope) {
        val owner = viewer()
        if (owner == null) {
            cancel()
            publish(SubscriptionInboxState())
        } else if (!state().removing) {
            reload(scope, owner)
        }
    }

    private fun reload(scope: CoroutineScope, owner: Long, removed: VideoSubscription? = null): Job =
        refreshes.launchLatest(scope) { lease ->
            fun current() = lease.isCurrent && viewer() == owner
            if (!current()) return@launchLatest
            val pending = beforeRefresh
            val previous = when {
                pending == null -> state()
                pending.first == owner -> pending.second
                else -> SubscriptionInboxState()
            }
            beforeRefresh = owner to previous
            subscriptions.refreshInbox(
                owner, previous, loadError,
                publish = { next ->
                    if (current()) {
                        if (!next.busy) beforeRefresh = null
                        // The site can serve the pre-delete list on the first read after a write.
                        publish(if (removed != null && next.load is LoadState.Ready) next.removed(removed) else next)
                    }
                },
                onFailure = { failure ->
                    if (current()) onLoadFailure(failure) {
                        if (current()) reload(scope, owner, removed)
                    }
                },
            )
        }

    fun unsubscribe(scope: CoroutineScope, row: VideoSubscription) {
        val owner = viewer() ?: return
        if (state().busy) return
        val started = session
        fun current() = started == session && viewer() == owner
        mutations.launch(scope) {
            val previous = state()
            if (!current() || previous.busy || row !in previous.rows.orEmpty()) return@launch
            publish(previous.copy(removing = true))
            val id = try {
                val fallback = videos()
                withContext(removalContext) { subscriptions.removeSubscription(row, fallback) }
            } catch (failure: Exception) {
                if (!current()) return@launch
                publish(previous)
                if (failure is CancellationException) throw failure
                currentCoroutineContext().ensureActive()
                if (failure !is CaptchaRequiredException) reload(scope, owner).join()
                if (current()) onRemoveFailure(failure) {
                    if (current()) unsubscribe(scope, row)
                }
                return@launch
            }
            currentCoroutineContext().ensureActive()
            if (!current()) return@launch
            onRemoved(previous.removed(row), row, id)
            // Only a rejected write may retry DELETE. A read failure retries this refresh alone.
            if (current()) reload(scope, owner, row)
        }
    }
}
