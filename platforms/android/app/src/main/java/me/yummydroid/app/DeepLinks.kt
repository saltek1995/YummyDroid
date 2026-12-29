package me.yummydroid.app

import java.net.URI
import me.yummydroid.app.data.VideoVariant
import me.yummydroid.app.data.downloadPlanVoiceKey
import me.yummydroid.app.data.externalVideoUrl
import me.yummydroid.app.data.matchingEpisodeKey
import me.yummydroid.app.data.siteDefaultVideo

private const val MAX_LINK_POSITION_MS = 24 * 60 * 60 * 1000L

internal fun VideoVariant.linkPositionMs(positionMs: Long?): Long? {
    if (isExternalVideo) return null
    val duration = durationSeconds?.takeIf { it > 0 }?.times(1000L)
    val limit = duration?.minus(5_000L) ?: MAX_LINK_POSITION_MS
    return positionMs?.takeIf { it in 1..MAX_LINK_POSITION_MS }?.coerceAtMost(limit)?.takeIf { it > 0L }
}

private val playPath = Regex("/([1-9][0-9]{0,18})/?")
private val videoIdValue = Regex("[1-9][0-9]{0,18}")
private val episodeValue = Regex("""[1-9][0-9]{0,5}(?:\.[0-9]{1,3})?""")
private val positionValue = Regex("0|[1-9][0-9]{0,7}")

// Only catalog identifiers cross the intent boundary. Never decode URLs, tokens or nested intents.
internal fun URI.playbackTarget(): LinkedContent.Episode? {
    val animeId = playPath.matchEntire(rawPath)?.groupValues?.get(1)?.toLongOrNull() ?: return null
    val query = rawQuery ?: return null
    var videoId: Long? = null
    var episode: String? = null
    var positionMs: Long? = null
    for (field in query.split('&')) {
        val value = field.substringAfter('=', "")
        when (field.substringBefore('=')) {
            "videoId" -> {
                if (videoId != null || !videoIdValue.matches(value)) return null
                videoId = value.toLongOrNull() ?: return null
            }
            "episode" -> {
                if (episode != null || !episodeValue.matches(value)) return null
                episode = if ('.' in value) value.trimEnd('0').trimEnd('.') else value
            }
            "positionMs" -> {
                if (positionMs != null || !positionValue.matches(value)) return null
                positionMs = value.toLong().takeIf { it <= MAX_LINK_POSITION_MS } ?: return null
            }
            else -> return null
        }
    }
    if ((videoId == null) == (episode == null)) return null
    return LinkedContent.Episode(animeId, videoId, episode, positionMs)
}

internal fun LinkedContent.Episode.resolveVariants(videos: List<VideoVariant>, offline: Boolean): List<VideoVariant> {
    fun available(video: VideoVariant) = when {
        video.isOfflineAvailable -> true
        offline -> false
        video.isExternalVideo -> video.externalVideoUrl() != null
        else -> video.url.isNotBlank()
    }
    if (videoId != null) return listOfNotNull(resolveVariant(videos)?.takeIf(::available))
    return videos.filter {
        it.animeId == animeId && it.id > 0 && it.matchingEpisodeKey == episode && available(it)
    }.groupBy { it.downloadPlanVoiceKey }.values.mapNotNull { it.siteDefaultVideo() }
}
