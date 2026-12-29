package me.yummydroid.app.data

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.currentCoroutineContext
import okhttp3.OkHttpClient
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** Both playback engines ask this runtime to resolve the selected episode.
 * A browser is a source of requests and metadata, not a second player UI.
 */
class BrowserStreamRuntime(
    private val host: PlaybackBrowserHost?,
    client: OkHttpClient,
    siteDomainResolver: SiteDomainResolver? = null,
    cookieProvider: PlaybackCookieProvider = PlaybackCookieProvider { url ->
        url.toHttpUrlOrNull()?.let { client.cookieJar.loadForRequest(it) }
            ?.joinToString("; ") { "${it.name}=${it.value}" }
    },
    subtitleTrackMaterializer: CapturedSubtitleCache? = null,
    nativeTrackSelection: Boolean = false,
) : PlaybackBrowser {
    private val baseUrl = { siteDomainResolver?.cachedOrDefaultBaseUrl() ?: DEFAULT_SITE_BASE_URL }
    private val resolver = ClientStreamResolver(
        client = client,
        siteDomainResolver = siteDomainResolver,
        browser = this,
        cookieProvider = cookieProvider,
        subtitleTrackMaterializer = subtitleTrackMaterializer,
        nativeTrackSelection = nativeTrackSelection,
    )
    private val playerMetadataInspector = PlayerMetadataInspector(
        subtitleMetadataParser = resolver.subtitleMetadataParser,
        playbackRequestHeaders = resolver.playbackRequestHeaders,
        fallbackSiteBaseUrl = baseUrl,
    )
    private val webViewStreamResolver = WebViewStreamResolver(
        host = host,
        providerStreamResolver = resolver.providerStreamResolver,
        subtitleMetadataParser = resolver.subtitleMetadataParser,
        capture = subtitleTrackMaterializer,
        playbackRequestHeaders = resolver.playbackRequestHeaders,
        playerMetadataInspector = playerMetadataInspector,
        fallbackSiteBaseUrl = baseUrl,
    )
    private val allohaBootstrapResolver = AllohaBootstrapResolver(host, client, playerMetadataInspector)

    suspend fun resolve(
        video: VideoVariant,
        preferredQuality: PreferredQuality = PreferredQuality.Auto,
        waitForRuntimeSubtitles: Boolean = true,
        screenHeightPx: Int? = null,
    ): ResolvedVideoStream = resolver.resolve(video, preferredQuality, waitForRuntimeSubtitles, screenHeightPx)

    override val available: Boolean get() = host != null

    override suspend fun discover(
        sourceUrl: String,
        siteBaseUrl: String,
        preferredQuality: PreferredQuality,
        waitForRuntimeSubtitles: Boolean,
    ): ResolvedVideoStream = webViewStreamResolver.resolve(
        sourceUrl, siteBaseUrl, preferredQuality, waitForRuntimeSubtitles,
    )

    override suspend fun bootstrapAlloha(
        sourceUrl: String,
        siteBaseUrl: String,
        preferredQuality: PreferredQuality,
    ): ResolvedVideoStream = allohaBootstrapResolver.resolve(sourceUrl, siteBaseUrl, preferredQuality)

    override suspend fun withSubtitlePreparation(block: suspend () -> ResolvedVideoStream): ResolvedVideoStream {
        val preparation = SubtitlePreparation(
            CoroutineScope(currentCoroutineContext()), resolver.providerStreamResolver::getResponse,
        )
        return withSubtitlePreparation(preparation, block)
    }

    override fun reportAllohaTimings(domainsMs: Long, streamMs: Long, postprocessMs: Long) {
        runCatching {
            host?.logTiming("domainsMs=$domainsMs streamMs=$streamMs postprocessMs=$postprocessMs")
        }
    }
}
