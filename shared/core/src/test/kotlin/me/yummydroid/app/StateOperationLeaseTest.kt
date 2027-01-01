package me.yummydroid.app

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking

class StateOperationLeaseTest {
    @Test
    fun waitingForAScheduledOperationNeitherStartsNorCancelsIt() = runBlocking {
        val operations = LatestStateOperationCoordinator()
        var ran = false
        operations.launchLatest(this) { ran = true }
        val observer = async(start = CoroutineStart.UNDISPATCHED) { operations.awaitCurrentOperation() }
        assertFalse(observer.isCompleted)
        assertFalse(ran)
        val completed = observer.await()
        assertTrue(ran)
        assertTrue(completed.isCurrent)
        operations.cancel()
        assertFalse(completed.isCurrent)
    }

    @Test
    fun supersededObserverCannotActOnTheReplacement() = runBlocking {
        val operations = LatestStateOperationCoordinator()
        val idle = operations.awaitCurrentOperation()
        val started = CompletableDeferred<Unit>()
        val hold = CompletableDeferred<Unit>()
        operations.launchLatest(this) {
            started.complete(Unit)
            hold.await()
        }
        started.await()
        assertFalse(idle.isCurrent)
        val observer = async(start = CoroutineStart.UNDISPATCHED) { operations.awaitCurrentOperation() }
        val next = operations.launchLatest(this) { hold.await() }
        try {
            assertFalse(observer.await().isCurrent)
            assertTrue(next.isActive)
        } finally {
            hold.complete(Unit)
        }
        assertTrue(operations.awaitCurrentOperation().isCurrent)
    }
}
