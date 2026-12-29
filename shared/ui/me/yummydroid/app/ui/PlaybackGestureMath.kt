package me.yummydroid.app.ui

import kotlin.math.roundToInt
import kotlin.math.roundToLong

internal fun holdPlaybackSpeed(original: Float, distanceFraction: Float): Float {
    val initial = if (original < 2f) 2f else original + 0.5f
    return (initial + (distanceFraction * 20f).roundToInt() * 0.25f).coerceIn(0.5f, 4f)
}

internal fun dragSeekPosition(startMs: Long, durationMs: Long?, distanceFraction: Float): Long {
    // Limit sensitivity on films but let a full swipe cover a short clip.
    val span = minOf(durationMs ?: 120_000L, 120_000L)
    val offset = (span * distanceFraction / 1_000f).roundToLong() * 1_000L
    return (startMs + offset).coerceIn(0L, durationMs ?: Long.MAX_VALUE)
}
