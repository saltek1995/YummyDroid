package me.yummydroid.app.player

import java.net.URI
import me.yummydroid.app.PlaybackFailure
import me.yummydroid.app.data.PlaybackStreamAlternative
import me.yummydroid.app.data.ResolvedVideoStream
import me.yummydroid.app.data.detectVideoHeight
import me.yummydroid.app.data.mimeTypeFromUrl
import me.yummydroid.app.data.publicWebUri
import me.yummydroid.app.data.urlOrigin

/** One bounded set per resolution. Changing a signature or a fragment does not change the mirror. */
class PlaybackMirrors(private val stream: ResolvedVideoStream) {
    private val pending = buildList<PlaybackStreamAlternative> {
        val allowHttp = stream.url.startsWith("http://", ignoreCase = true)
        if (playbackWebUri(stream.url, allowHttp) == null || stream.isBrowserFrame || stream.isYummyFrame) return@buildList
        val seen = mutableSetOf(identity(stream.url))
        // A legacy URL must not resurrect a typed rendition rejected for its height or audio.
        val typed = stream.alternatives.mapTo(mutableSetOf()) { identity(it.url) }
        val legacy = stream.fallbackUrls.asSequence().map(String::trim).filterNot { identity(it) in typed }.map { url ->
            val headers = if (url.urlOrigin() == stream.url.urlOrigin()) stream.headers else {
                stream.headers.publicPlaybackHeaders()
            }
            PlaybackStreamAlternative(url, url.mimeTypeFromUrl() ?: stream.mimeType, headers,
                url.detectVideoHeight() ?: stream.selectedVideoHeight, stream.providerAudioId)
        }
        for (candidate in stream.alternatives.asSequence() + legacy) {
            val url = candidate.url.trim()
            if (playbackWebUri(url, allowHttp) == null || candidate.videoHeight != stream.selectedVideoHeight ||
                candidate.providerAudioId != stream.providerAudioId || !seen.add(identity(url))) continue
            add(candidate.copy(url = url))
            if (size == 3) break
        }
    }.toMutableList()

    val remaining: List<PlaybackStreamAlternative> get() = pending.toList()

    fun next(currentUrl: String?, failure: PlaybackFailure): ResolvedVideoStream? {
        if (!failure.canTryMirror ||
            (failure.playbackGeneration != null && failure.playbackGeneration != stream.playbackGeneration)) return null
        val current = currentUrl?.let(::identity)
        while (pending.isNotEmpty()) {
            val item = pending.removeAt(0)
            if (identity(item.url) != current) return stream.copy(
                url = item.url,
                mimeType = item.mimeType ?: item.url.mimeTypeFromUrl(),
                headers = item.headers,
                selectedVideoHeight = item.videoHeight,
                providerAudioId = item.providerAudioId,
                maxVideoHeight = item.videoHeight ?: stream.maxVideoHeight,
                alternatives = remaining,
                fallbackUrls = emptyList(),
            )
        }
        return null
    }

    private fun identity(url: String) = url.trim().substringBefore('?').substringBefore('#')
}

/** A captured Referer can itself contain a signed path or query. Only share its origin. */
fun Map<String, String>.publicPlaybackHeaders(): Map<String, String> = buildMap {
    for ((name, value) in this@publicPlaybackHeaders) {
        when (name.lowercase()) {
            "referer" -> value.urlOrigin()?.let { put(name, "$it/") }
            "origin" -> value.urlOrigin()?.let { put(name, it) }
            "accept", "accept-language", "user-agent" -> put(name, value)
        }
    }
}

fun playbackWebUri(url: String, allowHttp: Boolean = false): URI? = publicWebUri(url, allowHttp)
