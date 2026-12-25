package me.yummydroid.app.data

import android.annotation.SuppressLint
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.View
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.core.net.toUri
import androidx.webkit.ScriptHandler
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import java.io.ByteArrayInputStream
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

// WebViewStreamResolver
internal class WebViewStreamResolver(
    context: Context?,
    private val providerStreamResolver: ProviderStreamResolver,
    private val subtitleMetadataParser: SubtitleMetadataParser,
    private val subtitleTrackMaterializer: SubtitleTrackMaterializer,
    private val playbackRequestHeaders: PlaybackRequestHeaders,
    private val playerMetadataInspector: PlayerMetadataInspector,
    private val fallbackSiteBaseUrl: () -> String,
) {
    private val appContext = context?.applicationContext

    suspend fun resolve(
        sourceUrl: String,
        siteBaseUrl: String,
        preferredQuality: PreferredQuality,
        waitForRuntimeSubtitles: Boolean,
    ): ResolvedVideoStream = withContext(Dispatchers.Main) {
        val context = appContext ?: throw IOException("Context is required for JS stream capture")
        suspendCancellableCoroutine { continuation ->
            WebViewCaptureSession(
                context = context,
                sourceUrl = sourceUrl,
                siteBaseUrl = siteBaseUrl,
                preferredQuality = preferredQuality,
                waitForRuntimeSubtitles = waitForRuntimeSubtitles,
                providerStreamResolver = providerStreamResolver,
                subtitleMetadataParser = subtitleMetadataParser,
                subtitleTrackMaterializer = subtitleTrackMaterializer,
                playbackRequestHeaders = playbackRequestHeaders,
                playerMetadataInspector = playerMetadataInspector,
                fallbackSiteBaseUrl = fallbackSiteBaseUrl,
                continuation = continuation,
            ).start()
        }
    }
}

private class WebViewCaptureSession(
    context: Context,
    private val sourceUrl: String,
    private val siteBaseUrl: String,
    private val preferredQuality: PreferredQuality,
    private val waitForRuntimeSubtitles: Boolean,
    private val providerStreamResolver: ProviderStreamResolver,
    private val subtitleMetadataParser: SubtitleMetadataParser,
    private val subtitleTrackMaterializer: SubtitleTrackMaterializer,
    private val playbackRequestHeaders: PlaybackRequestHeaders,
    private val playerMetadataInspector: PlayerMetadataInspector,
    private val fallbackSiteBaseUrl: () -> String,
    private val continuation: CancellableContinuation<ResolvedVideoStream>,
) {
    private val startedAtUptimeMs = SystemClock.uptimeMillis()
    private val discoveryTimings = linkedMapOf<String, Long>()
    private val handler = Handler(Looper.getMainLooper())
    private val webView = WebView(context)
    private var rendererGone = false
    private val capturedRequestHeaders = ConcurrentHashMap<String, Map<String, String>>()
    private val capturedSubtitleTracks = linkedSetOf<ResolvedSubtitleTrack>()
    private val knownSubtitleUrls = ConcurrentHashMap.newKeySet<String>()
    private val knownPlaybackUrls = ConcurrentHashMap.newKeySet<String>()
    private val capturedEmbeddedSubtitleTracks = linkedSetOf<ResolvedEmbeddedSubtitleTrack>()
    private val isAllohaIframe = sourceUrl.isAllohaIframeUrl()
    private val isVkIframe = sourceUrl.toUri().path.equals("/iframeVK.html", ignoreCase = true)
    private val isCvhIframe = sourceUrl.toUri().path.orEmpty().contains("iframeCVH", ignoreCase = true)

    private val termination = WebViewSessionTermination(continuation.context)
    private val subtitleCacheGeneration = SubtitleCacheAccess.generation()
    private var capturedPlayback: CapturedPlayback? = null
    private var capturedHasEmbeddedSubtitles = false
    private var discoveryVersion = 0
    private val discoveryWindow = WebViewDiscoveryWindow()
    private val documentScripts = mutableListOf<ScriptHandler>()
    private var handoffPending = false
    private var handoffCaptured = false
    private val captureNonce = java.util.UUID.randomUUID().toString()
    private val allohaSessionCapture = AllohaSessionCapture(sourceUrl, captureNonce)

    fun start() {
        markDiscoveryStage("webViewCreated")
        registerCancellationCleanup()
        if (!canStart()) return

        runCatching(::configureAndLoadWebView).onFailure { failure ->
            finish(Result.failure(failure))
        }
    }

    private fun registerCancellationCleanup() {
        continuation.invokeOnCancellation {
            if (termination.tryTerminate()) handler.post(::cleanupAfterTermination)
        }
    }

    private fun canStart(): Boolean = continuation.isActive && !termination.isTerminated

    private fun configureAndLoadWebView() {
        // Only Alloha installs a document script. Other frames need no JavaScript interface.
        if (isAllohaIframe) installJavascriptBridge()
        CookieManager.getInstance().setAcceptCookie(true)
        CookieManager.getInstance().setAcceptThirdPartyCookies(webView, true)
        configureWebViewSettings()
        configureVkViewport()
        muteEmbeddedAudioIfSupported()
        installDocumentStartScript()
        installRequestInterceptor()
        handler.postDelayed({ finishWithCapturedPlaybackOrFailure(deadlineReached = true) }, STREAM_WEBVIEW_RESOLVE_TIMEOUT_MS)
        loadPlayerFrame()
        markDiscoveryStage("loadRequested")
    }

    @SuppressLint("SetJavaScriptEnabled") // The embedded provider loads its playback manifest via JavaScript.
    private fun configureWebViewSettings() {
        PlayerWebPolicy.configure(webView)
        webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            // VK discovery only needs the manifest; audible autoplay belongs to the native player.
            mediaPlaybackRequiresUserGesture = isVkIframe
            mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
            if (!isAllohaIframe) userAgentString = BROWSER_USER_AGENT
            loadsImagesAutomatically = isVkIframe
            blockNetworkImage = !isVkIframe
        }
    }

    private fun configureVkViewport() {
        // VK's embedded player uses viewport/preview readiness before loading
        // its manifest. An unattached discovery WebView otherwise has 0x0 bounds.
        if (!isVkIframe) return
        webView.measure(
            View.MeasureSpec.makeMeasureSpec(1280, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(720, View.MeasureSpec.EXACTLY),
        )
        webView.layout(0, 0, 1280, 720)
    }

    private fun muteEmbeddedAudioIfSupported() {
        if (WebViewFeature.isFeatureSupported(WebViewFeature.MUTE_AUDIO)) {
            WebViewCompat.setAudioMuted(webView, true)
        }
    }

    private fun installJavascriptBridge() {
        webView.addJavascriptInterface(
            object {
                @JavascriptInterface
                fun captureResponse(rawUrl: String?, contentType: String?, rawBody: String?) {
                    captureJavascriptResponse(rawUrl, contentType, rawBody)
                }

                @JavascriptInterface
                fun handoffSession(raw: String?) {
                    if (!isAllohaIframe || termination.isTerminated || raw == null) return
                    val page = runCatching { (VIDEO_RESOLVER_JSON.parseToJsonElement(raw) as? JsonObject)
                        ?.get("pageUrl")?.let { (it as? JsonPrimitive)?.contentOrNull } }.getOrNull()
                    val nonce = runCatching { (VIDEO_RESOLVER_JSON.parseToJsonElement(raw) as? JsonObject)
                        ?.get("captureNonce")?.let { (it as? JsonPrimitive)?.contentOrNull } }.getOrNull()
                    if (page != sourceUrl || nonce != captureNonce) return
                    allohaSessionCapture.record(raw)
                    handler.post {
                        if (handoffPending && !termination.isTerminated) {
                            handoffCaptured = true
                            markDiscoveryStage("handoffReceived")
                            finishWithCapturedPlaybackOrFailure()
                        }
                    }
                }

                @JavascriptInterface
                fun captureSession(raw: String?) {
                    if (!isAllohaIframe || termination.isTerminated || raw == null) return
                    if (allohaSessionCapture.record(raw)) handler.post { onSessionReadinessChanged() }
                }
            },
            STREAM_WEBVIEW_DISCOVERY_BRIDGE_NAME,
        )
    }

    private fun captureJavascriptResponse(
        rawUrl: String?,
        contentType: String?,
        rawBody: String?,
    ) {
        if (termination.isTerminated) return
        val url = rawUrl
            ?.takeIf { it.isNotBlank() }
            ?.normalizeAgainst(sourceUrl)
            ?: return
        if (isBlockedRequest(url)) return
        val body = rawBody?.takeIf { it.isNotBlank() } ?: return
        if (
            !playerMetadataInspector.isInspectableUrl(url) &&
            !subtitleMetadataParser.isResolvableCandidate(url) &&
            !body.looksLikePlayerMetadataBody()
        ) {
            return
        }

        val playbackHeaders = playbackRequestHeaders.forwardedPlayback(
            sourceHeaders = capturedRequestHeaders[url].orEmpty(),
            streamUrl = url,
            sourceUrl = sourceUrl,
            siteBaseUrl = siteBaseUrl,
        )
        val metadataCapture = runCatching {
            playerMetadataInspector.inspect(
                document = PlayerMetadataDocument(url, body, playbackHeaders),
                sourceUrl = sourceUrl,
                siteBaseUrl = siteBaseUrl,
                preferredQuality = preferredQuality,
            )
        }.getOrNull()
        val capturedSubtitle = runCatching {
            subtitleTrackMaterializer.materializeCapturedBody(
                url = url,
                contentType = contentType,
                body = body,
                cacheGeneration = subtitleCacheGeneration,
            )
        }.getOrNull()

        handler.post {
            metadataCapture?.playback?.let(::capturePlayback)
            captureSubtitleTracks(metadataCapture?.subtitles.orEmpty() + listOfNotNull(capturedSubtitle))
            metadataCapture?.let { capture ->
                captureEmbeddedSubtitleTracks(
                    tracks = capture.embeddedSubtitles,
                    hasEmbeddedSubtitles = capture.hasEmbeddedSubtitles,
                )
            }
        }
    }

    private fun installDocumentStartScript() {
        if (!isAllohaIframe) return
        if (WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
            val origins = setOf(runtimeDocumentStartOriginRule(sourceUrl))
            documentScripts += WebViewCompat.addDocumentStartJavaScript(
                webView, "window.__yummyCaptureNonce = ${JsonPrimitive(captureNonce)};" +
                    "window.__yummyExpectedProviderPage = ${JsonPrimitive(sourceUrl)};" +
                    "window.__yummyExpectedParentOrigin = ${JsonPrimitive(siteBaseUrl.urlOrigin().orEmpty())};\n" + ALLOHA_SESSION_CAPTURE_SCRIPT,
                origins,
            )
            documentScripts += WebViewCompat.addDocumentStartJavaScript(webView, STREAM_PLAYER_DISCOVERY_BRIDGE_SCRIPT, origins)
            preferredQuality.height?.let { height ->
                documentScripts += WebViewCompat.addDocumentStartJavaScript(webView, allohaPreferredQualityScript(height), origins)
            }
        } else {
            throw IOException("WebView document-start script is not supported for runtime player discovery.")
        }
    }

    private fun installRequestInterceptor() {
        webView.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) =
                PlayerWebPolicy.blockNavigation(request)

            override fun onRenderProcessGone(view: WebView?, detail: RenderProcessGoneDetail?): Boolean {
                rendererGone = true
                finish(Result.failure(IOException("Player browser renderer stopped")))
                return true
            }

            override fun shouldInterceptRequest(
                view: WebView?,
                request: WebResourceRequest?,
            ): WebResourceResponse? {
                return interceptRequest(request)
            }

            override fun onReceivedHttpError(view: WebView?, request: WebResourceRequest?, errorResponse: WebResourceResponse?) {
                val url = request?.url?.toString().orEmpty()
                if (isBlockedRequest(url)) return
                val policy = continuation.context[HttpRequestPolicy] ?: return
                // Subtitle playlists also end in .m3u8; they are not the video source.
                if (policy is PlaybackResolveRequestPolicy && isOptionalSubtitleRequest(url)) {
                    try {
                        policy.subtitlePolicy().onResponse(errorResponse?.statusCode ?: return)
                    } catch (_: SourceHttpRestricted) {
                        // Stop optional subtitle work without invalidating the captured video.
                    }
                    return
                }
                if (url != sourceUrl && !url.isCapturedPlaybackUrl()) return
                try {
                    policy.onResponse(errorResponse?.statusCode ?: return)
                } catch (failure: DownloadSourceCoolingDown) {
                    finish(Result.failure(failure))
                } catch (failure: SourceHttpRestricted) {
                    finish(Result.failure(failure))
                }
            }
        }
    }

    private fun isBlockedRequest(url: String): Boolean =
        PlayerWebPolicy.isAdvertising(url) || (isAllohaIframe && isAllohaAdvertisingRequest(url, sourceUrl))

    private fun interceptRequest(request: WebResourceRequest?): WebResourceResponse? {
        if (termination.isTerminated) return emptyInterceptedResponse()
        if (isBlockedRequest(request?.url?.toString().orEmpty())) {
            return WebResourceResponse("text/plain", "UTF-8", 410, "Gone", emptyMap(), ByteArrayInputStream(ByteArray(0)))
        }
        return try {
            continuation.context[HttpRequestPolicy]?.beforeRequest()
            interceptActiveRequest(request)
        } catch (failure: DownloadSourceCoolingDown) {
            handler.post { finish(Result.failure(failure)) }
            emptyInterceptedResponse()
        } catch (failure: SourceHttpRestricted) {
            handler.post { finish(Result.failure(failure)) }
            emptyInterceptedResponse()
        } catch (failure: Exception) {
            // WebView callbacks run outside the resolving coroutine. An invalid provider
            // response must fail that resolution rather than escape on a browser thread.
            handler.post { finish(Result.failure(IOException("Could not read player response", failure))) }
            emptyInterceptedResponse()
        }
    }

    private fun emptyInterceptedResponse() = WebResourceResponse("text/plain", "UTF-8", ByteArrayInputStream(ByteArray(0)))

    private fun interceptActiveRequest(request: WebResourceRequest?): WebResourceResponse? {
        val url = request?.url?.toString().orEmpty()
        val method = request?.method.orEmpty()
        val requestHeaders = request?.requestHeaders.orEmpty()
        if (isAllohaIframe) allohaSessionCapture.observeProviderRequest(url, requestHeaders)
        return if (method.equals("GET", ignoreCase = true)) {
            interceptGetRequest(url, requestHeaders)
        } else {
            captureForwardedHeadersIfNeeded(url, requestHeaders)
            null
        }
    }

    private fun interceptGetRequest(
        url: String,
        requestHeaders: Map<String, String>,
    ): WebResourceResponse? {
        val sessionChanged = isAllohaIframe && allohaSessionCapture.observeRequest(url, requestHeaders)
        val playbackHeaders = forwardedPlaybackHeaders(url, requestHeaders)
        capturedRequestHeaders[url] = playbackHeaders
        captureAllohaPlaybackHeaders(url, playbackHeaders)
        // Apply the matching media headers before a ready session can complete.
        if (sessionChanged) handler.post { onSessionReadinessChanged() }
        val potentialSubtitle = if (isOptionalSubtitleRequest(url)) {
            subtitleMetadataParser.potentialTrack(url) ?: ResolvedSubtitleTrack(url)
        } else null
        if (potentialSubtitle != null && !potentialSubtitle.uri.isHlsPlaylistUrl()) {
            return interceptDirectSubtitle(url, playbackHeaders)
        }
        potentialSubtitle?.let { track ->
            capturePotentialSubtitleTrack(track, playbackHeaders)
            // Already materialized for native playback. Do not fetch/inspect this playlist again.
            return emptyInterceptedResponse()
        }
        return interceptInspectablePlayerMetadata(url, playbackHeaders)
            ?: capturePlaybackRequest(url, playbackHeaders)
    }

    private fun captureAllohaPlaybackHeaders(
        url: String,
        playbackHeaders: Map<String, String>,
    ) {
        if (!isAllohaIframe || !url.isCapturedPlaybackUrl()) return
        handler.post {
            val playback = capturedPlayback ?: return@post
            if (playback.url != url && url !in playback.fallbackUrls) return@post
            capturedPlayback = playback.withHeadersFor(url, playbackHeaders)
            onSessionReadinessChanged()
        }
    }

    private fun forwardedPlaybackHeaders(
        url: String,
        requestHeaders: Map<String, String>,
    ): Map<String, String> {
        return playbackRequestHeaders.forwardedPlayback(
            sourceHeaders = requestHeaders,
            streamUrl = url,
            sourceUrl = sourceUrl,
            siteBaseUrl = siteBaseUrl,
        )
    }

    private fun capturePotentialSubtitleTrack(
        track: ResolvedSubtitleTrack,
        playbackHeaders: Map<String, String>,
    ) {
        val trackWithHeaders = track.copy(headers = playbackHeaders)
        runCatching {
            termination.runRequest {
                subtitleTrackMaterializer.validateTracks(listOf(trackWithHeaders), playbackHeaders, subtitleCacheGeneration)
            }
        }
            .getOrElse { if (it is DownloadSourceCoolingDown || it is SourceHttpRestricted) throw it else null }
            ?.takeIf { it.isNotEmpty() }
            ?.let { tracks -> handler.post { captureSubtitleTracks(tracks) } }
    }

    private fun interceptDirectSubtitle(
        url: String,
        playbackHeaders: Map<String, String>,
    ): WebResourceResponse? {
        val response = runCatching {
            termination.runRequest {
                withOptionalPlaybackSubtitles<HttpResponseSnapshot?>(null) {
                    val preparation = continuation.context[SubtitlePreparation]
                    if (preparation == null) providerStreamResolver.getResponse(url, playbackHeaders)
                    else preparation.response(url, playbackHeaders)
                }
            }
        }.getOrElse { if (it is DownloadSourceCoolingDown || it is SourceHttpRestricted) throw it else null }
            ?: return emptyInterceptedResponse()
        if (response.isSuccessful && response.body.isNotEmpty()) {
            runCatching {
                subtitleTrackMaterializer.materializeCapturedBody(
                    url = url,
                    contentType = response.mimeType,
                    body = response.bodyString(),
                    cacheGeneration = subtitleCacheGeneration,
                )
            }.getOrNull()?.let { track -> handler.post { captureSubtitleTracks(listOf(track)) } }
        }
        return response.toWebResourceResponse()
    }

    private fun interceptInspectablePlayerMetadata(
        url: String,
        playbackHeaders: Map<String, String>,
    ): WebResourceResponse? {
        if (!playerMetadataInspector.isInspectableUrl(url)) return null
        val response = runCatching {
            termination.runRequest { providerStreamResolver.getResponse(url, playbackHeaders) }
        }.getOrElse { if (it is DownloadSourceCoolingDown || it is SourceHttpRestricted) throw it else null } ?: return null
        if (response.isSuccessful && response.body.isNotEmpty()) {
            runCatching {
                inspectPlayerMetadataResponse(url, playbackHeaders, response.bodyString())
            }.onSuccess { capture -> handler.post { capturePlayerMetadata(capture) } }
        }
        return response.toWebResourceResponse()
    }

    private fun capturePlaybackRequest(
        url: String,
        playbackHeaders: Map<String, String>,
    ): WebResourceResponse? {
        if (isAllohaIframe) return null
        if (url == sourceUrl || !url.isCapturedPlaybackUrl()) return null
        // A nested player can itself have a URL like ?preview=clip.mp4.
        // Preserve the established VK and CVH handling of extensionless CDN requests.
        if (!isVkIframe && !isCvhIframe && url.mimeTypeFromUrl() == null) return null
        handler.post {
            capturePlayback(
                CapturedPlayback(
                    url = url,
                    mimeType = url.mimeTypeFromUrl(),
                    headers = playbackHeaders,
                    maxVideoHeight = url.detectVideoHeight(),
                ),
            )
        }
        return if (url.isProgressivePlaybackUrl()) emptyProgressivePlaybackResponse(url) else null
    }

    private fun captureForwardedHeadersIfNeeded(
        url: String,
        requestHeaders: Map<String, String>,
    ) {
        if (url.isBlank()) return
        capturedRequestHeaders[url] = forwardedPlaybackHeaders(url, requestHeaders)
    }

    private fun capturePlayerMetadata(capture: PlayerMetadataCapture) {
        capture.playback?.let(::capturePlayback)
        captureSubtitleTracks(capture.subtitles)
        captureEmbeddedSubtitleTracks(
            tracks = capture.embeddedSubtitles,
            hasEmbeddedSubtitles = capture.hasEmbeddedSubtitles,
        )
    }

    private fun emptyProgressivePlaybackResponse(url: String): WebResourceResponse {
        return WebResourceResponse(
            url.mimeTypeFromUrl() ?: "text/plain",
            "UTF-8",
            ByteArrayInputStream(ByteArray(0)),
        )
    }

    private fun inspectPlayerMetadataResponse(
        url: String,
        requestHeaders: Map<String, String>,
        body: String,
    ): PlayerMetadataCapture {
        return playerMetadataInspector.inspect(
            document = PlayerMetadataDocument(url, body, requestHeaders),
            sourceUrl = sourceUrl,
            siteBaseUrl = siteBaseUrl,
            preferredQuality = preferredQuality,
        )
    }

    private fun HttpResponseSnapshot.toWebResourceResponse(): WebResourceResponse {
        if (code in 300..399) throw IOException("Player returned unsupported HTTP $code")
        return WebResourceResponse(
            mimeType ?: urlMimeTypeFallback(),
            encoding,
            code,
            message,
            headers,
            ByteArrayInputStream(body),
        )
    }

    private fun urlMimeTypeFallback(): String = "application/json"

    private fun capturePlayback(playback: CapturedPlayback) {
        if (termination.isTerminated || isBlockedRequest(playback.url)) return
        knownPlaybackUrls.add(playback.url)
        knownPlaybackUrls.addAll(playback.fallbackUrls)
        val enrichedPlayback = if (isAllohaIframe) playback.withCapturedAllohaPlaybackHeaders() else playback
        val mergedPlayback = capturedPlayback?.mergeWith(enrichedPlayback) ?: enrichedPlayback
        if (capturedPlayback == mergedPlayback) return
        capturedPlayback = mergedPlayback
        markDiscoveryStage("stream")
        scheduleFinishAfterDiscoveryIdle()
    }

    private fun CapturedPlayback.withCapturedAllohaPlaybackHeaders(): CapturedPlayback {
        return (listOf(url) + fallbackUrls)
            .firstNotNullOfOrNull { playbackUrl ->
                capturedRequestHeaders[playbackUrl]
                    ?.let { headers -> withHeadersFor(playbackUrl, headers) }
            }
            ?: this
    }

    private fun captureSubtitleTracks(tracks: List<ResolvedSubtitleTrack>) {
        if (termination.isTerminated || tracks.isEmpty()) return
        knownSubtitleUrls.addAll(tracks.map { it.uri })
        if (isAllohaIframe) continuation.context[SubtitlePreparation]?.prefetch(tracks)
        val changed = tracks.fold(false) { hasChanged, track ->
            capturedSubtitleTracks.add(track) || hasChanged
        }
        if (!changed) return
        markDiscoveryStage("subtitles")
        scheduleFinishAfterDiscoveryIdle()
    }

    private fun isOptionalSubtitleRequest(url: String): Boolean = isKnownOptionalSubtitleRequest(
        url, sourceUrl, knownSubtitleUrls, knownPlaybackUrls,
    )

    private fun captureEmbeddedSubtitleTracks(
        tracks: List<ResolvedEmbeddedSubtitleTrack>,
        hasEmbeddedSubtitles: Boolean,
    ) {
        if (termination.isTerminated) return
        val hadEmbeddedSubtitles = capturedHasEmbeddedSubtitles
        if (hasEmbeddedSubtitles) {
            capturedHasEmbeddedSubtitles = true
        }
        var changed = capturedHasEmbeddedSubtitles != hadEmbeddedSubtitles
        if (tracks.isNotEmpty()) {
            tracks.forEach { track ->
                if (capturedEmbeddedSubtitleTracks.add(track)) {
                    changed = true
                }
            }
        }
        if (changed) {
            scheduleFinishAfterDiscoveryIdle()
        }
    }

    private fun scheduleFinishAfterDiscoveryIdle() {
        if (termination.isTerminated || capturedPlayback == null) return
        val now = SystemClock.uptimeMillis()
        val delayMs = discoveryWindow.onMetadata(now, waitForRuntimeSubtitles,
            capturedSubtitleTracks.isNotEmpty(), isAllohaIframe)
        discoveryVersion += 1
        val scheduledVersion = discoveryVersion
        handler.postDelayed(
            {
                if (!termination.isTerminated && scheduledVersion == discoveryVersion) {
                    markDiscoveryStage("optionalDiscoveryElapsed")
                    finishWithCapturedPlaybackOrFailure()
                }
            },
            delayMs,
        )
    }

    private fun onSessionReadinessChanged() {
        if (termination.isTerminated) return
        markDiscoveryStage("sessionObserved")
        allohaSessionCapture.readinessSummary().split(',').filter { it.endsWith("=true") }.forEach {
            markDiscoveryStage(it.substringBefore('='))
        }
        // Credentials and headers are prerequisites, not new optional subtitle discoveries.
        if (capturedPlayback != null && discoveryWindow.isElapsed(SystemClock.uptimeMillis())) {
            finishWithCapturedPlaybackOrFailure()
        }
    }

    private fun markDiscoveryStage(stage: String) {
        if (isAllohaIframe) discoveryTimings.putIfAbsent(stage, SystemClock.uptimeMillis() - startedAtUptimeMs)
    }

    private fun finishWithCapturedPlaybackOrFailure(deadlineReached: Boolean = false) {
        val playback = capturedPlayback ?: return finishWithoutCapturedPlayback()
        capturedPlaybackResult(playback, deadlineReached)?.let(::finish)
    }

    private fun capturedPlaybackResult(playback: CapturedPlayback, deadlineReached: Boolean): Result<ResolvedVideoStream>? {
        val browserLanguage = browserAcceptLanguage()
        val stream = playbackStream(playback, browserLanguage)
        val telemetry = telemetryDescriptor(browserLanguage)
        val descriptor = sessionDescriptor(stream, browserLanguage)
        if (!isAllohaSessionReady(descriptor, telemetry, deadlineReached)) return null
        if (!isAllohaHandoffCaptured(deadlineReached)) return null
        return Result.success(stream.copy(sessionDescriptor = descriptor?.copy(telemetry = telemetry)))
    }

    private fun browserAcceptLanguage(): String? = if (isAllohaIframe) allohaSessionCapture.browserAcceptLanguage(
        WebViewCompat.getCurrentWebViewPackage(webView.context)?.versionName,
    ) else null

    private fun playbackStream(playback: CapturedPlayback, browserLanguage: String?): ResolvedVideoStream = playback.toStream(
        subtitles = capturedSubtitleTracks.toList(),
        embeddedSubtitles = capturedEmbeddedSubtitleTracks.toList(),
        hasEmbeddedSubtitles = capturedHasEmbeddedSubtitles,
    ).let { stream ->
        if (!isAllohaIframe) stream else stream.copy(
            headers = stream.headers.filterKeys {
                !it.equals("User-Agent", true) && (browserLanguage == null || !it.equals("Accept-Language", true))
            } + ("User-Agent" to webView.settings.userAgentString) +
                (browserLanguage?.let { mapOf("Accept-Language" to it) } ?: emptyMap()),
        )
    }

    private fun telemetryDescriptor(browserLanguage: String?) = if (isAllohaIframe) allohaSessionCapture.telemetryDescriptor { endpoint, observed ->
        buildMap {
            observed.forEach { (name, value) ->
                if (name.lowercase() !in setOf("cookie", "user-agent", "referer", "origin",
                        "accept-language", "connection", "host", "content-length", "content-type",
                        "accept-encoding", "transfer-encoding", "te", "trailer", "upgrade",
                        "proxy-authorization", "proxy-authenticate")) put(name, value)
            }
            put("User-Agent", webView.settings.userAgentString)
            put("Referer", sourceUrl)
            put("Origin", sourceUrl.urlOrigin().orEmpty())
            browserLanguage?.let { put("Accept-Language", it) }
            if (keys.none { it.equals("Sec-Fetch-Site", true) }) put("Sec-Fetch-Site", "same-origin")
            if (keys.none { it.equals("Sec-Fetch-Mode", true) }) put("Sec-Fetch-Mode", "cors")
            if (keys.none { it.equals("Sec-Fetch-Dest", true) }) put("Sec-Fetch-Dest", "empty")
            CookieManager.getInstance().getCookie(endpoint)?.takeIf { it.isNotBlank() }?.let { put("Cookie", it) }
        }
    } else null

    private fun sessionDescriptor(stream: ResolvedVideoStream, browserLanguage: String?) = if (isAllohaIframe) {
        allohaSessionCapture.descriptor(stream) { socketUrl ->
            buildMap {
                put("Origin", sourceUrl.urlOrigin() ?: "https://alloha.yani.tv")
                put("User-Agent", webView.settings.userAgentString)
                browserLanguage?.let { put("Accept-Language", it) }
                val cookieUrl = socketUrl.replaceFirst(Regex("^ws"), "http")
                CookieManager.getInstance().getCookie(cookieUrl)?.takeIf { it.isNotBlank() }?.let { put("Cookie", it) }
            }
        }
    } else null

    private fun isAllohaSessionReady(
        descriptor: AllohaSessionDescriptor?,
        telemetry: AllohaHttpTelemetryDescriptor?,
        deadlineReached: Boolean,
    ): Boolean {
        if (!isAllohaIframe || allohaSessionCapture.contentOnlyReady && descriptor != null && telemetry != null) return true
        if (deadlineReached) finish(Result.failure(IOException("Alloha: playback session initialization did not complete (${allohaSessionCapture.readinessSummary()})")))
        return false
    }

    private fun isAllohaHandoffCaptured(deadlineReached: Boolean): Boolean {
        if (!isAllohaIframe || handoffCaptured) return true
        markDiscoveryStage("sessionReady")
        if (deadlineReached) {
            finish(Result.failure(IOException("Alloha: final session capture did not complete (${allohaSessionCapture.readinessSummary()},handoffPending=$handoffPending)")))
        } else if (!handoffPending) {
            handoffPending = true
            markDiscoveryStage("handoffRequested")
            webView.evaluateJavascript(
                "document.querySelector('iframe').contentWindow.postMessage('__yummySessionHandoff', " +
                    "${JsonPrimitive(sourceUrl.urlOrigin().orEmpty())});", null,
            )
        }
        return false
    }

    private fun finishWithoutCapturedPlayback() {
        val timeoutSeconds = STREAM_WEBVIEW_RESOLVE_TIMEOUT_MS / 1_000L
        finish(Result.failure(IOException(
            if (isAllohaIframe) "Alloha: no stream after $timeoutSeconds seconds (${allohaSessionCapture.readinessSummary()},handoffPending=$handoffPending)"
            else "Could not capture an HLS/MP4/DASH player stream in $timeoutSeconds seconds. Iframe: $sourceUrl",
        )))
    }

    private fun finish(result: Result<ResolvedVideoStream>) {
        if (!termination.tryTerminate()) return
        if (isAllohaIframe) {
            markDiscoveryStage("finished")
            android.util.Log.i("AllohaDiscovery", "success=${result.isSuccess} timingMs=$discoveryTimings")
        }
        handler.removeCallbacksAndMessages(null)
        cleanup()
        if (continuation.isActive) {
            result
                .onSuccess { continuation.resume(it.copy(runtimeMetadataResolved = waitForRuntimeSubtitles)) }
                .onFailure { continuation.resumeWithException(it) }
        }
    }

    private fun cleanupAfterTermination() {
        handler.removeCallbacksAndMessages(null)
        cleanup()
    }

    private fun cleanup() {
        if (documentScripts.isNotEmpty() && WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
            documentScripts.forEach { script -> runCatching { script.remove() } }
        }
        documentScripts.clear()
        if (!rendererGone) {
            runCatching { webView.stopLoading() }
            runCatching { webView.removeJavascriptInterface(STREAM_WEBVIEW_DISCOVERY_BRIDGE_NAME) }
        }
        runCatching { webView.removeAllViews() }
        runCatching { webView.destroy() }
    }

    private fun loadPlayerFrame() {
        val html = """
            <!doctype html>
            <html>
                <head><meta name="referrer" content="no-referrer-when-downgrade"></head>
                <body style="margin:0;background:#000">
                    <iframe
                        src="${android.text.TextUtils.htmlEncode(sourceUrl)}"
                        width="1280"
                        height="720"
                        allow="accelerometer *; autoplay *; clipboard-write *; encrypted-media *; gyroscope *; picture-in-picture *; fullscreen *"
                        allowfullscreen>
                    </iframe>
                </body>
            </html>
        """.trimIndent()
        webView.loadDataWithBaseURL(
            siteBaseUrl,
            html,
            "text/html",
            "UTF-8",
            null,
        )
    }

    private fun String.normalizeAgainst(baseUrl: String): String {
        return normalizeVideoUrlAgainstBase(baseUrl, fallbackSiteBaseUrl())
    }
}

internal fun CapturedPlayback.mergeWith(newer: CapturedPlayback): CapturedPlayback {
    if (url != newer.url) {
        return when {
            skipPlaybackProbe && !newer.skipPlaybackProbe -> this
            // A DASH/HLS player can request initialization fragments immediately after the manifest.
            !newer.skipPlaybackProbe && newer.url.isProgressivePlaybackUrl() &&
                url.looksLikeAdaptiveStreamUrl(mimeType) -> this
            else -> newer
        }
    }
    return newer.copy(
        mimeType = newer.mimeType ?: mimeType,
        headers = newer.headers.ifEmpty { headers },
        maxVideoHeight = maxOfOrNull(maxVideoHeight, newer.maxVideoHeight),
        availableQualities = (availableQualities + newer.availableQualities).normalizedSourceQualities(),
        selectedVideoHeight = newer.selectedVideoHeight ?: selectedVideoHeight,
        fallbackUrls = (newer.fallbackUrls + fallbackUrls).distinct(),
        fallbackUrlHeights = fallbackUrlHeights + newer.fallbackUrlHeights,
        providerAudioId = newer.providerAudioId ?: providerAudioId,
        fallbackUrlAudioIds = fallbackUrlAudioIds + newer.fallbackUrlAudioIds,
        skipPlaybackProbe = skipPlaybackProbe || newer.skipPlaybackProbe,
    )
}

internal fun CapturedPlayback.withHeadersFor(
    playbackUrl: String,
    playbackHeaders: Map<String, String>,
): CapturedPlayback {
    return when {
        url == playbackUrl -> copy(headers = playbackHeaders)
        playbackUrl in fallbackUrls -> copy(
            url = playbackUrl,
            headers = playbackHeaders,
            selectedVideoHeight = fallbackUrlHeights[playbackUrl]
                ?: playbackUrl.detectVideoHeight()
                ?: selectedVideoHeight,
            fallbackUrls = listOf(url) + fallbackUrls.filterNot { it == playbackUrl },
            fallbackUrlHeights = (fallbackUrlHeights - playbackUrl) + listOfNotNull(
                selectedVideoHeight?.let { height -> url to height },
            ),
            providerAudioId = fallbackUrlAudioIds[playbackUrl],
            fallbackUrlAudioIds = (fallbackUrlAudioIds - playbackUrl) + listOfNotNull(
                providerAudioId?.let { audioId -> url to audioId },
            ),
        )
        else -> this
    }
}

internal class WebViewSessionTermination(private val context: CoroutineContext = EmptyCoroutineContext) {
    private val terminated = AtomicBoolean(false)
    private val requests = SupervisorJob(context[Job])

    val isTerminated: Boolean
        get() = terminated.get()

    fun tryTerminate(): Boolean {
        if (!terminated.compareAndSet(false, true)) return false
        requests.cancel()
        return true
    }

    // WebView requires a synchronous callback; its HTTP work still belongs to this capture session.
    fun <T> runRequest(action: suspend () -> T): T = runBlocking(context + requests + Dispatchers.IO) { action() }
}

internal class WebViewDiscoveryWindow {
    private var firstMetadataAt: Long? = null
    private var deadline: Long? = null

    fun onMetadata(now: Long, waitForSubtitles: Boolean, hasSubtitles: Boolean, alloha: Boolean): Long {
        val first = firstMetadataAt ?: now.also { firstMetadataAt = it }
        val delay = webViewDiscoveryIdleMs(waitForSubtitles, hasSubtitles, alloha, (now - first).coerceAtLeast(0L))
        deadline = now + delay
        return delay
    }

    fun isElapsed(now: Long): Boolean = deadline?.let { now >= it } ?: false
}

internal fun webViewDiscoveryIdleMs(
    waitForRuntimeSubtitles: Boolean,
    hasCapturedSubtitles: Boolean,
    isAllohaIframe: Boolean,
    elapsedSincePlaybackDiscoveryMs: Long = 0L,
): Long {
    val idleMs = when {
        !waitForRuntimeSubtitles -> STREAM_WEBVIEW_PLAYBACK_DISCOVERY_IDLE_MS
        !hasCapturedSubtitles && isAllohaIframe -> STREAM_WEBVIEW_SUBTITLE_DISCOVERY_GRACE_MS
        else -> STREAM_WEBVIEW_DISCOVERY_IDLE_MS
    }
    // Session/token/header discoveries must not restart a full subtitle grace period.
    // This only ends optional discovery; finish still waits for required session credentials.
    return if (isAllohaIframe && waitForRuntimeSubtitles) {
        minOf(idleMs, STREAM_WEBVIEW_SUBTITLE_DISCOVERY_GRACE_MS -
            elapsedSincePlaybackDiscoveryMs.coerceIn(0L, STREAM_WEBVIEW_SUBTITLE_DISCOVERY_GRACE_MS))
    } else idleMs
}

internal fun runtimeDocumentStartOriginRule(sourceUrl: String): String {
    return sourceUrl.urlOrigin()
        ?: throw IOException("Runtime player URL has no valid origin: $sourceUrl")
}

internal fun allohaPreferredQualityScript(height: Int): String {
    return """
        (function() {
            if (window.__yummyPreferredQualityHeight === $height) return;
            window.__yummyPreferredQualityHeight = $height;
            var attemptsLeft = 80;

            function matchesTarget(value) {
                return String(value || '').replace(/[^\d]/g, '') === '$height';
            }

            function applyPreferredQuality() {
                try {
                    var player = window.player || window.allplay || window.videoPlayer;
                    if (!player) return false;
                    if (matchesTarget(player.quality)) return true;
                    if (typeof player.setQuality === 'function') {
                        player.setQuality($height);
                    } else {
                        player.quality = $height;
                    }
                    return true;
                } catch (error) {
                    return false;
                }
            }

            var timer = window.setInterval(function() {
                if (applyPreferredQuality()) {
                    window.clearInterval(timer);
                    return;
                }
                attemptsLeft -= 1;
                if (attemptsLeft <= 0) window.clearInterval(timer);
            }, 250);
        })();
    """.trimIndent()
}

internal const val STREAM_WEBVIEW_RESOLVE_TIMEOUT_MS = 30_000L
private const val STREAM_WEBVIEW_PLAYBACK_DISCOVERY_IDLE_MS = 250L
private const val STREAM_WEBVIEW_DISCOVERY_IDLE_MS = 1_200L
private const val STREAM_WEBVIEW_SUBTITLE_DISCOVERY_GRACE_MS = 4_000L
private const val STREAM_WEBVIEW_DISCOVERY_BRIDGE_NAME = "YummyResolverBridge"

internal val STREAM_PLAYER_DISCOVERY_BRIDGE_SCRIPT = """
    (function() {
        if (window.__yummyResolverBridgeInstalled) return;
        window.__yummyResolverBridgeInstalled = true;
        var attemptsLeft = 80;
        var lastCapturedBody = '';

        function pushCandidate(target, value) {
            if (!value) return;
            if (Array.isArray(value)) {
                value.forEach(function(item) { pushCandidate(target, item); });
                return;
            }
            target.push(value);
        }

        function isEmptyObject(value) {
            return value && typeof value === 'object' && !Array.isArray(value) && Object.keys(value).length === 0;
        }

        function safeClone(value, depth, seen) {
            if (value == null || depth > 5) return null;
            var valueType = typeof value;
            if (valueType === 'string' || valueType === 'number' || valueType === 'boolean') return value;
            if (valueType !== 'object') return null;
            if (value === window || value === document || value.nodeType) return null;
            if (seen.indexOf(value) >= 0) return null;
            seen.push(value);
            try {
                if (Array.isArray(value)) {
                    return value.map(function(item) {
                        return safeClone(item, depth + 1, seen);
                    }).filter(function(item) {
                        return item != null && !isEmptyObject(item);
                    });
                }
                var clone = {};
                Object.keys(value).forEach(function(key) {
                    try {
                        var cloned = safeClone(value[key], depth + 1, seen);
                        if (cloned != null && !isEmptyObject(cloned)) clone[key] = cloned;
                    } catch (error) {}
                });
                return clone;
            } finally {
                seen.pop();
            }
        }

        function collectDomTracks() {
            var tracks = [];
            try {
                Array.prototype.forEach.call(document.querySelectorAll('track'), function(track) {
                    tracks.push({
                        src: track.src || track.getAttribute('src') || '',
                        label: track.label || track.getAttribute('label') || '',
                        language: track.srclang || track.getAttribute('srclang') || '',
                        kind: track.kind || track.getAttribute('kind') || 'subtitles'
                    });
                });
            } catch (error) {}
            return tracks;
        }

        function collectTextTrackList(value) {
            var tracks = [];
            if (!value || typeof value.length !== 'number') return tracks;
            try {
                for (var index = 0; index < value.length; index += 1) {
                    var track = value[index];
                    tracks.push({
                        id: track.id || '',
                        label: track.label || '',
                        language: track.language || track.srclang || '',
                        kind: track.kind || 'subtitles',
                        mode: track.mode || ''
                    });
                }
            } catch (error) {}
            return tracks;
        }

        function payloadHasPattern(payload, pattern) {
            try {
                return pattern.test(JSON.stringify(payload));
            } catch (error) {
                return false;
            }
        }

        function callPlayerGetter(player, name) {
            try {
                if (!player || typeof player[name] !== 'function') return null;
                return player[name]();
            } catch (error) {
                return null;
            }
        }

        var timer = window.setInterval(function() {
            try {
                var player = window.player || window.allplay || window.videoPlayer;
                var candidates = [];
                pushCandidate(candidates, player && player.currentSource);
                pushCandidate(candidates, player && player.source);
                pushCandidate(candidates, player && player.sources);
                pushCandidate(candidates, player && player.hlsSource);
                pushCandidate(candidates, player && player.config && player.config.source);
                pushCandidate(candidates, player && player.config && player.config.sources);
                pushCandidate(candidates, player && player.config && player.config.hlsSource);
                pushCandidate(candidates, player && player.options && player.options.source);
                pushCandidate(candidates, player && player.options && player.options.sources);
                pushCandidate(candidates, player && player.options && player.options.hlsSource);
                pushCandidate(candidates, callPlayerGetter(player, 'getSources'));
                pushCandidate(candidates, callPlayerGetter(player, 'getQualityOptions'));

                var textTracks = [];
                pushCandidate(textTracks, player && player.textTracks);
                pushCandidate(textTracks, player && player.captions);
                pushCandidate(textTracks, player && player.config && player.config.textTracks);
                pushCandidate(textTracks, player && player.config && player.config.captions);
                pushCandidate(textTracks, player && player.config && player.config.tracks);
                pushCandidate(textTracks, player && player.options && player.options.textTracks);
                pushCandidate(textTracks, player && player.options && player.options.captions);
                pushCandidate(textTracks, player && player.options && player.options.tracks);
                pushCandidate(textTracks, callPlayerGetter(player, 'getTracks'));
                var video = document.querySelector('video');
                pushCandidate(textTracks, collectTextTrackList(video && video.textTracks));
                pushCandidate(textTracks, collectDomTracks());

                var payload = {
                    hlsSource: safeClone(candidates, 0, []),
                    source: safeClone(player && player.source, 0, []),
                    sources: safeClone(player && player.sources, 0, []),
                    currentSource: safeClone(player && player.currentSource, 0, []),
                    textTracks: safeClone(textTracks, 0, []),
                    captions: safeClone(player && player.captions, 0, [])
                };
                var hasPlayback = payloadHasPattern(payload, /\.(?:m3u8|mp4|mpd)(?:[?#]|${'$'})/i);
                var hasSubtitle = payloadHasPattern(payload, /\.(?:vtt|srt|ass|ssa|ttml|dfxp)(?:[?#]|${'$'})/i) ||
                    (payload.textTracks && payload.textTracks.length > 0);
                if (!hasPlayback && !hasSubtitle) {
                    attemptsLeft -= 1;
                    if (attemptsLeft <= 0) window.clearInterval(timer);
                    return;
                }
                var bridge = window['$STREAM_WEBVIEW_DISCOVERY_BRIDGE_NAME'];
                if (bridge && bridge.captureResponse) {
                    var body = JSON.stringify(payload);
                    if (body === lastCapturedBody) {
                        attemptsLeft -= 1;
                        if (attemptsLeft <= 0) window.clearInterval(timer);
                        return;
                    }
                    lastCapturedBody = body;
                    bridge.captureResponse(
                        String(location.href),
                        'application/json',
                        body
                    );
                    if (hasPlayback && hasSubtitle) window.clearInterval(timer);
                }
            } catch (error) {}
            attemptsLeft -= 1;
            if (attemptsLeft <= 0) window.clearInterval(timer);
        }, 250);
    })();
""".trimIndent()

// AllohaRuntimeStreams
internal fun String.extractAllohaRuntimeStreams(baseUrl: String): List<AllohaRuntimeStream> {
    val payload = runCatching { VIDEO_RESOLVER_JSON.parseToJsonElement(this) as? JsonObject }.getOrNull()
        ?: return emptyList()
    return payload.allohaRuntimeSourceContainers()
        .flatMap { source -> source.collectAllohaRuntimeStreams(baseUrl, inheritedHeight = null, inheritedAudioId = null) }
        .distinctBy { it.url }
}

internal fun String.isAllohaRuntimeStatePayload(): Boolean {
    val payload = runCatching { VIDEO_RESOLVER_JSON.parseToJsonElement(this) as? JsonObject }.getOrNull()
        ?: return false
    return payload.keys.any { it in ALLOHA_RUNTIME_STATE_KEYS }
}

private fun JsonObject.allohaRuntimeSourceContainers(): List<JsonElement> {
    return listOfNotNull(
        this["currentSource"],
        this["hlsSource"],
        this["sources"],
        this["source"],
    ).ifEmpty { listOf(this) }
}

private fun JsonElement.collectAllohaRuntimeStreams(
    baseUrl: String,
    inheritedHeight: Int?,
    inheritedAudioId: String?,
): List<AllohaRuntimeStream> {
    return when (this) {
        is JsonArray -> flatMapIndexed { sourceIndex, source ->
            source.collectAllohaRuntimeStreams(baseUrl, inheritedHeight, inheritedAudioId)
                .map { stream -> stream.copy(mirrorIndex = stream.mirrorIndex + sourceIndex * ALLOHA_MIRROR_INDEX_BLOCK) }
        }
        is JsonObject -> collectAllohaRuntimeObjectStreams(baseUrl, inheritedHeight, inheritedAudioId)
        is JsonPrimitive -> collectAllohaRuntimePrimitiveStreams(baseUrl, inheritedHeight, inheritedAudioId)
    }
}

private fun JsonObject.collectAllohaRuntimeObjectStreams(
    baseUrl: String,
    inheritedHeight: Int?,
    inheritedAudioId: String?,
): List<AllohaRuntimeStream> {
    val audioId = (this["audioId"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
        ?: inheritedAudioId
    (this["quality"] as? JsonObject)
        ?.entries
        ?.flatMap { (qualityLabel, qualityValue) ->
            val qualityHeight = qualityLabel.allohaQualityHeight()
                ?: qualityValue.allohaRuntimeHeight()
                ?: inheritedHeight
            qualityValue.collectAllohaRuntimeStreams(baseUrl, qualityHeight, audioId)
        }
        ?.takeIf { it.isNotEmpty() }
        ?.let { return it }

    val height = inheritedHeight ?: allohaRuntimeHeight()
    val directStreams = ALLOHA_RUNTIME_STREAM_KEYS
        .flatMap { key -> get(key)?.collectAllohaRuntimeStreams(baseUrl, height, audioId).orEmpty() }
        .takeIf { height != null && it.isNotEmpty() }
    if (directStreams != null) return directStreams

    return entries
        .filterNot { (key, _) -> key.isAllohaSubtitleMetadataKey() }
        .filter { (key, _) -> key in ALLOHA_RUNTIME_CONTAINER_KEYS }
        .flatMap { (_, value) -> value.collectAllohaRuntimeStreams(baseUrl, height, audioId) }
}

private fun JsonPrimitive.collectAllohaRuntimePrimitiveStreams(
    baseUrl: String,
    inheritedHeight: Int?,
    inheritedAudioId: String?,
): List<AllohaRuntimeStream> {
    val height = inheritedHeight?.validVideoQualityHeight() ?: return emptyList()
    return contentOrNull
        ?.extractDirectStreamUrls(baseUrl)
        .orEmpty()
        .mapIndexed { mirrorIndex, url ->
            AllohaRuntimeStream(url = url, height = height, mirrorIndex = mirrorIndex, providerAudioId = inheritedAudioId)
        }
}

private fun JsonElement.allohaRuntimeHeight(): Int? {
    return when (this) {
        is JsonObject -> entries.firstNotNullOfOrNull { (key, value) ->
            key.takeIf { it in ALLOHA_RUNTIME_QUALITY_KEYS }
                ?.let { (value as? JsonPrimitive)?.contentOrNull?.allohaQualityHeight() }
        }
        is JsonPrimitive -> contentOrNull?.allohaQualityHeight()
        else -> null
    }
}

private fun String.allohaQualityHeight(): Int? {
    return AllohaQualityHeightPattern.find(this)
        ?.groupValues
        ?.getOrNull(1)
        ?.toIntOrNull()
        .validVideoQualityHeight()
}

private val AllohaQualityHeightPattern =
    Regex("""(?:^|[^\d])(2160|1440|1080|720|576|540|480|360|240|144)p?(?:[^\d]|$)""")

private fun String.isAllohaSubtitleMetadataKey(): Boolean {
    val key = lowercase()
    return "subtitle" in key || "caption" in key || "texttrack" in key
}

internal fun List<AllohaRuntimeStream>.sortedForPreferredQuality(
    preferredQuality: PreferredQuality,
): List<AllohaRuntimeStream> {
    val remaining = toMutableList()
    val sorted = mutableListOf<AllohaRuntimeStream>()
    while (remaining.isNotEmpty()) {
        val selected = remaining.selectForPreferredQuality(
            preferredQuality = preferredQuality,
            height = AllohaRuntimeStream::height,
            priority = { -it.mirrorIndex },
        ) ?: break
        sorted += selected
        remaining.remove(selected)
    }
    return sorted.distinctBy { it.url }
}

private const val ALLOHA_MIRROR_INDEX_BLOCK = 1_000

private val ALLOHA_RUNTIME_CONTAINER_KEYS = setOf(
    "hlsSource",
    "sources",
    "source",
    "currentSource",
    "items",
    "files",
    "videos",
    "quality",
)

private val ALLOHA_RUNTIME_STATE_KEYS = ALLOHA_RUNTIME_CONTAINER_KEYS + setOf(
    "textTracks",
    "captions",
)

private val ALLOHA_RUNTIME_STREAM_KEYS = setOf(
    "file",
    "src",
    "url",
    "hls",
    "m3u8",
    "stream",
    "link",
)

internal fun isKnownOptionalSubtitleRequest(
    url: String,
    sourceUrl: String,
    knownSubtitleUrls: Set<String>,
    knownPlaybackUrls: Set<String>,
): Boolean {
    if (url == sourceUrl || url in knownPlaybackUrls) return false
    if (url in knownSubtitleUrls) return true
    val mimeType = url.subtitleMimeTypeFromUrl() ?: return false
    return !url.isHlsPlaylistUrl() && !mimeType.contains("mpegurl", ignoreCase = true)
}

private val ALLOHA_RUNTIME_QUALITY_KEYS = setOf(
    "quality",
    "label",
    "title",
    "name",
    "height",
    "resolution",
)
