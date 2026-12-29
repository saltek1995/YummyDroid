package me.yummydroid.app.data

import java.net.URLDecoder

// SubtitleTrackClassifier
internal class SubtitleTrackClassifier(
    private val fallbackSiteBaseUrl: () -> String,
) {
    fun extractDirectTracks(body: String, baseUrl: String): List<ResolvedSubtitleTrack> {
        return subtitleUrlRegex
            .findAll(body)
            .mapNotNull { match ->
                match.value
                    .trim('"', '\'', ' ', '\\')
                    .let { value -> normalizeAgainst(value, baseUrl) }
                    .let(::directTrack)
            }
            .toList()
    }

    fun normalizeAgainst(value: String, baseUrl: String): String {
        return value.normalizeVideoUrlAgainstBase(baseUrl, fallbackSiteBaseUrl())
    }

    fun directTrack(url: String): ResolvedSubtitleTrack? {
        if (!url.isSubtitleUrl()) return null
        return ResolvedSubtitleTrack(
            uri = url,
            label = url.subtitleLabelFromUrl(),
            mimeType = url.subtitleMimeTypeFromUrl(),
        )
    }

    fun potentialTrack(
        url: String,
        label: String = "",
        language: String? = null,
    ): ResolvedSubtitleTrack? {
        if (!isResolvableCandidate(url)) return null
        return ResolvedSubtitleTrack(
            uri = url,
            label = label.takeIf(String::isNotBlank) ?: url.subtitleLabelFromUrl(),
            language = language?.takeIf(String::isNotBlank),
            mimeType = url.subtitleMimeTypeFromUrl(),
        )
    }

    fun isResolvableCandidate(url: String): Boolean {
        val value = url.trim()
        if (value.isBlank()) return false
        if (value.isSubtitleUrl()) return true
        return value.isUrlLike() && isPotentialRequestUrl(value)
    }

    fun isPotentialRequestUrl(value: String): Boolean {
        val lower = runCatching { URLDecoder.decode(value, Charsets.UTF_8.name()) }
            .getOrDefault(value)
            .lowercase()
        return subtitleUrlMarkers.any(lower::contains)
    }

    fun isMetadataKey(value: String): Boolean {
        val lower = value.lowercase()
        return subtitleMetadataKeyMarkers.any(lower::contains) || lower in exactSubtitleMetadataKeys
    }

    fun isUrlKey(value: String): Boolean = value.lowercase() in subtitleUrlKeys

    fun isDescriptor(value: String): Boolean = value.trim().lowercase() in subtitleDescriptors

    fun looksLikeJsonPayload(value: String): Boolean {
        val trimmed = value.trim()
        return (trimmed.startsWith("{") && trimmed.endsWith("}")) ||
            (trimmed.startsWith("[") && trimmed.endsWith("]"))
    }

    private fun String.isSubtitleUrl(): Boolean {
        val lower = substringBefore('?').substringBefore('#').lowercase()
        return subtitleExtensions.any(lower::endsWith)
    }

    private fun String.isUrlLike(): Boolean {
        val value = trim()
        if (value.startsWith("http://", ignoreCase = true) || value.startsWith("https://", ignoreCase = true)) {
            return true
        }
        if (value.startsWith("//") || value.startsWith("/")) return true
        return relativeSubtitleUrlRegex.matches(value)
    }

    private companion object {
        val subtitleUrlRegex = Regex(
            """(?:(?:https?:)?//|/)?[^"'\s<>\\]+?\.(?:vtt|srt|ass|ssa|ttml|dfxp)(?:\?[^"'\s<>\\]*)?""",
            RegexOption.IGNORE_CASE,
        )
        val relativeSubtitleUrlRegex = Regex(
            """^[\w.-]+\.(?:vtt|srt|ass|ssa|ttml|dfxp)(?:[?#].*)?$""",
            RegexOption.IGNORE_CASE,
        )
        val subtitleExtensions = setOf(".vtt", ".srt", ".ass", ".ssa", ".ttml", ".dfxp")
        val subtitleUrlMarkers = setOf(
            "subtitle",
            "subtitles",
            "caption",
            "captions",
            "texttrack",
            "texttracks",
            "/track",
            "track=",
            ".vtt",
            ".srt",
            ".ass",
            ".ssa",
            ".ttml",
            ".dfxp",
        )
        val subtitleMetadataKeyMarkers = setOf("subtitle", "caption")
        val exactSubtitleMetadataKeys = setOf("texttrack", "texttracks")
        val subtitleUrlKeys = setOf("src", "url", "file", "href", "path", "link", "track", "tracks")
        val subtitleDescriptors = setOf("subtitle", "subtitles", "caption", "captions", "sub", "subs", "texttrack")
    }
}

// SubtitleTrackModels
private val GENERIC_SUBTITLE_TRACK_PATTERN =
    Regex("""(?:sub|subs|subtitle|subtitles|caption|captions)\s*[a-z]{2,3}\s*\d*""")
private val GENERIC_SUBTITLE_LABELS = setOf("subtitles", "subtitle", "captions", "caption")

data class ResolvedSubtitleTrack(
    val uri: String,
    val label: String = "",
    val language: String? = null,
    val mimeType: String? = null,
    val headers: Map<String, String> = emptyMap(),
    val deferredLoad: DeferredPlaybackSubtitle? = null,
)

private val subtitleTransportHeaders = setOf(
    "host", "connection", "content-length", "transfer-encoding", "accept-encoding", "range", "if-range",
)
private val publicSubtitleHeaders = setOf(
    "accept", "accept-language", "origin", "user-agent", "sec-fetch-dest", "sec-fetch-mode", "sec-fetch-site",
)

/** Some resolvers attach the manifest's headers to each track, including tracks on a different CDN. */
fun ResolvedSubtitleTrack.withSubtitleRequestHeaders(
    streamUrl: String,
    streamHeaders: Map<String, String>,
): ResolvedSubtitleTrack = copy(headers = headers.ifEmpty { streamHeaders }.subtitleRequestHeaders(streamUrl, uri))

fun Map<String, String>.subtitleRequestHeaders(sourceUrl: String, targetUrl: String): Map<String, String> {
    val sameOrigin = sourceUrl.urlOrigin()?.let { it == targetUrl.urlOrigin() } == true
    return buildMap {
        for ((key, value) in this@subtitleRequestHeaders.normalizedHttpHeaders()) {
            val name = key.lowercase()
            when {
                name in subtitleTransportHeaders -> continue
                sameOrigin -> put(key, value)
                name == "referer" -> value.urlOrigin()?.let { put(key, "$it/") }
                name in publicSubtitleHeaders -> put(key, value)
            }
        }
    }
}

data class ResolvedEmbeddedSubtitleTrack(
    val id: String = "",
    val label: String = "",
    val language: String? = null,
)

fun List<ResolvedEmbeddedSubtitleTrack>.normalizedEmbeddedSubtitleTracks(): List<ResolvedEmbeddedSubtitleTrack> {
    return asSequence()
        .map(ResolvedEmbeddedSubtitleTrack::trimmed)
        .filter(ResolvedEmbeddedSubtitleTrack::hasIdentity)
        .groupBy(ResolvedEmbeddedSubtitleTrack::identityKey)
        .values
        .map(::mergeEmbeddedSubtitleTracks)
        .toList()
}

fun List<ResolvedSubtitleTrack>.normalizedSubtitleTracks(): List<ResolvedSubtitleTrack> {
    return asSequence()
        .filter { it.uri.isNotBlank() }
        .groupBy { it.uri.trim().lowercase() }
        .values
        .map(::mergeSubtitleTracks)
        .toList()
}

private fun ResolvedEmbeddedSubtitleTrack.trimmed(): ResolvedEmbeddedSubtitleTrack {
    return copy(
        id = id.trim(),
        label = label.trim(),
        language = language?.trim()?.takeIf { it.isNotBlank() },
    )
}

private fun ResolvedEmbeddedSubtitleTrack.hasIdentity(): Boolean {
    return id.isNotBlank() || label.isNotBlank() || language.orEmpty().isNotBlank()
}

private fun ResolvedEmbeddedSubtitleTrack.identityKey(): String {
    return id.takeIf { it.isNotBlank() }?.lowercase()
        ?: listOf(label.lowercase(), language.orEmpty().lowercase()).joinToString(":")
}

private fun mergeEmbeddedSubtitleTracks(
    tracks: List<ResolvedEmbeddedSubtitleTrack>,
): ResolvedEmbeddedSubtitleTrack {
    val metadata = tracks.maxWithOrNull(
        compareBy<ResolvedEmbeddedSubtitleTrack> { it.label.subtitleLabelScore() }
            .thenBy { if (it.language.orEmpty().isNotBlank()) 1 else 0 }
            .thenBy { if (it.id.isNotBlank()) 1 else 0 },
    ) ?: tracks.first()
    return metadata.copy(
        id = tracks.firstOrNull { it.id.isNotBlank() }?.id.orEmpty(),
        label = metadata.label.takeIf { it.isNotBlank() }.orEmpty(),
        language = metadata.language?.takeIf { it.isNotBlank() }
            ?: tracks.firstOrNull { it.language.orEmpty().isNotBlank() }?.language,
    )
}

private fun mergeSubtitleTracks(tracks: List<ResolvedSubtitleTrack>): ResolvedSubtitleTrack {
    val source = tracks.firstOrNull { it.uri.startsWith("file:", ignoreCase = true) }
        ?: tracks.firstOrNull { it.headers.isNotEmpty() }
        ?: tracks.first()
    val metadata = tracks.maxWithOrNull(
        compareBy<ResolvedSubtitleTrack> { it.label.subtitleLabelScore() }
            .thenBy { if (it.language.orEmpty().isNotBlank()) 1 else 0 }
            .thenBy { if (it.mimeType.orEmpty().isNotBlank()) 1 else 0 },
    )
    return source.copy(
        label = metadata?.label?.takeIf { it.isNotBlank() }.orEmpty(),
        language = metadata?.language?.takeIf { it.isNotBlank() } ?: source.language,
        mimeType = source.mimeType ?: metadata?.mimeType,
        deferredLoad = source.deferredLoad ?: tracks.firstNotNullOfOrNull { it.deferredLoad },
    )
}

private fun String.subtitleLabelScore(): Int {
    val normalized = trim().lowercase()
    return when {
        normalized.isOpaqueSubtitleLabel() -> 0
        GENERIC_SUBTITLE_TRACK_PATTERN.matches(normalized) -> 1
        normalized in GENERIC_SUBTITLE_LABELS -> 2
        else -> 3
    }
}

private fun String.isOpaqueSubtitleLabel(): Boolean {
    return isBlank() || all(Char::isDigit) || isShortHexToken() || isGeneratedSubtitleToken()
}

private fun String.isShortHexToken(): Boolean {
    if (length !in 4..16) return false
    if (!all { it in '0'..'9' || it in 'a'..'f' }) return false
    return any(Char::isDigit) && any { it in 'a'..'f' }
}

private fun String.isGeneratedSubtitleToken(): Boolean {
    if (!startsWith("subtitle_") || length < 24) return false
    return removePrefix("subtitle_").all { it in '0'..'9' || it in 'a'..'f' }
}
