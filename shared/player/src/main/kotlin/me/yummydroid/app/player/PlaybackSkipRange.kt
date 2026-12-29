package me.yummydroid.app.player

import me.yummydroid.app.data.VideoSkipSegment
import me.yummydroid.app.data.normalizedSkipSegments

data class PlaybackSkipRange(
    val startMs: Long,
    val endMs: Long,
    val keys: Set<String>,
)

// A provider can mark the same opening several times. A gap, even a short one, is real content.
fun List<VideoSkipSegment>.playbackSkipRanges(): List<PlaybackSkipRange> {
    val result = mutableListOf<PlaybackSkipRange>()
    for (segments in normalizedSkipSegments().groupBy { it.kind }.values) {
        var start = segments.first().startMs
        var end = start
        var keys = mutableSetOf<String>()
        for (segment in segments) {
            if (segment.startMs > end) {
                result += PlaybackSkipRange(start, end, keys)
                start = segment.startMs
                keys = mutableSetOf()
            }
            end = maxOf(end, segment.endMs)
            keys += segment.key
        }
        result += PlaybackSkipRange(start, end, keys)
    }
    return result.sortedBy { it.startMs }
}

/** The transport may have already left the segment since the last frame was drawn. */
fun PlaybackSkipRange.seekTarget(positionMs: Long, durationMs: Long): Long? =
    minOf(endMs, durationMs).takeIf { positionMs in startMs until it }

fun PlaybackSkipRange.timelineFraction(durationMs: Long): ClosedFloatingPointRange<Float>? {
    if (durationMs <= 0 || startMs >= durationMs) return null
    return (startMs.toFloat() / durationMs)..(minOf(endMs, durationMs).toFloat() / durationMs)
}
