package me.yummydroid.app.ui

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DownloadQueuePolicyTest {
    @Test
    fun onlyUnfinishedTasksOfferAPrimaryActionAndCancellation() {
        for (state in listOf(DownloadQueueState.Queued, DownloadQueueState.Running)) {
            assertEquals(DownloadQueueAction.Pause, state.primaryAction)
            assertTrue(state.isActive)
            assertFalse(state.canResume)
            assertTrue(state.isUnfinished)
        }
        assertEquals(DownloadQueueAction.Resume, DownloadQueueState.Paused.primaryAction)
        assertEquals(DownloadQueueAction.Retry, DownloadQueueState.Failed.primaryAction)
        for (state in listOf(DownloadQueueState.Paused, DownloadQueueState.Failed)) {
            assertFalse(state.isActive)
            assertTrue(state.canResume)
            assertTrue(state.isUnfinished)
        }
        for (state in listOf(DownloadQueueState.Completed, DownloadQueueState.Closed)) {
            assertNull(state.primaryAction)
            assertFalse(state.isActive)
            assertFalse(state.canResume)
            assertFalse(state.isUnfinished)
        }
    }

    @Test
    fun byteCountsOverrideStaleFractionsAndReserveOneHundredForTheLastByte() {
        for (state in DownloadQueueState.entries.filter { it.isUnfinished }) {
            assertEquals(43, state.percent(427, 1_000, fraction = 1f))
            assertEquals(99, state.percent(999, 1_000))
            assertEquals(99, state.percent(Long.MAX_VALUE - 1, Long.MAX_VALUE))
            assertEquals(100, state.percent(1_000, 1_000))
            assertEquals(100, state.percent(1_001, 1_000))
        }
    }

    @Test
    fun knownZeroUnknownSizesAndSegmentProgressRemainDistinct() {
        val running = DownloadQueueState.Running
        assertEquals(0, running.percent(0, 100))
        assertNull(DownloadQueueState.Paused.percent(0, 100))
        assertNull(running.percent(5, 0))
        assertNull(running.percent(5, -1))
        assertNull(running.percent(5, -1, Float.NaN))
        assertEquals(33, running.percent(5, -1, 0.333f))
        assertEquals(99, running.percent(5, -1, 0.999f))
        assertEquals(100, DownloadQueueState.Completed.percent(0, -1))
        assertNull(DownloadQueueState.Closed.percent(100, 100))
    }
}
