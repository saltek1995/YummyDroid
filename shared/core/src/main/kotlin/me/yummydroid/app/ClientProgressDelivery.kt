package me.yummydroid.app

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.joinAll
import me.yummydroid.app.data.PlaybackProgress
import me.yummydroid.app.data.progressSyncKey

private typealias DeliverPosition = suspend (StateOperationLease) -> Unit

/**
 * Only one sender per title. Merge samples for an episode and voice until dispatch,
 * without cancelling an upload that already reached the server. A reset, manual
 * edit or viewer change invalidates both the running request and queued samples.
 */
class ClientProgressDelivery {
    private val deliveries = mutableSetOf<Job>()
    private val coordinators = mutableMapOf<Long, LatestStateOperationCoordinator>()
    private val queues = mutableMapOf<Long, PositionQueue>()

    private class PositionQueue(val key: Long) {
        val pending = linkedMapOf<String, DeliverPosition>()
        var remaining = 0
    }

    private sealed interface Dispatch {
        object Wait : Dispatch
        class Send(val deliver: DeliverPosition) : Dispatch
    }

    @Synchronized
    fun record(progress: PlaybackProgress, scope: CoroutineScope, deliver: DeliverPosition) {
        val key = progress.animeId
        val slot = progress.progressSyncKey()
        val existing = queues[key]
        if (existing != null) {
            existing.pending[slot] = deliver
            return
        }
        val queue = PositionQueue(key)
        queue.pending[slot] = deliver
        queues[key] = queue
        launch(key, scope, queue) { lease ->
            var next: Dispatch = Dispatch.Wait
            while (lease.isCurrent) {
                when (val step = next) {
                    Dispatch.Wait -> delay(250)
                    is Dispatch.Send -> step.deliver(lease)
                }
                next = claimNext(queue, startBatch = next === Dispatch.Wait) ?: return@launch
            }
        }
    }

    // Only the sender removes slots. Replacements retain their order, so the batch size
    // fixes its boundary without copying keys or freezing a sample before its turn.
    @Synchronized
    private fun claimNext(queue: PositionQueue, startBatch: Boolean): Dispatch? {
        if (queues[queue.key] !== queue) return null
        val pending = queue.pending
        if (pending.isEmpty()) {
            queues.remove(queue.key)
            return null
        }
        if (startBatch) queue.remaining = pending.size
        if (queue.remaining == 0) return Dispatch.Wait
        queue.remaining--
        return Dispatch.Send(checkNotNull(pending.remove(pending.keys.first())))
    }

    // A delayed CAPTCHA answer can join an existing queue, but must never
    // replace a player sample in the same slot or cancel an active reset.
    @Synchronized
    fun retry(progress: PlaybackProgress, scope: CoroutineScope, deliver: DeliverPosition) {
        val queue = queues[progress.animeId]
        if (queue == null && coordinators[progress.animeId]?.isActive == true) return
        if (queue?.pending?.containsKey(progress.progressSyncKey()) == true) return
        record(progress, scope, deliver)
    }

    // A refresh must not retry a journal entry that the player is still sending.
    suspend fun awaitRecorded() {
        synchronized(this) { deliveries.toList() }.joinAll()
    }

    @Synchronized
    fun launchLatest(key: Long, scope: CoroutineScope, block: DeliverPosition) {
        queues.remove(key)
        launch(key, scope, null, block)
    }

    private fun launch(
        key: Long, scope: CoroutineScope, queue: PositionQueue?, block: DeliverPosition,
    ) {
        val coordinator = coordinators.getOrPut(key) { LatestStateOperationCoordinator() }
        val job = coordinator.launchLatest(scope, block)
        if (queue != null) deliveries.add(job)
        job.invokeOnCompletion {
            synchronized(this) {
                deliveries.remove(job)
                if (queues[key] === queue) queues.remove(key)
                if (coordinators[key] === coordinator && !coordinator.isActive) coordinators.remove(key)
            }
        }
    }

    @Synchronized
    fun cancel(key: Long) {
        queues.remove(key)
        coordinators.remove(key)?.cancel()
    }

    @Synchronized
    fun cancelAll() {
        queues.clear()
        val pending = coordinators.values.toList()
        coordinators.clear()
        pending.forEach(LatestStateOperationCoordinator::cancel)
    }
}
