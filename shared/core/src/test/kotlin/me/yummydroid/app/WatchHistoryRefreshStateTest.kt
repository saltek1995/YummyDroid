package me.yummydroid.app

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.test.assertEquals
import kotlin.test.assertNull

class WatchHistoryRefreshStateTest {
    @Test
    fun coalescesManualClicksAndNeverLetsASupersededLoadClearTheReplacement() = runBlocking<Unit> {
        val events = mutableListOf<Boolean>()
        val clock = WatchHistoryRefreshState({ 7L })
        val operations = LatestStateOperationCoordinator(serializeExecution = false, onActiveChanged = events::add)
        val old = CompletableDeferred<Unit>()
        val new = CompletableDeferred<Unit>()
        val late = CompletableDeferred<Boolean>()
        withTimeout(3_000) {
            assertTrue(clock.request(this, operations, HistoryRefreshMode.Manual, true, { true }, { true }) {
                assertTrue(it.startRemote())
                withContext(NonCancellable) {
                    old.await()
                    late.complete(it.canReceive)
                }
            })
            yield()
            assertFalse(clock.request(this, operations, HistoryRefreshMode.Manual, true, { true }, { true }) {
                error("Second click must coalesce")
            })
            assertTrue(clock.request(this, operations, HistoryRefreshMode.Replace, true, { true }, { true }) {
                new.await()
            })
            old.complete(Unit)
            assertFalse(late.await())
            assertTrue(operations.isActive)
            assertEquals(listOf(true), events)
            new.complete(Unit)
        }
        assertEquals(listOf(true, false), events)
    }

    @Test
    fun guestAndRevokedRequestsCannotStartTheTransportAfterReadingDisk() = runBlocking<Unit> {
        val clock = WatchHistoryRefreshState({ 11L })
        val operations = LatestStateOperationCoordinator()
        for (original in listOf(false, true)) {
            var allowed = original
            var viewer = 4
            var cached = false
            clock.request(
                this, operations, HistoryRefreshMode.Manual, false, { viewer == 4 }, { allowed },
                onStart = { cached = it },
            ) {
                allowed = !original
                assertFalse(it.startRemote())
                viewer = 5
                assertFalse(it.lease.isCurrent)
            }
            yield()
            assertTrue(cached)
            assertEquals(5, viewer)
        }
    }

    @Test
    fun failedRemoteRequestLeavesCacheVisibleAndAllowsImmediateRetry() = runBlocking<Unit> {
        val clock = WatchHistoryRefreshState({ 99L })
        val operations = LatestStateOperationCoordinator()
        val errors = mutableListOf<String?>()
        clock.request(
            this, operations, HistoryRefreshMode.Automatic, true, { true }, { true },
            onStart = { assertFalse(it) }, onError = { errors += it.message },
        ) {
            assertTrue(it.startRemote())
            error("transport")
        }
        yield()
        assertEquals(listOf<String?>("transport"), errors)
        assertTrue(clock.request(this, operations, HistoryRefreshMode.Automatic, true, { true }, { true }) {
            assertFalse(it.plan.showCachedSnapshot)
            assertTrue(it.startRemote())
        })
        yield()
        assertFalse(clock.request(this, operations, HistoryRefreshMode.Automatic, true, { true }, { true }) {
            error("Interval should suppress this request")
        })
    }


    @Test
    fun oneCacheClockPreventsCompetingLoadsAndReopensWhenDue() {
        var nowMs = 1_000L
        val state = WatchHistoryRefreshState(
            monotonicClockMs = { nowMs },
            refreshIntervalMs = 60_000L,
        )

        assertEquals(true, state.beginRefresh(false, false, true, false)?.showCachedSnapshot)
        state.markRemoteSynchronized()
        assertNull(state.beginRefresh(false, true, true, false))

        nowMs += 60_001L
        assertEquals(false, state.beginRefresh(false, true, true, false)?.showCachedSnapshot)

        state.reset()
        assertNull(state.beginRefresh(false, false, true, true))
        assertEquals(true, state.beginRefresh(true, true, true, true)?.showCachedSnapshot)
    }

    @Test
    fun aLocalSnapshotDoesNotDelaySignInAndZeroIsAValidClockReading() {
        var now = 0L
        val state = WatchHistoryRefreshState({ now })
        state.markLocalReady()
        assertNull(state.beginRefresh(false, true, false, false))
        assertEquals(false, state.beginRefresh(false, true, true, false)?.showCachedSnapshot)
        state.markRemoteCheckStarted()
        assertNull(state.beginRefresh(false, true, true, false))
        now += BROWSE_REMOTE_REFRESH_INTERVAL_MS
        assertEquals(false, state.beginRefresh(false, true, true, false)?.showCachedSnapshot)
    }
}
