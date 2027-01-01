package me.yummydroid.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import me.yummydroid.app.R
import me.yummydroid.app.ResumeVisibility
import me.yummydroid.app.data.PlaybackProgress
import me.yummydroid.app.formatPlaybackTime
import me.yummydroid.app.ui.components.focusRing
import me.yummydroid.app.ui.theme.YummyRadii

@Composable
internal fun FeaturedTitle(
    progress: PlaybackProgress, compact: Boolean, modifier: Modifier,
    visibility: ResumeVisibility, beforeHide: () -> Unit, onOpen: () -> Unit,
) {
    val viewer = LocalViewerId.current
    val label = featuredContinueLabel()
    val colors = MaterialTheme.colorScheme
    val shape = YummyRadii.actionShape
    Surface(onClick = onOpen, modifier = modifier.focusRing(shape), shape = shape, color = colors.surface) {
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val scale = LocalDensity.current.fontScale.coerceAtLeast(1f)
            val wide = maxWidth >= 540.dp * scale
            val actionWidth = 56.dp
            val inlineLabel = !wide && maxWidth - actionWidth > 252.dp * scale
            val showThumb = progress.posterUrl.isNotBlank() && maxWidth - actionWidth >= 156.dp + 130.dp * scale
            val gap = if (compact || !wide) 8.dp else 12.dp
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = if (compact) 6.dp else 8.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(gap),
            ) {
                if (showThumb) {
                    PosterImage(progress.posterUrl, null, Modifier.size(40.dp, 56.dp), cornerRadius = 8.dp)
                }
                FeaturedCaption(progress, label, inlineLabel, wide)
                FeaturedPlayLabel(label, wide)
                DialogHeaderAction(Icons.Default.VisibilityOff, uiText(R.string.home_continue_hide), {
                    beforeHide()
                    visibility.hide(viewer, progress)
                })
            }
        }
    }
}

@Composable
private fun RowScope.FeaturedCaption(progress: PlaybackProgress, label: String, inlineLabel: Boolean, wide: Boolean) {
    val colors = MaterialTheme.colorScheme
    val subtitle = featuredEpisodeLabel(progress.episode)
    val fraction = cardProgressFraction(progress.positionMs, progress.durationMs)
    Column(Modifier.weight(1f).heightIn(min = 48.dp), verticalArrangement = Arrangement.Center) {
        if (progress.animeTitle.isNotBlank()) {
            Text(progress.animeTitle, fontSize = 16.sp, lineHeight = 20.sp,
                fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Spacer(Modifier.height(3.dp))
        }
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            if (inlineLabel) {
                Text(label, style = MaterialTheme.typography.labelMedium, color = colors.primary,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text("·", style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
            }
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (wide && fraction != null) {
                Text("·", style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                Text(formatPlaybackTime(progress.positionMs) + " / " + formatPlaybackTime(progress.durationMs),
                    style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant, maxLines = 1)
            }
        }
        if (fraction != null) {
            Spacer(Modifier.height(5.dp))
            Box(Modifier.widthIn(max = 360.dp).fillMaxWidth().height(3.dp)
                .semantics { progressBarRangeInfo = ProgressBarRangeInfo(fraction, 0f..1f) }
                .background(colors.onSurface.copy(alpha = 0.14f), RoundedCornerShape(2.dp))) {
                Box(Modifier.fillMaxHeight().fillMaxWidth(fraction).background(colors.primary, RoundedCornerShape(2.dp)))
            }
        }
    }
}

@Composable
private fun FeaturedPlayLabel(label: String, wide: Boolean) {
    val colors = MaterialTheme.colorScheme
    val shape = YummyRadii.actionShape
    Row(Modifier.background(colors.primary, shape)
        .padding(horizontal = if (wide) 14.dp else 8.dp, vertical = if (wide) 10.dp else 8.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Icon(Icons.Default.PlayArrow, featuredResumeHint(), Modifier.size(24.dp), tint = colors.onPrimary)
        if (wide) Text(label, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold,
            color = colors.onPrimary, maxLines = 1)
    }
}

@Composable
internal fun HiddenContinueSettings(storage: ResumeVisibility) {
    val viewer = LocalViewerId.current
    val hidden by remember(storage, viewer) { storage.observe(viewer) }.collectAsState(initial = emptyMap())
    if (hidden.isEmpty()) return
    var reset by remember(viewer) { mutableStateOf(false) }
    SettingsActionRow(
        title = uiText(R.string.home_continue_undo),
        value = uiText(R.string.home_continue_hidden, hidden.size),
        onClick = { storage.undo(viewer) },
    )
    if (hidden.size > 1) {
        SettingsActionRow(
            title = uiText(R.string.home_continue_reset),
            value = uiText(R.string.library_continue),
            onClick = { reset = true },
        )
        if (reset) ConfirmActionDialog(
            title = uiText(R.string.home_continue_reset),
            message = uiText(R.string.home_continue_reset_hint),
            confirmText = uiText(R.string.home_continue_restore),
            dismiss = { reset = false },
            confirm = {
                reset = false
                storage.reset(viewer)
            },
        )
    }
}
