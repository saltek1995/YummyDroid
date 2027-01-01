package me.yummydroid.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Subtitles
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import me.yummydroid.app.data.PlaybackProgress
import me.yummydroid.app.data.cleanVideoSourceLabel
import me.yummydroid.app.data.isKnownPlayerLabel
import me.yummydroid.app.formatPlaybackTime

private val historyProgressInset = 10.dp
private val historyProgressBottom = 7.dp
private val historyProgressHeight = 4.dp
private val historyProgressShape = RoundedCornerShape(50)

private val historyScrim = Brush.verticalGradient(
    0f to Color.Transparent, 0.15f to Color(0xD4090A0F), 1f to Color(0xFA090A0E),
)

@Composable
private fun historyAccent() =
    if (isLightAppearance()) Color(0xFFFFBD78) else MaterialTheme.colorScheme.primary

internal data class HistoryVoice(val title: String, val subtitles: Boolean)

internal fun historyVoice(groupKey: String): HistoryVoice? {
    // Older desktop entries can have just a voice, without the player prefix.
    val raw = groupKey.substringAfter('|').trim()
    if (raw.isBlank() || "://" in raw || raw.startsWith("//") || raw.isKnownPlayerLabel()) return null
    val subtitles = raw.startsWith("Субтитры", true) || raw.startsWith("Subtitles", true) ||
        raw.startsWith("Субтитри", true)
    val title = if (subtitles) raw else raw.cleanVideoSourceLabel().trimStart(' ', ':', '–', '-')
    return title.takeIf { it.isNotBlank() }?.let { HistoryVoice(it, subtitles) }
}

@Composable
internal fun HistoryCardCaption(
    title: String, history: PlaybackProgress, expanded: Boolean, modifier: Modifier,
) {
    val accent = historyAccent()
    val secondary = Color(0xFFE0E1E5)
    val voice = remember(history.groupKey) { historyVoice(history.groupKey) }
    val timing = historyTiming(history)
    val style = MaterialTheme.typography.labelMedium.copy(fontSize = 12.sp, lineHeight = 17.sp,
        letterSpacing = 0.sp, fontWeight = FontWeight.SemiBold)
    val measurer = rememberTextMeasurer()
    val inset = 9.dp
    val top = 18.dp
    val bottom = if (history.durationMs > 0) historyProgressBottom + historyProgressHeight + 4.dp
        else 12.dp
    BoxWithConstraints(modifier, contentAlignment = Alignment.BottomStart) {
        val widthPx = with(LocalDensity.current) { (maxWidth - inset * 2).roundToPx() }
        fun fits(size: Int) = measurer.measure(timing.label + timing.suffix, style.copy(fontSize = size.sp), maxLines = 1)
            .size.width + 1 <= widthPx
        // Keep the time pair together when the episode number or translation needs its own line.
        val fullSize = fits(12)
        val stacked = timing.episode.isNotBlank() && !fullSize && !fits(11)
        val roomForVoice = with(LocalDensity.current) {
            maxHeight - top - bottom >= 19.sp.toDp() + 17.sp.toDp() * (if (stacked) 2 else 1) + 16.sp.toDp() + 6.dp
        }
        Column(
            Modifier.fillMaxWidth().background(historyScrim)
                .padding(start = inset, end = inset, top = top, bottom = bottom),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(title, Modifier.weight(1f, fill = false), color = Color.White,
                fontSize = 15.sp, lineHeight = 19.sp, fontWeight = FontWeight.Bold,
                maxLines = if (expanded) AnimeCardExpandedTitleLines else 2, overflow = TextOverflow.Ellipsis)
            timing.Caption(stacked, fullSize, style, accent, secondary)
            if (voice != null && roomForVoice) {
                voice.Caption(secondary)
            }
        }
    }
}

@Composable
private fun HistoryVoice.Caption(secondary: Color) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        Icon(if (subtitles) Icons.Default.Subtitles else Icons.Default.GraphicEq, null,
            Modifier.size(14.dp), tint = secondary)
        Text(title, fontSize = 12.sp, lineHeight = 16.sp, color = secondary,
            maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

private class HistoryTiming(val episode: String, val label: String, val position: String, val suffix: String)

@Composable
private fun historyTiming(history: PlaybackProgress): HistoryTiming {
    val position = remember(history.positionMs, history.durationMs) {
        val end = history.durationMs.takeIf { it > 0 } ?: Long.MAX_VALUE
        formatPlaybackTime(history.positionMs.coerceAtMost(end))
    }
    val suffix = remember(history.durationMs) {
        if (history.durationMs > 0) " / " + formatPlaybackTime(history.durationMs) else ""
    }
    val episode = history.episode.trim()
    val label = if (episode.isBlank()) position else cardHistoryPositionLabel(episode, position)
    return HistoryTiming(episode, label, position, suffix)
}

@Composable
private fun HistoryTiming.Caption(stacked: Boolean, fullSize: Boolean, style: TextStyle, accent: Color, secondary: Color) {
    if (stacked) {
        Text(featuredEpisodeLabel(episode), color = accent, style = style, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
    if (stacked || episode.isBlank()) {
        Text(position + suffix, color = if (stacked) secondary else accent, style = style, maxLines = 1,
            autoSize = TextAutoSize.StepBased(10.sp, 12.sp), overflow = TextOverflow.Ellipsis)
    } else {
        val timingStyle = if (fullSize) style else style.copy(fontSize = 11.sp)
        Row {
            Text(label, color = accent, style = timingStyle, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (suffix.isNotEmpty()) Text(suffix, color = secondary, style = timingStyle, maxLines = 1)
        }
    }
}

@Composable
internal fun HistoryCardProgress(history: PlaybackProgress, modifier: Modifier) {
    val fraction = cardProgressFraction(history.positionMs, history.durationMs) ?: return
    val label = cardHistoryProgressLabel((100 * fraction).toInt())
    val track = Color.White
    Box(
        modifier.padding(start = historyProgressInset, end = historyProgressInset, bottom = historyProgressBottom)
            .fillMaxWidth().height(historyProgressHeight)
            .semantics {
                contentDescription = label
                progressBarRangeInfo = ProgressBarRangeInfo(fraction, 0f..1f)
            }
            .background(track.copy(alpha = 0.23f), historyProgressShape),
    ) {
        Box(Modifier.fillMaxHeight().fillMaxWidth(fraction).background(historyAccent(), historyProgressShape))
    }
}
