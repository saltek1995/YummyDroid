package me.yummydroid.app.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import kotlinx.coroutines.delay
import me.yummydroid.app.data.EpisodeLabels
import me.yummydroid.app.data.VideoVariant
import me.yummydroid.app.data.loadEpisodeLabels

internal val LocalEpisodeKindsEnabled = compositionLocalOf { false }

@Composable
internal fun rememberEpisodeLabels(
    videos: List<VideoVariant>,
    offline: Boolean,
    load: suspend (Long) -> EpisodeLabels = ::loadEpisodeLabels,
): EpisodeLabels? {
    if (offline || !LocalEpisodeKindsEnabled.current) return null
    val anime = LocalEpisodeAnime.current ?: return null
    val malId = anime.myAnimeListId?.takeIf { it > 0 } ?: return null
    val eligible = remember(videos, anime.id) {
        videos.all { it.animeId == anime.id } && videos.any { numericEpisode(it.episode) != null }
    }
    if (!eligible) return null

    var labels by remember(anime.id, malId) { mutableStateOf<EpisodeLabels?>(null) }
    LaunchedEffect(anime.id, malId) {
        // Avoid requests for titles passed over quickly. Render the playable grid immediately.
        delay(300L)
        labels = load(malId)
    }
    return labels
}
