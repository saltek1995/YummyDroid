package me.yummydroid.app.data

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
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

// WebViewStreamResolver
internal class WebViewStreamResolver(
    private val host: PlaybackBrowserHost?,
    private val providerStreamResolver: ProviderStreamResolver,
    private val subtitleMetadataParser: SubtitleMetadataParser,
    private val capture: CapturedSubtitleCache?,
    private val playbackRequestHeaders: PlaybackRequestHeaders,
    private val playerMetadataInspector: PlayerMetadataInspector,
    private val fallbackSiteBaseUrl: () -> String,
) {
    suspend fun resolve(
        sourceUrl: String,
        siteBaseUrl: String,
        preferredQuality: PreferredQuality,
        waitForRuntimeSubtitles: Boolean,
    ): ResolvedVideoStream {
        val browser = host ?: throw IOException("A browser is required for JS stream capture")
        return withContext(browser.dispatcher) {
            suspendCancellableCoroutine { continuation ->
                WebViewCaptureSession(
                    host = browser,
                    sourceUrl = sourceUrl,
                    siteBaseUrl = siteBaseUrl,
                    preferredQuality = preferredQuality,
                    waitForRuntimeSubtitles = waitForRuntimeSubtitles,
                    providerStreamResolver = providerStreamResolver,
                    subtitleMetadataParser = subtitleMetadataParser,
                    capture = capture,
                    playbackRequestHeaders = playbackRequestHeaders,
                    playerMetadataInspector = playerMetadataInspector,
                    fallbackSiteBaseUrl = fallbackSiteBaseUrl,
                    continuation = continuation,
                ).start()
            }
        }
    }
}

private class WebViewCaptureSession(
    private val host: PlaybackBrowserHost,
    private val sourceUrl: String,
    private val siteBaseUrl: String,
    private val preferredQuality: PreferredQuality,
    private val waitForRuntimeSubtitles: Boolean,
    private val providerStreamResolver: ProviderStreamResolver,
    private val subtitleMetadataParser: SubtitleMetadataParser,
    private val capture: CapturedSubtitleCache?,
    private val playbackRequestHeaders: PlaybackRequestHeaders,
    private val playerMetadataInspector: PlayerMetadataInspector,
    private val fallbackSiteBaseUrl: () -> String,
    private val continuation: CancellableContinuation<ResolvedVideoStream>,
) {
    private val startedAtUptimeMs = browserClockMs()
    private val discoveryTimings = linkedMapOf<String, Long>()
    private val handler = BrowserTaskQueue(host.dispatcher)
    private val page = host.newPage()
    private val capturedRequestHeaders = ConcurrentHashMap<String, Map<String, String>>()
    private val capturedSubtitleTracks = linkedSetOf<ResolvedSubtitleTrack>()
    private val knownSubtitleUrls = ConcurrentHashMap.newKeySet<String>()
    private val knownPlaybackUrls = ConcurrentHashMap.newKeySet<String>()
    private val capturedEmbeddedSubtitleTracks = linkedSetOf<ResolvedEmbeddedSubtitleTrack>()
    private val isAllohaIframe = sourceUrl.isAllohaIframeUrl()
    private val downloadingAlloha = isAllohaIframe && continuation.context[HttpRequestPolicy] is DownloadSourceRequestPolicy
    private val sourcePath = sourceUrl.toHttpUrlOrNull()?.encodedPath.orEmpty()
    private val isVkIframe = sourcePath.equals("/iframeVK.html", ignoreCase = true)
    private val isCvhIframe = sourcePath.contains("iframeCVH", ignoreCase = true)
    private val acceptsExtensionlessMedia = isVkIframe || isCvhIframe
    private val subtitlePreparation = if (isAllohaIframe) continuation.context[SubtitlePreparation] else null

    private val termination = WebViewSessionTermination(continuation.context)
    private val subtitleCacheGeneration = capture?.generation ?: 0L
    private var capturedPlayback: CapturedPlayback? = null
    private var capturedHasEmbeddedSubtitles = false
    private var discoveryVersion = 0
    private val discoveryWindow = WebViewDiscoveryWindow()
    private var handoffPending = false
    private var handoffCaptured = false
    private val captureNonce = java.util.UUID.randomUUID().toString()
    private val allohaSessionCapture = AllohaSessionCapture(sourceUrl, captureNonce)

    fun start() {
        markDiscoveryStage("webViewCreated")
        registerCancellationCleanup()
        if (!canStart()) return

        runCatching(::loadPlayerFrame).onFailure { failure ->
            finish(Result.failure(failure))
        }
    }

    private fun registerCancellationCleanup() {
        continuation.invokeOnCancellation {
            if (termination.tryTerminate()) handler.post(::cleanupAfterTermination)
        }
    }

    private fun canStart(): Boolean = continuation.isActive && !termination.isTerminated

    private data class DiscoveryBridge(val origin: String, val script: String, val methods: Set<String>)

    private fun discoveryBridge(): DiscoveryBridge? {
        if (isAllohaIframe) return DiscoveryBridge(
            runtimeDocumentStartOriginRule(sourceUrl),
            allohaDocumentScript(),
            setOf("captureResponse", "handoffSession", "captureSession"),
        )
        if (!isVkIframe || !page.supportsDocumentStartScript) return null
        val script = vkUnavailableScript(sourceUrl, STREAM_WEBVIEW_DISCOVERY_BRIDGE_NAME, captureNonce) ?: return null
        return DiscoveryBridge(VK_EMBED_ORIGIN, script, setOf("failed"))
    }

    private fun loadPlayerFrame() {
        handler.postDelayed({ finishWithCapturedPlaybackOrFailure(deadlineReached = true) }, STREAM_WEBVIEW_RESOLVE_TIMEOUT_MS)
        val bridge = discoveryBridge()
        page.load(
            PageConfig(
                baseUrl = siteBaseUrl,
                html = playerFrameHtml(),
                userAgent = if (isAllohaIframe) null else BROWSER_USER_AGENT,
                // VK waits for the preview and viewport before requesting its manifest.
                loadImages = isVkIframe,
                requireGesture = isVkIframe,
                allowMixedContent = true,
                scriptOrigin = bridge?.origin,
                documentScript = bridge?.script,
                bridgeName = bridge?.let { STREAM_WEBVIEW_DISCOVERY_BRIDGE_NAME },
                bridgeMethods = bridge?.methods.orEmpty(),
                message = ::onBridgeMessage,
                intercept = ::interceptRequest,
                httpError = ::onHttpError,
                failed = { failure -> finish(Result.failure(failure)) },
            ),
        )
        markDiscoveryStage("loadRequested")
    }

    private fun allohaDocumentScript(): String = buildString {
        appendLine("window.__yummyCaptureNonce = ${JsonPrimitive(captureNonce)};")
        appendLine("window.__yummyExpectedProviderPage = ${JsonPrimitive(sourceUrl)};")
        appendLine("window.__yummyExpectedParentOrigin = ${JsonPrimitive(siteBaseUrl.urlOrigin().orEmpty())};")
        appendLine(ALLOHA_SESSION_CAPTURE_SCRIPT)
        appendLine(STREAM_PLAYER_DISCOVERY_BRIDGE_SCRIPT)
        preferredQuality.height?.let { appendLine(allohaPreferredQualityScript(it)) }
    }

    private fun onBridgeMessage(method: String, args: List<String?>) {
        if (termination.isTerminated) return
        val raw = args.firstOrNull() ?: return
        if (method == "failed") return handleVkFailure(raw)
        if (isAllohaIframe) onAllohaMessage(method, raw, args)
    }

    private fun onAllohaMessage(method: String, raw: String, args: List<String?>) {
        when (method) {
            "captureResponse" -> captureJavascriptResponse(raw, args.getOrNull(1), args.getOrNull(2))
            "handoffSession" -> captureSessionHandoff(raw)
            "captureSession" -> if (allohaSessionCapture.record(raw)) handler.post(::onSessionReadinessChanged)
        }
    }

    private fun handleVkFailure(nonce: String) {
        if (!isVkIframe || nonce != captureNonce) return
        handler.post {
            if (capturedPlayback == null) finish(Result.failure(ProviderVideoUnavailable()))
        }
    }

    private fun isCurrentHandoff(raw: String): Boolean {
        val payload = raw.playerJsonObject() ?: return false
        return (payload["pageUrl"] as? JsonPrimitive)?.contentOrNull == sourceUrl &&
            (payload["captureNonce"] as? JsonPrimitive)?.contentOrNull == captureNonce
    }

    private fun captureSessionHandoff(raw: String) {
        if (!isCurrentHandoff(raw)) return
        allohaSessionCapture.record(raw)
        handler.post {
            if (!handoffPending || termination.isTerminated) return@post
            handoffCaptured = true
            markDiscoveryStage("handoffReceived")
            finishWithCapturedPlaybackOrFailure()
        }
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
        if (!isMetadataCandidate(url, body)) return

        val playbackHeaders = forwardedPlaybackHeaders(url, capturedRequestHeaders[url].orEmpty())
        val metadataCapture = runCatching {
            inspectPlayerMetadataResponse(url, playbackHeaders, body)
        }.getOrNull()
        val capturedSubtitle = runCatching {
            capture?.materializeCapturedBody(
                url = url,
                contentType = contentType,
                body = body,
                cacheGeneration = subtitleCacheGeneration,
            )
        }.getOrNull()

        handler.post { capturePlayerMetadata(metadataCapture ?: PlayerMetadataCapture(), capturedSubtitle) }
    }

    private fun isMetadataCandidate(url: String, body: String): Boolean =
        playerMetadataInspector.isInspectableUrl(url) ||
            subtitleMetadataParser.isResolvableCandidate(url) ||
            body.looksLikePlayerMetadataBody()

    private fun onHttpError(url: String, statusCode: Int) {
        if (isBlockedRequest(url)) return
        val policy = continuation.context[HttpRequestPolicy] ?: return
        if (handleOptionalSubtitleError(url, statusCode, policy)) return
        if (isPlaybackResource(url)) reportPlaybackError(policy, statusCode)
    }

    private fun isPlaybackResource(url: String): Boolean = url == sourceUrl || url.isCapturedPlaybackUrl()

    private fun reportPlaybackError(policy: HttpRequestPolicy, statusCode: Int) {
        try {
            policy.onResponse(statusCode)
        } catch (failure: DownloadSourceCoolingDown) {
            finish(Result.failure(failure))
        } catch (failure: SourceHttpRestricted) {
            finish(Result.failure(failure))
        }
    }

    private fun handleOptionalSubtitleError(url: String, statusCode: Int, policy: HttpRequestPolicy): Boolean {
        // Subtitle playlists also end in .m3u8; they are not the video source.
        if (!isOptionalSubtitleRequest(url)) return false
        if (policy !is PlaybackResolveRequestPolicy) return downloadingAlloha && statusCode == 403
        reportSubtitleError(policy, statusCode)
        return true
    }

    private fun reportSubtitleError(policy: PlaybackResolveRequestPolicy, statusCode: Int) {
        try {
            policy.subtitlePolicy().onResponse(statusCode)
        } catch (_: SourceHttpRestricted) {
            // Stop optional subtitle work without invalidating the captured video.
        }
    }

    private fun isBlockedRequest(url: String): Boolean =
        PlaybackUrlPolicy.isAdvertising(url) || (isAllohaIframe && isAllohaAdvertisingRequest(url, sourceUrl))

    private fun interceptRequest(request: PageRequest): PageResponse? {
        if (termination.isTerminated) return emptyInterceptedResponse()
        if (isBlockedRequest(request.url)) {
            return PageResponse("text/plain", "UTF-8", 410, "Gone", emptyMap(), ByteArray(0))
        }
        return interceptAllowedRequest(request)
    }

    private fun interceptAllowedRequest(request: PageRequest): PageResponse? {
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

    private fun emptyInterceptedResponse() = PageResponse("text/plain", ByteArray(0))

    private fun interceptActiveRequest(request: PageRequest): PageResponse? {
        val url = request.url
        val method = request.method
        val requestHeaders = request.requestHeaders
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
    ): PageResponse? {
        // Sidecar subtitles are not written to the offline video. Do not fetch them or
        // adopt their request headers as media-session credentials.
        if (downloadingAlloha && isOptionalSubtitleRequest(url)) return emptyInterceptedResponse()
        val playbackHeaders = observePlaybackHeaders(url, requestHeaders)
        if (isOptionalSubtitleRequest(url)) return interceptSubtitle(url, playbackHeaders)
        return interceptInspectablePlayerMetadata(url, playbackHeaders)
            ?: capturePlaybackRequest(url, playbackHeaders)
    }

    private fun observePlaybackHeaders(url: String, requestHeaders: Map<String, String>): Map<String, String> {
        val sessionChanged = isAllohaIframe && allohaSessionCapture.observeRequest(url, requestHeaders)
        val playbackHeaders = forwardedPlaybackHeaders(url, requestHeaders)
        capturedRequestHeaders[url] = playbackHeaders
        captureAllohaPlaybackHeaders(url, playbackHeaders)
        // Apply the matching media headers before a ready session can complete.
        if (sessionChanged) handler.post(::onSessionReadinessChanged)
        return playbackHeaders
    }

    private fun interceptSubtitle(url: String, playbackHeaders: Map<String, String>): PageResponse? {
        val track = subtitleMetadataParser.potentialTrack(url) ?: ResolvedSubtitleTrack(url)
        if (capture == null) {
            // Keep the original URL and headers when the host has no local subtitle cache.
            handler.post { captureSubtitleTracks(listOf(track.copy(headers = playbackHeaders))) }
            return null
        }
        if (!track.uri.isHlsPlaylistUrl()) return interceptDirectSubtitle(url, playbackHeaders)
        capturePotentialSubtitleTrack(track, playbackHeaders)
        // Already materialized for native playback. Do not fetch/inspect this playlist again.
        return emptyInterceptedResponse()
    }

    private fun captureAllohaPlaybackHeaders(
        url: String,
        playbackHeaders: Map<String, String>,
    ) {
        if (!isAllohaIframe || !url.isCapturedPlaybackUrl()) return
        handler.post {
            val playback = capturedPlayback ?: return@post
            if (playback.url != url) return@post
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
        readInterceptedRequest {
            capture?.validateTracks(listOf(trackWithHeaders), playbackHeaders, subtitleCacheGeneration)
        }?.takeIf { it.isNotEmpty() }
            ?.let { tracks -> handler.post { captureSubtitleTracks(tracks) } }
    }

    private fun <T> readInterceptedRequest(action: suspend () -> T): T? =
        runCatching { termination.runRequest(action) }.getOrElse { failure ->
            if (failure is DownloadSourceCoolingDown || failure is SourceHttpRestricted) throw failure
            null
        }

    private fun HttpResponseSnapshot.hasReadableBody() = isSuccessful && body.isNotEmpty()

    private fun interceptDirectSubtitle(
        url: String,
        playbackHeaders: Map<String, String>,
    ): PageResponse? {
        val response = readInterceptedRequest {
            withOptionalPlaybackSubtitles<HttpResponseSnapshot?>(null) {
                val preparation = continuation.context[SubtitlePreparation]
                if (preparation == null) providerStreamResolver.getResponse(url, playbackHeaders)
                else preparation.response(url, playbackHeaders)
            }
        } ?: return emptyInterceptedResponse()
        if (response.hasReadableBody()) {
            runCatching {
                capture?.materializeCapturedBody(
                    url = url,
                    contentType = response.mimeType,
                    body = response.bodyString(),
                    cacheGeneration = subtitleCacheGeneration,
                )
            }.getOrNull()?.let { track -> handler.post { captureSubtitleTracks(listOf(track)) } }
        }
        return response.toPageResponse()
    }

    private fun interceptInspectablePlayerMetadata(
        url: String,
        playbackHeaders: Map<String, String>,
    ): PageResponse? {
        if (!playerMetadataInspector.isInspectableUrl(url)) return null
        val response = readInterceptedRequest { providerStreamResolver.getResponse(url, playbackHeaders) } ?: return null
        if (response.hasReadableBody()) {
            runCatching {
                inspectPlayerMetadataResponse(url, playbackHeaders, response.bodyString())
            }.onSuccess { capture -> handler.post { capturePlayerMetadata(capture) } }
        }
        return response.toPageResponse()
    }

    private fun capturePlaybackRequest(
        url: String,
        playbackHeaders: Map<String, String>,
    ): PageResponse? {
        if (isAllohaIframe || !isPlaybackCandidate(url)) return null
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

    private fun isPlaybackCandidate(url: String): Boolean {
        if (url == sourceUrl || !url.isCapturedPlaybackUrl()) return false
        // A nested player can itself have a URL like ?preview=clip.mp4.
        // Only VK and CVH also accept extensionless CDN requests.
        return acceptsExtensionlessMedia || url.mimeTypeFromUrl() != null
    }

    private fun captureForwardedHeadersIfNeeded(
        url: String,
        requestHeaders: Map<String, String>,
    ) {
        if (url.isBlank()) return
        capturedRequestHeaders[url] = forwardedPlaybackHeaders(url, requestHeaders)
    }

    private fun capturePlayerMetadata(capture: PlayerMetadataCapture, subtitle: ResolvedSubtitleTrack? = null) {
        capture.playback?.let(::capturePlayback)
        captureSubtitleTracks(if (subtitle == null) capture.subtitles else capture.subtitles + subtitle)
        captureEmbeddedSubtitleTracks(
            tracks = capture.embeddedSubtitles,
            hasEmbeddedSubtitles = capture.hasEmbeddedSubtitles,
        )
    }

    private fun emptyProgressivePlaybackResponse(url: String): PageResponse {
        return PageResponse(
            url.mimeTypeFromUrl() ?: "text/plain",
            ByteArray(0),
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

    private fun HttpResponseSnapshot.toPageResponse(): PageResponse {
        if (code in 300..399) throw IOException("Player returned unsupported HTTP $code")
        return PageResponse(
            mimeType ?: urlMimeTypeFallback(),
            encoding,
            code,
            message,
            headers,
            body,
        )
    }

    private fun urlMimeTypeFallback(): String = "application/json"

    private fun capturePlayback(playback: CapturedPlayback) {
        if (termination.isTerminated || isBlockedRequest(playback.url)) return
        knownPlaybackUrls.add(playback.url)
        playback.alternatives.mapTo(knownPlaybackUrls) { it.url }
        val enrichedPlayback = playback.withObservedHeaders()
        val mergedPlayback = capturedPlayback?.mergeWith(enrichedPlayback) ?: enrichedPlayback
        if (capturedPlayback == mergedPlayback) return
        capturedPlayback = mergedPlayback
        markDiscoveryStage("stream")
        scheduleFinishAfterDiscoveryIdle()
    }

    private fun CapturedPlayback.withObservedHeaders(): CapturedPlayback {
        if (!isAllohaIframe) return this
        val observed = capturedRequestHeaders[url] ?: return this
        return copy(headers = observed)
    }

    private fun captureSubtitleTracks(tracks: List<ResolvedSubtitleTrack>) {
        if (termination.isTerminated || tracks.isEmpty()) return
        tracks.mapTo(knownSubtitleUrls) { it.uri }
        subtitlePreparation?.prefetch(tracks)
        if (capturedSubtitleTracks.addAll(tracks)) {
            markDiscoveryStage("subtitles")
            scheduleFinishAfterDiscoveryIdle()
        }
    }

    private fun isOptionalSubtitleRequest(url: String): Boolean = isKnownOptionalSubtitleRequest(
        url, sourceUrl, knownSubtitleUrls, knownPlaybackUrls,
    )

    private fun captureEmbeddedSubtitleTracks(
        tracks: List<ResolvedEmbeddedSubtitleTrack>,
        hasEmbeddedSubtitles: Boolean,
    ) {
        if (termination.isTerminated) return
        val added = capturedEmbeddedSubtitleTracks.addAll(tracks)
        if (recordEmbeddedSubtitleHint(hasEmbeddedSubtitles) || added) scheduleFinishAfterDiscoveryIdle()
    }

    private fun recordEmbeddedSubtitleHint(hasEmbeddedSubtitles: Boolean): Boolean {
        if (!hasEmbeddedSubtitles || capturedHasEmbeddedSubtitles) return false
        capturedHasEmbeddedSubtitles = true
        return true
    }

    private fun scheduleFinishAfterDiscoveryIdle() {
        if (termination.isTerminated || capturedPlayback == null) return
        val now = browserClockMs()
        val delayMs = discoveryWindow.onMetadata(now, waitForRuntimeSubtitles,
            capturedSubtitleTracks.isNotEmpty(), isAllohaIframe)
        discoveryVersion += 1
        val scheduledVersion = discoveryVersion
        handler.postDelayed({ finishDiscoveryIfCurrent(scheduledVersion) }, delayMs)
    }

    private fun finishDiscoveryIfCurrent(version: Int) {
        if (termination.isTerminated || version != discoveryVersion) return
        markDiscoveryStage("optionalDiscoveryElapsed")
        finishWithCapturedPlaybackOrFailure()
    }

    private fun onSessionReadinessChanged() {
        if (termination.isTerminated) return
        markDiscoveryStage("sessionObserved")
        allohaSessionCapture.readinessSummary().split(',').filter { it.endsWith("=true") }.forEach {
            markDiscoveryStage(it.substringBefore('='))
        }
        // Credentials and headers are prerequisites, not new optional subtitle discoveries.
        if (capturedPlayback != null && discoveryWindow.isElapsed(browserClockMs())) {
            finishWithCapturedPlaybackOrFailure()
        }
    }

    private fun markDiscoveryStage(stage: String) {
        if (isAllohaIframe) discoveryTimings.putIfAbsent(stage, browserClockMs() - startedAtUptimeMs)
    }

    private fun finishWithCapturedPlaybackOrFailure(deadlineReached: Boolean = false) {
        val playback = capturedPlayback ?: return finishWithoutCapturedPlayback()
        capturedPlaybackResult(playback, deadlineReached)?.let(::finish)
    }

    private fun capturedPlaybackResult(playback: CapturedPlayback, deadlineReached: Boolean): Result<ResolvedVideoStream>? {
        val browserLanguage = browserAcceptLanguage()
        val stream = playbackStream(playback, browserLanguage)
        if (!isAllohaIframe) return Result.success(stream)
        val session = initializedSession(stream, browserLanguage, deadlineReached) ?: return null
        if (!isAllohaHandoffCaptured(deadlineReached)) return null
        return Result.success(stream.copy(sessionDescriptor = session))
    }

    private fun initializedSession(
        stream: ResolvedVideoStream,
        browserLanguage: String?,
        deadlineReached: Boolean,
    ): AllohaSessionDescriptor? {
        val telemetry = telemetryDescriptor(browserLanguage)
        val descriptor = sessionDescriptor(stream, browserLanguage)
        if (isAllohaSessionReady(descriptor, telemetry)) return descriptor?.copy(telemetry = telemetry)
        if (deadlineReached) {
            val summary = allohaSessionCapture.readinessSummary()
            finish(Result.failure(IOException("Alloha: playback session initialization did not complete ($summary)")))
        }
        return null
    }

    private fun isAllohaSessionReady(
        descriptor: AllohaSessionDescriptor?,
        telemetry: AllohaHttpTelemetryDescriptor?,
    ): Boolean = allohaSessionCapture.contentOnlyReady && descriptor != null && telemetry != null

    private fun browserAcceptLanguage(): String? = if (isAllohaIframe) allohaSessionCapture.browserAcceptLanguage(
        page.version,
    ) else null

    private fun playbackStream(playback: CapturedPlayback, browserLanguage: String?): ResolvedVideoStream = playback.toStream(
        subtitles = capturedSubtitleTracks.toList(),
        embeddedSubtitles = capturedEmbeddedSubtitleTracks.toList(),
        hasEmbeddedSubtitles = capturedHasEmbeddedSubtitles,
    ).let { stream ->
        if (!isAllohaIframe) stream else stream.copy(
            headers = stream.headers.filterKeys {
                !it.equals("User-Agent", true) && (browserLanguage == null || !it.equals("Accept-Language", true))
            } + ("User-Agent" to page.userAgent) +
                (browserLanguage?.let { mapOf("Accept-Language" to it) } ?: emptyMap()),
        )
    }

    private fun telemetryDescriptor(browserLanguage: String?) = allohaSessionCapture.telemetryDescriptor { endpoint, observed ->
        buildMap {
            observed.forEach { (name, value) ->
                if (name.lowercase() !in setOf("cookie", "user-agent", "referer", "origin",
                        "accept-language", "connection", "host", "content-length", "content-type",
                        "accept-encoding", "transfer-encoding", "te", "trailer", "upgrade",
                        "proxy-authorization", "proxy-authenticate")) put(name, value)
            }
            put("User-Agent", page.userAgent)
            put("Referer", sourceUrl)
            put("Origin", sourceUrl.urlOrigin().orEmpty())
            browserLanguage?.let { put("Accept-Language", it) }
            putDefaultHeader("Sec-Fetch-Site", "same-origin")
            putDefaultHeader("Sec-Fetch-Mode", "cors")
            putDefaultHeader("Sec-Fetch-Dest", "empty")
            page.cookie(endpoint)?.takeIf { it.isNotBlank() }?.let { put("Cookie", it) }
        }
    }

    private fun MutableMap<String, String>.putDefaultHeader(name: String, value: String) {
        if (keys.none { it.equals(name, ignoreCase = true) }) put(name, value)
    }

    private fun sessionDescriptor(stream: ResolvedVideoStream, browserLanguage: String?) =
        allohaSessionCapture.descriptor(stream) { socketUrl ->
            buildMap {
                put("Origin", sourceUrl.urlOrigin() ?: "https://alloha.yani.tv")
                put("User-Agent", page.userAgent)
                browserLanguage?.let { put("Accept-Language", it) }
                val cookieUrl = socketUrl.replaceFirst(Regex("^ws"), "http")
                page.cookie(cookieUrl)?.takeIf { it.isNotBlank() }?.let { put("Cookie", it) }
            }
        }

    private fun isAllohaHandoffCaptured(deadlineReached: Boolean): Boolean {
        if (handoffCaptured) return true
        markDiscoveryStage("sessionReady")
        if (deadlineReached) {
            finish(Result.failure(IOException("Alloha: final session capture did not complete (${allohaSessionCapture.readinessSummary()},handoffPending=$handoffPending)")))
        } else if (!handoffPending) {
            handoffPending = true
            markDiscoveryStage("handoffRequested")
            page.evaluate(
                "document.querySelector('iframe').contentWindow.postMessage('__yummySessionHandoff', " +
                    "${JsonPrimitive(sourceUrl.urlOrigin().orEmpty())});",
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
            host.logTiming("AllohaDiscovery success=${result.isSuccess} timingMs=$discoveryTimings")
        }
        cleanupAfterTermination()
        if (continuation.isActive) {
            result
                .onSuccess { continuation.resume(it.copy(runtimeMetadataResolved = waitForRuntimeSubtitles)) }
                .onFailure { continuation.resumeWithException(it) }
        }
    }

    private fun cleanupAfterTermination() {
        handler.cancel()
        runCatching { page.close() }
    }

    private fun playerFrameHtml(): String {
        val frameUrl = sourceUrl.replace("&", "&amp;").replace("\"", "&quot;")
            .replace("'", "&#39;").replace("<", "&lt;").replace(">", "&gt;")
        return """
            <!doctype html>
            <html>
                <head><meta name="referrer" content="no-referrer-when-downgrade"></head>
                <body style="margin:0;background:#000">
                    <iframe
                        src="$frameUrl"
                        width="1280"
                        height="720"
                        allow="accelerometer *; autoplay *; clipboard-write *; encrypted-media *; gyroscope *; picture-in-picture *; fullscreen *"
                        allowfullscreen>
                    </iframe>
                </body>
            </html>
        """.trimIndent()
    }

    private fun String.normalizeAgainst(baseUrl: String): String {
        return normalizeVideoUrlAgainstBase(baseUrl, fallbackSiteBaseUrl())
    }
}

fun CapturedPlayback.mergeWith(newer: CapturedPlayback): CapturedPlayback {
    if (hasDifferentAudio(newer)) return this
    if (url != newer.url) return preferredPlayback(newer)
    val audio = providerAudioId ?: newer.providerAudioId
    val selectedHeight = selectedVideoHeight ?: newer.selectedVideoHeight
    return newer.copy(
        mimeType = newer.mimeType ?: mimeType,
        headers = newer.headers.ifEmpty { headers },
        maxVideoHeight = maxOfOrNull(maxVideoHeight, newer.maxVideoHeight),
        availableQualities = (availableQualities + newer.availableQualities).normalizedSourceQualities(),
        selectedVideoHeight = selectedHeight,
        alternatives = mergedAlternatives(newer, audio, selectedHeight),
        providerAudioId = audio,
        skipPlaybackProbe = skipPlaybackProbe || newer.skipPlaybackProbe,
    )
}

private fun CapturedPlayback.hasDifferentAudio(newer: CapturedPlayback): Boolean =
    providerAudioId != null && newer.providerAudioId != null && newer.providerAudioId != providerAudioId

private fun CapturedPlayback.mergedAlternatives(newer: CapturedPlayback, audio: String?, height: Int?) =
    (alternatives + newer.alternatives)
        .filter { it.providerAudioId == audio && it.videoHeight != height && it.url != url }
        .distinctBy { it.videoHeight }

// Prefer provider metadata over a preload and a manifest over a raw initialization
// fragment. Requests of equal authority cannot replace the selected stream.
private fun CapturedPlayback.preferredPlayback(newer: CapturedPlayback): CapturedPlayback = when {
    selectedVideoHeight != null -> this
    newer.selectedVideoHeight != null -> newer
    skipPlaybackProbe -> this
    newer.skipPlaybackProbe -> newer
    url.isProgressivePlaybackUrl() && newer.url.looksLikeAdaptiveStreamUrl(newer.mimeType) -> newer
    else -> this
}

fun CapturedPlayback.withHeadersFor(
    playbackUrl: String,
    playbackHeaders: Map<String, String>,
): CapturedPlayback = if (url == playbackUrl) copy(headers = playbackHeaders) else this

class WebViewSessionTermination(private val context: CoroutineContext = EmptyCoroutineContext) {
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
    if (!waitForRuntimeSubtitles) return STREAM_WEBVIEW_PLAYBACK_DISCOVERY_IDLE_MS
    if (!isAllohaIframe) return STREAM_WEBVIEW_DISCOVERY_IDLE_MS
    val idleMs = if (hasCapturedSubtitles) STREAM_WEBVIEW_DISCOVERY_IDLE_MS else STREAM_WEBVIEW_SUBTITLE_DISCOVERY_GRACE_MS
    // Session/token/header discoveries must not restart a full subtitle grace period.
    // This only ends optional discovery; finish still waits for required session credentials.
    val elapsed = elapsedSincePlaybackDiscoveryMs.coerceIn(0L, STREAM_WEBVIEW_SUBTITLE_DISCOVERY_GRACE_MS)
    return minOf(idleMs, STREAM_WEBVIEW_SUBTITLE_DISCOVERY_GRACE_MS - elapsed)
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

const val STREAM_WEBVIEW_RESOLVE_TIMEOUT_MS = 30_000L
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

private fun String.playerJsonObject(): JsonObject? =
    runCatching { VIDEO_RESOLVER_JSON.parseToJsonElement(this) as? JsonObject }.getOrNull()

// AllohaRuntimeStreams
fun String.extractAllohaRuntimeStreams(baseUrl: String): List<AllohaRuntimeStream> {
    val payload = playerJsonObject() ?: return emptyList()
    val selectedSource = payload["currentSource"] as? JsonObject ?: payload.defaultAllohaSource()
    val selectedAudio = selectedSource?.allohaAudioId()
    val streams = payload.allohaRuntimeSourceContainers()
        .flatMap { source -> source.collectAllohaRuntimeStreams(baseUrl, inheritedHeight = null, inheritedAudioId = null) }
        .filter { selectedAudio == null || it.providerAudioId == selectedAudio }
        .groupBy { it.url }
        .values.map { matches -> matches.resolveRuntimeAudio() }
    val audio = selectedAudio ?: streams.firstOrNull()?.providerAudioId
    // When the provider omits track IDs, two separate quality maps need not be the same dub.
    val sourceStreams = if (audio == null && selectedSource?.get("quality") is JsonObject) {
        selectedSource.collectAllohaRuntimeStreams(baseUrl, inheritedHeight = null, inheritedAudioId = null)
    } else streams
    return sourceStreams.filter { it.providerAudioId == audio }.distinctBy { it.url }.distinctBy { it.height }
}

// Some pages omit the track id from currentSource but include it for the same URL in hlsSource.
private fun List<AllohaRuntimeStream>.resolveRuntimeAudio(): AllohaRuntimeStream {
    val first = first()
    if (first.providerAudioId != null || size == 1) return first
    return first.copy(providerAudioId = mapNotNull { it.providerAudioId }.distinct().singleOrNull())
}

internal fun String.isAllohaRuntimeStatePayload(): Boolean {
    val payload = playerJsonObject() ?: return false
    return payload.keys.any { it in ALLOHA_RUNTIME_STATE_KEYS }
}

private fun JsonObject.allohaRuntimeSourceContainers(): List<JsonElement> {
    return listOfNotNull(
        this["currentSource"],
        defaultAllohaSource(),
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
        is JsonArray -> if (inheritedHeight != null) {
            firstOrNull()?.collectAllohaRuntimeStreams(baseUrl, inheritedHeight, inheritedAudioId).orEmpty()
        } else {
            flatMap { source -> source.collectAllohaRuntimeStreams(baseUrl, inheritedHeight, inheritedAudioId) }
        }
        is JsonObject -> collectAllohaRuntimeObjectStreams(baseUrl, inheritedHeight, inheritedAudioId)
        is JsonPrimitive -> collectAllohaRuntimePrimitiveStreams(baseUrl, inheritedHeight, inheritedAudioId)
    }
}

private fun JsonObject.allohaAudioId(): String? =
    (this["audioId"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }

private fun JsonObject.collectAllohaRuntimeObjectStreams(
    baseUrl: String,
    inheritedHeight: Int?,
    inheritedAudioId: String?,
): List<AllohaRuntimeStream> {
    val audioId = allohaAudioId() ?: inheritedAudioId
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
    val url = contentOrNull?.substringBefore(" or ")?.extractDirectStreamUrls(baseUrl)?.firstOrNull() ?: return emptyList()
    return listOf(AllohaRuntimeStream(url = url, height = height, providerAudioId = inheritedAudioId))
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
    return url.isDirectSubtitleUrl()
}

private fun String.isDirectSubtitleUrl(): Boolean {
    val mimeType = subtitleMimeTypeFromUrl() ?: return false
    return !isHlsPlaylistUrl() && !mimeType.contains("mpegurl", ignoreCase = true)
}

private val ALLOHA_RUNTIME_QUALITY_KEYS = setOf(
    "quality",
    "label",
    "title",
    "name",
    "height",
    "resolution",
)
