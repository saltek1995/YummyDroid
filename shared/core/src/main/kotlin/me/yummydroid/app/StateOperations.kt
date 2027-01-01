package me.yummydroid.app

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

// StateOperationCoordination
class StateOperationLease(
    private val isCurrentGeneration: () -> Boolean,
) {
    val isCurrent: Boolean
        get() = isCurrentGeneration()
}

class LatestStateOperationCoordinator(
    serializeExecution: Boolean = true,
    private val onActiveChanged: ((Boolean) -> Unit)? = null,
) {
    private val executionMutex = if (serializeExecution) Mutex() else null

    suspend fun awaitIdle() {
        executionMutex?.withLock { }
    }

    @Volatile
    private var generation = 0L
    private var job: Job? = null

    @get:Synchronized
    val isActive: Boolean
        get() = job?.let { !it.isCancelled && !it.isCompleted } == true

    // Unlike awaitIdle, also wait for a job scheduled but not yet inside the mutex.
    // The returned lease expires if another operation supersedes it, even while we wait.
    suspend fun awaitCurrentOperation(): StateOperationLease {
        val (pending, lease) = synchronized(this) { job to currentLease() }
        pending?.join()
        return lease
    }

    private fun currentLease(): StateOperationLease {
        val snapshot = generation
        return StateOperationLease { synchronized(this) { generation == snapshot } }
    }

    @Synchronized
    fun launchLatest(
        scope: CoroutineScope,
        block: suspend (StateOperationLease) -> Unit,
    ): Job {
        generation++
        val lease = currentLease()
        val previous = job
        val launched = scope.launch(start = CoroutineStart.LAZY) {
            if (executionMutex != null) executionMutex.withLock {
                if (lease.isCurrent) block(lease)
            } else {
                if (lease.isCurrent) block(lease)
            }
        }
        job = launched
        if (previous == null) onActiveChanged?.invoke(true)
        launched.invokeOnCompletion {
            synchronized(this) {
                if (job === launched) {
                    job = null
                    onActiveChanged?.invoke(false)
                }
            }
        }
        // Cancellation can synchronously run completion callbacks on the main thread.
        // Publish the replacement first so the previous job cannot clear its slot.
        previous?.cancel()
        launched.start()
        return launched
    }

    @Synchronized
    fun cancel() {
        generation += 1L
        val previous = job
        job = null
        if (previous != null) onActiveChanged?.invoke(false)
        previous?.cancel()
    }
}

class SerialStateOperationCoordinator {
    private val executionMutex = Mutex()

    @Volatile
    private var generation = 0L
    private var tail: Job? = null
    private val jobs = mutableSetOf<Job>()

    suspend fun awaitPending() {
        val pending = synchronized(this) { tail }
        pending?.join()
    }

    @Synchronized
    fun launch(
        scope: CoroutineScope,
        block: suspend (StateOperationLease) -> Unit,
    ): Job {
        val operationGeneration = ++generation
        val lease = StateOperationLease { synchronized(this) { generation == operationGeneration } }
        val predecessor = tail
        val launched = scope.launch(start = CoroutineStart.LAZY) {
            predecessor?.join()
            executionMutex.withLock { block(lease) }
        }
        jobs += launched
        tail = launched
        launched.invokeOnCompletion {
            synchronized(this) {
                jobs -= launched
                if (tail === launched) tail = null
            }
        }
        launched.start()
        return launched
    }

    @Synchronized
    fun cancel() {
        generation += 1L
        val pending = jobs.toList()
        jobs.clear()
        tail = null
        pending.forEach(Job::cancel)
    }
}
