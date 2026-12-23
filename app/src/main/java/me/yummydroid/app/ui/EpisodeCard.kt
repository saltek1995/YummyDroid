package me.yummydroid.app.ui

import me.yummydroid.app.R
import me.yummydroid.app.data.matchingVoiceTitle

import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import java.util.Locale
import me.yummydroid.app.data.AnimeDetails
import me.yummydroid.app.data.PlaybackProgress
import me.yummydroid.app.data.VideoVariant
import me.yummydroid.app.data.compactEpisodeRanges
import me.yummydroid.app.data.downloadEpisodeSlot
import me.yummydroid.app.data.downloadEpisodeSlotComparator
import me.yummydroid.app.data.downloadVoiceEpisodeCount
import me.yummydroid.app.data.episodeOrderValue
import me.yummydroid.app.data.matchingEpisodeKey
import me.yummydroid.app.formatDuration
import me.yummydroid.app.ui.components.dpadClickable
import me.yummydroid.app.ui.theme.YummyColors
import me.yummydroid.app.ui.theme.YummyRadii
import me.yummydroid.app.ui.theme.YummySpacing
import me.yummydroid.app.ui.theme.yummyActionBorder
import me.yummydroid.app.ui.theme.yummyActionContentColor
import me.yummydroid.app.ui.theme.yummyActionSurfaceColor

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
) {
    val contentAlpha = if (enabled) 1f else 0.46f
    val progressFraction = watchProgress?.watchProgressFraction() ?: 0f
    val shape = YummyRadii.actionShape
    val cardHeight = episodeCardHeight(compact, episodeTextScale())
    Surface(
        shape = shape,
        color = yummyActionSurfaceColor(enabled = enabled),
        contentColor = yummyActionContentColor(enabled = enabled),
        border = yummyActionBorder(enabled = enabled),
        modifier = modifier
            .fillMaxWidth()
            .height(cardHeight)
            .dpadClickable(shape, enabled = enabled, onClick = onClick),
    ) {
        Box(modifier = Modifier.fillMaxSize()) {
            EpisodeProgressBar(progressFraction)
            EpisodeCardContent(
                video = video,
                episodeViews = episodeViews,
                isDownloaded = downloadedVariants.isNotEmpty(),
                contentAlpha = contentAlpha,
                fallbackVoice = fallbackVoice,
            )
        }
    }
}

@Composable
private fun BoxScope.EpisodeProgressBar(progressFraction: Float) {
    if (progressFraction <= 0f) return
    Box(
        modifier = Modifier
            .align(Alignment.BottomStart)
            .fillMaxWidth(progressFraction)
            .height(4.dp)
            .background(YummyColors.watched.copy(alpha = 0.88f), YummyRadii.smallShape),
    )
}

@Composable
private fun EpisodeCardContent(
    video: VideoVariant,
    episodeViews: Long,
    isDownloaded: Boolean,
    contentAlpha: Float,
    fallbackVoice: Boolean,
) {
    Row(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 8.dp, vertical = 5.dp)
            .graphicsLayer { alpha = contentAlpha },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        EpisodePlayIcon()
        Column(
            modifier = Modifier
                .weight(1f)
                .widthIn(min = 0.dp),
            verticalArrangement = Arrangement.spacedBy(YummySpacing.xs),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(YummySpacing.sm),
            ) {
                Text(
                    text = video.localizedEpisodeTitle(),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                if (isDownloaded) {
                    EpisodeOfflineBadge()
                }
            }
            Text(
                text = if (fallbackVoice) uiText(R.string.ux_fallback_voice, video.matchingVoiceTitle) else listOfNotNull(
                    formatDuration(video.durationSeconds),
                    localizedViews(episodeViews),
                ).joinToString(" \u2022 "),
                style = MaterialTheme.typography.bodySmall,
                color = if (fallbackVoice) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun EpisodePlayIcon() {
    Surface(
        shape = YummyRadii.pillShape,
        color = YummyColors.focus,
        contentColor = YummyColors.onFocus,
    ) {
        Icon(
            imageVector = Icons.Default.PlayArrow,
            contentDescription = null,
            modifier = Modifier
                .padding(5.dp)
                .size(14.dp),
        )
    }
}

@Composable
private fun EpisodeOfflineBadge() {
    Surface(
        color = YummyColors.offline,
        contentColor = Color.Black,
        shape = YummyRadii.pillShape,
    ) {
        Text(
            text = "OFF",
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.Black,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
        )
    }
}

// EpisodePresentation
@Composable
internal fun List<VideoVariant>.downloadedEpisodeSummary(): String? {
    val ranges = remember(this) { downloadedEpisodeRanges() }
    return ranges.takeIf { it.isNotEmpty() }?.let { "${uiText(UiStringKey.Downloaded)}: ${it.joinToString(", ")}" }
}

internal fun List<VideoVariant>.downloadedEpisodeRanges(): List<String> =
    filter { it.isOfflineAvailable }.episodeNumberRanges()

internal fun List<VideoVariant>.availableEpisodeLabel(totalEpisodeCount: Int): String {
    val episodes = distinctBy { it.matchingEpisodeKey }.filter { it.matchingEpisodeKey.isNotBlank() }
    return if (episodes.size < totalEpisodeCount) episodes.episodeNumberRanges().joinToString(", ")
        .ifBlank { "0" } else episodes.size.toString()
}

private fun List<VideoVariant>.episodeNumberRanges(): List<String> =
    distinctBy { it.matchingEpisodeKey }
        .map { video ->
            video.downloadEpisodeSlot().copy(
                title = video.shortEpisodeNumberLabel(),
                order = if (video.episode.isBlank()) video.episodeOrderValue()
                    else video.episode.trim().replace(',', '.').toDoubleOrNull(),
            )
        }
        .sortedWith(downloadEpisodeSlotComparator())
        .compactEpisodeRanges()

@Composable
internal fun AnimeDetails.effectiveEpisodeSummary(): String {
    return when {
        episodeAired > 0 && episodeCount > 0 ->
            "${uiText(UiStringKey.Released)} $episodeAired " +
                "${uiText(UiStringKey.Of)} $episodeCount"
        episodeAired > 0 -> "${uiText(UiStringKey.Released)} $episodeAired"
        episodeCount > 0 -> "$episodeCount ${localizedEpisodesWord(episodeCount)}"
        episodeSummary.isNotBlank() -> episodeSummary
        else -> ""
    }
}

internal fun VideoVariant.shortEpisodeLabel(episodeWord: String): String {
    return episode.takeIf { it.isNotBlank() }
        ?.let { "$episodeWord $it" }
        ?: episodeTitle.lowercase(Locale.ROOT)
}

internal fun VideoVariant.shortEpisodeNumberLabel(): String {
    return episode.trim().takeIf { it.isNotBlank() }
        ?: index.takeIf { it > 0 }?.toString()
        ?: id.toString()
}

internal fun VideoVariant.localizedEpisodeTitle(episodeWord: String, fallback: String): String {
    return episodeTitle(episodeWord, fallback)
}

@Composable
internal fun VideoVariant.localizedEpisodeTitle(): String {
    return localizedEpisodeTitle(
        episodeWord = uiText(UiStringKey.Episode),
        fallback = uiText(UiStringKey.Episode4da919),
    )
}

@Composable
internal fun VideoVariant.downloadVoiceSubtitle(videos: List<VideoVariant>): String {
    val count = remember(this, videos) { downloadVoiceEpisodeCount(videos) }
    return "$count ${localizedEpisodesWord(count)}"
}
