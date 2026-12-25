package me.yummydroid.app.data

import java.io.IOException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.SerializationException
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** A change in the player page is recoverable. Transport and provider errors are not parser misses. */
internal class PlayerLayoutChanged(message: String) : IOException(message)

internal enum class PlaybackRoute { Direct, YummyFrame, Alloha, Cvh, Vk, Kodik, Aksor, Sibnet, Page }

internal fun playbackRoute(url: String, provider: PlaybackProvider, knownSite: (String) -> Boolean): PlaybackRoute {
    val parsed = url.toHttpUrlOrNull() ?: throw IOException("Invalid video URL")
    if (PlayerWebPolicy.isAdvertising(url)) throw IOException("Advertising URL is not an episode")
    return when {
        // Match the path, not extensions inside query values such as a poster or ad URL.
        url.mimeTypeFromUrl() != null -> PlaybackRoute.Direct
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

/** Only discovery is generic. An interactive frame requires its own control and progress protocol. */
internal suspend fun PlaybackRoute.resolveAdaptively(
    browserAvailable: Boolean,
    primary: suspend () -> ResolvedVideoStream,
    discover: suspend () -> ResolvedVideoStream,
): ResolvedVideoStream {
    val failure = try {
        return primary()
    } catch (failure: Exception) {
        failure.throwIfResolutionStopped()
        val compatible = when (this) {
            PlaybackRoute.Alloha -> failure is UnsupportedAllohaBootstrap
            PlaybackRoute.Cvh -> true
            PlaybackRoute.Kodik, PlaybackRoute.Aksor, PlaybackRoute.Sibnet, PlaybackRoute.Page ->
                failure is PlayerLayoutChanged || failure is SerializationException
            else -> false
        }
        if (!compatible || !browserAvailable) throw failure
        failure
    }

    currentCoroutineContext()[HttpRequestPolicy]?.beforeRequest()
    return try {
        // Alloha and CVH retain the existing provider timeout and session handoff.
        if (this == PlaybackRoute.Alloha || this == PlaybackRoute.Cvh) discover()
        else withTimeoutOrNull(5_000L) { discover() } ?: throw failure
    } catch (runtimeFailure: Exception) {
        runtimeFailure.throwIfResolutionStopped()
        if (this == PlaybackRoute.Alloha) throw runtimeFailure
        if (failure !== runtimeFailure) failure.addSuppressed(runtimeFailure)
        throw failure
    }
}

private val adPlaylist = Regex("""(?i)<(?:VAST|(?:\w+:)?VMAP)(?:\s|>)""")
internal fun String.isAdPlaylist(): Boolean {
    val prefix = take(1024).trimStart()
    return prefix.startsWith('<') && adPlaylist.containsMatchIn(prefix)
}

private val dynamicMarkup = Regex("""(?i)<(?:script|iframe|video|source)\b""")
internal fun String.noPlayerStream(message: String): IOException =
    if (dynamicMarkup.containsMatchIn(this)) PlayerLayoutChanged(message) else IOException(message)

private val mediaTag = Regex("""(?i)<(?:video|source)\b[^>]*?\s+src\s*=\s*["']([^"']+)["']""")
private val excludedField = Regex("""(?i)\b(?:ads?|advertising|preroll|postroll|midroll|vast|ad_tag_url|preview|trailer)["']?\s*[:=]\s*["'][^"']*["']""")

/** Prefer a video element to unrelated media in scripts. Resolve relative paths against the final page. */
internal fun String.pageStreamUrl(baseUrl: String): String? {
    if (isAdPlaylist()) return null
    mediaTag.findAll(this).forEach { match ->
        val value = match.groupValues[1].replace("&amp;", "&")
        val media = baseUrl.toHttpUrlOrNull()?.resolve(value)?.toString() ?: return@forEach
        if (media.mimeTypeFromUrl() != null && media.isCapturedPlaybackUrl()) return media
    }
    return replace(excludedField, "").extractDirectStreamUrls(baseUrl).firstOrNull { it.mimeTypeFromUrl() != null }
}
