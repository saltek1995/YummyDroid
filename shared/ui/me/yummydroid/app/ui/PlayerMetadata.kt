package me.yummydroid.app.ui

import me.yummydroid.app.data.*

internal class PlayerMetadataParts(val voice: String, val source: String, episode: String) {
    val track = listOf(voice, source).filter { it.isNotBlank() }.joinToString(" • ")
    val suffix = when {
        episode.isBlank() -> ""
        track.isEmpty() -> episode
        else -> " • $episode"
    }
    val full = track + suffix
}

internal fun VideoVariant.playerMetadata(
    videos: Collection<VideoVariant>, source: String, episodeLabel: String, fallback: String, of: String,
): String = playerMetadataParts(videos, source, episodeLabel, fallback, of).full

internal fun VideoVariant.playerMetadataParts(
    videos: Collection<VideoVariant>, source: String, episodeLabel: String, fallback: String, of: String,
): PlayerMetadataParts {
    val number = episode.trim()
    val episodeText = if (number.isEmpty()) fallback else {
        val coverage = videos.filter { it.animeId == animeId && it.matchingVoiceKey == matchingVoiceKey }
            .ifEmpty { listOf(this) }.episodeCoverage()
        val current = "$episodeLabel $number"
        when {
            coverage.ranges == null -> "$current $of ${coverage.count}"
            coverage.count == 1 -> current
            else -> "$current (${coverage.ranges})"
        }
    }
    return PlayerMetadataParts(dubbing.cleanVideoSourceLabel(), source, episodeText)
}
