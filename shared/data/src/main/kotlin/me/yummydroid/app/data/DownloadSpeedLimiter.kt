package me.yummydroid.app.data

import kotlinx.coroutines.delay

interface DownloadBandwidthLimiter {
    suspend fun throttle(bytes: Long)
}

object NoOpDownloadBandwidthLimiter : DownloadBandwidthLimiter {
    override suspend fun throttle(bytes: Long) = Unit
}

class DownloadSpeedLimiter(
    private val bytesPerSecondProvider: () -> Long,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
    private val sleepMs: suspend (Long) -> Unit = { delay(it) },
) : DownloadBandwidthLimiter {
    private val lock = Any()
    private var windowStartMs = clockMs()
    private var windowBytes = 0L

    override suspend fun throttle(bytes: Long) {
        var remaining = bytes
        while (remaining > 0L) {
            val pending = reserve(remaining) ?: return
            remaining = pending.bytes
            sleepMs(pending.waitMs)
        }
    }

    private data class Pending(val bytes: Long, val waitMs: Long)

    // Grant the available part and compute the wait together. Never hold the lock while sleeping.
    private fun reserve(requested: Long): Pending? = synchronized(lock) {
        val limit = bytesPerSecondProvider()
        if (limit <= 0L) return null
        val now = clockMs()
        val elapsed = now - windowStartMs
        if (elapsed >= WINDOW_MS || elapsed < 0L) {
            windowStartMs = now
            windowBytes = 0L
        }
        val granted = requested.coerceAtMost((limit - windowBytes).coerceAtLeast(0L))
        windowBytes += granted
        if (granted == requested) return null
        Pending(requested - granted, WINDOW_MS - (now - windowStartMs))
    }

    private companion object {
        const val WINDOW_MS = 1_000L
    }
}
