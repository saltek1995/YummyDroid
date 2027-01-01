package me.yummydroid.app

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout

class ClientConnectionMonitorTest {
    @Test
    fun recoveryDistinguishesTheSavedTitleFromAnInterruptedOnlineVisitAndAvoidsDoubleHistorySync() {
        val title = AppRoute.Details(7)
        assertEquals(SiteRecovery(null, true), title.siteRecovery(BrowseSection.Downloads, 7))
        assertEquals(SiteRecovery(title, true), title.siteRecovery(BrowseSection.History, 8))
        assertEquals(SiteRecovery(AppRoute.Home, false), AppRoute.Home.siteRecovery(BrowseSection.History, null))
        assertEquals(SiteRecovery(AppRoute.Home, true), AppRoute.Home.siteRecovery(BrowseSection.Downloads, null))
        assertEquals(SiteRecovery(AppRoute.Home, true), AppRoute.Home.siteRecovery(BrowseSection.Downloads, 7))
        val video = me.yummydroid.app.data.VideoVariant(
            id = 1, animeId = 7, player = "Player", dubbing = "AniLibria", episode = "1",
            url = "", index = 0, durationSeconds = 1200, views = 0,
        )
        val player = AppRoute.Player(video, "Title")
        assertTrue(player.showsTitle(7))
        assertFalse(player.showsTitle(8))
        assertEquals(SiteRecovery(null, true), player.siteRecovery(BrowseSection.History, null))
    }

    private val foreground = MutableStateFlow(true)
    private val changes = Channel<Unit>(Channel.UNLIMITED)
    private val reads = Channel<Boolean>(Channel.UNLIMITED)
    private val confirmations = Channel<CompletableDeferred<Unit>>(Channel.UNLIMITED)
    private val probes = Channel<CompletableDeferred<String?>>(Channel.UNLIMITED)
    private val checking = Channel<Pair<Boolean, Boolean>>(Channel.UNLIMITED)
    private val reconnected = mutableListOf<String>()
    private var available = false
    private var offline = true
    private var offlineCalls = 0
    private var lateResult: String? = null

    private val monitor = ClientConnectionMonitor(
        appForeground = foreground,
        networkChanges = changes.receiveAsFlow(),
        isNetworkAvailable = { available.also { reads.trySend(it) } },
        isOffline = { offline },
        checkReachableSiteBaseUrl = {
            val reply = CompletableDeferred<String?>()
            probes.send(reply)
            try {
                reply.await()
            } catch (cancelled: CancellationException) {
                lateResult ?: throw cancelled
            }
        },
        onOffline = { offline = true; offlineCalls++ },
        onReconnect = { offline = false; reconnected += it },
        onChecking = { active, connected -> checking.trySend(active to connected) },
        awaitOfflineConfirmation = {
            val confirmation = CompletableDeferred<Unit>(currentCoroutineContext().job)
            confirmations.send(confirmation)
            confirmation.await()
        },
    )

    @Test
    fun offlineStartWaitsForANetworkAndThenForAReachableSite() = observe {
        assertEquals(true to false, checking.receive())
        confirmations.receive().complete(Unit)
        assertEquals(false to false, checking.receive())
        assertTrue(probes.tryReceive().isFailure)
        assertEquals(0, offlineCalls)

        available = true
        changes.send(Unit)
        assertEquals(true to true, checking.receive())
        val reply = probes.receive()
        assertTrue(offline)
        reply.complete("https://site.invalid")
        assertEquals(false to true, checking.receive())
        assertEquals(listOf("https://site.invalid"), reconnected)
        assertFalse(offline)
    }

    @Test
    fun transientLossRecoversWithoutASecondNetworkEventAndSustainedLossEntersOfflineOnce() {
        offline = false
        observe {
            assertFalse(reads.receive())
            val first = confirmations.receive()
            available = true
            first.complete(Unit)
            assertTrue(reads.receive())
            assertFalse(offline)
            assertTrue(probes.tryReceive().isFailure)

            available = false
            changes.send(Unit)
            confirmations.receive().complete(Unit)
            assertFalse(reads.receive())
            assertFalse(reads.receive())
            assertTrue(offline)
            changes.send(Unit)
            confirmations.receive().complete(Unit)
            assertEquals(true to false, checking.receive())
            assertEquals(false to false, checking.receive())
            assertEquals(1, offlineCalls)
        }
    }

    @Test
    fun backgroundingCancelsLossConfirmationAndResumeRechecksConnectivity() {
        offline = false
        observe {
            val pending = confirmations.receive()
            assertFalse(reads.receive())
            foreground.value = false
            pending.join()
            assertTrue(pending.isCancelled)
            available = true
            foreground.value = true
            assertTrue(reads.receive())
            assertEquals(0, offlineCalls)
        }
    }

    @Test
    fun backgroundCancelsTheProbeAndResumeChecksWithoutANetworkEvent() {
        available = true
        observe {
            val reply = probes.receive()
            foreground.value = false
            assertConnectedCheck()
            reply.complete("https://stale.invalid")
            foreground.value = true
            probes.receive().complete("https://current.invalid")
            assertConnectedCheck()
            assertEquals(listOf("https://current.invalid"), reconnected)
        }
    }

    @Test
    fun aSuccessfulProbeCannotReconnectIfConnectivityDisappearsBeforeItReturns() {
        available = true
        observe {
            assertEquals(true to true, checking.receive())
            val reply = probes.receive()
            available = false
            reply.complete("https://stale.invalid")
            assertEquals(false to false, checking.receive())
            assertTrue(offline)
            assertTrue(reconnected.isEmpty())
        }
    }

    @Test
    fun manualRetryStillWorksAfterFailureAndAnUnreachableSite() {
        available = true
        observe {
            probes.receive().completeExceptionally(IllegalStateException("Probe failed"))
            assertConnectedCheck()
            monitor.retryConnection()
            probes.receive().complete(null)
            assertConnectedCheck()
            assertTrue(offline)
            monitor.retryConnection()
            probes.receive().complete("https://new.invalid")
            assertConnectedCheck()
            assertEquals(listOf("https://new.invalid"), reconnected)
        }
    }

    @Test
    fun manualRetryDiscardsALateReplyFromThePreviousCheck() {
        available = true
        lateResult = "https://late.invalid"
        observe {
            probes.receive()
            monitor.retryConnection()
            assertConnectedCheck()
            probes.receive().complete("https://current.invalid")
            assertConnectedCheck()
            assertEquals(listOf("https://current.invalid"), reconnected)
        }
    }

    @Test
    fun cancellationDiscardsEvenAProbeThatReturnsItsResultAfterBeingCancelled() {
        available = true
        lateResult = "https://late.invalid"
        observe {
            probes.receive()
            cancelAndJoin()
            assertConnectedCheck()
            assertTrue(offline)
            assertTrue(reconnected.isEmpty())
        }
    }

    private suspend fun assertConnectedCheck() {
        assertEquals(true to true, checking.receive())
        assertEquals(false to true, checking.receive())
    }

    private fun observe(block: suspend Job.() -> Unit) = runBlocking {
        withTimeout(3_000) {
            val job = monitor.start(this)
            try {
                job.block()
            } finally {
                job.cancelAndJoin()
            }
        }
    }
}
