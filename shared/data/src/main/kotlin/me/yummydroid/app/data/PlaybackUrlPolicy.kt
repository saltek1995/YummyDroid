package me.yummydroid.app.data

import java.net.URI
import java.net.URISyntaxException
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** Check the URL's syntax and public host name before handing it to a transport. */
fun publicWebUri(url: String, allowHttp: Boolean = false): URI? {
    if (!url.startsWith("https://", true) && !(allowHttp && url.startsWith("http://", true))) return null
    if (url.any { it.isWhitespace() || it.isISOControl() }) return null
    val uri = absoluteWebUri(url) ?: return null
    return uri.takeIf { it.host.lowercase().trimEnd('.').isPublicPlaybackHost() }
}

internal fun String.isPublicPlaybackHost(): Boolean =
    '.' in this && ':' !in this && !substringAfterLast('.').all(Char::isDigit) &&
        !endsWith(".localhost") && !endsWith(".local")

/** Shared authority checks for absolute episode pages and media links, including local hosts. */
internal fun absoluteWebUri(url: String): URI? {
    val uri = try {
        URI(url)
    } catch (_: URISyntaxException) {
        return null
    }
    if (!uri.scheme.equals("https", true) && !uri.scheme.equals("http", true)) return null
    if (uri.host == null || uri.rawUserInfo != null || uri.port == 0 || uri.port > 65535) return null
    return uri
}

/** A host must still validate its own transport, destination and decoder capabilities. */
fun VideoVariant.directPlaybackUrl(): String? = directMediaUrl(playbackExtensions)

/** Direct file/manifest downloads require an explicit media path, even on a known provider. */
fun VideoVariant.directDownloadUrl(): String? =
    if (isPlaybackOnlySource) null else directMediaUrl(downloadExtensions)

private val downloadExtensions = setOf("mp4", "m4v", "m3u8", "mpd")
internal val playbackExtensions = downloadExtensions + setOf("mov", "wmv", "avi", "mkv", "webm", "mpg", "mpeg")

private fun VideoVariant.directMediaUrl(extensions: Set<String>): String? {
    // Local file metadata cannot turn an external provider into a downloadable stream.
    if (isExternalVideo || (isOfflineAvailable && withoutLocalPlayback().isExternalVideo)) return null
    val uri = absoluteWebUri(url) ?: return null
    if (uri.rawPath.substringAfterLast('.', "").lowercase() !in extensions) return null
    if (PlaybackUrlPolicy.isAdvertising(url, declaredMedia = true)) return null
    return url
}

object PlaybackUrlPolicy {
    private val adDomains = setOf(
        "doubleclick.net", "googlesyndication.com", "googleadservices.com", "ads.adfox.ru",
    )
    private val adPaths = setOf("ads", "preroll", "midroll", "postroll", "vast", "vpaid")
    private val adFiles = setOf("preroll", "midroll", "postroll", "vast", "vpaid")

    // Match parsed components only. A signed content URL may contain an entire ad URL as a parameter.
    fun isAdvertising(url: String, declaredMedia: Boolean = false): Boolean {
        val request = url.toHttpUrlOrNull() ?: return false
        val host = request.host.trimEnd('.')
        if (adDomains.any { host == it || host.endsWith(".$it") }) return true
        if (host == "imasdk.googleapis.com" && request.encodedPath in imaScripts) return true
        val file = request.pathSegments.last().lowercase()
        if (!declaredMedia && file.substringAfterLast('.', "") !in mediaExtensions) return false
        return file.substringBeforeLast('.', "") in adFiles || request.pathSegments.any { it.lowercase() in adPaths }
    }

    private val imaScripts = setOf("/js/sdkloader/ima3.js", "/js/sdkloader/ima3_debug.js")
    private val mediaExtensions = setOf("mp4", "m4v", "mkv", "m3u8", "mpd", "webm", "xml")
}
