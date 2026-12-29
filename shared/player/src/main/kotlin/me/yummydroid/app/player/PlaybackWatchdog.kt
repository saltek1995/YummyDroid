package me.yummydroid.app.player

import me.yummydroid.app.data.PlayerBufferPreset

const val PLAYBACK_SEEK_BUFFER_GRACE_MS = 4_500L
private const val PLAYBACK_BUFFER_END_IGNORE_MS = 30_000L
private const val PLAYBACK_BUFFER_END_EPSILON_MS = 1_000L
private const val STARTUP_LIMIT_MS = 60_000L

fun resolvedPlaybackDurationMs(
    playerDurationMs: Long,
    contentDurationMs: Long,
    metadataDurationSeconds: Int?,
): Long? = playerDurationMs.takeIf { it > 0L }
    ?: contentDurationMs.takeIf { it > 0L }
    ?: metadataDurationSeconds?.takeIf { it > 0 }?.times(1_000L)

fun isPlaybackEndCloseOrBuffered(
    positionMs: Long,
    bufferedPositionMs: Long,
    durationMs: Long?,
    switchFallbackThresholdMs: Long,
): Boolean {
    val duration = durationMs?.takeIf { it > 0L } ?: return false
    val endWindowMs = maxOf(PLAYBACK_BUFFER_END_IGNORE_MS, switchFallbackThresholdMs * 2)
    return duration - positionMs.coerceAtLeast(0L) <= endWindowMs ||
        bufferedPositionMs.coerceAtLeast(0L) >= duration - PLAYBACK_BUFFER_END_EPSILON_MS
}

enum class PlaybackWait { Startup, Rebuffer }

fun playbackFallbackDelayMs(wait: PlaybackWait, preset: PlayerBufferPreset, remote: Boolean = false): Long =
    if (wait == PlaybackWait.Startup || remote) preset.prepareFallbackThresholdMs else preset.switchFallbackThresholdMs

// A receiver may be filling its buffer without a local network transfer.
fun playbackNetworkStallTimeoutMs(baseMs: Long, isLoading: Boolean, remote: Boolean = false): Long =
    if (isLoading || remote) maxOf(baseMs, 60_000L) else baseMs

/** Repeated cache reports and a disappearing buffer estimate do not represent progress. */
class PlaybackStallTracker(
    private var lastProgressAtMs: Long,
    private var positionMs: Long,
    private var bufferedPositionMs: Long,
    private var receivedBytes: Long = 0L,
    private var bufferingPercent: Int = 0,
) {
    fun inactivityMs(nowMs: Long): Long = (nowMs - lastProgressAtMs).coerceAtLeast(0L)

    fun isStalled(
        nowMs: Long,
        positionMs: Long,
        bufferedPositionMs: Long,
        enabled: Boolean,
        timeoutMs: Long,
        receivedBytes: Long = 0L,
        bufferingPercent: Int = 0,
    ): Boolean {
        val moved = !enabled || positionMs != this.positionMs
        if (moved || bufferedPositionMs > this.bufferedPositionMs ||
            receivedBytes > this.receivedBytes || bufferingPercent > this.bufferingPercent
        ) {
            lastProgressAtMs = nowMs
        }
        this.positionMs = positionMs
        this.bufferedPositionMs = if (moved) bufferedPositionMs else maxOf(this.bufferedPositionMs, bufferedPositionMs)
        this.bufferingPercent = if (moved) bufferingPercent else maxOf(this.bufferingPercent, bufferingPercent)
        this.receivedBytes = receivedBytes
        return enabled && inactivityMs(nowMs) >= timeoutMs
    }
}

data class PlaybackStall(val wait: PlaybackWait, val timeoutMs: Long, val inactivityMs: Long)

/** One instance per media attempt. Call from the engine's existing poll or listener on a monotonic clock. */
class PlaybackWatchdog {
    private var previousWait: PlaybackWait? = null
    private var waitStartedAtMs = 0L
    private var tracker: PlaybackStallTracker? = null
    private var reported = false

    fun observe(
        nowMs: Long,
        wait: PlaybackWait?,
        preset: PlayerBufferPreset,
        enabled: Boolean,
        positionMs: Long,
        bufferedPositionMs: Long,
        durationMs: Long?,
        receivedBytes: Long = 0L,
        bufferingPercent: Int = 0,
        isLoading: Boolean = false,
        remote: Boolean = false,
        suppressedUntilMs: Long? = null,
    ): PlaybackStall? {
        if (reported) return null
        if (wait == null || !enabled || (suppressedUntilMs != null && nowMs < suppressedUntilMs) ||
            (wait == PlaybackWait.Rebuffer &&
                isPlaybackEndCloseOrBuffered(positionMs, bufferedPositionMs, durationMs, preset.switchFallbackThresholdMs))
        ) {
            tracker = null
            return null
        }
        val current = tracker
        if (current == null || previousWait != wait) {
            waitStartedAtMs = nowMs
            tracker = PlaybackStallTracker(nowMs, positionMs, bufferedPositionMs, receivedBytes, bufferingPercent)
            previousWait = wait
            return null
        }
        // A server can keep returning bytes while the decoder never supplies the first frame.
        if (wait == PlaybackWait.Startup && nowMs - waitStartedAtMs >= STARTUP_LIMIT_MS) {
            reported = true
            return PlaybackStall(wait, STARTUP_LIMIT_MS, current.inactivityMs(nowMs))
        }
        val timeoutMs = playbackNetworkStallTimeoutMs(playbackFallbackDelayMs(wait, preset, remote), isLoading, remote)
        if (!current.isStalled(nowMs, positionMs, bufferedPositionMs, true, timeoutMs, receivedBytes, bufferingPercent)) {
            return null
        }
        reported = true
        return PlaybackStall(wait, timeoutMs, current.inactivityMs(nowMs))
    }
}
