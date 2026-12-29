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

/** The same resolver drives native playback and downloads. Browser work stays with the host. */
class ClientStreamResolver(
    client: OkHttpClient,
    private val siteDomainResolver: SiteDomainResolver? = null,
    private val browser: PlaybackBrowser? = null,
    cookieProvider: PlaybackCookieProvider = PlaybackCookieProvider { url ->
        url.toHttpUrlOrNull()?.let { client.cookieJar.loadForRequest(it) }
            ?.joinToString("; ") { "${it.name}=${it.value}" }
    },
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
        // Site reachability probes have their own HTTP semantics (including reachable 403).
        val resolveStartedNanos = System.nanoTime()
        val siteBaseUrls = siteDomainResolver?.orderedBaseUrlsFor(url) ?: listOf(DEFAULT_SITE_BASE_URL)
        val domainsReadyNanos = System.nanoTime()
        val policy = currentCoroutineContext()[HttpRequestPolicy] ?: PlaybackResolveRequestPolicy(
            // Other providers may recover through a site mirror or their browser player.
            // HTTP 403 alone is not proof of a provider-wide rate limit.
            stopOnForbidden = video.url.isAllohaIframeUrl(),
        )
        return withContext(Dispatchers.IO + policy) {
            suspend fun resolveStream(): ResolvedVideoStream {
                val stream = resolveInternal(video, preferredQuality, waitForRuntimeSubtitles, siteBaseUrls, screenHeightPx)
                // An interactive frame owns its media session. Never probe its HTML as a manifest.
                if (stream.isBrowserFrame) return stream
                val streamReadyNanos = System.nanoTime()
                val processed = streamPostProcessor.process(
                    stream, validateSubtitles = waitForRuntimeSubtitles || stream.runtimeMetadataResolved,
                    deferSubtitles = stream.provider == PlaybackProvider.Alloha &&
                        stream.runtimeMetadataResolved && stream.skipPlaybackProbe && policy is PlaybackResolveRequestPolicy,
                    // A native track selector reads the master itself, with its provider session active.
                    playbackHeight = if (!nativeTrackSelection && screenHeightPx != null) {
                        preferredQuality.playbackTargetHeight(screenHeightPx)
                    } else null,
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

    private suspend fun resolveInternal(
        video: VideoVariant,
        preferredQuality: PreferredQuality,
        waitForRuntimeSubtitles: Boolean,
        siteBaseUrls: List<String>,
        screenHeightPx: Int?,
    ): ResolvedVideoStream = withContext(Dispatchers.IO) {
        var lastFailure: Throwable? = null
        val attemptedSourceUrls = mutableSetOf<String>()
        for (siteBaseUrl in siteBaseUrls) {
            val request = if (siteDomainResolver == null) {
                video.playbackRequest(siteBaseUrl)
            } else {
                video.playbackRequest(siteBaseUrl, siteDomainResolver::isKnownSiteHost)
            }
            if (request == null) throw IOException("Invalid video URL")
            // Changing the site origin cannot repair an unchanged external iframe URL.
            if (!attemptedSourceUrls.add(request.url)) continue
            try {
                val stream = resolveInternalForBaseUrl(
                    video = video,
                    request = request,
                    siteBaseUrl = siteBaseUrl,
                    preferredQuality = preferredQuality,
                    waitForRuntimeSubtitles = waitForRuntimeSubtitles,
                    screenHeightPx = screenHeightPx,
                )
                if (!stream.isYummyFrame) siteDomainResolver?.markAvailable(siteBaseUrl)
                return@withContext stream
            } catch (throwable: Throwable) {
                throwable.throwIfResolutionStopped()
                lastFailure = throwable
                siteDomainResolver?.markUnavailable(siteBaseUrl)
            }
        }
        throw lastFailure ?: IOException("Could not select a working site domain")
    }

    private suspend fun resolveInternalForBaseUrl(
        video: VideoVariant,
        request: PlaybackRequest,
        siteBaseUrl: String,
        preferredQuality: PreferredQuality,
        waitForRuntimeSubtitles: Boolean,
        screenHeightPx: Int?,
    ): ResolvedVideoStream {
        val sourceUrl = request.url
        val route = request.route
        val providerQuality = preferredQuality.providerQuality(screenHeightPx)
        suspend fun page() = genericStreamResolver.resolve(sourceUrl, siteBaseUrl, preferredQuality, screenHeightPx)
        suspend fun discover() = browser?.discover(
            sourceUrl, siteBaseUrl, providerQuality,
            waitForRuntimeSubtitles = waitForRuntimeSubtitles || route == PlaybackRoute.Alloha,
        ) ?: page()
        return route.resolveAdaptively(
            browserAvailable = browser?.available == true,
            primary = {
                when (route) {
                    PlaybackRoute.Direct -> genericStreamResolver.directStream(sourceUrl, siteBaseUrl)
                    PlaybackRoute.Page -> page()
                    PlaybackRoute.YummyFrame -> {
                        val frame = resolveYummyFrame(sourceUrl)
                        if (browser != null) frame else page()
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
        val iframe = sourceUrl.toHttpUrlOrNull()
        if (iframe == null || !iframe.isHttps || iframe.host != "yummyplayer.me" || iframe.port != 443 ||
            iframe.username.isNotEmpty() || iframe.password.isNotEmpty() ||
            !YUMMY_EPISODE_PATH.matches(iframe.encodedPath)
        ) throw IOException("YummyPlayer: invalid episode URL")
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

fun maxOfOrNull(vararg values: Int?): Int? {
    return values.filterNotNull().maxOrNull()
}
