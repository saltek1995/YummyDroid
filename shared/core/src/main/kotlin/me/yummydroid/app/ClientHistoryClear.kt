package me.yummydroid.app

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import me.yummydroid.app.data.Anime

class ClearedDeviceHistory internal constructor(val profileId: Long?) {
    val history = WatchHistorySnapshot(emptyList(), emptyMap())
    val titles = LoadState.Ready(emptyList<Anime>())
    val filePositions = emptyMap<String, PlaybackPosition>()
    val guestOffer: LocalWatchHistoryMergePrompt? = null
}

/** Clear the confirmed viewer's device copy. This command never queues a site reset. */
class ClientHistoryClear(
    private val scope: CoroutineScope,
    private val delivery: ClientProgressDelivery,
    private val refresh: WatchHistoryRefreshState,
    private val operations: LatestStateOperationCoordinator,
    private val guestHistory: GuestHistorySession,
    private val writes: Mutex = Mutex(),
) {
    // Join the same queue as playback writes and viewer changes before dispatching file IO.
    fun clear(
        expected: ContentContext,
        current: () -> ContentContext?,
        cancelEdits: () -> Unit,
        eraseLocal: suspend (profileId: Long?) -> Boolean,
        onFailure: () -> Unit,
        publish: (ClearedDeviceHistory) -> Unit,
    ): Job = scope.launch(start = CoroutineStart.UNDISPATCHED) {
        fun sameViewer(): Boolean {
            val active = current() ?: return false
            return active.profileId == expected.profileId && active.sessionRevision == expected.sessionRevision
        }

        ensureActive()
        if (expected != current()) return@launch
        cancelEdits()
        delivery.cancelAll()
        refresh.cancel(operations)
        writes.withLock {
            ensureActive()
            if (!sameViewer()) return@withLock
            val cleared = try {
                eraseLocal(expected.profileId)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                false
            }
            ensureActive()
            if (!sameViewer()) return@withLock
            if (!cleared) {
                onFailure()
                return@withLock
            }
            // A refresh may have started while waiting for the writer. Retire its lease
            // and guest consent only after the device snapshot has been removed.
            refresh.cancel(operations, localReady = true)
            guestHistory.clear()
            publish(ClearedDeviceHistory(expected.profileId))
        }
    }
}
