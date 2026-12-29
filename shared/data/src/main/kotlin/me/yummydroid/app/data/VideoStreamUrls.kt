package me.yummydroid.app.data

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

private object VideoStreamPatterns {
    val playerMetadataMarkers = listOf(
        ".m3u8",
        ".mp4",
        ".mpd",
        ".m4v",
        ".webm",
        ".mkv",
        "subtitle",
        "subtitles",
        "caption",
        "captions",
        "texttrack",
        "texttracks",
    )
    val streamUrl = Regex(
        """(?:(?:https?:)?//|/)[^"'\s<>\\]+?\.(?:m3u8|mp4|mpd|m4v|webm|mkv)(?:\?[^"'\s<>\\]*)?""",
        RegexOption.IGNORE_CASE,
    )
    val embeddedAbsoluteStreamUrl = Regex(
        """https?://[^"'\s<>\\]+?\.(?:m3u8|mp4|mpd|m4v|webm|mkv)(?:\?[^"'\s<>\\]*)?""",
        RegexOption.IGNORE_CASE,
    )
}

// VideoStreamUrlParsing
fun String.mimeTypeFromUrl(): String? {
    val lower = (toHttpUrlOrNull()?.encodedPath ?: substringBefore('?').substringBefore('#')).lowercase()
    return when {
        lower.endsWith(".m3u8") -> "application/x-mpegURL"
        lower.endsWith(".mpd") -> "application/dash+xml"
        lower.endsWith(".mp4") || lower.endsWith(".m4v") -> "video/mp4"
        lower.endsWith(".webm") -> "video/webm"
        lower.endsWith(".mkv") -> "video/x-matroska"
        else -> null
    }
}

fun String.looksLikeAdaptiveStreamUrl(mimeType: String? = null): Boolean {
    val type = mimeType.playbackMimeType() ?: mimeTypeFromUrl()
    if (type != null) return type == "application/x-mpegURL" || type == "application/dash+xml"
    // Extensionless browser captures can have only the provider's original manifest URL as a hint.
    return contains(".m3u8", ignoreCase = true) || contains(".mpd", ignoreCase = true)
}

fun String.rewriteKnownSiteHost(siteBaseUrl: String): String {
    val targetOrigin = siteBaseUrl.urlOrigin() ?: siteBaseUrl.trimEnd('/')
    return runCatching {
        val url = toHttpUrlOrNull() ?: return@runCatching this
        val path = url.encodedPath
        val query = url.encodedQuery?.let { "?$it" }.orEmpty()
        val fragment = url.encodedFragment?.let { "#$it" }.orEmpty()
        "$targetOrigin$path$query$fragment"
    }.getOrDefault(this)
}

fun String.normalizeVideoUrlAgainstBase(baseUrl: String, fallbackSiteBaseUrl: String): String {
    // Some CDNs return literal spaces in otherwise valid media paths. Resolve
    // them before any engine parses the URL, without re-encoding signed queries.
    val value = trim().replace(" ", "%20")
    return when {
        value.startsWith("//") -> "https:$value"
        value.startsWith("/") -> "${baseUrl.urlOrigin() ?: fallbackSiteBaseUrl.trimEnd('/')}$value"
        value.startsWith("http://", ignoreCase = true) || value.startsWith("https://", ignoreCase = true) -> value
        value.startsWith("blob:", ignoreCase = true) -> value
        else -> value.extractEmbeddedAbsoluteStreamUrl()
            ?: baseUrl.toHttpUrlOrNull()?.resolve(value)?.toString()
            ?: value
    }
}

private fun String.extractEmbeddedAbsoluteStreamUrl(): String? {
    val normalized = replace("\\/", "/")
        .replace("&amp;", "&")
        .replace("\\u0026", "&")
        .trim()
    return VideoStreamPatterns.embeddedAbsoluteStreamUrl
        .find(normalized)
        ?.value
        ?.trim('"', '\'', ' ', '\\')
        ?.takeIf { it.isNotBlank() }
}

fun String.isCapturedPlaybackUrl(): Boolean {
    val lower = lowercase()
    return isDirectStreamUrl() &&
        "blank.mp4" !in lower &&
        "cdn.plyr.io" !in lower &&
        !PlaybackUrlPolicy.isAdvertising(this)
}

fun String.isProgressivePlaybackUrl(): Boolean {
    return mimeTypeFromUrl()?.startsWith("video/") == true
}

private fun String.isDirectStreamUrl(): Boolean {
    // VK/CVH discovery also observes extensionless CDN requests with a media hint in the query.
    val lower = lowercase()
    return ".m3u8" in lower || ".mp4" in lower || ".mpd" in lower ||
        isProgressivePlaybackUrl() || isHlsManifestBody()
}

fun String.extractDirectStreamUrls(baseUrl: String): List<String> {
    val normalized = this
        .replace("\\/", "/")
        .replace("&amp;", "&")
        .replace("\\u0026", "&")

    return VideoStreamPatterns.streamUrl
        .findAll(normalized)
        .map { it.value.trim('"', '\'', ' ', '\\') }
        .map { it.normalizeVideoUrlAgainstBase(baseUrl, DEFAULT_SITE_BASE_URL) }
        .filter { it.isCapturedPlaybackUrl() }
        .distinct()
        .toList()
}

fun String.looksLikePlayerMetadataBody(): Boolean {
    val normalized = trimStart()
    if (normalized.isHlsManifestBody()) return true
    val sample = normalized.take(8192).lowercase()
    return VideoStreamPatterns.playerMetadataMarkers.any(sample::contains)
}

fun String.isHlsManifestBody(): Boolean {
    return trimStart().startsWith("#EXTM3U", ignoreCase = true)
}

fun String.isDashManifestBody(): Boolean {
    val normalized = trimStart()
    if (normalized.startsWith("<MPD", ignoreCase = true)) return true
    if (!normalized.startsWith("<", ignoreCase = true)) return false
    return "<MPD" in normalized.take(8192)
}
