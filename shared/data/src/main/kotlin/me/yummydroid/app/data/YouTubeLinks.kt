package me.yummydroid.app.data

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

private val youtubeHosts = setOf(
    "youtube.com", "www.youtube.com", "m.youtube.com", "youtu.be",
    "youtube-nocookie.com", "www.youtube-nocookie.com",
)
private val videoId = Regex("[A-Za-z0-9_-]{11}")
private val playlistId = Regex("[A-Za-z0-9_-]{1,128}")

private fun String.youtubeUrl(): HttpUrl? {
    val value = trim()
    val url = (if (value.startsWith("//")) "https:$value" else value).toHttpUrlOrNull() ?: return null
    return url.takeIf { it.host in youtubeHosts && it.username.isEmpty() && it.password.isEmpty() &&
        it.port == HttpUrl.defaultPort(it.scheme) }
}

internal fun String.isYouTubeUrl(): Boolean = contains("youtu", ignoreCase = true) && youtubeUrl() != null

/** Rebuild the public watch link. Never pass an arbitrary iframe or redirect to another app. */
fun VideoVariant.youtubeWatchUrl(): String? {
    if (!isExternalYouTube) return null
    return url.youtubeWatchUrl()
}

internal fun String.youtubeWatchUrl(): String? {
    val link = youtubeUrl() ?: return null
    val path = link.pathSegments.dropLastWhile(String::isEmpty)
    val id = when {
        link.host == "youtu.be" -> path.singleOrNull()
        path.singleOrNull() == "watch" -> link.queryParameter("v")
        path.size == 2 && path.first() in listOf("embed", "shorts", "live") -> path.last()
        else -> null
    }?.takeIf(videoId::matches) ?: return null

    return HttpUrl.Builder().scheme("https").host("www.youtube.com").addPathSegment("watch")
        .addQueryParameter("v", id)
        .apply {
            link.queryParameter("list")?.takeIf(playlistId::matches)?.let { addQueryParameter("list", it) }
        }
        .build().toString()
}
