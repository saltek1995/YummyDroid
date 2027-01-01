package me.yummydroid.app.data

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.runBlocking

class DownloadSpeedLimiterTest {
    @Test
    fun limiterSharesOneBudgetAcrossSequentialConsumers() = runBlocking {
        var nowMs = 0L
        val sleeps = mutableListOf<Long>()
        val limiter = DownloadSpeedLimiter(
            bytesPerSecondProvider = { 100L },
            clockMs = { nowMs },
            sleepMs = { delayMs ->
                sleeps += delayMs
                nowMs += delayMs
            },
        )

        limiter.throttle(60L)
        limiter.throttle(60L)

        assertEquals(listOf(1_000L), sleeps)
    }

    @Test
    fun partialGrantWaitsOnceAndRechecksTheLimitAfterEachWindow() = runBlocking {
        var now = 0L
        var limit = 100L
        val reads = mutableListOf<Long>()
        val limiter = DownloadSpeedLimiter(
            bytesPerSecondProvider = { reads += now; limit },
            clockMs = { now },
            sleepMs = { wait ->
                now += wait
                limit = if (now == 1_000L) 50L else 0L
            },
        )
        limiter.throttle(160)
        assertEquals(listOf(0L, 1_000L, 2_000L), reads)
    }

    @Test
    fun zeroLimitIsUnlimited() = runBlocking {
        var nowMs = 0L
        val sleeps = mutableListOf<Long>()
        val limiter = DownloadSpeedLimiter(
            bytesPerSecondProvider = { 0L },
            clockMs = { nowMs },
            sleepMs = { delayMs ->
                sleeps += delayMs
                nowMs += delayMs
            },
        )

        limiter.throttle(1_000_000L)

        assertEquals(emptyList(), sleeps)
    }
}
