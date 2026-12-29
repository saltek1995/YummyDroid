package me.yummydroid.app

import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withTimeout
import me.yummydroid.app.data.PlaybackProgress

class ClientHistoryClearTest {
    private val viewer = ContentContext(profileId = 7L, sessionRevision = 3L)
    private val writes = Mutex()
    private val delivery = ClientProgressDelivery()
    private val refresh = WatchHistoryRefreshState({ 0L })
    private val operations = LatestStateOperationCoordinator()
    private val guest = GuestHistorySession()
    private var active: ContentContext? = viewer
    private val events = mutableListOf<String>()
    private var result: ClearedDeviceHistory? = null

    private fun CoroutineScope.clear(
        expected: ContentContext = viewer,
        erase: suspend (Long?) -> Boolean = { true },
    ) = ClientHistoryClear(this, delivery, refresh, operations, guest, writes).clear(
        expected, current = { active },
        cancelEdits = { events += "cancel edits" },
        eraseLocal = { events += "erase"; erase(it) },
        onFailure = { events += "failure" },
        publish = { events += "publish"; result = it },
    )

    @Test
    fun offlineGuestClearsOnlyTheGuestCopyAndPublishesAnEmptySnapshot() = runBlocking {
        val offline = ContentContext(offline = true)
        active = offline
        val copies = mutableSetOf(null, viewer.profileId)
        clear(offline) { copies.remove(it) }.join()
        assertEquals(setOf(viewer.profileId), copies)
        assertEquals(listOf("cancel edits", "erase", "publish"), events)
        val cleared = assertNotNull(result)
        assertNull(cleared.profileId)
        assertNull(cleared.guestOffer)
        assertTrue(cleared.filePositions.isEmpty())
        assertTrue(cleared.titles.data.isEmpty())
        assertTrue(cleared.history.latest.isEmpty())
        assertTrue(cleared.history.progress.isEmpty())
        assertTrue(cleared.history.startedThrough.isEmpty())
        assertNull(refresh.beginRefresh(false, true, false, false))
    }

    @Test
    fun staleConfirmationCannotCancelWorkOrEraseAReopenedSession() = runBlocking {
        for (replacement in listOf(null, viewer.copy(profileId = 8), viewer.copy(sessionRevision = 4))) {
            active = replacement
            clear().join()
        }
        assertTrue(events.isEmpty())
        active = viewer
        writes.lock()
        val queued = clear()
        assertEquals(listOf("cancel edits"), events)
        active = viewer.copy(sessionRevision = 4)
        writes.unlock()
        queued.join()
        assertEquals(listOf("cancel edits"), events)
    }

    @Test
    fun previousSessionCannotPublishSuccessOrFailureAfterStorageReturns() = runBlocking {
        for (success in listOf(false, true)) {
            active = viewer
            val transfer = guest.refresh()
            clear {
                assertEquals(viewer.profileId, it)
                active = viewer.copy(sessionRevision = 4)
                success
            }.join()
            assertTrue(transfer.isCurrent)
            assertEquals(listOf("cancel edits", "erase"), events)
            events.clear()
        }
    }

    @Test
    fun failedOrCancelledEraseKeepsTheOfferAndExistingSnapshotUntilRetry() = runBlocking {
        guest.commit(null, viewer.profileId, ViewerActivation.Interactive)
        val transfer = guest.refresh()
        val row = PlaybackProgress(
            animeId = 1, videoId = 21, groupKey = "voice", episode = "1",
            positionMs = 2_000, durationMs = 30_000, updatedAtMs = 4_000,
        )
        transfer.reconcile(emptyList(), { true }, { listOf(row) }, { error("No consent") })
        val offer = assertNotNull(transfer.prompt)
        clear { throw IOException() }.join()
        clear { false }.join()
        val cancelled = clear { currentCoroutineContext().cancel(); true }
        cancelled.join()
        assertTrue(cancelled.isCancelled)
        assertEquals(2, events.count { it == "failure" })
        assertNull(result)
        assertSame(offer, guest.refresh().prompt)
        clear().join()
        assertFalse(transfer.isCurrent)
        assertNull(guest.answer(offer, accept = true, canSend = true))
        assertEquals(viewer.profileId, assertNotNull(result).profileId)
    }

    @Test
    fun sendsAndRefreshesLoseTheirLeasesEvenIfTheyReturnLate() = runBlocking<Unit> {
        withTimeout(3_000) {
            suspend fun pending(lease: StateOperationLease, started: CompletableDeferred<StateOperationLease>) {
                started.complete(lease)
                awaitCancellation()
            }
            val sending = CompletableDeferred<StateOperationLease>()
            val loading = CompletableDeferred<StateOperationLease>()
            delivery.launchLatest(1L, this) { pending(it, sending) }
            operations.launchLatest(this) { pending(it, loading) }
            val send = sending.await()
            val load = loading.await()
            val startedDuringErase = CompletableDeferred<StateOperationLease>()
            clear {
                assertFalse(send.isCurrent)
                assertFalse(load.isCurrent)
                operations.launchLatest(this@withTimeout) { pending(it, startedDuringErase) }
                startedDuringErase.await()
                true
            }.join()
            assertFalse(startedDuringErase.await().isCurrent)
            assertFalse(operations.isActive)
            assertNotNull(result)
        }
    }
}
