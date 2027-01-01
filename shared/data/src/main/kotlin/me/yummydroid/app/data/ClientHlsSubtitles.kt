package me.yummydroid.app.data

import kotlin.math.roundToLong
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response

private const val MAX_SUBTITLE_BYTES = 2 * 1024 * 1024
private const val MAX_SUBTITLE_SEGMENTS = 2048
private const val MAX_SUBTITLE_REDIRECTS = 4

fun ResolvedSubtitleTrack.isHlsSubtitlePlaylist(): Boolean =
    uri.isHlsPlaylistUrl() || mimeType?.contains("mpegurl", ignoreCase = true) == true

/** Fetch a single subtitle document or assemble its WebVTT media playlist before publication. */
suspend fun ResolvedSubtitleTrack.loadRemoteSubtitle(
    client: OkHttpClient,
    session: PlaybackRuntimeSession? = null,
): PlayableSubtitleBody = withContext(Dispatchers.IO) {
    requireNotNull(publicWebUri(uri))
    val resources = SubtitleResources(client, session)
    val playlist = resources.read(uri.toHttpUrl(), headers.subtitleRequestHeaders(uri, uri))
    val playable = if (isHlsSubtitlePlaylist() || playlist.text.isHlsManifestBody()) {
        val body = assembleHlsSubtitleBody(playlist, resources)
        body.toPlayableSubtitleBody("text/vtt")
    } else {
        require(!playlist.text.looksLikeStandaloneHlsWebVttSegment())
        playlist.text.toPlayableSubtitleBody(mimeType, playlist.url.encodedPath)
    }
    requireNotNull(playable)
    require(playable.text.encodeToByteArray().size <= MAX_SUBTITLE_BYTES)
    playable
}

private data class SubtitleResource(val url: HttpUrl, val headers: Map<String, String>, val text: String)

/** Share one byte budget across the playlist and all its segments, including chunked responses. */
private class SubtitleResources(client: OkHttpClient, private val session: PlaybackRuntimeSession?) {
    private val transport = client.newBuilder()
        .followRedirects(false)
        .cookieJar(CookieJar.NO_COOKIES)
        .dns(client.dns.publicMediaDns())
        .build()
    private var remainingBytes = MAX_SUBTITLE_BYTES

    suspend fun read(url: HttpUrl, headers: Map<String, String>): SubtitleResource {
        var target = url
        var allowed = if (session == null) headers else headers.filterKeys {
            !it.equals("Accepts-Controls", true) && !it.equals("Authorizations", true)
        }
        for (hop in 0..MAX_SUBTITLE_REDIRECTS) {
            val request = requestFor(target, allowed)
            val document = transport.withCancellableResponse(request) { response ->
                if (response.isRedirect) {
                    // Resolve relative segment names against the final URL. A redirect can only lose headers.
                    val next = requireNotNull(response.header("Location")?.let(target::resolve))
                    allowed = allowed.subtitleRequestHeaders(target.toString(), next.toString())
                    target = next
                    return@withCancellableResponse null
                }
                SubtitleResource(target, allowed, readText(response))
            }
            if (document != null) return document
        }
        throw IllegalArgumentException("Too many subtitle redirects")
    }

    private fun requestFor(target: HttpUrl, allowed: Map<String, String>): Request {
        require(remainingBytes > 0 && publicWebUri(target.toString()) != null)
        // Never persist live headers in the playlist or pass them on through a redirect.
        val request = Request.Builder().url(target).headers(allowed.toOkHttpHeaders())
        if (session != null && session.permitsMediaOrigin(target)) {
            for ((name, value) in session.requestHeaders(target.toString())) request.header(name, value)
        }
        return request.build()
    }

    private fun readText(response: Response): String {
        val body = response.body
        require(response.code == 200 && body.contentLength() <= remainingBytes)
        require(!body.source().request(remainingBytes + 1L))
        val bytes = body.bytes()
        require(bytes.isNotEmpty())
        remainingBytes -= bytes.size
        val text = bytes.decodeToString(throwOnInvalidSequence = true).removePrefix("\uFEFF").trimStart()
        require('\u0000' !in text)
        return text
    }
}

private data class HlsSubtitleSegment(val url: HttpUrl, val offsetMs: Long, val durationMs: Long)

private val unsupportedSubtitleTags = listOf("#EXT-X-STREAM-INF:", "#EXT-X-BYTERANGE:", "#EXT-X-MAP:", "#EXT-X-KEY:")

private fun String.subtitleDurationMs(): Double {
    val seconds = substringAfter(':').substringBefore(',').trim().toDouble()
    require(seconds > 0 && seconds <= Int.MAX_VALUE / 1000.0)
    return seconds * 1000
}

private fun SubtitleResource.hlsSubtitleSegments(): List<HlsSubtitleSegment> {
    require(text.lineSequence().first().trim().equals("#EXTM3U", ignoreCase = true))
    val segments = mutableListOf<HlsSubtitleSegment>()
    var offsetMs = 0.0
    var durationMs: Double? = null
    for (rawLine in text.lineSequence()) {
        val line = rawLine.trim()
        when {
            line.startsWith("#EXTINF:", ignoreCase = true) -> {
                require(durationMs == null)
                durationMs = line.subtitleDurationMs()
            }
            unsupportedSubtitleTags.any { line.startsWith(it, ignoreCase = true) } ->
                throw IllegalArgumentException("Unsupported subtitle playlist")
            line.isNotBlank() && !line.startsWith('#') -> {
                val duration = requireNotNull(durationMs)
                val segment = requireNotNull(url.resolve(line))
                require(segments.size < MAX_SUBTITLE_SEGMENTS && publicWebUri(segment.toString()) != null)
                segments += HlsSubtitleSegment(segment, offsetMs.roundToLong(), duration.roundToLong())
                offsetMs += duration
                durationMs = null
            }
        }
    }
    require(durationMs == null && segments.isNotEmpty())
    return segments
}

private suspend fun assembleHlsSubtitleBody(playlist: SubtitleResource, resources: SubtitleResources): String {
    // Some subtitle endpoints return the whole document even when the master advertises an m3u8.
    val segments = if (playlist.text.startsWith("WEBVTT", ignoreCase = true)) {
        listOf(playlist.text.toMaterializedSegment(0L, 0L))
    } else {
        playlist.hlsSubtitleSegments().map { segment ->
            val headers = playlist.headers.subtitleRequestHeaders(playlist.url.toString(), segment.url.toString())
            resources.read(segment.url, headers).text.toMaterializedSegment(segment.offsetMs, segment.durationMs)
        }
    }
    val shift = segments.shouldShiftWebVttCueTimes()
    return buildString {
        append("WEBVTT\n\n")
        for (block in segments.flatMap { it.topLevelBlocks }.distinct()) append(block).append("\n\n")
        // A cue spanning two media intervals can be present in both segments.
        val cues = linkedSetOf<String>()
        for (segment in segments) {
            if (segment.body.isBlank()) continue
            cues += segment.normalizedWebVttCueBody(shift).split("\n\n")
        }
        require(cues.isNotEmpty())
        append(cues.joinToString("\n\n"))
        append('\n')
    }
}

private fun String.toMaterializedSegment(offsetMs: Long, durationMs: Long): MaterializedSubtitleSegment {
    require(lineSequence().first().substringBefore(' ').substringBefore('\t').equals("WEBVTT", ignoreCase = true))
    val body = webVttCueBody()
    require(body.hasValidWebVttCueBlocks())
    return MaterializedSubtitleSegment(body.text, offsetMs, durationMs, body.localMapMs, body.topLevelBlocks)
}

fun String.looksLikeStandaloneHlsWebVttSegment(): Boolean {
    val normalized = removePrefix("\uFEFF").trimStart()
    if (!normalized.startsWith("WEBVTT", ignoreCase = true)) return false
    return normalized.lineSequence().drop(1).takeWhile { it.isNotBlank() }
        .any { it.trim().startsWith("X-TIMESTAMP-MAP", ignoreCase = true) }
}
