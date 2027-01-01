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

/** Progress measurements taken together in a single engine poll. */
data class PlaybackSample(
    val positionMs: Long,
    val bufferedPositionMs: Long,
    val durationMs: Long? = null,
    val receivedBytes: Long = 0L,
    val bufferingPercent: Int = 0,
    val isLoading: Boolean = false,
    val remote: Boolean = false,
) {
    fun timeoutMs(wait: PlaybackWait, preset: PlayerBufferPreset) =
        playbackNetworkStallTimeoutMs(playbackFallbackDelayMs(wait, preset, remote), isLoading, remote)

    fun nearEnd(preset: PlayerBufferPreset) = isPlaybackEndCloseOrBuffered(
        positionMs, bufferedPositionMs, durationMs, preset.switchFallbackThresholdMs,
    )
}

/** Repeated cache reports and a disappearing buffer estimate do not represent progress. */
class PlaybackStallTracker(private var lastProgressAtMs: Long, initial: PlaybackSample) {
    private var positionMs = initial.positionMs
    private var bufferedPositionMs = initial.bufferedPositionMs
    private var receivedBytes = initial.receivedBytes
    private var bufferingPercent = initial.bufferingPercent

    fun inactivityMs(nowMs: Long): Long = (nowMs - lastProgressAtMs).coerceAtLeast(0L)

    fun isStalled(nowMs: Long, sample: PlaybackSample, enabled: Boolean, timeoutMs: Long): Boolean {
        if (!enabled || sample.positionMs != positionMs) {
            lastProgressAtMs = nowMs
            positionMs = sample.positionMs
            bufferedPositionMs = sample.bufferedPositionMs
            bufferingPercent = sample.bufferingPercent
        } else {
            if (sample.bufferedPositionMs > bufferedPositionMs ||
                sample.receivedBytes > receivedBytes || sample.bufferingPercent > bufferingPercent
            ) lastProgressAtMs = nowMs
            bufferedPositionMs = maxOf(bufferedPositionMs, sample.bufferedPositionMs)
            bufferingPercent = maxOf(bufferingPercent, sample.bufferingPercent)
        }
        receivedBytes = sample.receivedBytes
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
        sample: PlaybackSample,
        suppressedUntilMs: Long? = null,
    ): PlaybackStall? {
        if (reported) return null
        val inSeekGracePeriod = suppressedUntilMs != null && nowMs < suppressedUntilMs
        val ignoreWait = !enabled || inSeekGracePeriod
        val bufferingAtEnd = wait == PlaybackWait.Rebuffer && sample.nearEnd(preset)
        if (wait == null || ignoreWait || bufferingAtEnd) {
            tracker = null
            return null
        }
        return checkProgress(nowMs, wait, sample, sample.timeoutMs(wait, preset))
    }

    private fun checkProgress(
        nowMs: Long,
        wait: PlaybackWait,
        sample: PlaybackSample,
        timeoutMs: Long,
    ): PlaybackStall? {
        val current = tracker
        if (current == null || previousWait != wait) {
            waitStartedAtMs = nowMs
            tracker = PlaybackStallTracker(nowMs, sample)
            previousWait = wait
            return null
        }
        // A server can keep returning bytes while the decoder never supplies the first frame.
        if (wait == PlaybackWait.Startup && nowMs - waitStartedAtMs >= STARTUP_LIMIT_MS) {
            reported = true
            return PlaybackStall(wait, STARTUP_LIMIT_MS, current.inactivityMs(nowMs))
        }
        if (!current.isStalled(nowMs, sample, true, timeoutMs)) {
            return null
        }
        reported = true
        return PlaybackStall(wait, timeoutMs, current.inactivityMs(nowMs))
    }
}
