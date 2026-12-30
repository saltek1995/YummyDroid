package me.yummydroid.app.data

import java.io.IOException
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

enum class PlaybackProvider { Unknown, Alloha, Cvh, Kodik, Aksor, Sibnet, Vk, Yummy }

/** Yummy is available for local viewing only, even when the catalogue supplies a direct media URL. */
val VideoVariant.isPlaybackOnlySource: Boolean
    get() = playbackProvider() == PlaybackProvider.Yummy

fun VideoVariant.playbackProvider(): PlaybackProvider {
    val name = player.cleanVideoSourceLabel().lowercase()
    return when {
        name == "yummy" || name == "yummyplayer" || name == "yummy player" ||
            (url.contains("yummyplayer.me", ignoreCase = true) &&
                url.normalizeUrl().toHttpUrlOrNull()?.host == "yummyplayer.me") -> PlaybackProvider.Yummy
        "alloha" in name -> PlaybackProvider.Alloha
        "cvh" in name || "cdnvideohub" in name -> PlaybackProvider.Cvh
        "kodik" in name -> PlaybackProvider.Kodik
        "aksor" in name || "askor" in name -> PlaybackProvider.Aksor
        "sibnet" in name -> PlaybackProvider.Sibnet
        name == "vk" || name == "вк" || "vkvideo" in name -> PlaybackProvider.Vk
        else -> PlaybackProvider.Unknown
    }
}

/** Alternatives can change container; never carry the previous URL's MIME into the new load. */
data class PlaybackStreamAlternative(
    val url: String,
    val mimeType: String?,
    val headers: Map<String, String>,
    val videoHeight: Int? = null,
    val providerAudioId: String? = null,
)

enum class PlaybackRoute { Direct, YummyFrame, Alloha, Cvh, Vk, Kodik, Aksor, Sibnet, Page }

data class PlaybackRequest(val url: String, val route: PlaybackRoute)

private val siteHostsForPlayback = KNOWN_YUMMY_SITE_DOMAINS.mapNotNull { it.toHttpUrlOrNull()?.host }.toSet()

/** Turn a site's relative, protocol-relative or absolute episode address into one decoder or resolver request. */
fun VideoVariant.playbackRequest(
    siteBaseUrl: String = DEFAULT_SITE_BASE_URL,
    knownSite: (String) -> Boolean = siteHostsForPlayback::contains,
): PlaybackRequest? {
    if (withoutLocalPlayback().isExternalVideo || url.any { it.isWhitespace() || it.isISOControl() }) return null
    val absolute = when {
        url.startsWith("//") -> "https:$url"
        url.startsWith("/") -> (siteBaseUrl.urlOrigin() ?: return null) + url
        else -> url
    }
    val uri = try {
        java.net.URI(absolute)
    } catch (_: java.net.URISyntaxException) {
        return null
    }
    if (uri.host == null) return null
    if ((!uri.scheme.equals("https", true) && !uri.scheme.equals("http", true)) ||
        uri.rawUserInfo != null || uri.port == 0 || uri.port > 65535
    ) return null
    val target = absolute
    return try {
        PlaybackRequest(target, playbackRoute(target, playbackProvider(), knownSite))
    } catch (_: IOException) {
        null
    }
}

fun playbackRoute(url: String, provider: PlaybackProvider, knownSite: (String) -> Boolean): PlaybackRoute {
    val parsed = url.toHttpUrlOrNull() ?: throw IOException("Invalid video URL")
    if (PlaybackUrlPolicy.isAdvertising(url)) throw IOException("Advertising URL is not an episode")
    return when {
        // Match the path, not extensions inside query values such as a poster or ad URL.
        url.mimeTypeFromUrl() != null ||
            parsed.encodedPath.substringAfterLast('.', "").lowercase() in playbackExtensions -> PlaybackRoute.Direct
        parsed.host == "yummyplayer.me" || provider == PlaybackProvider.Yummy -> PlaybackRoute.YummyFrame
        knownSite(parsed.host) && parsed.encodedPath.equals("/iframeVK.html", true) -> PlaybackRoute.Vk
        knownSite(parsed.host) && parsed.encodedPath.contains("iframeCVH", true) -> PlaybackRoute.Cvh
        url.isAllohaIframeUrl() -> PlaybackRoute.Alloha
        url.isKodikIframeUrl() -> PlaybackRoute.Kodik
        url.isAksorIframeUrl() -> PlaybackRoute.Aksor
        url.isSibnetIframeUrl() -> PlaybackRoute.Sibnet
        else -> PlaybackRoute.Page
    }
}

internal fun String.isKodikIframeUrl(): Boolean {
    val host = toHttpUrlOrNull()?.host.orEmpty()
    return host.equals("kodikplayer.com", ignoreCase = true) ||
        host.endsWith(".kodikplayer.com", ignoreCase = true)
}

internal fun String.isAksorIframeUrl(): Boolean {
    val url = toHttpUrlOrNull() ?: return false
    return url.host.equals("player.aksor.tv", ignoreCase = true) &&
        url.encodedPath.startsWith("/video/", ignoreCase = true)
}

internal fun String.isSibnetIframeUrl(): Boolean {
    val url = toHttpUrlOrNull() ?: return false
    return url.host.equals("video.sibnet.ru", ignoreCase = true) &&
        url.encodedPath.contains("shell.php", ignoreCase = true)
}

fun String.isAllohaIframeUrl(): Boolean {
    val host = toHttpUrlOrNull()?.host.orEmpty().lowercase()
    return "alloha" in host || "alloh" in host
}
