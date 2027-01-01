package me.yummydroid.app.player

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import me.yummydroid.app.data.PlayerBufferPreset

class PlaybackWatchdogTest {
    private val watchdog = PlaybackWatchdog()

    private fun PlaybackWatchdog.sample(
        nowMs: Long,
        wait: PlaybackWait? = PlaybackWait.Rebuffer,
        enabled: Boolean = true,
        positionMs: Long = 1_000L,
        bufferedMs: Long = 0L,
        durationMs: Long? = null,
        bytes: Long = 0L,
        percent: Int = 0,
        loading: Boolean = false,
        remote: Boolean = false,
        suppressedUntilMs: Long? = null,
    ) = observe(
        nowMs, wait, PlayerBufferPreset.Standard, enabled,
        PlaybackSample(positionMs, bufferedMs, durationMs, bytes, percent, loading, remote), suppressedUntilMs,
    )

    @Test
    fun theDefaultObservationStartsImmediatelyOnTheFirstNonzeroClockReading() {
        val sample = PlaybackSample(60_000L, 60_000L)
        fun observe(now: Long) =
            watchdog.observe(now, PlaybackWait.Rebuffer, PlayerBufferPreset.Standard, enabled = true, sample = sample)
        assertNull(observe(900_000L))
        assertNull(observe(902_999L))
        assertEquals(PlaybackStall(PlaybackWait.Rebuffer, 3_000L, 3_000L), observe(903_000L))
    }

    @Test
    fun startupTimesOutOnceAndAReplacementHasItsOwnWindow() {
        assertNull(watchdog.sample(0L, PlaybackWait.Startup))
        assertNull(watchdog.sample(9_999L, PlaybackWait.Startup))
        assertEquals(PlaybackStall(PlaybackWait.Startup, 10_000L, 10_000L), watchdog.sample(10_000L, PlaybackWait.Startup))
        assertNull(watchdog.sample(20_000L, PlaybackWait.Startup))
        assertNull(watchdog.sample(30_000L))
        val replacement = PlaybackWatchdog()
        assertNull(replacement.sample(30_000L))
        assertEquals(PlaybackWait.Rebuffer, replacement.sample(33_000L)?.wait)
    }

    @Test
    fun activeRequestsCannotKeepStartupAliveWithoutAFrameAndPausingResetsTheLimit() {
        assertNull(watchdog.sample(0L, PlaybackWait.Startup, loading = true))
        assertNull(watchdog.sample(58_000L, PlaybackWait.Startup, enabled = false))
        assertNull(watchdog.sample(70_000L, PlaybackWait.Startup, loading = true))
        assertNull(watchdog.sample(129_999L, PlaybackWait.Startup, bytes = 400, loading = true))
        assertEquals(60_000L, watchdog.sample(130_000L, PlaybackWait.Startup, bytes = 500, loading = true)?.timeoutMs)
        assertNull(watchdog.sample(135_000L, PlaybackWait.Startup, loading = true))
    }

    @Test
    fun firstFrameAndPlaybackRecoveryStartFreshRebufferWindows() {
        assertNull(watchdog.sample(0L, PlaybackWait.Startup))
        assertNull(watchdog.sample(9_000L))
        assertNull(watchdog.sample(11_999L))
        assertNull(watchdog.sample(12_000L, wait = null))
        assertNull(watchdog.sample(70_000L))
        assertEquals(3_000L, watchdog.sample(73_000L)?.inactivityMs)
    }

    @Test
    fun onlyProgressExtendsTheWindowAndRepeatedCacheFillDoesNot() {
        assertNull(watchdog.sample(0L))
        assertNull(watchdog.sample(3_000L, bufferedMs = 5_000L))
        assertNull(watchdog.sample(6_000L, bytes = 400L))
        assertNull(watchdog.sample(9_000L, bytes = 400L, percent = 30))
        assertNull(watchdog.sample(10_000L, bytes = 400L, percent = 20))
        assertEquals(3_000L, watchdog.sample(12_000L, bufferedMs = 5_000L, bytes = 400L, percent = 30)?.inactivityMs)
    }

    @Test
    fun pauseSeekAndSuppressionDoNotConsumeTheNextWindow() {
        assertNull(watchdog.sample(0L))
        assertNull(watchdog.sample(3_000L, enabled = false))
        assertNull(watchdog.sample(40_000L))
        assertNull(watchdog.sample(43_000L, positionMs = 50_000L))
        assertNull(watchdog.sample(45_000L, positionMs = 50_000L, suppressedUntilMs = 47_500L))
        assertNull(watchdog.sample(47_500L, positionMs = 50_000L))
        assertNull(watchdog.sample(50_499L, positionMs = 50_000L))
        assertEquals(3_000L, watchdog.sample(50_500L, positionMs = 50_000L)?.inactivityMs)
    }

    @Test
    fun localAndRemoteTransfersAllowInPlaceRecoveryButExpireWithoutProgress() {
        for (remote in listOf(false, true)) {
            val attempt = PlaybackWatchdog()
            assertNull(attempt.sample(0L, remote = remote, loading = !remote))
            assertNull(attempt.sample(59_999L, remote = remote, loading = !remote))
            assertEquals(60_000L, attempt.sample(60_000L, remote = remote, loading = !remote)?.timeoutMs)
        }
    }

    @Test
    fun knownTailAndFullyBufferedMediaAreIgnoredButUnknownDurationIsObserved() {
        assertNull(watchdog.sample(0L))
        assertNull(watchdog.sample(5_000L, durationMs = 31_000L))
        assertNull(watchdog.sample(50_000L, bufferedMs = 99_000L, durationMs = 100_000L))
        assertNull(watchdog.sample(80_000L))
        assertEquals(3_000L, watchdog.sample(83_000L)?.timeoutMs)
    }
}
