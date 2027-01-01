package me.yummydroid.app.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.DownloadDone
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import me.yummydroid.app.R
import me.yummydroid.app.data.AnimeDetails
import me.yummydroid.app.data.EpisodeKind
import me.yummydroid.app.data.EpisodeLabels
import me.yummydroid.app.data.PlaybackProgress
import me.yummydroid.app.data.VideoVariant
import me.yummydroid.app.data.WatchedPolicy
import me.yummydroid.app.data.matchingVoiceTitle
import me.yummydroid.app.formatDuration
import me.yummydroid.app.isEpisodeWatched
import me.yummydroid.app.ui.components.dpadClickable
import me.yummydroid.app.ui.components.focusRing
import me.yummydroid.app.ui.theme.YummyAlpha
import me.yummydroid.app.ui.theme.YummyRadii
import me.yummydroid.app.ui.theme.YummySpacing
import me.yummydroid.app.ui.theme.watchedTextColor
import me.yummydroid.app.ui.theme.yummyActionBorder
import me.yummydroid.app.ui.theme.yummyActionSurfaceColor

internal val LocalEpisodeLabels = compositionLocalOf<EpisodeLabels?> { null }
internal val LocalWatchedPolicy = compositionLocalOf<WatchedPolicy> { WatchedPolicy.Percent() }

// EpisodeCard
@Composable
internal fun EpisodeCard(
    video: VideoVariant,
    episodeViews: Long,
    modifier: Modifier = Modifier,
    watchProgress: PlaybackProgress? = null,
    downloadedVariants: List<VideoVariant> = if (video.isOfflineAvailable) listOf(video) else emptyList(),
    onClick: () -> Unit,
    enabled: Boolean = true,
    compact: Boolean = false,
    fallbackVoice: Boolean = false,
    onMore: (() -> Unit)? = null,
    selected: Boolean = false,
) {
    val shape = YummyRadii.actionShape
    val menuLabel = if (onMore != null) uiText(R.string.episode_menu_label, video.shortEpisodeNumberLabel()) else ""
    val interaction = if (onMore == null) Modifier.dpadClickable(shape, enabled = enabled, onClick = onClick)
    else Modifier.episodeMenuKeys(onMore).focusRing(shape).combinedClickable(
        onClick = if (enabled) onClick else onMore,
        onClickLabel = if (enabled) uiText(R.string.ui_watch) else menuLabel,
        onLongClickLabel = menuLabel,
        onLongClick = onMore,
    )
    DetailsEpisodeCard(
        video = video,
        episodeViews = episodeViews,
        modifier = modifier,
        interaction = interaction,
        watchProgress = watchProgress,
        compact = compact,
        fallbackVoice = fallbackVoice,
        selected = selected,
        isDownloaded = video.isOfflineAvailable || downloadedVariants.isNotEmpty(),
        enabled = enabled,
        hasMenu = onMore != null,
        labels = LocalEpisodeLabels.current,
        watchedPolicy = LocalWatchedPolicy.current,
    )
}

@Composable
internal fun AnimeDetails.effectiveEpisodeSummary(): String {
    return when {
        episodeAired > 0 && episodeCount > 0 ->
            "${uiText(R.string.ui_released)} $episodeAired " +
                "${uiText(R.string.ui_of)} $episodeCount"
        episodeAired > 0 -> "${uiText(R.string.ui_released)} $episodeAired"
        episodeCount > 0 -> "$episodeCount ${localizedEpisodesWord(episodeCount)}"
        episodeSummary.isNotBlank() -> episodeSummary
        else -> ""
    }
}

@Composable
internal fun episodeFallbackVoiceLabel(voice: String): String = uiText(R.string.ux_fallback_voice, voice)

@Composable
internal fun episodeWatchedLabel(): String = uiText(R.string.ui_watched)

@Composable
internal fun episodeAvailableOfflineLabel(): String = uiText(R.string.ui_available_offline)

@Composable
internal fun episodeKindLabel(kind: EpisodeKind): String = when (kind) {
    EpisodeKind.Filler -> uiText(R.string.episode_kind_filler)
    EpisodeKind.Recap -> uiText(R.string.episode_kind_recap)
    EpisodeKind.Special -> uiText(R.string.episode_kind_special)
    EpisodeKind.Ova -> "OVA"
    EpisodeKind.Oad -> "OAD"
    EpisodeKind.Ona -> "ONA"
}

internal fun VideoVariant.localizedEpisodeTitle(episodeWord: String, fallback: String): String {
    return episodeTitle(episodeWord, fallback)
}

@Composable
internal fun VideoVariant.localizedEpisodeTitle(): String {
    return localizedEpisodeTitle(
        episodeWord = uiText(R.string.ui_episode),
        fallback = uiText(R.string.ui_episode_4da919),
    )
}

@Composable
private fun DetailsEpisodeCard(
    video: VideoVariant,
    episodeViews: Long,
    modifier: Modifier,
    interaction: Modifier,
    watchProgress: PlaybackProgress?,
    compact: Boolean,
    fallbackVoice: Boolean,
    selected: Boolean,
    isDownloaded: Boolean = video.isOfflineAvailable,
    enabled: Boolean = true,
    hasMenu: Boolean = false,
    labels: EpisodeLabels? = null,
    watchedPolicy: WatchedPolicy = WatchedPolicy.Percent(),
) {
    val isWatched = watchProgress?.isEpisodeWatched(watchedPolicy) == true
    val progressFraction = watchProgress?.watchProgressFraction() ?: 0f
    EpisodeCardSurface(modifier, interaction, compact, selected, enabled, interactive = enabled || hasMenu) { focusVisible ->
        Row(
            modifier = Modifier.fillMaxSize(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(if (compact) YummySpacing.xs else YummySpacing.sm),
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(YummySpacing.xxs),
            ) {
                EpisodeHeading(video, labels, isDownloaded)
                EpisodeSubtitle(video, episodeViews, fallbackVoice, compact)
            }
            EpisodePlaybackIcon(compact, selected || focusVisible, isWatched)
        }
        if (progressFraction > 0f) EpisodeProgressBar(progressFraction, isWatched)
    }
}

@Composable
private fun EpisodeCardSurface(
    modifier: Modifier,
    interaction: Modifier,
    compact: Boolean,
    selected: Boolean,
    enabled: Boolean,
    interactive: Boolean,
    content: @Composable BoxScope.(focusVisible: Boolean) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    var focused by remember { mutableStateOf(false) }
    val focusVisible = focused && showsKeyboardFocus()
    Surface(
        shape = YummyRadii.actionShape,
        color = yummyActionSurfaceColor(enabled = enabled, selected = selected),
        contentColor = if (selected && enabled) colors.primary else colors.onSurface,
        border = if (focusVisible) BorderStroke(2.dp, colors.primary)
            else yummyActionBorder(enabled = enabled, selected = selected),
        modifier = modifier
            .fillMaxWidth()
            .height(episodeCardHeight(compact, episodeTextScale()))
            .semantics {
                role = Role.Button
                this.selected = selected
                if (!interactive) disabled()
            }
            .onFocusChanged { focused = it.isFocused }
            .then(if (interactive) Modifier.pointerHoverIcon(PointerIcon.Hand) else Modifier)
            .then(interaction),
    ) {
        val inset = if (compact) YummySpacing.sm else YummySpacing.md
        Box(
            Modifier.fillMaxSize()
                .padding(horizontal = inset)
                .alpha(YummyAlpha.contentAlpha(enabled, disabledDark = 0.46f)),
        ) {
            content(focusVisible)
        }
    }
}

@Composable
private fun BoxScope.EpisodeProgressBar(progressFraction: Float, isWatched: Boolean) {
    val colors = MaterialTheme.colorScheme
    Box(
        Modifier.align(Alignment.BottomStart)
            .padding(bottom = 4.dp)
            .fillMaxWidth()
            .height(3.dp)
            .clip(YummyRadii.pillShape)
            .background(colors.onSurface.copy(alpha = 0.12f)),
    ) {
        Box(
            Modifier.fillMaxWidth(progressFraction)
                .height(3.dp)
                .background(if (isWatched) watchedTextColor() else colors.primary, YummyRadii.pillShape),
        )
    }
}

@Composable
private fun EpisodeHeading(video: VideoVariant, labels: EpisodeLabels?, isDownloaded: Boolean) {
    val metadata = remember(video.episode, labels) { episodeMetadata(video.episode, labels) }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(YummySpacing.xs),
    ) {
        val title = if (metadata == null) video.localizedEpisodeTitle() else metadata.number
        if (title != null) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = if (metadata == null) Modifier.weight(1f, fill = false) else Modifier,
            )
        }
        if (metadata != null) EpisodeKindBadge(metadata.kind, Modifier.weight(1f, fill = false))
        if (isDownloaded) EpisodeOfflineBadge()
    }
}

@Composable
private fun EpisodeSubtitle(video: VideoVariant, episodeViews: Long, fallbackVoice: Boolean, compact: Boolean) {
    val colors = MaterialTheme.colorScheme
    val style = MaterialTheme.typography.bodySmall
    if (fallbackVoice) {
        Text(
            episodeFallbackVoiceLabel(video.matchingVoiceTitle),
            style = style, color = colors.primary, maxLines = 1, overflow = TextOverflow.Ellipsis,
        )
        return
    }
    val duration = formatDuration(video.durationSeconds)
    if (duration == null && episodeViews <= 0) return
    Row(verticalAlignment = Alignment.CenterVertically) {
        if (duration != null) {
            Text(duration, style = style, color = colors.onSurfaceVariant, maxLines = 1)
        }
        if (episodeViews > 0) {
            val gap = if (compact) YummySpacing.xs else YummySpacing.sm
            Icon(
                Icons.Default.Visibility,
                contentDescription = cardViewsLabel(),
                modifier = Modifier.padding(start = if (duration != null) gap else 0.dp, end = 2.dp).size(13.dp),
                tint = colors.onSurfaceVariant,
            )
            Text(
                localizedViews(episodeViews),
                style = style, color = colors.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun EpisodeKindBadge(kind: EpisodeKind, modifier: Modifier) {
    val label = episodeKindLabel(kind)
    Text(
        text = label,
        style = MaterialTheme.typography.labelSmall,
        fontWeight = FontWeight.Bold,
        color = MaterialTheme.colorScheme.onPrimaryContainer,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = modifier
            .background(MaterialTheme.colorScheme.primaryContainer, YummyRadii.smallShape)
            .padding(horizontal = 4.dp),
    )
}

@Composable
private fun EpisodePlaybackIcon(compact: Boolean, highlighted: Boolean, isWatched: Boolean) {
    val colors = MaterialTheme.colorScheme
    val background = when {
        isWatched -> watchedTextColor().copy(alpha = 0.12f)
        highlighted -> colors.primary
        else -> colors.onSurface.copy(alpha = 0.08f)
    }
    val tint = when {
        isWatched -> watchedTextColor()
        highlighted -> colors.onPrimary
        else -> colors.onSurface
    }
    Box(
        Modifier.size(if (compact) 24.dp else 32.dp).background(background, CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = if (isWatched) Icons.Default.Check else Icons.Default.PlayArrow,
            contentDescription = if (isWatched) episodeWatchedLabel() else null,
            modifier = Modifier.size(if (compact) 18.dp else 22.dp),
            tint = tint,
        )
    }
}

@Composable
private fun EpisodeOfflineBadge() {
    Icon(
        imageVector = Icons.Default.DownloadDone,
        contentDescription = episodeAvailableOfflineLabel(),
        tint = MaterialTheme.colorScheme.primary,
        modifier = Modifier.size(16.dp),
    )
}
