package me.yummydroid.app.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import java.util.Locale
import me.yummydroid.app.data.VideoVariant

// EpisodePresentation
@Composable
internal fun List<VideoVariant>.downloadedEpisodeSummary(): String? {
    val ranges = remember(this) { downloadedEpisodeRanges().joinToString(", ") }
    return ranges.takeIf { it.isNotEmpty() }?.let { "${uiText(UiStringKey.Downloaded)}: $it" }
}

internal fun VideoVariant.shortEpisodeLabel(episodeWord: String): String {
    return episode.takeIf { it.isNotBlank() }
        ?.let { "$episodeWord $it" }
        ?: episodeTitle.lowercase(Locale.ROOT)
}
