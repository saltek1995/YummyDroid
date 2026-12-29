package me.yummydroid.app.data

import java.util.Locale

// SiteNotification
@kotlinx.serialization.Serializable
data class SiteNotification(
    val id: Long,
    val title: String,
    val text: String,
    val clickUrl: String,
    val type: String,
    val subType: String,
    val objectId: Long,
    val dateSeconds: Long,
    val viewed: Boolean,
)

// VideoSubscription
data class VideoSubscription(
    val animeId: Long,
    val title: String,
    val posterUrl: String,
    val player: String,
    val dubbing: String,
    val playerId: Long = 0L,
    val videoId: Long = 0L,
    val subscriptionId: Long = 0L,
)

// VideoSubscriptionMatching
// The API can list both subtitles and a dub from the same studio, or just "Субтитры".
private fun String.isSubtitleLabel(): Boolean =
    trim().startsWith("Субтитры", ignoreCase = true) || trim().startsWith("Subtitles", ignoreCase = true)

internal fun String.subscriptionVoiceKey(): String {
    val label = cleanVideoSourceLabel()
    if (isSubtitleLabel()) return "subtitles:" + label.normalizedVoiceKey()
    if (label.isKnownPlayerLabel()) return ""
    return label.normalizedVoiceKey().ifBlank { trim().lowercase(Locale.ROOT) }
}

internal fun String.subscriptionVoiceTitle(): String =
    if (isSubtitleLabel()) trim() else cleanVideoSourceLabel().ifBlank { trim() }

val VideoSubscription.matchingVoiceKey: String
    get() = dubbing.subscriptionVoiceKey()

val VideoSubscription.profileDisplayKey: String
    get() {
        if (subscriptionId > 0) return "$animeId|subscription:$subscriptionId"
        val playerKey = playerId.takeIf { it > 0L }?.let { "id:$it" }
            ?: player.cleanVideoSourceLabel()
            .lowercase(Locale.ROOT)
            .replace(whitespaceRegex, " ")
            .trim()
            .takeIf { it.isNotBlank() }
            ?.let { "name:$it" }
            .orEmpty()
        val voiceKey = matchingVoiceKey.ifBlank {
            dubbing
                .lowercase(Locale.ROOT)
                .replace('\u0451', '\u0435')
                .replace(whitespaceRegex, " ")
                .trim()
        }
        return "$animeId|$playerKey|$voiceKey"
    }

val VideoSubscription.profileVoiceTitle: String
    get() = dubbing.subscriptionVoiceTitle()

val VideoSubscription.profilePlayerTitle: String
    get() = player.cleanVideoSourceLabel().ifBlank { player.trim() }

fun List<VideoSubscription>.withResolvedSubscriptionVoices(
    videosByAnime: Map<Long, List<VideoVariant>>,
): List<VideoSubscription> = flatMap { subscription ->
    if (subscription.subscriptionId > 0L || subscription.matchingVoiceKey.isNotBlank()) {
        listOf(subscription)
    } else {
        subscription.resolveSubscribedVoices(videosByAnime[subscription.animeId].orEmpty())
            .ifEmpty { listOf(subscription) }
    }
}.distinctBy(VideoSubscription::profileDisplayKey)

private fun VideoSubscription.resolveSubscribedVoices(
    videos: List<VideoVariant>,
): List<VideoSubscription> = videos
    .asSequence()
    .filter(VideoVariant::subscribed)
    .filter(::matchesVideoPlayer)
    .filter { video -> video.subscriptionVoiceKey.isNotBlank() }
    .sortedWith(compareBy<VideoVariant> { it.index }.thenBy(VideoVariant::id))
    .distinctBy(VideoVariant::subscriptionSourceKey)
    .map { video ->
        copy(
            player = video.player.cleanVideoSourceLabel().ifBlank { player },
            dubbing = video.dubbing,
            playerId = video.playerId.takeIf { it > 0L } ?: playerId,
            videoId = video.id,
        )
    }
    .toList()

fun VideoSubscription.matchesVideoPlayer(video: VideoVariant): Boolean {
    if (animeId != video.animeId) return false
    if (playerId > 0L && video.playerId > 0L) return video.playerId == playerId
    val subscriptionPlayer = player.cleanVideoSourceLabel()
    return subscriptionPlayer.isNotBlank() &&
        subscriptionPlayer.equals(video.player.cleanVideoSourceLabel(), ignoreCase = true)
}

fun VideoSubscription.matchesVideo(video: VideoVariant): Boolean =
    matchesVideoPlayer(video) && matchingVoiceKey.isNotBlank() && matchingVoiceKey == video.subscriptionVoiceKey

val VideoSubscription.matchingPlayerKey: String
    get() = player.cleanVideoSourceLabel().normalizedVoiceKey()
