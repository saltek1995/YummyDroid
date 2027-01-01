package me.yummydroid.app.data

import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient

internal fun Throwable.throwIfResolutionStopped() {
    throwIfCancellation()
    if (this is DownloadSourceCoolingDown || this is SourceHttpRestricted || this is ProviderVideoUnavailable) throw this
}

// VideoResolverConfiguration
val VIDEO_RESOLVER_JSON = Json {
    ignoreUnknownKeys = true
    coerceInputValues = true
}

/** Only pages requiring a live browser need a platform adapter. */
interface PlaybackBrowser {
    val available: Boolean
    suspend fun discover(
        sourceUrl: String,
        siteBaseUrl: String,
        preferredQuality: PreferredQuality,
        waitForRuntimeSubtitles: Boolean,
    ): ResolvedVideoStream

    suspend fun bootstrapAlloha(
        sourceUrl: String,
        siteBaseUrl: String,
        preferredQuality: PreferredQuality,
    ): ResolvedVideoStream

    suspend fun withSubtitlePreparation(block: suspend () -> ResolvedVideoStream): ResolvedVideoStream
    fun reportAllohaTimings(domainsMs: Long, streamMs: Long, postprocessMs: Long)
}

/** Resolve one episode without a browser or host-side subtitle cache. No site reachability probes. */
suspend fun resolveClientStream(
    video: VideoVariant,
    preferredQuality: PreferredQuality,
    client: OkHttpClient,
    screenHeightPx: Int? = null,
): ResolvedVideoStream = ClientStreamResolver(client, screenHeightPx = screenHeightPx).resolve(video, preferredQuality)

internal fun OkHttpClient.playbackCookieProvider() = PlaybackCookieProvider { url ->
    url.toHttpUrlOrNull()?.let { cookieJar.loadForRequest(it) }
        ?.joinToString("; ") { "${it.name}=${it.value}" }
}

/** The same resolver drives native playback and downloads. Browser work stays with the host. */
class ClientStreamResolver(
    client: OkHttpClient,
    private val siteDomainResolver: SiteDomainResolver? = null,
    private val browser: PlaybackBrowser? = null,
    cookieProvider: PlaybackCookieProvider = client.playbackCookieProvider(),
    subtitleTrackMaterializer: PlaybackSubtitleMaterializer? = null,
    private val nativeTrackSelection: Boolean = false,
    private val screenHeightPx: Int? = null,
) {
    private val fallbackSiteBaseUrl = { siteDomainResolver?.cachedOrDefaultBaseUrl() ?: DEFAULT_SITE_BASE_URL }
    val subtitleMetadataParser = SubtitleMetadataParser(fallbackSiteBaseUrl, VIDEO_RESOLVER_JSON)
    val playbackRequestHeaders = PlaybackRequestHeaders(fallbackSiteBaseUrl, cookieProvider)
    val providerStreamResolver = ProviderStreamResolver(
        client, playbackRequestHeaders, subtitleMetadataParser, fallbackSiteBaseUrl, VIDEO_RESOLVER_JSON,
    )
    private val genericStreamResolver = GenericStreamResolver(client, playbackRequestHeaders, subtitleMetadataParser)
    private val streamPostProcessor = ResolvedStreamPostProcessor(client, subtitleMetadataParser, subtitleTrackMaterializer)

    suspend fun resolve(
        video: VideoVariant,
        preferredQuality: PreferredQuality = PreferredQuality.Auto,
        waitForRuntimeSubtitles: Boolean = true,
        screenHeightPx: Int? = this.screenHeightPx,
    ): ResolvedVideoStream {
        if (video.isExternalVideo) throw IOException("${video.externalVideoService} videos open externally")
        val url = video.url.trim().let { if (it.startsWith("//")) "https:$it" else it }
        val resolveStartedNanos = System.nanoTime()
        val siteBaseUrl = siteBaseUrlFor(url)
        val domainsReadyNanos = System.nanoTime()
        val policy = currentCoroutineContext()[HttpRequestPolicy] ?: PlaybackResolveRequestPolicy(
            // HTTP 403 alone is not proof of a provider-wide rate limit.
            stopOnForbidden = video.url.isAllohaIframeUrl(),
        )
        if (policy is DownloadSourceRequestPolicy && video.isPlaybackOnlySource) throw UnsupportedDownloadFormat()
        val preferences = StreamPreferences(preferredQuality, waitForRuntimeSubtitles, screenHeightPx)
        return withContext(Dispatchers.IO + policy) {
            suspend fun resolveStream(): ResolvedVideoStream {
                val stream = resolveInternal(video, siteBaseUrl, preferences)
                // An interactive frame owns its media session. Never probe its HTML as a manifest.
                if (stream.isBrowserFrame) return stream
                val streamReadyNanos = System.nanoTime()
                val processed = streamPostProcessor.process(
                    stream,
                    validateSubtitles = preferences.validateSubtitles(stream, video, policy),
                    deferSubtitles = stream.deferSubtitles(policy),
                    // A native track selector reads the master itself, with its provider session active.
                    playbackHeight = if (nativeTrackSelection) null else preferences.playbackHeight,
                )
                policy.beforeRequest() // A queued WebView success must not overtake a restriction.
                if (video.url.isAllohaIframeUrl()) {
                    browser?.reportAllohaTimings(
                        (domainsReadyNanos - resolveStartedNanos) / 1_000_000,
                        (streamReadyNanos - domainsReadyNanos) / 1_000_000,
                        (System.nanoTime() - streamReadyNanos) / 1_000_000,
                    )
                }
                return processed.copy(provider = video.playbackProvider())
            }
            if (browser != null && video.url.isAllohaIframeUrl() && policy is PlaybackResolveRequestPolicy) {
                browser.withSubtitlePreparation(::resolveStream)
            } else resolveStream()
        }
    }

    private fun siteBaseUrlFor(url: String): String {
        val source = url.toHttpUrlOrNull() ?: return fallbackSiteBaseUrl()
        if (siteDomainResolver?.isKnownSiteHost(source.host) != true) return fallbackSiteBaseUrl()
        return source.toString().urlOrigin() ?: throw IOException("Invalid video origin")
    }

    private class StreamPreferences(
        val quality: PreferredQuality,
        val waitForRuntimeSubtitles: Boolean,
        val screenHeightPx: Int?,
    ) {
        val playbackHeight: Int? get() = screenHeightPx?.let { quality.playbackTargetHeight(it) }

        fun validateSubtitles(stream: ResolvedVideoStream, video: VideoVariant, policy: HttpRequestPolicy): Boolean =
            (waitForRuntimeSubtitles || stream.runtimeMetadataResolved) &&
                !(policy is DownloadSourceRequestPolicy && video.playbackProvider() == PlaybackProvider.Alloha)
    }

    private fun ResolvedVideoStream.deferSubtitles(policy: HttpRequestPolicy): Boolean =
        provider == PlaybackProvider.Alloha && runtimeMetadataResolved && skipPlaybackProbe &&
            policy is PlaybackResolveRequestPolicy

    private suspend fun resolveInternal(
        video: VideoVariant,
        siteBaseUrl: String,
        preferences: StreamPreferences,
    ): ResolvedVideoStream {
        val request = if (siteDomainResolver == null) video.playbackRequest(siteBaseUrl)
            else video.playbackRequest(siteBaseUrl, siteDomainResolver::isKnownSiteHost)
        if (request == null) throw IOException("Invalid video URL")
        val sourceUrl = request.url
        val route = request.route
        val preferredQuality = preferences.quality
        val screenHeightPx = preferences.screenHeightPx
        val providerQuality = preferredQuality.providerQuality(screenHeightPx)
        suspend fun page() = genericStreamResolver.resolve(sourceUrl, siteBaseUrl, preferredQuality, screenHeightPx)
        suspend fun discover() = browser?.discover(
            sourceUrl, siteBaseUrl, providerQuality,
            waitForRuntimeSubtitles = preferences.waitForRuntimeSubtitles || route == PlaybackRoute.Alloha,
        ) ?: page()
        return route.resolveAdaptively(
            browserAvailable = browser?.available == true,
            primary = {
                when (route) {
                    PlaybackRoute.Direct -> genericStreamResolver.directStream(sourceUrl, siteBaseUrl)
                    PlaybackRoute.Page -> page()
                    PlaybackRoute.YummyFrame -> {
                        val frame = resolveYummyFrame(sourceUrl)
                        val resolved = try {
                            genericStreamResolver.yummyEpisode(frame, siteBaseUrl, preferredQuality, screenHeightPx)
                        } catch (failure: PlayerLayoutChanged) {
                            if (browser == null) throw failure
                            null
                        } ?: frame
                        if (resolved.isBrowserFrame && browser == null) {
                            throw PlayerLayoutChanged("YummyPlayer: no direct media for the selected episode")
                        }
                        resolved
                    }
                    PlaybackRoute.Vk -> discover()
                    PlaybackRoute.Cvh -> providerStreamResolver.resolveCvh(sourceUrl, video, siteBaseUrl, providerQuality)
                    PlaybackRoute.Alloha -> browser?.bootstrapAlloha(sourceUrl, siteBaseUrl, providerQuality) ?: page()
                    PlaybackRoute.Kodik -> providerStreamResolver.resolveKodik(sourceUrl, siteBaseUrl, preferredQuality, screenHeightPx)
                    PlaybackRoute.Aksor -> providerStreamResolver.resolveAksor(sourceUrl, siteBaseUrl, providerQuality)
                    PlaybackRoute.Sibnet -> providerStreamResolver.resolveSibnet(sourceUrl, siteBaseUrl)
                }
            },
            discover = ::discover,
        )
    }

    private fun resolveYummyFrame(sourceUrl: String): ResolvedVideoStream {
        if (!sourceUrl.isYummyEpisodeFrame()) throw IOException("YummyPlayer: invalid episode URL")
        val iframe = checkNotNull(sourceUrl.toHttpUrlOrNull())
        return ResolvedVideoStream(
            url = iframe.toString(),
            mimeType = "text/html",
            headers = playbackRequestHeaders.iframe(iframe.toString()),
            provider = PlaybackProvider.Yummy,
            skipPlaybackProbe = true,
            runtimeMetadataResolved = true,
        )
    }
}

fun String.subtitleLabelFromUrl(): String {
    val path = toHttpUrlOrNull()?.pathSegments?.lastOrNull { it.isNotBlank() }
        ?: substringBefore('?').substringBefore('#').substringAfterLast('/')
    return path
        .substringBeforeLast('.', path)
        .replace('_', ' ')
        .replace('-', ' ')
        .trim()
        .takeIf { it.isNotBlank() }
        ?: "Subtitles"
}

private val YUMMY_EPISODE_PATH = Regex("""/player/[0-9]+/[0-9]+(?:[.,][0-9]+)?/?""")

internal fun String.isYummyEpisodeFrame(): Boolean {
    val iframe = (if (startsWith("//")) "https:$this" else this).toHttpUrlOrNull() ?: return false
    return iframe.isHttps && iframe.host == "yummyplayer.me" && iframe.port == 443 &&
        iframe.username.isEmpty() && iframe.password.isEmpty() && YUMMY_EPISODE_PATH.matches(iframe.encodedPath)
}

fun maxOfOrNull(vararg values: Int?): Int? {
    return values.filterNotNull().maxOrNull()
}
