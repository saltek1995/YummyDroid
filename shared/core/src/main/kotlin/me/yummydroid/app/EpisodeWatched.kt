package me.yummydroid.app

import kotlin.math.ceil
import me.yummydroid.app.data.PlaybackProgress
import me.yummydroid.app.data.WATCHED_THRESHOLD_PERCENT_RANGE
import me.yummydroid.app.data.WatchedPolicy

private const val MAX_REMAINING_DIVISOR = 5
public const val MIN_WATCHED_TIME_PERCENT = 100 - 100 / MAX_REMAINING_DIVISOR

public fun PlaybackProgress.isEpisodeWatched(policy: WatchedPolicy = WatchedPolicy.Percent()): Boolean =
    when (policy) {
        is WatchedPolicy.Percent -> highestWatchedThreshold(positionMs, durationMs) >=
            policy.percent.coerceIn(WATCHED_THRESHOLD_PERCENT_RANGE)
        is WatchedPolicy.RemainingTime -> minimumRemainingSeconds(positionMs, durationMs) <= policy.secondsFor(durationMs)
    }

// The missing fractions of a second cannot change the duration bracket, whose
// endpoints are whole minutes. Compare the decisions for every selectable limit.
public fun watchedThresholdsDiffer(positionMs: Long, durationMs: Long, otherPositionMs: Long, otherDurationMs: Long) =
    highestWatchedThreshold(positionMs, durationMs) != highestWatchedThreshold(otherPositionMs, otherDurationMs) ||
        minimumRemainingSeconds(positionMs, durationMs) != minimumRemainingSeconds(otherPositionMs, otherDurationMs)

// Even when the configured allowance exceeds the entire clip, require at least
// 80% playback. Round up so that a single extra millisecond stays unfinished.
private fun minimumRemainingSeconds(positionMs: Long, durationMs: Long): Long {
    if (durationMs <= 0L || positionMs <= 0L) return Long.MAX_VALUE
    val remainingMs = (durationMs - positionMs).coerceAtLeast(0L)
    if (remainingMs > durationMs / MAX_REMAINING_DIVISOR ||
        remainingMs > WatchedPolicy.RemainingTime.FEATURE_RANGE.last * 1_000L
    ) {
        return Long.MAX_VALUE
    }
    val step = WatchedPolicy.RemainingTime.STEP_SECONDS
    val stepMs = step * 1_000L
    return (remainingMs + stepMs - 1) / stepMs * step
}

// Keep the existing strict "past 95%" boundary at any chosen percentage. A
// completed episode (including a manual mark) also qualifies at the 100% setting.
private fun highestWatchedThreshold(positionMs: Long, durationMs: Long): Int {
    if (durationMs <= 0L || positionMs <= 0L) return 0
    if (positionMs >= durationMs) return 100
    val percent = ceil(positionMs * 100.0 / durationMs).toInt() - 1
    return if (percent in WATCHED_THRESHOLD_PERCENT_RANGE) percent else 0
}
