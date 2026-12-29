package me.yummydroid.app.data

import java.net.URI
import java.net.URISyntaxException
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

data class PageMediaSource(val url: String, val mimeType: String, val height: Int?)

data class PageSubtitle(
    val url: String,
    val label: String = "",
    val language: String? = null,
    val mimeType: String? = null,
)

private data class PageMediaCandidate(val source: PageMediaSource, val subtitles: List<PageSubtitle>)

/** A static response can supply several qualities of one episode, with mirrors at the same height. */
data class PageMediaSelection(
    val selected: PageMediaSource,
    val sources: List<PageMediaSource>,
    val availableQualities: List<SourceQuality>,
    val subtitles: List<PageSubtitle> = emptyList(),
) {
    val alternatives: List<PageMediaSource>
        get() = sources.filter { it.url != selected.url && it.height == selected.height }
}

fun String.selectPageMedia(
    baseUrl: String,
    preference: PreferredQuality,
    screenHeightPx: Int? = null,
    scriptSubtitles: (String) -> List<PageSubtitle> = { emptyList() },
): PageMediaSelection? {
    val candidates = pageMediaCandidates(baseUrl, scriptSubtitles)
    val sources = candidates.map { it.source }
    val selected = sources.selectPageMedia(preference, screenHeightPx) ?: return null
    val qualities = sources.mapNotNull { it.height?.let { height -> SourceQuality(height) } }
        .ifEmpty { detectSourceQualities() }
        .normalizedSourceQualities()
    val subtitles = candidates.first { it.source == selected }.subtitles.distinctBy { it.url }
    return PageMediaSelection(selected, sources, qualities, subtitles)
}

fun String?.playbackMimeType(): String? = when (this?.substringBefore(';')?.trim()?.lowercase()) {
    "application/x-mpegurl", "application/vnd.apple.mpegurl", "application/mpegurl",
    "audio/mpegurl", "audio/x-mpegurl", "hls", "m3u8" ->
        "application/x-mpegURL"
    "application/dash+xml", "dash", "mpd" -> "application/dash+xml"
    "video/mp4", "video/x-m4v", "mp4", "m4v" -> "video/mp4"
    "video/webm", "webm" -> "video/webm"
    "video/x-matroska", "application/x-matroska", "mkv" -> "video/x-matroska"
    else -> null
}

fun List<PageMediaSource>.selectPageMedia(preference: PreferredQuality, screenHeightPx: Int? = null): PageMediaSource? {
    val target = preference.playbackTargetHeight(screenHeightPx)
    if (target != null) firstOrNull { it.height == target }?.let { return it }
    // Let the player choose a representation when the page also supplies a master manifest.
    return firstOrNull { it.height == null && it.url.looksLikeAdaptiveStreamUrl(it.mimeType) }
        ?: selectForPreferredQuality(preference, height = PageMediaSource::height, screenHeightPx = screenHeightPx)
}

private fun HttpUrl.mediaSource(raw: String, type: String? = null, height: Int? = null): PageMediaSource? {
    val value = raw.trim().takeIf { it.isNotEmpty() && !it.startsWith('#') } ?: return null
    val target = resolve(value) ?: return null
    if (target.username.isNotEmpty() || target.password.isNotEmpty()) return null
    val url = target.toString()
    val mime = type.playbackMimeType() ?: when (type?.substringBefore('/')?.trim()?.lowercase()) {
        "audio", "image", "text" -> return null
        else -> url.mimeTypeFromUrl() ?: return null
    }
    if (PlaybackUrlPolicy.isAdvertising(url, declaredMedia = true) || target.host == "cdn.plyr.io" ||
        target.pathSegments.last().equals("blank.mp4", ignoreCase = true)
    ) return null
    return PageMediaSource(url, mime, height ?: target.encodedPath.detectVideoHeight())
}

private val mediaTag = Regex("""(?i)<(/?video|source|track)\b[^>]*>""")
private val excludedField = Regex("""(?i)\b(?:ads?|advertising|preroll|postroll|midroll|vast|ad_tag_url|preview|trailer|poster)["']?\s*[:=]\s*["'][^"']*["']""")
private val attribute = Regex("""(?i)\s(src|type|height|label|data-height|kind|srclang)\s*=\s*(?:"([^"]*)"|'([^']*)'|([^\s"'=<>]+))""")
private val qualityKey = Regex("""(?i)q?(\d{3,4})p?""")

private fun String?.mediaHeight(): Int? = when (val key = this?.trim()?.lowercase()) {
    null -> null
    "q4k", "4k" -> 2160
    "q2k", "2k" -> 1440
    else -> qualityKey.matchEntire(key)?.groupValues?.get(1)?.toIntOrNull().validVideoQualityHeight()
}

fun String.pageMediaSources(baseUrl: String): List<PageMediaSource> =
    pageMediaCandidates(baseUrl) { emptyList() }.map { it.source }

private fun String.pageJson(): JsonElement? {
    val prefix = firstOrNull { !it.isWhitespace() }
    if (prefix != '{' && prefix != '[') return null
    return try {
        Json.parseToJsonElement(this)
    } catch (_: SerializationException) {
        null
    }
}

/** A parsed JSON document is authoritative. Never scan its ads, previews or subtitle URLs as video. */
private fun String.pageMediaCandidates(
    baseUrl: String,
    scriptSubtitles: (String) -> List<PageSubtitle>,
): List<PageMediaCandidate> {
    if (isAdPlaylist()) return emptyList()
    val base = baseUrl.toHttpUrlOrNull() ?: return emptyList()
    val json = pageJson()
    if (json != null) return buildList { collectPageMedia(base, json) }.distinctBy { it.source.url }

    val media = mutableListOf<PageMediaSource>()
    val tracks = mutableListOf<PageSubtitle>()
    var inVideo = false
    for (tag in mediaTag.findAll(this)) {
        val name = tag.groupValues[1].lowercase()
        // A second <video> can be another episode or a trailer, never a fallback for the first.
        if (name == "video" || name == "/video") {
            if (media.isNotEmpty()) break
            tracks.clear()
            inVideo = name == "video"
            if (!inVideo) continue
        }
        val attributes = attribute.findAll(tag.value).associate { match ->
            match.groupValues[1].lowercase() to match.groupValues.drop(2)
                .firstOrNull(String::isNotEmpty).orEmpty().replace("&amp;", "&")
        }
        val src = attributes["src"] ?: continue
        if (name == "track") {
            if (inVideo && attributes["kind"].isSubtitleKind()) {
                base.subtitle(src, attributes["label"], attributes["srclang"], attributes["type"])?.let(tracks::add)
            }
            continue
        }
        val height = (attributes["data-height"] ?: attributes["label"] ?: attributes["height"]).mediaHeight()
        base.mediaSource(src, attributes["type"], height)?.let(media::add)
    }
    if (media.isNotEmpty()) return media.distinctBy { it.url }.map { PageMediaCandidate(it, tracks) }
    // Keep the existing script fallback, without reinterpreting a rejected video element as a URL.
    val script = replace(mediaTag, "").replace(excludedField, "")
    val fallback = script.extractDirectStreamUrls(baseUrl).firstNotNullOfOrNull { base.mediaSource(it) }
        ?: return emptyList()
    val supplemental = scriptSubtitles(script).mapNotNull { base.subtitle(it.url, it.label, it.language, it.mimeType) }
    return listOf(PageMediaCandidate(fallback, supplemental))
}

private fun JsonObject.text(name: String): String? = (this[name] as? JsonPrimitive)?.contentOrNull

private val subtitleKeys = setOf("subtitle", "subtitles", "caption", "captions", "texttrack", "texttracks", "tracks", "subs")
private val subtitleUrlKeys = listOf("src", "url", "file", "href", "link", "path")

private fun String?.isSubtitleKind() = when (this?.trim()?.lowercase()) {
    null, "", "subtitles", "subtitle", "captions", "caption", "sub", "subs", "texttrack" -> true
    else -> false
}

private fun JsonObject.subtitleTracks(base: HttpUrl): List<PageSubtitle> = buildList {
    for ((key, field) in this@subtitleTracks) {
        if (key.lowercase() !in subtitleKeys) continue
        // Some players JSON-encode the list a second time inside a subtitle field.
        val value = (field as? JsonPrimitive)?.contentOrNull?.pageJson() ?: field
        val entries = if (value is JsonArray) value else listOf(value)
        for (entry in entries) {
            when (entry) {
                is JsonPrimitive -> if (entry.isString) base.subtitle(entry.content)?.let(::add)
                is JsonObject -> {
                    if (!(entry.text("kind") ?: entry.text("role")).isSubtitleKind()) continue
                    val url = subtitleUrlKeys.firstNotNullOfOrNull { name ->
                        (entry[name] as? JsonPrimitive)?.takeIf { it.isString }?.content
                    } ?: continue
                    val label = entry.text("label") ?: entry.text("title") ?: entry.text("name") ?: entry.text("displayName")
                    val language = entry.text("srclang") ?: entry.text("lang") ?: entry.text("language")
                    val type = entry.text("mimeType") ?: entry.text("type")
                    base.subtitle(url, label, language, type)?.let(::add)
                }
                else -> Unit
            }
        }
    }
}

private fun HttpUrl.subtitle(
    raw: String,
    label: String? = null,
    language: String? = null,
    type: String? = null,
): PageSubtitle? {
    // Validate before resolution too. OkHttp normalizes backslashes and empty user info.
    val value = raw.trim()
    val reference = try {
        URI(value)
    } catch (_: URISyntaxException) {
        return null
    }
    if (reference.rawUserInfo != null || reference.rawPath.isNullOrEmpty() ||
        (reference.isAbsolute || value.startsWith("//")) && reference.host == null
    ) return null
    val target = resolve(value) ?: return null
    val host = target.host.trimEnd('.')
    if (target.username.isNotEmpty() || target.password.isNotEmpty() ||
        '.' !in host || ':' in host || host.substringAfterLast('.').all(Char::isDigit) ||
        host.endsWith(".local") || host.endsWith(".localhost") || host.endsWith(".internal") || host.endsWith(".home.arpa")
    ) return null
    val url = target.toString()
    if (PlaybackUrlPolicy.isAdvertising(url, declaredMedia = true)) return null
    val declared = when (type?.trim()?.lowercase()) {
        "vtt", "webvtt" -> "text/vtt"
        "srt" -> "application/x-subrip"
        "ass", "ssa" -> "text/x-ssa"
        "ttml", "dfxp" -> "application/ttml+xml"
        else -> type.subtitleMimeTypeFromContentType()
    }
    if (declared == null && !type.isSubtitleKind()) return null
    val mime = url.subtitleMimeTypeFromUrl() ?: declared?.takeIf { url.mimeTypeFromUrl() == null } ?: return null
    return PageSubtitle(url, label?.trim().orEmpty(), language?.trim()?.ifEmpty { null }, mime)
}

/** Follow media containers only, carrying the format and the quality down to the actual link. */
private fun MutableList<PageMediaCandidate>.collectPageMedia(
    base: HttpUrl,
    item: JsonElement,
    height: Int? = null,
    type: String? = null,
    depth: Int = 0,
    subtitles: List<PageSubtitle> = emptyList(),
) {
    if (depth > 8) return
    when (item) {
        is JsonPrimitive -> if (item.isString) base.mediaSource(item.content, type, height)?.let {
            add(PageMediaCandidate(it, subtitles))
        }
        is JsonArray -> item.forEach { collectPageMedia(base, it, height, type, depth + 1, subtitles) }
        is JsonObject -> {
            val ownTracks = item.subtitleTracks(base)
            val tracks = if (ownTracks.isEmpty()) subtitles else ownTracks + subtitles
            val itemHeight = item.text("height").mediaHeight() ?: item.text("label").mediaHeight()
                ?: item.text("quality").mediaHeight() ?: height
            val itemType = item.text("type") ?: item.text("mimeType") ?: type
            for ((key, value) in item) {
                val quality = key.mediaHeight()
                val format = when (key.lowercase()) {
                    "hls", "hlsurl" -> "hls"
                    "dash", "dashurl" -> "dash"
                    "mp4" -> "mp4"
                    "src", "file", "url", "link", "download", "sources", "source", "links", "qualities" -> itemType
                    "response", "data", "video", "quality" -> if (value is JsonPrimitive) continue else itemType
                    else -> if (quality == null) continue else itemType
                }
                collectPageMedia(base, value, quality ?: itemHeight, format, depth + 1, tracks)
            }
        }
    }
}

private val adPlaylist = Regex("""(?i)<(?:VAST|(?:\w+:)?VMAP)(?:\s|>)""")
fun String.isAdPlaylist(): Boolean {
    val prefix = take(1024).trimStart()
    return prefix.startsWith('<') && adPlaylist.containsMatchIn(prefix)
}

fun String.pageStreamUrl(baseUrl: String): String? =
    pageMediaSources(baseUrl).firstOrNull { it.url.mimeTypeFromUrl() != null }?.url
