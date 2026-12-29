package me.yummydroid.app.data

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

data class CapturedPlayback(
    val url: String,
    val mimeType: String?,
    val headers: Map<String, String>,
    val maxVideoHeight: Int?,
    val availableQualities: List<SourceQuality> = emptyList(),
    val selectedVideoHeight: Int? = null,
    val fallbackUrls: List<String> = emptyList(),
    val fallbackUrlHeights: Map<String, Int> = emptyMap(),
    val skipPlaybackProbe: Boolean = false,
    val providerAudioId: String? = null,
    val fallbackUrlAudioIds: Map<String, String> = emptyMap(),
) {
    fun toStream(
        subtitles: List<ResolvedSubtitleTrack>,
        embeddedSubtitles: List<ResolvedEmbeddedSubtitleTrack>,
        hasEmbeddedSubtitles: Boolean,
    ): ResolvedVideoStream {
        return ResolvedVideoStream(
            url = url,
            mimeType = mimeType,
            headers = headers,
            maxVideoHeight = maxVideoHeight,
            availableQualities = availableQualities.normalizedSourceQualities(),
            selectedVideoHeight = selectedVideoHeight,
            fallbackUrls = fallbackUrls,
            alternatives = fallbackUrls.map { fallbackUrl ->
                PlaybackStreamAlternative(fallbackUrl, mimeType, headers, fallbackUrlHeights[fallbackUrl], fallbackUrlAudioIds[fallbackUrl])
            },
            providerAudioId = providerAudioId,
            skipPlaybackProbe = skipPlaybackProbe,
            subtitles = subtitles.normalizedSubtitleTracks(),
            embeddedSubtitles = embeddedSubtitles.normalizedEmbeddedSubtitleTracks(),
            hasEmbeddedSubtitles = hasEmbeddedSubtitles || embeddedSubtitles.isNotEmpty(),
        )
    }
}

data class PlayerMetadataCapture(
    val playback: CapturedPlayback? = null,
    val subtitles: List<ResolvedSubtitleTrack> = emptyList(),
    val embeddedSubtitles: List<ResolvedEmbeddedSubtitleTrack> = emptyList(),
    val hasEmbeddedSubtitles: Boolean = false,
)

class PlayerMetadataDocument(
    val url: String,
    val body: String,
    val requestHeaders: Map<String, String>,
) {
    val bodyIsHlsManifest = body.isHlsManifestBody()
    val bodyIsDashManifest = body.isDashManifestBody()
}

private val playerMetadataPrefixes = listOf("/movies/", "/serials/", "/trailers/", "/playlist/", "/player/", "/video/")

// PlayerMetadataInspector
class PlayerMetadataInspector(
    private val subtitleMetadataParser: SubtitleMetadataParser,
    private val playbackRequestHeaders: PlaybackRequestHeaders,
    private val fallbackSiteBaseUrl: () -> String,
) {
    fun isInspectableUrl(url: String): Boolean {
        if (url.isVkDashManifestUrl()) return true
        val parsedUrl = url.toHttpUrlOrNull() ?: return false
        val host = parsedUrl.host.lowercase()
        if ("alloh" !in host) return false
        val path = parsedUrl.encodedPath.lowercase()
        return playerMetadataPrefixes.any { path.startsWith(it) }
    }

    fun inspect(
        document: PlayerMetadataDocument,
        sourceUrl: String,
        siteBaseUrl: String,
        preferredQuality: PreferredQuality,
    ): PlayerMetadataCapture {
        if (PlaybackUrlPolicy.isAdvertising(document.url) || document.body.isAdPlaylist()) return PlayerMetadataCapture()
        val playback = document.capturedPlayback(sourceUrl, siteBaseUrl, preferredQuality)
        val subtitleDetection = document.capturedSubtitles(sourceUrl, siteBaseUrl)
        return PlayerMetadataCapture(
            playback = playback,
            subtitles = subtitleDetection.tracks,
            embeddedSubtitles = subtitleDetection.embeddedSubtitles,
            hasEmbeddedSubtitles = subtitleDetection.hasEmbeddedSubtitles,
        )
    }

    private fun PlayerMetadataDocument.capturedPlayback(
        sourceUrl: String,
        siteBaseUrl: String,
        preferredQuality: PreferredQuality,
    ): CapturedPlayback? {
        val runtimeStreams = body.extractAllohaRuntimeStreams(url)
            .filterNot { PlaybackUrlPolicy.isAdvertising(it.url) }
            .sortedForPreferredQuality(preferredQuality)
        val runtimeStream = runtimeStreams.firstOrNull()
        val isRuntimeStatePayload = body.isAllohaRuntimeStatePayload()
        val capturedUrl = capturedPlaybackUrl(runtimeStream, isRuntimeStatePayload) ?: return null
        val playbackUrl = capturedUrl.normalizeVideoUrlAgainstBase(sourceUrl, fallbackSiteBaseUrl())
        val playbackMimeType = capturedPlaybackMimeType(
            capturedMetadataUrl = capturedUrl == url,
            bodyIsHlsManifest = bodyIsHlsManifest,
            bodyIsDashManifest = bodyIsDashManifest,
            playbackUrl = playbackUrl,
        )
        return CapturedPlayback(
            url = playbackUrl,
            mimeType = playbackMimeType,
            headers = playbackRequestHeaders.forwardedPlayback(
                sourceHeaders = requestHeaders,
                streamUrl = playbackUrl,
                sourceUrl = sourceUrl,
                siteBaseUrl = siteBaseUrl,
            ),
            maxVideoHeight = maxOfOrNull(
                body.detectVideoHeight(),
                runtimeStream?.height,
                playbackUrl.detectVideoHeight(),
            ),
            availableQualities = (
                runtimeStreams.map { stream -> SourceQuality(height = stream.height) } +
                    body.detectSourceQualities() +
                    playbackUrl.detectSourceQualities()
                ).normalizedSourceQualities(),
            selectedVideoHeight = runtimeStream?.height,
            providerAudioId = runtimeStream?.providerAudioId,
            fallbackUrls = runtimeStreams
                .drop(1)
                .map { stream -> stream.url.normalizeVideoUrlAgainstBase(sourceUrl, fallbackSiteBaseUrl()) },
            fallbackUrlHeights = runtimeStreams
                .drop(1)
                .associate { stream ->
                    stream.url.normalizeVideoUrlAgainstBase(sourceUrl, fallbackSiteBaseUrl()) to stream.height
                },
            fallbackUrlAudioIds = runtimeStreams.drop(1).mapNotNull { stream ->
                stream.providerAudioId?.let { audioId ->
                    stream.url.normalizeVideoUrlAgainstBase(sourceUrl, fallbackSiteBaseUrl()) to audioId
                }
            }.toMap(),
            skipPlaybackProbe = true,
        )
    }

    private fun PlayerMetadataDocument.capturedPlaybackUrl(
        runtimeStream: AllohaRuntimeStream?,
        isRuntimeStatePayload: Boolean,
    ): String? {
        // A manifest may contain segment URLs ending in .mp4. Keep the manifest
        // itself so the player receives every audio/video representation.
        if (bodyIsHlsManifest || bodyIsDashManifest) return url
        runtimeStream?.url?.let { return it }
        if (!isRuntimeStatePayload) {
            body.pageStreamUrl(url)?.let { return it }
        }
        return null
    }

    private fun capturedPlaybackMimeType(
        capturedMetadataUrl: Boolean,
        bodyIsHlsManifest: Boolean,
        bodyIsDashManifest: Boolean,
        playbackUrl: String,
    ): String? {
        if (!capturedMetadataUrl) return playbackUrl.mimeTypeFromUrl()
        if (bodyIsHlsManifest) return "application/x-mpegURL"
        if (bodyIsDashManifest) return "application/dash+xml"
        return playbackUrl.mimeTypeFromUrl()
    }

    private fun PlayerMetadataDocument.capturedSubtitles(
        sourceUrl: String,
        siteBaseUrl: String,
    ): SubtitleDetection {
        val hlsSubtitles = if (bodyIsHlsManifest) {
            subtitleMetadataParser.extractHlsTracks(body, url)
        } else {
            SubtitleDetection(tracks = emptyList(), embeddedSubtitles = emptyList(), hasEmbeddedSubtitles = false)
        }
        val dashEmbeddedSubtitles = if (bodyIsDashManifest) {
            subtitleMetadataParser.extractDashEmbeddedTracks(body)
        } else {
            emptyList()
        }
        val subtitleHeaders = playbackRequestHeaders.forwardedPlayback(
            sourceHeaders = requestHeaders,
            streamUrl = url,
            sourceUrl = sourceUrl,
            siteBaseUrl = siteBaseUrl,
        )
        val subtitles = (subtitleMetadataParser.extractTracks(body, url) + hlsSubtitles.tracks)
            .map { track -> track.withFallbackHeaders(subtitleHeaders) }
            .normalizedSubtitleTracks()
        val runtimeEmbeddedSubtitles = subtitleMetadataParser.extractEmbeddedTracks(body)
        return SubtitleDetection(
            tracks = subtitles,
            embeddedSubtitles = (hlsSubtitles.embeddedSubtitles + dashEmbeddedSubtitles + runtimeEmbeddedSubtitles)
                .normalizedEmbeddedSubtitleTracks(),
            hasEmbeddedSubtitles = hlsSubtitles.hasEmbeddedSubtitles ||
                dashEmbeddedSubtitles.isNotEmpty() ||
                runtimeEmbeddedSubtitles.isNotEmpty(),
        )
    }

    private fun ResolvedSubtitleTrack.withFallbackHeaders(
        fallbackHeaders: Map<String, String>,
    ): ResolvedSubtitleTrack {
        if (uri.startsWith("file:", ignoreCase = true)) return this
        if (uri.startsWith("content:", ignoreCase = true)) return this
        return copy(headers = headers.ifEmpty { fallbackHeaders })
    }
}

data class AllohaRuntimeStream(
    val url: String,
    val height: Int,
    val mirrorIndex: Int,
    val providerAudioId: String? = null,
)
