package me.yummydroid.app

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

enum class HistoryRefreshMode { Automatic, Manual, Replace }

class HistoryRefreshVisit internal constructor(
    val plan: WatchHistoryRefreshPlan,
    val lease: StateOperationLease,
    private val permitted: () -> Boolean,
    private val clock: WatchHistoryRefreshState,
) {
    val canReceive get() = lease.isCurrent && permitted()

    // Disk reads can suspend. Check permissions again when the transport actually starts.
    fun startRemote(): Boolean {
        if (!canReceive) return false
        clock.markRemoteCheckStarted()
        return true
    }
}

const val BROWSE_REMOTE_REFRESH_INTERVAL_MS = 60_000L

data class WatchHistoryRefreshPlan(
    val showCachedSnapshot: Boolean,
)

fun watchHistoryRefreshPlan(
    force: Boolean,
    hasReadyHistory: Boolean,
    canUseRemote: Boolean,
    loadActive: Boolean,
    cacheInitialized: Boolean,
    remoteRefreshDue: Boolean,
): WatchHistoryRefreshPlan? {
    if (loadActive && !force) return null
    if (force) return WatchHistoryRefreshPlan(showCachedSnapshot = true)

    val cachedSnapshotMissing = !cacheInitialized || !hasReadyHistory
    if (cachedSnapshotMissing) return WatchHistoryRefreshPlan(showCachedSnapshot = true)
    if (canUseRemote && remoteRefreshDue) return WatchHistoryRefreshPlan(showCachedSnapshot = false)
    return null
}

class WatchHistoryRefreshState(
    private val monotonicClockMs: () -> Long,
    private val refreshIntervalMs: Long = BROWSE_REMOTE_REFRESH_INTERVAL_MS,
) {
    private var cacheInitialized = false
    private var lastRemoteCheckAtMs: Long? = null

    fun cancel(operations: LatestStateOperationCoordinator, localReady: Boolean = false) {
        operations.cancel()
        reset(localReady)
    }

    // One slot per viewer for both account synchronization and browsing. Only a
    // change of context, a storage notification or an explicit retry can replace work.
    fun request(
        scope: CoroutineScope,
        operations: LatestStateOperationCoordinator,
        mode: HistoryRefreshMode,
        ready: Boolean,
        current: () -> Boolean,
        canReceive: () -> Boolean,
        onStart: (showCache: Boolean) -> Unit = {},
        onError: (Exception) -> Unit = { throw it },
        load: suspend (HistoryRefreshVisit) -> Unit,
    ): Boolean {
        if (!current() || (mode == HistoryRefreshMode.Manual && operations.isActive)) return false
        val remote = canReceive()
        val plan = beginRefresh(mode != HistoryRefreshMode.Automatic, ready, remote, operations.isActive)
            ?: return false
        onStart(plan.showCachedSnapshot && !ready)
        if (!current()) return false
        operations.launchLatest(scope) { operation ->
            val job = currentCoroutineContext()[Job]
            val lease = StateOperationLease { operation.isCurrent && job?.isCancelled != true && current() }
            if (!lease.isCurrent) return@launchLatest
            val visit = HistoryRefreshVisit(plan, lease, { remote && canReceive() }, this)
            try {
                load(visit)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                currentCoroutineContext().ensureActive()
                if (lease.isCurrent) {
                    reset(localReady = ready)
                    onError(error)
                }
            }
        }
        return true
    }

    fun beginRefresh(
        force: Boolean,
        hasReadyHistory: Boolean,
        canUseRemote: Boolean,
        loadActive: Boolean,
    ): WatchHistoryRefreshPlan? {
        val plan = watchHistoryRefreshPlan(
            force = force,
            hasReadyHistory = hasReadyHistory,
            canUseRemote = canUseRemote,
            loadActive = loadActive,
            cacheInitialized = cacheInitialized,
            remoteRefreshDue = canUseRemote && remoteRefreshDue(),
        ) ?: return null
        cacheInitialized = true
        return plan
    }

    fun reset(localReady: Boolean = false) {
        cacheInitialized = localReady
        lastRemoteCheckAtMs = null
    }

    fun markLocalReady() {
        cacheInitialized = true
    }

    fun markRemoteCheckStarted() {
        lastRemoteCheckAtMs = monotonicClockMs()
    }

    fun markRemoteSynchronized() {
        cacheInitialized = true
        markRemoteCheckStarted()
    }

    private fun remoteRefreshDue(): Boolean {
        val lastCheck = lastRemoteCheckAtMs ?: return true
        return monotonicClockMs() - lastCheck >= refreshIntervalMs
    }
}
