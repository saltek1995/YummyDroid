package me.yummydroid.app.data

import java.io.IOException
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.json.Json
import okhttp3.FormBody
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response

private const val MAX_PLAYER_METADATA_BYTES = 2L * 1024 * 1024

private fun Response.metadataBody(): String {
    val source = body.source()
    if (body.contentLength() > MAX_PLAYER_METADATA_BYTES || source.request(MAX_PLAYER_METADATA_BYTES + 1)) {
        throw IOException("Player metadata exceeds 2 MiB")
    }
    return body.string()
}

private fun Response.playerHttpFailure(detail: String): PlaybackHttpException =
    object : PlaybackHttpException(code, httpRetryAfterEpochMs(headers.toMultimap(), System.currentTimeMillis())) {
        override val message = detail
    }

private suspend fun OkHttpClient.requiredMetadata(
    request: Request,
    errorMessage: (Int) -> String,
): String = withCancellableResponse(request) { response ->
    if (!response.isSuccessful) throw response.playerHttpFailure(errorMessage(response.code))
    response.metadataBody().ifBlank { throw IOException(errorMessage(response.code)) }
}

// GenericStreamResolver
internal class GenericStreamResolver(
    private val client: OkHttpClient,
    private val playbackRequestHeaders: PlaybackRequestHeaders,
    private val subtitleMetadataParser: SubtitleMetadataParser,
) {
    suspend fun resolve(
        sourceUrl: String,
        siteBaseUrl: String,
        preferredQuality: PreferredQuality = PreferredQuality.Auto,
        screenHeightPx: Int? = null,
    ): ResolvedVideoStream {
        if (PlaybackUrlPolicy.isAdvertising(sourceUrl)) throw IOException("Advertising URL is not an episode")
        if (sourceUrl.mimeTypeFromUrl() != null) {
            return directStream(sourceUrl, siteBaseUrl)
        }

        val request = Request.Builder()
            .url(sourceUrl)
            .headers(playbackRequestHeaders.iframe(sourceUrl, siteBaseUrl).toOkHttpHeaders())
            .build()
        return client.withCancellableResponse(request) { response ->
            if (!response.isSuccessful) throw response.playerHttpFailure("Player returned HTTP ${response.code}")
            val pageUrl = response.request.url.toString()
            if (PlaybackUrlPolicy.isAdvertising(pageUrl)) throw IOException("Player redirected to advertising")
            val type = response.body.contentType()?.toString().playbackMimeType()
            if (type != null && type.startsWith("video/")) {
                return@withCancellableResponse directStream(sourceUrl, siteBaseUrl).copy(mimeType = type)
            }
            val body = response.metadataBody()
            manifestStream(sourceUrl, siteBaseUrl, body)?.let { return@withCancellableResponse it }
            body.selectPageMedia(pageUrl, preferredQuality, screenHeightPx) { script ->
                subtitleMetadataParser.extractTracks(script, pageUrl).map {
                    PageSubtitle(it.uri, it.label, it.language, it.mimeType)
                }
            }?.let { selection ->
                return@withCancellableResponse staticStream(pageUrl, siteBaseUrl, selection)
            }
            throw body.noPlayerStream("Generic: HLS/MP4/DASH stream was not found")
        }
    }

    private fun manifestStream(sourceUrl: String, siteBaseUrl: String, body: String): ResolvedVideoStream? {
        if (body.isHlsManifestBody()) return hlsManifestStream(sourceUrl, siteBaseUrl, body)
        if (!body.isDashManifestBody()) return null
        val tracks = subtitleMetadataParser.extractDashEmbeddedTracks(body)
        return directStream(sourceUrl, siteBaseUrl).copy(
            mimeType = "application/dash+xml",
            maxVideoHeight = body.detectVideoHeight(),
            availableQualities = body.detectSourceQualities(),
            embeddedSubtitles = tracks,
            hasEmbeddedSubtitles = tracks.isNotEmpty(),
        )
    }

    /** Only the ready player belonging to this episode and studio may supply a native stream. */
    internal suspend fun yummyEpisode(
        interactive: ResolvedVideoStream,
        siteBaseUrl: String,
        preference: PreferredQuality,
        screenHeightPx: Int?,
    ): ResolvedVideoStream? {
        val frame = interactive.url
        require(frame.isYummyEpisodeFrame())
        val page = frame.toHttpUrl()
        val audio = page.queryParameterValues("default_audio")
        if (audio.isEmpty()) {
            val stream = resolve(frame, siteBaseUrl, preference, screenHeightPx)
            return stream.takeIf { publicWebUri(it.url) != null && !it.isBrowserFrame &&
                (it.isHlsStream() || it.isDashStream() || it.mimeType == "video/mp4") }
        }
        val studio = audio.singleOrNull()?.takeIf { it.isNotBlank() } ?: return null
        val selection = YummySelection(page, frame, siteBaseUrl, studio)
        val sessionClient = client.newBuilder().followRedirects(false).followSslRedirects(false).build()
        val open = Request.Builder().url(page)
            .headers(playbackRequestHeaders.iframe(frame, siteBaseUrl).toOkHttpHeaders())
            .header("Cache-Control", "no-store")
            .build()
        val guest = sessionClient.requiredMetadata(open) { "YummyPlayer page returned HTTP $it" }.yummyGuestSession()
            ?: return selection.catalogueStream()
        return selection.guestStream(sessionClient, guest, interactive)
    }

    private class YummySelection(
        val page: HttpUrl,
        val frame: String,
        val siteBaseUrl: String,
        val studio: String,
    ) {
        val title = page.pathSegments[1]
        val episode = page.pathSegments[2]

        fun endpoint(path: String): HttpUrl = page.newBuilder().encodedPath(path).query(null).fragment(null).build()
    }

    private suspend fun YummySelection.guestStream(
        sessionClient: OkHttpClient,
        guest: String,
        interactive: ResolvedVideoStream,
    ): ResolvedVideoStream {
        val info = endpoint("/api/media/$title/episodes/$episode")
        val describe = Request.Builder().url(info)
            .headers(playbackRequestHeaders.playback(info.toString(), frame, siteBaseUrl).toOkHttpHeaders())
            .header("Accept", "application/json")
            .header("Cache-Control", "no-store")
            .header("X-Player-Token", guest)
            .build()
        val body = sessionClient.requiredMetadata(describe) { "YummyPlayer episode returned HTTP $it" }
        val metadata = body.yummyEpisodeMetadata(title, episode, studio) ?: return interactive
        val fallback = interactive.copy(
            availableQualities = metadata.qualities,
            maxVideoHeight = metadata.qualities.firstOrNull()?.height,
        )
        val media = metadata.manifest ?: return fallback
        val headers = playbackRequestHeaders.playback(media, frame, siteBaseUrl)
        val mpd = Request.Builder().url(media).headers(headers.toOkHttpHeaders()).build()
        val xml = sessionClient.requiredMetadata(mpd) { "YummyPlayer manifest returned HTTP $it" }
        val qualities = try {
            parseDashDocument(xml, metadata.audioRole).yummyVideoQualities()
        } catch (_: IOException) {
            return fallback
        }
        if (qualities.isEmpty()) return fallback
        val subtitles = subtitleMetadataParser.extractDashEmbeddedTracks(xml)
        return directStream(media, siteBaseUrl).copy(
            headers = headers,
            mimeType = "application/dash+xml",
            provider = PlaybackProvider.Yummy,
            providerAudioId = metadata.audioRole,
            availableQualities = qualities,
            maxVideoHeight = qualities.first().height,
            embeddedSubtitles = subtitles,
            hasEmbeddedSubtitles = subtitles.isNotEmpty(),
        )
    }

    private suspend fun YummySelection.catalogueStream(): ResolvedVideoStream? {
        val listing = endpoint("/api/v1/media/$title/episodes")
        val request = Request.Builder().url(listing)
            .headers(playbackRequestHeaders.playback(listing.toString(), frame, siteBaseUrl).toOkHttpHeaders())
            .header("Accept", "application/json")
            .build()
        val body = client.requiredMetadata(request) { "YummyPlayer catalogue returned HTTP $it" }
        val media = body.yummyEpisodeMedia(page, episode, studio) ?: return null
        return directStream(media, siteBaseUrl).copy(
            headers = playbackRequestHeaders.playback(media, frame, siteBaseUrl),
            providerAudioId = studio,
            provider = PlaybackProvider.Yummy,
        )
    }

    fun directStream(sourceUrl: String, siteBaseUrl: String): ResolvedVideoStream {
        return ResolvedVideoStream(
            url = sourceUrl,
            mimeType = sourceUrl.mimeTypeFromUrl(),
            headers = playbackRequestHeaders.playback(sourceUrl, sourceUrl, siteBaseUrl),
            maxVideoHeight = sourceUrl.detectVideoHeight(),
            availableQualities = sourceUrl.detectSourceQualities(),
            skipPlaybackProbe = true,
            subtitles = listOfNotNull(subtitleMetadataParser.directTrack(sourceUrl)).normalizedSubtitleTracks(),
        )
    }

    private fun hlsManifestStream(
        sourceUrl: String,
        siteBaseUrl: String,
        body: String,
    ): ResolvedVideoStream {
        val subtitles = subtitleMetadataParser.extractHlsTracks(body, sourceUrl)
        return ResolvedVideoStream(
            url = sourceUrl,
            mimeType = "application/x-mpegURL",
            headers = playbackRequestHeaders.playback(sourceUrl, sourceUrl, siteBaseUrl),
            maxVideoHeight = body.detectVideoHeight(),
            availableQualities = body.detectSourceQualities(),
            skipPlaybackProbe = true,
            subtitles = subtitles.tracks,
            embeddedSubtitles = subtitles.embeddedSubtitles,
            hasEmbeddedSubtitles = subtitles.hasEmbeddedSubtitles,
        )
    }

    private fun staticStream(
        sourceUrl: String,
        siteBaseUrl: String,
        selection: PageMediaSelection,
    ): ResolvedVideoStream {
        val selected = selection.selected
        val qualities = selection.availableQualities
        fun headers(url: String) = playbackRequestHeaders.playback(url, sourceUrl, siteBaseUrl)
        return ResolvedVideoStream(
            url = selected.url,
            mimeType = selected.mimeType,
            headers = headers(selected.url),
            maxVideoHeight = qualities.mapNotNull(SourceQuality::height).maxOrNull(),
            selectedVideoHeight = selected.height,
            availableQualities = qualities,
            skipPlaybackProbe = true,
            subtitles = selection.subtitles.map {
                ResolvedSubtitleTrack(it.url, it.label.ifBlank { it.url.subtitleLabelFromUrl() }, it.language, it.mimeType)
            }.normalizedSubtitleTracks(),
        )
    }
}

// ProviderStreamResolver
class ProviderStreamResolver(
    private val client: OkHttpClient,
    private val playbackRequestHeaders: PlaybackRequestHeaders,
    private val subtitleMetadataParser: SubtitleMetadataParser,
    private val fallbackSiteBaseUrl: () -> String,
    private val json: Json,
) {
    suspend fun resolveKodik(
        sourceUrl: String,
        siteBaseUrl: String,
        preferredQuality: PreferredQuality,
        screenHeightPx: Int? = null,
    ): ResolvedVideoStream {
        val html = getText(sourceUrl, playbackRequestHeaders.iframe(sourceUrl, siteBaseUrl))
        val params = html.kodikParams()
        val form = FormBody.Builder()
            .add("d", params.domain)
            .add("d_sign", params.domainSign)
            .add("pd", params.playerDomain)
            .add("pd_sign", params.playerDomainSign)
            .add("ref", params.referer)
            .add("ref_sign", params.refererSign)
            .add("bad_user", "false")
            .add("cdn_is_working", "true")
            .add("type", params.type)
            .add("hash", params.hash)
            .add("id", params.id)
            .build()
        val request = Request.Builder()
            .url(KODIK_FTOR_URL)
            .headers(playbackRequestHeaders.kodikApi(sourceUrl).toOkHttpHeaders())
            .post(form)
            .build()

        val body = client.requiredMetadata(request) { code -> "Kodik API returned HTTP $code" }
        val dto = json.decodeFromString<KodikFtorDto>(body)
        val stream = dto.bestStream(preferredQuality, screenHeightPx)
            ?: throw IOException("Kodik: HLS/MP4/DASH stream was not found")
        val selectedHeight = maxOfOrNull(stream.height, stream.url.detectVideoHeight())

        return ResolvedVideoStream(
            url = stream.url,
            mimeType = stream.mimeType ?: stream.url.mimeTypeFromUrl(),
            headers = playbackRequestHeaders.kodikPlayback(stream.url),
            maxVideoHeight = selectedHeight,
            availableQualities = (dto.availableQualities() + stream.url.detectSourceQualities())
                .normalizedSourceQualities(),
            selectedVideoHeight = selectedHeight,
            skipPlaybackProbe = true,
            subtitles = subtitleMetadataParser.extractTracks(body, sourceUrl),
        )
    }

    suspend fun resolveAksor(
        sourceUrl: String,
        siteBaseUrl: String,
        preferredQuality: PreferredQuality,
    ): ResolvedVideoStream {
        val videoId = sourceUrl.toHttpUrlOrNull()
            ?.pathSegments
            ?.lastOrNull { it.isNotBlank() }
            ?: throw IOException("Aksor: missing video id")
        val origin = sourceUrl.urlOrigin() ?: AKSOR_ORIGIN
        val apiUrl = origin.toHttpUrl().newBuilder()
            .addPathSegment("api")
            .addPathSegment("video")
            .addPathSegment(videoId)
            .build().toString()
        val video = getJson<AksorVideoDto>(
            url = apiUrl,
            headers = playbackRequestHeaders.aksorApi(sourceUrl),
            providerName = "Aksor",
        )
        val stream = video.bestStream(preferredQuality)
            ?: throw IOException("Aksor: stream is unavailable")
        val streamUrl = stream.url.normalizeAgainst(sourceUrl)
        val selectedHeight = maxOfOrNull(stream.height, streamUrl.detectVideoHeight())

        return ResolvedVideoStream(
            url = streamUrl,
            mimeType = streamUrl.mimeTypeFromUrl(),
            headers = playbackRequestHeaders.playback(streamUrl, sourceUrl, siteBaseUrl),
            maxVideoHeight = selectedHeight,
            availableQualities = (video.qualities.availableQualities() + streamUrl.detectSourceQualities())
                .normalizedSourceQualities(),
            selectedVideoHeight = selectedHeight,
            skipPlaybackProbe = true,
        )
    }

    suspend fun resolveSibnet(sourceUrl: String, siteBaseUrl: String): ResolvedVideoStream {
        val html = getText(sourceUrl, playbackRequestHeaders.iframe(sourceUrl, siteBaseUrl))
        val streamUrl = html.extractSibnetStreamUrl(sourceUrl)
            ?: html.pageStreamUrl(sourceUrl)
            ?: throw html.noPlayerStream("Sibnet: HLS/MP4/DASH stream was not found")

        return ResolvedVideoStream(
            url = streamUrl,
            mimeType = streamUrl.mimeTypeFromUrl(),
            headers = playbackRequestHeaders.playback(streamUrl, sourceUrl, siteBaseUrl),
            maxVideoHeight = streamUrl.detectVideoHeight(),
            skipPlaybackProbe = true,
        )
    }

    suspend fun resolveCvh(
        sourceUrl: String,
        video: VideoVariant,
        siteBaseUrl: String,
        preferredQuality: PreferredQuality,
    ): ResolvedVideoStream {
        val iframeUrl = sourceUrl.toHttpUrlOrNull()
            ?: throw IOException("CVH: invalid iframe URL")
        val titleId = iframeUrl.queryParameter("anime_id")?.takeIf { it.isNotBlank() }
            ?: throw IOException("CVH: anime_id was not found in iframe")
        val episode = iframeUrl.queryParameter("episode")?.toIntOrNull()
            ?: video.episode.toIntOrNull()
            ?: 1
        val season = iframeUrl.queryParameter("season")?.toIntOrNull()
        val priorityVoices = buildCvhVoiceCandidates(iframeUrl, video)

        val playlistUrl = CVH_PLAYLIST_URL.newBuilder()
            .addQueryParameter("pub", CVH_PUBLISHER_ID)
            .addQueryParameter("id", titleId)
            .addQueryParameter("aggr", CVH_AGGREGATOR)
            .build()
            .toString()
        val playlist = getJson<CvhPlaylistDto>(
            url = playlistUrl,
            headers = playbackRequestHeaders.cvhApi(sourceUrl),
            providerName = "CVH",
        )
        val selectedVideo = playlist.items.selectCvhItem(
            season = season,
            episode = episode,
            priorityVoices = priorityVoices,
        ) ?: throw IOException(
            "CVH: voice is unavailable for episode $episode: ${priorityVoices.firstOrNull().orEmpty()}",
        )

        val vkId = selectedVideo.vkId.takeIf { it.isNotBlank() }
            ?: throw IOException("CVH: episode has no vkId")
        val videoUrl = "$CVH_VIDEO_URL/$vkId"
        val cvhVideo = getJson<CvhVideoDto>(
            url = videoUrl,
            headers = playbackRequestHeaders.cvhApi(sourceUrl),
            providerName = "CVH",
        )
        val source = cvhVideo.sources?.bestStream(preferredQuality)
            ?: throw IOException("CVH: HLS/DASH/MP4 stream was not found")

        val selectedHeight = maxOfOrNull(source.height, source.url.detectVideoHeight())
        return ResolvedVideoStream(
            url = source.url,
            mimeType = source.mimeType,
            headers = playbackRequestHeaders.cvhPlayback(source.url, sourceUrl, siteBaseUrl),
            alternatives = cvhVideo.sources.alternativesFor(source, preferredQuality).map { alternative ->
                PlaybackStreamAlternative(alternative.url, alternative.mimeType,
                    playbackRequestHeaders.cvhPlayback(alternative.url, sourceUrl, siteBaseUrl), alternative.height)
            },
            maxVideoHeight = selectedHeight,
            availableQualities = (cvhVideo.sources.availableQualities() + source.url.detectSourceQualities())
                .normalizedSourceQualities(),
            selectedVideoHeight = selectedHeight,
            skipPlaybackProbe = true,
        )
    }

    suspend fun getResponse(url: String, headers: Map<String, String>): HttpResponseSnapshot {
        return client.readResponseSnapshot(url, headers)
    }

    private suspend fun getText(url: String, headers: Map<String, String>): String {
        return readRequiredResponseBody(url, headers) { code -> "Player returned HTTP $code" }
    }

    private suspend inline fun <reified T> getJson(
        url: String,
        headers: Map<String, String>,
        providerName: String,
    ): T {
        val body = readRequiredResponseBody(url, headers) { code -> "$providerName API returned HTTP $code" }
        return json.decodeFromString(body)
    }

    private suspend fun readRequiredResponseBody(
        url: String,
        headers: Map<String, String>,
        errorMessage: (Int) -> String,
    ): String {
        val request = Request.Builder().url(url).headers(headers.toOkHttpHeaders()).build()
        return client.requiredMetadata(request, errorMessage)
    }

    private fun String.extractSibnetStreamUrl(baseUrl: String): String? {
        val normalized = replace("\\/", "/")
            .replace("&amp;", "&")
            .replace("\\u0026", "&")
        return SIBNET_PLAYER_SOURCE_REGEX
            .find(normalized)
            ?.groupValues
            ?.getOrNull(1)
            ?.trim('"', '\'', ' ', '\\')
            ?.normalizeAgainst(baseUrl)
            ?.takeIf { it.isCapturedPlaybackUrl() }
    }

    private fun String.normalizeAgainst(baseUrl: String): String {
        return normalizeVideoUrlAgainstBase(baseUrl, fallbackSiteBaseUrl())
    }

    private companion object {
        const val CVH_PUBLISHER_ID = "745"
        const val CVH_AGGREGATOR = "mali"
        const val CVH_VIDEO_URL = "https://plapi.cdnvideohub.com/api/v1/player/sv/video"
        val CVH_PLAYLIST_URL = "https://plapi.cdnvideohub.com/api/v1/player/sv/playlist".toHttpUrl()
        const val KODIK_FTOR_URL = "https://kodikplayer.com/ftor"
        const val AKSOR_ORIGIN = "https://player.aksor.tv"
        val SIBNET_PLAYER_SOURCE_REGEX = Regex(
            """src\s*:\s*["']([^"']+\.(?:m3u8|mp4|mpd)(?:\?[^"']*)?)["']""",
            RegexOption.IGNORE_CASE,
        )
    }
}
