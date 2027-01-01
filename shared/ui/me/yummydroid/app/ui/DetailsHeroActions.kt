package me.yummydroid.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.PlaylistPlay
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import me.yummydroid.app.formatPlaybackTime
import me.yummydroid.app.ui.theme.YummySizes
import me.yummydroid.app.ui.theme.YummySpacing

@Composable
internal fun TitlePlaybackRow(
    text: String,
    onPlay: (() -> Unit)?,
    episodeLabel: String,
    onEpisodes: (() -> Unit)?,
    target: @Composable (Int) -> Modifier,
    resume: HeroResumeTarget? = null,
) {
    val playModifier = target(DetailsHeroFocusIndex.PrimaryAction)
    val episodesModifier = target(DetailsHeroFocusIndex.EpisodesAction)
    if (onPlay == null && onEpisodes == null) return
    val position = resume?.takeIf { it.positionMs > 0 }?.let {
        val time = formatPlaybackTime(it.positionMs)
        if (it.video.episode.isBlank()) time else cardHistoryPositionLabel(it.video.episode, time)
    }
    val play = heroPlayLabel(text, position)
    val buttonHeight = with(LocalDensity.current) {
        val positionHeight = if (position == null) 0.dp else 16.sp.toDp()
        maxOf(YummySizes.actionSize, play.style.lineHeight.toDp() + positionHeight + 16.dp)
    }
    val style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold)
    val measurer = rememberTextMeasurer()
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val labelWidth = with(LocalDensity.current) { measurer.measure(episodeLabel, style, maxLines = 1).size.width.toDp() }
        val widths = PlaybackRowWidths(maxWidth, labelWidth, onPlay != null, onEpisodes != null)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(widths.gap),
            verticalAlignment = Alignment.CenterVertically) {
            if (onPlay != null) {
                DetailsHeroPrimaryAction(
                    onPlay, Modifier.weight(1f).heightIn(min = buttonHeight).then(playModifier),
                    with(LocalDensity.current) { widths.primary.roundToPx() }, play,
                )
            }
            if (onEpisodes != null) {
                ShelfActionSurface(
                    Modifier.width(widths.episodes).then(episodesModifier).heightIn(min = buttonHeight)
                        .semantics { contentDescription = episodeLabel },
                    primary = false, enabled = true, loading = false, onClick = onEpisodes,
                ) { _, _ ->
                    Row(Modifier.padding(horizontal = 6.dp, vertical = YummySpacing.sm),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally)) {
                        if (widths.showEpisodeIcon) {
                            Icon(Icons.AutoMirrored.Filled.PlaylistPlay, null, Modifier.size(23.dp))
                        }
                        Text(episodeLabel, style = style, textAlign = TextAlign.Center)
                    }
                }
            }
        }
    }
}

private class PlaybackRowWidths(width: Dp, labelWidth: Dp, hasPlay: Boolean, hasEpisodes: Boolean) {
    val gap = if (hasPlay && hasEpisodes) YummySpacing.sm else 0.dp
    private val room = width - gap
    val episodes = when {
        !hasEpisodes -> 0.dp
        !hasPlay -> room
        else -> maxOf(room * 0.36f, labelWidth + 44.dp).coerceAtMost(room * 0.43f)
    }
    val primary = room - episodes
    val showEpisodeIcon = episodes >= labelWidth + 42.dp
}

private data class HeroPlayLabel(
    val text: String,
    val position: String?,
    val style: TextStyle,
    val fullWidthPx: Int,
    val compactWidthPx: Int,
)

private val playIconSize = 24.dp
private val playLabelGap = 6.dp
private val compactPlayFontSize = 13.sp

@Composable
private fun heroPlayLabel(text: String, position: String?): HeroPlayLabel {
    val style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
    val measurer = rememberTextMeasurer()
    return with(LocalDensity.current) {
        val full = measurer.measure(text, style, maxLines = 1).size.width +
            playIconSize.roundToPx() + YummySpacing.md.roundToPx() * 2 + playLabelGap.roundToPx()
        val compact = if (fontScale <= 1f) {
            measurer.measure(text, style.copy(fontSize = compactPlayFontSize), maxLines = 1).size.width +
                YummySpacing.sm.roundToPx() * 2
        } else full
        HeroPlayLabel(text, position, style, full, compact)
    }
}

@Composable
private fun DetailsHeroPrimaryAction(
    onPlay: () -> Unit,
    modifier: Modifier,
    availablePx: Int,
    play: HeroPlayLabel,
) {
    val labelOnly = availablePx < play.fullWidthPx
    ShelfActionSurface(
        modifier = modifier,
        primary = true,
        enabled = true,
        loading = false,
        onClick = onPlay,
    ) { _, _ ->
        Row(
            Modifier.padding(horizontal = if (labelOnly) YummySpacing.sm else YummySpacing.md, vertical = YummySpacing.sm),
            horizontalArrangement = Arrangement.spacedBy(playLabelGap, Alignment.CenterHorizontally),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (!labelOnly) Icon(Icons.Default.PlayArrow, null, Modifier.size(playIconSize))
            val fitSingleLine = labelOnly && availablePx >= play.compactWidthPx
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(
                    play.text, style = play.style, textAlign = TextAlign.Center,
                    maxLines = if (availablePx < play.compactWidthPx) Int.MAX_VALUE else 1,
                    autoSize = if (fitSingleLine) TextAutoSize.StepBased(compactPlayFontSize, play.style.fontSize) else null,
                )
                if (play.position != null) {
                    Text(
                        play.position, style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Medium, lineHeight = 16.sp, maxLines = 1,
                        overflow = TextOverflow.Ellipsis, autoSize = TextAutoSize.StepBased(10.sp, 12.sp),
                    )
                }
            }
        }
    }
}
