package me.yummydroid.app

import me.yummydroid.app.data.VideoVariant
import me.yummydroid.app.data.matchesPlaybackMetadataSource
import me.yummydroid.app.data.withoutLocalPlayback

/** A renewed URL for the selected video may supply metadata. Other videos never enter the resolver. */
fun VideoVariant.playbackMetadataCandidates(videos: List<VideoVariant>): List<VideoVariant> {
    if (isOfflineAvailable || isExternalVideo) return emptyList()
    return videos.asSequence()
        .filter { it.animeId == animeId && it.id == id }
        .map { if (it.isOfflineAvailable) it.withoutLocalPlayback() else it }
        .filter { !it.isExternalVideo && it.matchesPlaybackMetadataSource(this) }
        .distinctBy { it.url }
        .toList().ifEmpty { listOf(this) }
}
