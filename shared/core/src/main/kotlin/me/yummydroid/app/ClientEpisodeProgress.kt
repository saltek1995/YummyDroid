package me.yummydroid.app

import me.yummydroid.app.data.AnimeDetails
import me.yummydroid.app.data.PlaybackProgress
import me.yummydroid.app.data.VideoVariant
import me.yummydroid.app.data.downloadPlanVoiceKey
import me.yummydroid.app.data.episodeOrderValue
import me.yummydroid.app.data.isSameEpisodeAs
import me.yummydroid.app.data.matchingEpisodeKey

/** Resolve a confirmed episode selection against the active title and its actual voice and mirrors. */
fun episodeProgressTargets(
    title: AnimeDetails,
    videos: List<VideoVariant>,
    playbackHistory: List<PlaybackProgress>,
    requested: List<VideoVariant>,
    nowMs: Long,
): Map<PlaybackProgress, List<Long>> {
    if (requested.isEmpty()) return emptyMap()
    val first = requested.first()
    val available = videos.filter {
        it.animeId == title.id && it.id > 0L && it.downloadPlanVoiceKey == first.downloadPlanVoiceKey &&
            it.subscriptionVoiceKey == first.subscriptionVoiceKey
    }
    val byId = available.associateBy { it.id }
    val selected = requested.map { request ->
        val video = byId[request.id] ?: return emptyMap()
        if (request.animeId != title.id || request.downloadPlanVoiceKey != video.downloadPlanVoiceKey ||
            request.subscriptionVoiceKey != video.subscriptionVoiceKey || !video.isSameEpisodeAs(request)
        ) {
            return emptyMap()
        }
        video
    }.distinctBy { it.matchingEpisodeKey }.sortedBy { it.episodeOrderValue() }
    val byEpisode = available.groupBy { it.matchingEpisodeKey }
    val previous = playbackHistory.associateBy { it.videoId }
    return selected.mapIndexed { index, video ->
        val mirrors = byEpisode.getValue(video.matchingEpisodeKey)
        val duration = previous[video.id]?.durationMs?.takeIf { it > 0 }
            ?: mirrors.firstNotNullOfOrNull { it.durationSeconds?.takeIf { seconds -> seconds > 0 } }?.times(1_000L)
            // The site stores seconds. A title without any known duration still needs a nonzero completion.
            ?: title.durationSeconds.coerceAtLeast(1) * 1_000L
        val progress = PlaybackPosition.completed(positionMs = 0L, durationMs = duration)
            ?.toProgress(video, title.title, title.posterUrl, nowMs - selected.lastIndex + index) ?: return emptyMap()
        progress to mirrors.map { it.id }
    }.toMap()
}

fun VideoVariant.isFinalEpisodeFor(details: AnimeDetails, allVideos: List<VideoVariant>): Boolean {
    if (details.id != animeId) return false
    val sameAnimeVideos = allVideos.filter { it.animeId == animeId }
    val lastVideo = sameAnimeVideos
        .maxWithOrNull(
            compareBy<VideoVariant> { it.episodeOrderValue() ?: 0.0 }
                .thenBy { it.index }
                .thenBy { it.id },
    )
    if (lastVideo != null) return lastVideo.isSameEpisodeAs(this)

    return false
}
