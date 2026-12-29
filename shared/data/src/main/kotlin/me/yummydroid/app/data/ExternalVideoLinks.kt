package me.yummydroid.app.data

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

private val vkVideoPath = Regex("video-?[1-9][0-9]*_[1-9][0-9]*")
private val rutubeVideoId = Regex("[0-9a-fA-F]{32}")
private val rutubeHosts = setOf("rutube.ru", "www.rutube.ru")

internal fun String.isRutubeUrl(): Boolean =
    contains("rutube.ru", ignoreCase = true) && normalizeUrl().toHttpUrlOrNull()?.host in rutubeHosts

/** Only explicit episode selections may leave the player. Keep VK on its native playback path. */
fun VideoVariant.externalVideoUrl(): String? {
    val service = externalVideoService ?: return null
    return url.publicVideoLink()?.takeIf { it.first == service }?.second
}

// Only launch a public video page reconstructed from the service's validated ID.
internal fun String.publicVideoLink(): Pair<String, String>? {
    val url = normalizeUrl()
    url.youtubeWatchUrl()?.let { return "YouTube" to it }
    val link = url.toHttpUrlOrNull() ?: return null
    if (link.username.isNotEmpty() || link.password.isNotEmpty() || link.port != HttpUrl.defaultPort(link.scheme)) {
        return null
    }
    val path = link.pathSegments.dropLastWhile(String::isEmpty)
    return when (link.host) {
        "vk.com", "www.vk.com", "m.vk.com", "vkvideo.ru", "www.vkvideo.ru" -> {
            val video = when (val segment = path.singleOrNull()) {
                "video_ext.php" -> "video${link.queryParameter("oid")}_${link.queryParameter("id")}"
                else -> segment ?: return null
            }
            if (!vkVideoPath.matches(video)) return null
            "VK Video" to "https://vkvideo.ru/$video"
        }
        in rutubeHosts -> {
            val id = path.lastOrNull()?.takeIf(rutubeVideoId::matches) ?: return null
            if (path != listOf("play", "embed", id) && path != listOf("video", id)) return null
            "RUTUBE" to "https://rutube.ru/video/$id/"
        }
        else -> null
    }
}
