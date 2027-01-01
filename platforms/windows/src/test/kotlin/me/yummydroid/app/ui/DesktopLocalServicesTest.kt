package me.yummydroid.app.ui

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import me.yummydroid.app.BrowseSection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DesktopLocalServicesTest {
    @get:Rule val folder = TemporaryFolder()

    private class Transport {
        private val observerThread = Thread.currentThread()
        val firstPoll = CompletableDeferred<Boolean>()
        val firstCheck = CompletableDeferred<Boolean>()
        @Volatile var available = true

        fun sample(): Boolean {
            val value = available
            val signal = if (Thread.currentThread() === observerThread) firstCheck else firstPoll
            signal.complete(value)
            return value
        }
    }

    private fun CoroutineScope.client(transport: Transport): DesktopState {
        val api = offlineCommunityApi { throw AssertionError("Unexpected catalog request") }
        // Build an initially online guest without counting the constructor's connectivity read.
        var monitoring = false
        val catalog = DesktopCatalog(api) { if (monitoring) transport.sample() else true }
        val state = DesktopState(
            this, catalog, DesktopShelf(folder.newFolder()), DesktopPlayback(), DesktopDownloads(this, folder.newFolder()),
        )
        monitoring = true
        return state
    }

    @Test
    fun backgroundPollDetectsLossWithoutAManualRefresh() = runBlocking {
        val transport = Transport()
        val state = client(transport)
        val observer = launch { state.observeConnectivity(MutableStateFlow(true)) }
        try {
            withTimeout(10_000) {
                assertTrue(transport.firstPoll.await())
                assertTrue(transport.firstCheck.await())
                assertFalse(state.context.offline)
                // Stay disconnected. Reconnection would require a real site reachability check.
                transport.available = false
                while (!state.context.offline) delay(10)
                assertEquals(listOf(BrowseSection.Downloads), state.sections)
                assertEquals(BrowseSection.Downloads, state.section)
                assertTrue(state.shelfPage.offline)
            }
        } finally {
            observer.cancelAndJoin()
        }
    }

    @Test
    fun hiddenWindowDefersLossAndClosingCancelsConfirmation() = runBlocking {
        val transport = Transport()
        val state = client(transport)
        transport.available = false
        val foreground = MutableStateFlow(false)
        val observer = launch { state.observeConnectivity(foreground) }
        try {
            withTimeout(5_000) {
                assertFalse(transport.firstPoll.await())
                assertFalse(transport.firstCheck.isCompleted)
                assertFalse(state.context.offline)
                foreground.value = true
                assertFalse(transport.firstCheck.await())
            }
        } finally {
            observer.cancelAndJoin()
        }
        assertTrue(observer.isCancelled)
        assertFalse(state.context.offline)
        assertEquals(BrowseSection.Catalog, state.section)
    }
}
