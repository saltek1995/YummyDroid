package me.yummydroid.app.ui

import me.yummydroid.app.data.EpisodeKind
import me.yummydroid.app.data.EpisodeLabels
import me.yummydroid.app.data.EpisodeMetadata
import me.yummydroid.app.data.explicitEpisodeMetadata

internal fun numericEpisode(episode: String): Int? = episode.trim()
    .takeIf { it.length in 1..10 && it.all { digit -> digit in '0'..'9' } }
    ?.toIntOrNull()?.takeIf { it > 0 }

// Only exact, positive whole numbers can use external labels. Never match by list position.
// The original episode remains the identity for playback, downloads and history.
internal fun episodeMetadata(episode: String, labels: EpisodeLabels? = null): EpisodeMetadata? {
    if (labels == null) return explicitEpisodeMetadata(episode)
    val number = numericEpisode(episode) ?: return explicitEpisodeMetadata(episode)
    val kind = when (number) {
        in labels.recaps -> EpisodeKind.Recap
        in labels.fillers -> EpisodeKind.Filler
        else -> return null
    }
    return EpisodeMetadata(kind, episode.trim())
}
