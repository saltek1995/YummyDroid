package me.yummydroid.app.data

import java.io.IOException
import okhttp3.OkHttpClient
import okhttp3.Request

/** A host can cache or defer subtitle files. Other hosts consume the selected remote tracks. */
fun interface PlaybackSubtitleMaterializer {
    suspend fun prepareTracks(
        tracks: List<ResolvedSubtitleTrack>,
        headers: Map<String, String>,
        defer: Boolean,
    ): List<ResolvedSubtitleTrack>
}

// ResolvedStreamPostProcessor
class ResolvedStreamPostProcessor(
    private val client: OkHttpClient,
    private val subtitleMetadataParser: SubtitleMetadataParser,
    private val subtitleTrackMaterializer: PlaybackSubtitleMaterializer?,
) {
    suspend fun process(
        stream: ResolvedVideoStream,
        validateSubtitles: Boolean = true,
        deferSubtitles: Boolean = false,
        playbackHeight: Int? = null,
    ): ResolvedVideoStream {
        return stream.withFirstPlayableUrl().withDetectedSourceMetadata(validateSubtitles, deferSubtitles, playbackHeight)
    }

    private suspend fun ResolvedVideoStream.withFirstPlayableUrl(): ResolvedVideoStream {
        if (skipPlaybackProbe) {
            return copy(
                mimeType = mimeType ?: url.mimeTypeFromUrl(),
                maxVideoHeight = maxOfOrNull(maxVideoHeight, url.detectVideoHeight()),
            )
        }
        val candidates = (listOf(url) + fallbackUrls)
            .map(String::trim)
            .filter(String::isNotBlank)
            .distinct()
        var lastFailure: Throwable? = null
        val playable = candidates.firstNotNullOfOrNull { candidateUrl ->
            val candidate = copy(
                url = candidateUrl,
                mimeType = candidateUrl.mimeTypeFromUrl() ?: mimeType,
                maxVideoHeight = maxOfOrNull(maxVideoHeight, candidateUrl.detectVideoHeight()),
            )
            runCatching { validatePlayableStream(candidate) }
                .onFailure { throwable ->
                    throwable.throwIfResolutionStopped()
                    lastFailure = throwable
                }
                .map { candidate }
                .getOrNull()
        }
            ?: throw lastFailure ?: IOException("Player did not return a video URL")
        return playable.copy(fallbackUrls = candidates.filterNot { it == playable.url })
    }

    private suspend fun validatePlayableStream(stream: ResolvedVideoStream) {
        val url = stream.url.takeIf(String::isNotBlank)
            ?: throw IOException("Player did not return a video URL")
        if (url.startsWith("blob:", ignoreCase = true)) {
            throw IOException("Player returned a blob stream that native playback cannot use")
        }
        val requestBuilder = Request.Builder()
            .url(url)
            .headers(stream.headers.toOkHttpHeaders())
        if (!stream.looksLikeAdaptiveManifest()) requestBuilder.header("Range", "bytes=0-4095")
        client.withCancellableResponse(requestBuilder.build()) { response ->
            if (response.code !in listOf(200, 206)) {
                throw IOException("Source returned HTTP ${response.code}")
            }
            val contentType = response.header("Content-Type").orEmpty()
            val bodyPrefix = response.body.source().use { source ->
                source.request(512)
                source.buffer.clone().readUtf8().take(512)
            }
            if (!streamResponseLooksPlayable(stream, contentType, bodyPrefix)) {
                throw IOException("Source does not look like an HLS/DASH/MP4 stream")
            }
        }
    }

    private fun streamResponseLooksPlayable(
        stream: ResolvedVideoStream,
        contentType: String,
        bodyPrefix: String,
    ): Boolean {
        val metadata = listOf(stream.mimeType.orEmpty(), contentType)
        return metadata.any { value ->
            value.contains("mpegURL", ignoreCase = true) ||
                value.contains("dash", ignoreCase = true) ||
                value.contains("video", ignoreCase = true)
        } || bodyPrefix.trimStart().startsWith("#EXTM3U")
    }

    private suspend fun ResolvedVideoStream.withDetectedSourceMetadata(
        validateSubtitles: Boolean,
        deferSubtitles: Boolean,
        playbackHeight: Int?,
    ): ResolvedVideoStream {
        // A session-bound master can only be opened by the engine after the session starts.
        val selectHls = playbackHeight != null && isHlsStream() && sessionDescriptor == null
        val manifest = if (skipPlaybackProbe && !selectHls) null else loadAdaptiveManifestOrNull()
        val manifestText = manifest?.text
        val variant = if (selectHls && manifest != null && manifest.text.isHlsManifestBody()) {
            manifest.text.hlsVariants(manifest.url).selectForQuality(PreferredQuality.Auto, playbackHeight)
        } else null
        val detectedQualities = detectSourceQualities(manifestText)
        val detectedHeight = detectedQualities.mapNotNull(SourceQuality::height).maxOrNull()
        val resolvedHeight = maxOfOrNull(maxVideoHeight, detectedHeight, url.detectVideoHeight())
        val resolvedQualities = (
            availableQualities +
                detectedQualities +
                listOfNotNull(resolvedHeight?.let { SourceQuality(height = it) })
            ).normalizedSourceQualities()
        val detectedSubtitles = detectSubtitleTracks(manifestText, manifest?.url ?: url)
        val subtitleCandidates = (subtitles + detectedSubtitles.tracks).normalizedSubtitleTracks()
            .map { it.withSubtitleRequestHeaders(url, headers) }
        val validated = when {
            !validateSubtitles -> subtitleCandidates
            subtitleTrackMaterializer == null -> subtitleCandidates
            // An empty filtered set must not fall back to the original stream's credentials.
            else -> subtitleTrackMaterializer.prepareTracks(subtitleCandidates, emptyMap(), deferSubtitles)
        }
        return copy(
            // A standalone video playlist cannot resolve external audio or subtitle groups.
            url = variant?.url?.takeUnless { manifestText.orEmpty().requiresHlsMaster() } ?: url,
            selectedVideoHeight = variant?.height ?: selectedVideoHeight,
            maxVideoHeight = resolvedHeight,
            availableQualities = resolvedQualities,
            subtitles = validated,
            subtitleValidationFailed = validateSubtitles && subtitleCandidates.isNotEmpty() && validated.isEmpty(),
            embeddedSubtitles = (embeddedSubtitles + detectedSubtitles.embeddedSubtitles)
                .normalizedEmbeddedSubtitleTracks(),
            hasEmbeddedSubtitles = hasEmbeddedSubtitles ||
                detectedSubtitles.hasEmbeddedSubtitles ||
                detectedSubtitles.embeddedSubtitles.isNotEmpty(),
        )
    }

    private fun ResolvedVideoStream.detectSourceQualities(manifestText: String?): List<SourceQuality> {
        val urlHeight = url.detectVideoHeight()
        if (!looksLikeAdaptiveManifest()) {
            return listOfNotNull(urlHeight?.let { SourceQuality(height = it) })
        }
        val manifestQualities = manifestText?.detectSourceQualities()
        return (manifestQualities.orEmpty() + listOfNotNull(urlHeight?.let { SourceQuality(height = it) }))
            .normalizedSourceQualities()
    }

    private fun ResolvedVideoStream.detectSubtitleTracks(manifestText: String?, manifestUrl: String): SubtitleDetection {
        val directTrack = subtitleMetadataParser.directTrack(url)
        if (!looksLikeAdaptiveManifest() || manifestText == null) {
            return SubtitleDetection(
                tracks = listOfNotNull(directTrack).normalizedSubtitleTracks(),
                embeddedSubtitles = emptyList(),
                hasEmbeddedSubtitles = false,
            )
        }
        val hlsSubtitles = subtitleMetadataParser.extractHlsTracks(manifestText, manifestUrl)
        val dashEmbeddedSubtitles = if (manifestText.isDashManifestBody()) {
            subtitleMetadataParser.extractDashEmbeddedTracks(manifestText)
        } else {
            emptyList()
        }
        return SubtitleDetection(
            tracks = (
                listOfNotNull(directTrack) +
                    hlsSubtitles.tracks +
                    subtitleMetadataParser.extractTracks(manifestText, manifestUrl)
                ).normalizedSubtitleTracks(),
            embeddedSubtitles = (hlsSubtitles.embeddedSubtitles + dashEmbeddedSubtitles)
                .normalizedEmbeddedSubtitleTracks(),
            hasEmbeddedSubtitles = hlsSubtitles.hasEmbeddedSubtitles || dashEmbeddedSubtitles.isNotEmpty(),
        )
    }

    private data class Manifest(val url: String, val text: String)

    private fun String.requiresHlsMaster() = lineSequence().any {
        it.trimStart().startsWith("#EXT-X-MEDIA:", ignoreCase = true) ||
            it.trimStart().startsWith("#EXT-X-DEFINE:", ignoreCase = true)
    }

    private suspend fun ResolvedVideoStream.loadAdaptiveManifestOrNull(): Manifest? {
        if (!looksLikeAdaptiveManifest()) return null
        return runCatching {
            val request = Request.Builder()
                .url(url)
                .headers(headers.toOkHttpHeaders())
                .build()
            client.withCancellableResponse(request) { response ->
                if (response.code !in listOf(200, 206)) return@withCancellableResponse null
                if (response.body.source().request(2L * 1024 * 1024 + 1)) return@withCancellableResponse null
                Manifest(response.request.url.toString(), response.body.string())
            }
        }.onFailure { it.throwIfResolutionStopped() }.getOrNull()
    }

    private fun ResolvedVideoStream.looksLikeAdaptiveManifest(): Boolean {
        return url.looksLikeAdaptiveStreamUrl(mimeType)
    }
}
