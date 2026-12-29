package me.yummydroid.app

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SessionExitTest {
    @Test
    fun newerLoginMustWaitUntilBothCredentialsAreRemoved() = runBlocking {
        val gate = SessionExit(this)
        val release = CompletableDeferred<Unit>()
        var remembered = true
        var signedIn = true
        val events = mutableListOf<String>()
        gate.start {
            events += "start"
            release.await()
            remembered = false
            signedIn = false
            events += "revoked"
        }
        gate.start { error("Repeated logout must not start another transition") }
        val finished = CompletableDeferred<Unit>()
        assertTrue(gate.defer {
            assertFalse(remembered || signedIn)
            events += "login"
            finished.complete(Unit)
        })
        yield()
        assertEquals(listOf("start"), events)
        release.complete(Unit)
        withTimeout(2000) { finished.await() }
        assertEquals(listOf("start", "revoked", "login"), events)
        assertFalse(gate.defer { error("Idle") })
    }

    @Test
    fun closingUiCannotInterruptCredentialRemoval() = runBlocking {
        val scope = CoroutineScope(coroutineContext + SupervisorJob())
        val release = CompletableDeferred<Unit>()
        val revoked = CompletableDeferred<Unit>()
        SessionExit(scope).start {
            release.await()
            revoked.complete(Unit)
        }
        scope.cancel()
        release.complete(Unit)
        withTimeout(2000) { revoked.await() }
    }
}
