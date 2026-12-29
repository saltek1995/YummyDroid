package me.yummydroid.app.ui

import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.unit.dp
import me.yummydroid.app.player.PlaybackSkipRange
import me.yummydroid.app.player.VideoSnapshot
import me.yummydroid.app.player.timelineFraction

/** A single track for elapsed time, loaded media and the optional opening/ending ranges. */
internal fun Modifier.playerTimeline(
    state: VideoSnapshot,
    preview: Float?,
    ranges: List<PlaybackSkipRange>,
    accent: Color,
    emphasized: Boolean,
): Modifier = drawWithContent {
    val duration = state.durationMs.takeIf { it > 0 } ?: return@drawWithContent
    val inset = minOf(8.dp.toPx(), size.width / 2)
    val length = size.width - 2 * inset
    val stroke = 7.dp.toPx()
    fun point(fraction: Float) = Offset(inset + length * fraction.coerceIn(0f, 1f), center.y)
    val playhead = point(preview ?: (state.positionMs.toFloat() / duration))
    val start = point(0f)
    drawLine(Color.White.copy(alpha = .26f), start, point(1f), stroke, StrokeCap.Round)
    state.bufferedPositionMs?.takeIf { it > state.positionMs }?.let { buffered ->
        drawLine(Color.White.copy(alpha = .60f), start, point(buffered.toFloat() / duration), stroke, StrokeCap.Round)
    }
    drawLine(accent, start, playhead, stroke, StrokeCap.Round)
    for (range in ranges) {
        val marker = range.timelineFraction(duration) ?: continue
        drawLine(Color(0xFF59D98E), point(marker.start), point(marker.endInclusive), stroke)
    }
    drawCircle(accent, if (emphasized) 10.dp.toPx() else 8.dp.toPx(), playhead)
}
