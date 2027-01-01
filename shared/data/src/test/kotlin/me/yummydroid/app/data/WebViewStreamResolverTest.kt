package me.yummydroid.app.data

import java.io.IOException
import java.net.ServerSocket
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class WebViewStreamResolverTest {
    @Test
    fun unnamedQualityEntriesUseTheirOwnHeightOrTheEnclosingQuality() {
        val body = """{"currentSource":{"quality":{
            "hd":"https://cdn.test/720p/index.m3u8",
            "sd":{"height":480,"file":"https://cdn.test/sd.mp4"},
            "360":{"quality":{"primary":["https://cdn.test/low.mp4","https://mirror.test/low.mp4"]}},
            "unknown":"https://cdn.test/unlabelled.mp4"
        }}}"""
        assertEquals(
            listOf(
                AllohaRuntimeStream("https://cdn.test/720p/index.m3u8", 720),
                AllohaRuntimeStream("https://cdn.test/sd.mp4", 480),
                AllohaRuntimeStream("https://cdn.test/low.mp4", 360),
            ),
            body.extractAllohaRuntimeStreams("https://player.test/"),
        )
    }

    @Test
    fun qualitySelectionCannotSwitchTranslationsOrInferAnUnknownAudioId() {
        val source = "https://cdn.test/selected.m3u8"
        val other = "https://cdn.test/different.m3u8"
        for ((selectedId, otherId) in listOf("dub" to "other", null to "other", "dub" to null, null to null)) {
            fun entry(id: String?, height: Int, url: String) =
                """{"audioId":${id?.let { "\"$it\"" }},"quality":{"$height":"$url"}}"""
            val body = """{"currentSource":${entry(selectedId, 480, source)},"hlsSource":[${entry(otherId, 1080, other)}]}"""
            val playback = inspectRuntime(body, PreferredQuality.P1080)
            assertEquals(source, playback.url)
            assertEquals(selectedId, playback.providerAudioId)
            assertEquals(480, playback.maxVideoHeight)
            assertEquals(listOf(480), playback.availableQualities.map { it.height })
            assertTrue(playback.alternatives.isEmpty())
        }
    }

    @Test
    fun onlyTheFirstUrlPerQualityIsKeptWithoutSharingCrossOriginHeaders() {
        val body = """{"currentSource":{"audioId":"dub","quality":{
            "480":"https://cdn.test/low.m3u8",
            "720":["https://media.test/hd.mp4","https://mirror.test/hd.mp4"],
            "1080":"https://cdn.test/high.m3u8 or https://mirror.test/high.m3u8"
        }}}"""
        val capture = inspectRuntime(body, PreferredQuality.P480)
        assertEquals("https://cdn.test/low.m3u8", capture.url)
        val variants = capture.toStream(emptyList(), emptyList(), false).alternatives
        assertEquals(listOf(720, 1080), variants.map { it.videoHeight })
        assertEquals(listOf("https://media.test/hd.mp4", "https://cdn.test/high.m3u8"), variants.map { it.url })
        assertTrue(variants.all { it.providerAudioId == "dub" })
        assertEquals("video/mp4", variants.first().mimeType)
        assertFalse("Cookie" in variants.first().headers)
        assertEquals("scoped", capture.headers["Cookie"])
    }

    private fun inspectRuntime(body: String, quality: PreferredQuality): CapturedPlayback {
        val page = "https://alloha.example/player"
        val base = "https://site.test/"
        val inspector = PlayerMetadataInspector(
            SubtitleMetadataParser({ base }, VIDEO_RESOLVER_JSON),
            PlaybackRequestHeaders({ base }) { null },
        ) { base }
        return requireNotNull(inspector.inspect(
            PlayerMetadataDocument(page, body, mapOf("Cookie" to "scoped")), page, base, quality,
        ).playback)
    }

    @Test
    fun currentOrDefaultTranslationTakesPrecedenceOverHigherResolutionInRuntimeMetadata() {
        val low = """{"audioId":"low","quality":{"480":"https://cdn.test/low.m3u8"}}"""
        val high = """{"audioId":"high","default":true,"quality":{"1080":"https://cdn.test/high.m3u8"}}"""
        val active = """{"currentSource":$low,"hlsSource":[$high,$low]}"""
        val default = """{"hlsSource":[$low,$high]}"""
        val lowDefault = """{"hlsSource":[
            {"audioId":"high","quality":{"1080":"https://cdn.test/high.m3u8"}},
            {"audioId":"low","default":true,"quality":{"480":"https://cdn.test/low.m3u8"}}
        ]}"""
        fun ids(body: String) = body.extractAllohaRuntimeStreams("https://player.test/")
            .map { it.providerAudioId }
        assertEquals(listOf("low"), ids(active))
        assertEquals(listOf("high"), ids(default))
        assertEquals(listOf("low"), ids(lowDefault))
    }

    @Test
    fun missingCurrentAudioCanOnlyBeFilledFromAnUnambiguousMatchForTheSameUrl() {
        val plain = """{"quality":{"480":"https://cdn.test/low.m3u8"}}"""
        fun source(id: String) = """{"audioId":"$id","quality":{"480":"https://cdn.test/low.m3u8"}}"""
        fun inferred(others: String) = """{"currentSource":$plain,"hlsSource":[$others]}"""
            .extractAllohaRuntimeStreams("https://player.test/").single().providerAudioId
        assertEquals("dub", inferred(source("dub")))
        assertNull(inferred(listOf(source("dub"), source("other")).joinToString()))
    }

    @Test
    fun explicitAudioIdIsMatchedBeforeDeduplicatingSharedUrls() {
        val body = """{"currentSource":{"audioId":73},"hlsSource":[
            {"audioId":"default","default":true,"quality":{"720":"https://cdn.test/shared.m3u8"}},
            {"audioId":73,"quality":{"720":"https://cdn.test/shared.m3u8","480":"https://cdn.test/low.m3u8"}}
        ]}"""
        val playback = inspectRuntime(body, PreferredQuality.P720)
        assertEquals("https://cdn.test/shared.m3u8", playback.url)
        assertEquals("73", playback.providerAudioId)
        assertEquals("73", playback.alternatives.single().providerAudioId)
        assertTrue(body.replaceFirst("73", "99").extractAllohaRuntimeStreams("https://player.test/").isEmpty())
    }

    @Test
    fun invalidPrimaryDoesNotPromoteAMirror() {
        val body = """{"currentSource":{"audioId":"dub","quality":{
            "720":"unavailable or https://mirror.test/hd.m3u8",
            "480":["unavailable","https://mirror.test/low.m3u8"]
        }}}"""
        assertTrue(body.extractAllohaRuntimeStreams("https://player.test/").isEmpty())
    }

    @Test
    fun pagePreloadDoesNotOverrideAutoOrExplicitQuality() {
        val body = """{"hlsSource":[{"quality":{
            "1080":"https://cdn.test/high.m3u8",
            "720":"https://cdn.test/medium.m3u8",
            "480":"https://cdn.test/preload.m3u8",
            "360":"https://cdn.test/low.m3u8"
        }}]}"""
        val requests = listOf(
            PreferredQuality.Auto.providerQuality(2160) to 1080,
            PreferredQuality.Auto.providerQuality(900) to 720,
            PreferredQuality.P360 to 360,
        )
        for ((quality, expected) in requests) {
            val capture = inspectRuntime(body, quality)
            val playback = capture.withHeadersFor("https://cdn.test/preload.m3u8", mapOf("Cookie" to "preload"))
            assertEquals(expected, playback.selectedVideoHeight)
            assertEquals(capture, playback)
            assertEquals("scoped", playback.headers["Cookie"])
            assertEquals(3, playback.alternatives.size)
        }
    }

    @Test
    fun vkCapturesExtensionlessMediaAndClosesTheBrowser() = runBlocking {
        withTimeout(5_000) {
            val browser = DiscoveryBrowser()
            val result = async { browser.resolve("https://site.example/iframeVK.html?episode=1&lang=ru") }
            val config = browser.loaded.await()
            assertTrue(config.loadImages && config.requireGesture && config.allowMixedContent)
            assertTrue("episode=1&amp;lang=ru" in config.html)
            assertNull(config.documentScript)
            assertNull(config.bridgeName)
            assertTrue(config.bridgeMethods.isEmpty())
            val ad = PageRequest("https://cdn.example/preroll.mp4", "GET", emptyMap())
            assertEquals(410, config.intercept(ad)?.statusCode)
            val subtitles = "https://cdn.example/episode.vtt"
            val media = "https://cdn.example/stream?file=episode.mp4"
            assertNull(config.intercept(PageRequest(subtitles, "GET", emptyMap())))
            assertNull(config.intercept(PageRequest(media, "GET", emptyMap())))
            val stream = result.await()
            assertEquals(media, stream.url)
            assertEquals(subtitles, stream.subtitles.single().uri)
            assertTrue(browser.closed.isCompleted)
        }
    }

    @Test
    fun genericFrameIgnoresPreviewQueriesAndLateRequestsAfterCapturingVideo() = runBlocking {
        withTimeout(5_000) {
            val browser = DiscoveryBrowser()
            val result = async { browser.resolve("https://site.example/embed/1") }
            val config = browser.loaded.await()
            assertNull(config.bridgeName)
            assertFalse(config.loadImages || config.requireGesture)
            val preview = PageRequest("https://site.example/frame?preview=clip.mp4", "GET", emptyMap())
            assertNull(config.intercept(preview))
            val video = PageRequest("https://cdn.test/video.mp4", "GET", emptyMap())
            assertNull(config.intercept(video.copy(method = "POST")))
            assertEquals("video/mp4", config.intercept(video)?.mimeType)
            assertEquals(video.url, result.await().url)
            assertEquals("text/plain", config.intercept(video)?.mimeType)
        }
    }

    @Test
    fun optionalSubtitleRefusalDoesNotStopMediaOrUnrelatedRequests() = runBlocking {
        withTimeout(5_000) {
            val browser = DiscoveryBrowser()
            val policy = PlaybackResolveRequestPolicy()
            val source = "https://site.example/embed/1"
            val result = async(policy) { runCatching { browser.resolve(source) } }
            val config = browser.loaded.await()
            config.httpError(source, 500)
            config.httpError("https://cdn.test/caption.vtt", 404)
            policy.subtitlePolicy().beforeRequest()
            config.httpError("https://cdn.test/caption.vtt", 403)
            assertFailsWith<SourceHttpRestricted> { policy.subtitlePolicy().beforeRequest() }
            config.httpError("https://cdn.test/style.css", 429)
            config.httpError("https://cdn.test/preroll.mp4", 403)
            policy.beforeRequest()
            config.httpError(source, 429)
            assertTrue(result.await().exceptionOrNull() is SourceHttpRestricted)
            assertTrue(browser.closed.isCompleted)
        }
    }

    @Test
    fun directSubtitleCacheOnlyReceivesSuccessfulNonemptyResponses() = runBlocking {
        withTimeout(5_000) {
            val browser = DiscoveryBrowser { request ->
                val path = request.url.encodedPath
                if (path == "/failed.vtt") throw IOException("Offline")
                val body = if (path == "/empty.vtt") "" else "WEBVTT\n"
                Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                    .code(if (path == "/missing.vtt") 404 else 200).message("Fixture")
                    .body(body.toResponseBody()).build()
            }
            val cache = object : CapturedSubtitleCache {
                override fun materializeCapturedBody(
                    url: String, contentType: String?, body: String, cacheGeneration: Long,
                ) = ResolvedSubtitleTrack("file:///${url.substringAfterLast('/')}")

                override suspend fun validateTracks(
                    tracks: List<ResolvedSubtitleTrack>, headers: Map<String, String>, cacheGeneration: Long,
                ) = error("Unexpected subtitle playlist")

                override suspend fun prepareTracks(
                    tracks: List<ResolvedSubtitleTrack>, headers: Map<String, String>, defer: Boolean,
                ) = error("Unexpected subtitle preparation")
            }
            val result = async { browser.resolve("https://site.example/embed/1", cache) }
            val config = browser.loaded.await()
            fun get(path: String) = config.intercept(PageRequest("https://cdn.test/$path", "GET", emptyMap()))
            assertTrue(get("failed.vtt")?.body?.isEmpty() == true)
            assertEquals(404, get("missing.vtt")?.statusCode)
            assertEquals(200, get("empty.vtt")?.statusCode)
            assertEquals(200, get("captions.vtt")?.statusCode)
            get("video.mp4")
            assertEquals("file:///captions.vtt", result.await().subtitles.single().uri)
        }
    }

    @Test
    fun interceptedManifestRetainsEmbeddedTracksAndDoesNotDuplicateCaptions() = runBlocking {
        withTimeout(5_000) {
            val body = """
                #EXTM3U
                #EXT-X-MEDIA:TYPE=CLOSED-CAPTIONS,GROUP-ID="cc",NAME="English",INSTREAM-ID="CC1"
                #EXT-X-STREAM-INF:BANDWIDTH=400000,CLOSED-CAPTIONS="cc"
                main.m3u8
            """.trimIndent()
            val browser = DiscoveryBrowser { request ->
                Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                    .body(body.toResponseBody()).build()
            }
            val result = async { browser.resolve("https://site.example/embed/1") }
            val config = browser.loaded.await()
            val manifest = PageRequest("https://alloha.example/player/master.m3u8", "GET", emptyMap())
            repeat(2) { assertEquals(body, config.intercept(manifest)?.body?.decodeToString()) }
            val stream = result.await()
            assertEquals(manifest.url, stream.url)
            assertTrue(stream.hasEmbeddedSubtitles)
            assertEquals("CC1", stream.embeddedSubtitles.single().id)
        }
    }

    @Test
    fun vkDiscoveryRecognizesTheManifestOnBothCdnFamiliesButNotMediaSegments() {
        for (host in listOf("vkvd615.okcdn.ru", "vklive8-9.vkuser.net")) {
            assertTrue("https://$host/?expires=42&type=1&ct=video".isVkDashManifestUrl())
            assertFalse("https://$host/?type=0".isVkDashManifestUrl())
            assertFalse("https://$host/?type=2".isVkDashManifestUrl())
            assertFalse("https://$host/segment?type=1".isVkDashManifestUrl())
            assertFalse("https://$host.example.org/?type=1".isVkDashManifestUrl())
        }
        assertFalse("https://other.vkuser.net/?type=1".isVkDashManifestUrl())
    }

    @Test
    fun vkRefusalStopsDiscoveryOnlyForTheCurrentSession() = runBlocking {
        withTimeout(5_000) {
            val browser = DiscoveryBrowser()
            val result = async {
                assertFailsWith<ProviderVideoUnavailable> {
                    browser.resolve("https://site.example/iframeVK.html?id=video-12_34")
                }
            }
            val config = browser.loaded.await()
            assertEquals("https://vk.ru", config.scriptOrigin)
            assertEquals(setOf("failed"), config.bridgeMethods)
            val nonce = requireNotNull(config.documentScript).substringAfter(".failed(\"").substringBefore('"')
            assertTrue(nonce.matches(Regex("[a-f0-9-]{36}")))
            config.message("failed", listOf("stale-session"))
            config.message("captureResponse", listOf(nonce))
            kotlinx.coroutines.withContext(browser.dispatcher) { assertFalse(browser.closed.isCompleted) }
            config.message("failed", listOf(nonce))
            val failure = result.await()
            assertTrue(browser.closed.isCompleted)
            assertFailsWith<ProviderVideoUnavailable> { failure.throwIfResolutionStopped() }
            Unit
        }
    }

    @Test
    fun allohaScopesItsBridgeToTheProviderAndClosesOnCancellation() = runBlocking {
        withTimeout(5_000) {
            val browser = DiscoveryBrowser()
            val session = launch { browser.resolve("https://alloha.example:8443/embed/1") }
            val config = browser.loaded.await()
            assertFalse(config.loadImages || config.requireGesture)
            assertNull(config.userAgent)
            assertEquals("https://alloha.example:8443", config.scriptOrigin)
            assertEquals("YummyResolverBridge", config.bridgeName)
            assertEquals(setOf("captureResponse", "handoffSession", "captureSession"), config.bridgeMethods)
            assertTrue(allohaPreferredQualityScript(720) in config.documentScript.orEmpty())
            session.cancelAndJoin()
            browser.closed.await()
        }
    }

    @Test
    fun allohaDownloadSkipsSidecarsButStopsAtTheFirstMediaRefusal() = runBlocking {
        withTimeout(5_000) {
            val browser = DiscoveryBrowser()
            val policy = DownloadSourceRequestPolicy(restrict = { code, _ -> DownloadSourceCoolingDown(1000L, code) })
            val result = async(policy) { runCatching { browser.resolve("https://alloha.example/embed/1") } }
            val config = browser.loaded.await()
            val caption = "https://cdn.test/subtitles.vtt"
            assertTrue(config.intercept(PageRequest(caption, "GET", emptyMap()))?.body?.isEmpty() == true)
            config.httpError(caption, 403)
            policy.beforeRequest()
            config.httpError("https://cdn.test/master.m3u8", 403)
            assertTrue(result.await().isFailure)
            assertTrue(browser.closed.isCompleted)
        }
    }

    @Test
    fun allohaHandoffIgnoresPreloadsBeforeAndAfterMetadata() = runBlocking {
        withTimeout(5_000) {
            val browser = DiscoveryBrowser()
            val page = "https://alloha.example/embed/1"
            val result = async { browser.resolve(page) }
            val config = browser.loaded.await()
            val nonce = requireNotNull(config.documentScript).substringAfter("__yummyCaptureNonce = \"").substringBefore('"')
            val selected = "https://cdn.test/selected.m3u8"
            val lower = "https://lower.test/low.m3u8"
            val mirror = "https://mirror.test/backup.m3u8"
            val other = "https://other.test/audio.m3u8"
            val body = """{"hlsSource":[
                {"audioId":"active","quality":{"720":"$selected or $mirror","480":"$lower"}},
                {"audioId":"other","quality":{"720":"$other"}}
            ]}"""
            val session = readySession(page, nonce)
            fun preload(url: String) {
                config.intercept(PageRequest(url, "GET", mapOf("Authorization" to "preload")))
            }
            preload(lower)
            config.message("captureResponse", listOf(page, "application/json", body))
            preload(mirror)
            preload(other)
            config.message("captureResponse", listOf(lower, "application/x-mpegURL", "#EXTM3U\n#EXTINF:5,\nchunk.ts"))
            val eventHeaders = mapOf("X-Event" to "fixture", "Cookie" to "stale", "Content-Length" to "10")
            config.intercept(PageRequest("https://alloha.example/events", "POST", eventHeaders))
            config.message("captureSession", listOf(session))
            browser.handoff.await()
            config.intercept(PageRequest(selected, "GET", mapOf("X-Media" to "selected")))
            config.message("handoffSession", listOf("invalid json"))
            config.message("handoffSession", listOf(session.replace(nonce, "other")))
            config.message("handoffSession", listOf(session.replace(page, "https://alloha.example/embed/2")))
            kotlinx.coroutines.withContext(browser.dispatcher) { assertFalse(browser.closed.isCompleted) }
            config.message("handoffSession", listOf(session))
            val stream = result.await()
            assertEquals(selected, stream.url)
            assertEquals("active", stream.providerAudioId)
            assertEquals(720, stream.selectedVideoHeight)
            assertEquals(lower, stream.alternatives.single().url)
            assertEquals("selected", stream.headers["X-Media"])
            assertFalse("Authorization" in stream.headers)
            val descriptor = stream.sessionDescriptor as AllohaSessionDescriptor
            assertEquals(setOf("cdn.test"), descriptor.mediaHosts)
            val headers = requireNotNull(descriptor.telemetry).endpointHeaders.getValue("/events")
            assertEquals("fixture", headers["X-Event"])
            assertFalse("Cookie" in headers || "Content-Length" in headers)
            assertEquals("same-origin", headers["Sec-Fetch-Site"])
            assertEquals("cors", headers["Sec-Fetch-Mode"])
            assertEquals("empty", headers["Sec-Fetch-Dest"])
        }
    }

    internal class DiscoveryBrowser(
        override val dispatcher: CoroutineDispatcher = Dispatchers.Default.limitedParallelism(1),
        private val loadFailure: IOException? = null,
        private val respond: (Request) -> Response = { error("Unexpected network request") },
    ) : PlaybackBrowserHost, PlaybackPage {
        override val userAgent = "Test browser"
        override val version = "1"
        val loaded = CompletableDeferred<PageConfig>()
        val handoff = CompletableDeferred<Unit>()
        val closed = CompletableDeferred<Unit>()

        override fun newPage() = this
        override fun load(config: PageConfig) {
            loadFailure?.let { throw it }
            loaded.complete(config)
        }
        override fun cookie(url: String): String? = null
        override suspend fun setCookie(url: String, value: String) = Unit
        override fun evaluate(script: String) {
            if ("__yummySessionHandoff" in script) handoff.complete(Unit)
        }
        override fun close() { closed.complete(Unit) }

        suspend fun resolve(source: String, cache: CapturedSubtitleCache? = null): ResolvedVideoStream {
            val client = OkHttpClient.Builder().addInterceptor { respond(it.request()) }.build()
            val resolver = ClientStreamResolver(client)
            val base = "https://site.example/"
            val headers = resolver.playbackRequestHeaders
            val subtitles = resolver.subtitleMetadataParser
            return WebViewStreamResolver(
                host = this,
                providerStreamResolver = resolver.providerStreamResolver,
                subtitleMetadataParser = subtitles,
                capture = cache,
                playbackRequestHeaders = headers,
                playerMetadataInspector = PlayerMetadataInspector(subtitles, headers) { base },
                fallbackSiteBaseUrl = { base },
            ).resolve(source, base, PreferredQuality.P720, waitForRuntimeSubtitles = false)
        }
    }

    @Test
    fun sessionReadinessChecksDoNotRestartOptionalDiscovery() {
        val window = WebViewDiscoveryWindow()
        assertFalse(window.isElapsed(10_000L)) // No stream discovered yet.
        assertEquals(1_200L, window.onMetadata(100L, true, true, true))
        for (now in listOf(200L, 800L, 1_299L)) assertFalse(window.isElapsed(now))
        assertTrue(window.isElapsed(1_300L))
        // Credentials arriving late can finish immediately, without another idle window.
        assertTrue(window.isElapsed(3_000L))
    }

    @Test
    fun newSubtitleMetadataStillGetsIdleTimeWithinOriginalGrace() {
        val window = WebViewDiscoveryWindow()
        assertEquals(4_000L, window.onMetadata(100L, true, false, true))
        assertEquals(1_200L, window.onMetadata(500L, true, true, true))
        assertFalse(window.isElapsed(1_699L))
        assertTrue(window.isElapsed(1_700L))
        assertEquals(200L, window.onMetadata(3_900L, true, true, true))
        assertTrue(window.isElapsed(4_100L))
    }

    @Test
    fun subtitleHintsDoNotClassifyVideoAsOptional() {
        val source = "https://alloha.example/player"
        val media = "https://alloha.example/tracks/video.m3u8?track=1"
        val subtitles = "https://alloha.example/video/subtitles.m3u8"
        assertFalse(isKnownOptionalSubtitleRequest(media, source, emptySet(), emptySet()))
        assertTrue(isKnownOptionalSubtitleRequest(subtitles, source, setOf(subtitles), emptySet()))
        assertFalse(isKnownOptionalSubtitleRequest(media, source, setOf(media), setOf(media)))
        assertFalse(isKnownOptionalSubtitleRequest(source, source, setOf(source), emptySet()))
        assertTrue(isKnownOptionalSubtitleRequest("https://cdn.example/sub.vtt", source, emptySet(), emptySet()))
    }

    @Test
    fun terminatingCaptureClosesItsBlockingHttpInterception() = runBlocking {
        ServerSocket(0).use { server ->
            val ready = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            val serverJob = launch(Dispatchers.IO) {
                server.accept().use { socket ->
                    val input = socket.getInputStream().bufferedReader()
                    while (!input.readLine().isNullOrEmpty()) { /* Drain request headers. */ }
                    ready.complete(Unit)
                    release.await()
                }
            }
            val client = OkHttpClient.Builder().readTimeout(10, TimeUnit.SECONDS).build()
            val termination = WebViewSessionTermination()
            val callback = launch(Dispatchers.IO) {
                assertFailsWith<CancellationException> {
                    termination.runRequest {
                        client.withCancellableResponse(Request.Builder().url("http://127.0.0.1:${server.localPort}/").build()) { it.code }
                    }
                }
            }
            try {
                withTimeout(3_000) {
                    ready.await()
                    assertTrue(termination.tryTerminate())
                    callback.join()
                }
                assertFailsWith<CancellationException> { termination.runRequest { error("Late request admitted") } }
            } finally {
                termination.tryTerminate()
                release.complete(Unit)
                callback.cancelAndJoin()
                serverJob.join()
                client.connectionPool.evictAll()
            }
        }
        Unit
    }

    @Test
    fun sessionAllowsExactlyOneTerminalTransition() {
        val termination = WebViewSessionTermination()

        assertFalse(termination.isTerminated)
        assertTrue(termination.tryTerminate())
        assertTrue(termination.isTerminated)
        assertFalse(termination.tryTerminate())
    }

    @Test
    fun playbackOnlyResolutionUsesShortIdleWindow() {
        assertEquals(
            250L,
            webViewDiscoveryIdleMs(
                waitForRuntimeSubtitles = false,
                hasCapturedSubtitles = false,
                isAllohaIframe = true,
            ),
        )
    }

    @Test
    fun runtimeProviderWaitsForLateSubtitleDiscovery() {
        assertEquals(
            4_000L,
            webViewDiscoveryIdleMs(
                waitForRuntimeSubtitles = true,
                hasCapturedSubtitles = false,
                isAllohaIframe = true,
            ),
        )
    }

    @Test
    fun capturedOrStaticSubtitlesUseNormalIdleWindow() {
        assertEquals(
            1_200L,
            webViewDiscoveryIdleMs(
                waitForRuntimeSubtitles = true,
                hasCapturedSubtitles = true,
                isAllohaIframe = true,
            ),
        )
        assertEquals(
            1_200L,
            webViewDiscoveryIdleMs(
                waitForRuntimeSubtitles = true,
                hasCapturedSubtitles = false,
                isAllohaIframe = false,
            ),
        )
    }

    @Test
    fun sessionUpdatesCannotKeepExtendingAllohaSubtitleDiscovery() {
        for (elapsed in listOf(0L, 1_000L, 3_900L, 4_000L, 12_000L, Long.MAX_VALUE)) {
            val remaining = (4_000L - elapsed.coerceAtMost(4_000L)).coerceAtLeast(0L)
            assertEquals(remaining, webViewDiscoveryIdleMs(true, false, true, elapsed))
            assertEquals(minOf(1_200L, remaining), webViewDiscoveryIdleMs(true, true, true, elapsed))
        }
        // A late session descriptor is checked immediately, rather than waiting four more seconds.
        assertEquals(0L, webViewDiscoveryIdleMs(true, false, true, 8_000L))
        assertEquals(250L, webViewDiscoveryIdleMs(false, false, true, 8_000L))
        assertEquals(1_200L, webViewDiscoveryIdleMs(true, false, false, 8_000L))
    }

    @Test
    fun documentStartScriptUsesExactRuntimePlayerOrigin() {
        assertEquals(
            "https://player.allohastream.example:8443",
            runtimeDocumentStartOriginRule("https://player.allohastream.example:8443/embed/14?episode=2"),
        )
        assertFailsWith<IOException> {
            runtimeDocumentStartOriginRule("not a URL")
        }
    }

    @Test
    fun capturedPlaybackMergeKeepsRuntimeQualitiesAndSkipProbeFlag() {
        val runtimePlayback = CapturedPlayback(
            url = "https://cdn.example.test/480/master.m3u8",
            mimeType = "application/x-mpegURL",
            headers = mapOf("Referer" to "https://alloha.yani.tv/"),
            maxVideoHeight = 1080,
            availableQualities = listOf(
                SourceQuality(height = 360),
                SourceQuality(height = 480),
                SourceQuality(height = 720),
                SourceQuality(height = 1080),
            ),
            selectedVideoHeight = 480,
            alternatives = listOf(
                PlaybackStreamAlternative("https://cdn.example.test/720/master.m3u8", null, emptyMap(), 720),
            ),
            skipPlaybackProbe = true,
        )
        val networkPlayback = CapturedPlayback(
            url = "https://cdn.example.test/480/master.m3u8",
            mimeType = "application/x-mpegURL",
            headers = mapOf("Origin" to "https://alloha.yani.tv"),
            maxVideoHeight = 480,
            skipPlaybackProbe = false,
        )

        val merged = runtimePlayback.mergeWith(networkPlayback)

        assertEquals(listOf(1080, 720, 480, 360), merged.availableQualities.mapNotNull(SourceQuality::height))
        assertEquals(480, merged.selectedVideoHeight)
        assertEquals(1080, merged.maxVideoHeight)
        assertEquals(runtimePlayback.alternatives, merged.alternatives)
        assertTrue(merged.skipPlaybackProbe)
    }

    @Test
    fun runtimePlaybackIsNotReplacedByLaterRawNetworkRequest() {
        val runtimePlayback = CapturedPlayback(
            url = "https://cdn.example.test/1080/master.m3u8",
            mimeType = "application/x-mpegURL",
            headers = mapOf("Referer" to "https://alloha.yani.tv/"),
            maxVideoHeight = 1080,
            selectedVideoHeight = 1080,
            skipPlaybackProbe = true,
        )
        val rawNetworkPlayback = CapturedPlayback(
            url = "https://cdn.example.test/protected/master.m3u8",
            mimeType = "application/x-mpegURL",
            headers = mapOf("Origin" to "https://alloha.yani.tv"),
            maxVideoHeight = null,
            skipPlaybackProbe = false,
        )

        val merged = runtimePlayback.mergeWith(rawNetworkPlayback)

        assertEquals(runtimePlayback.url, merged.url)
        assertEquals(1080, merged.selectedVideoHeight)
        assertTrue(merged.skipPlaybackProbe)
    }

    @Test
    fun onlyTheSelectedUrlCanRefreshHeaders() {
        val selected = "https://cdn.example.test/1080/master.m3u8"
        val lower = "https://cdn.example.test/480/master.m3u8"
        val playback = CapturedPlayback(
            selected, "application/x-mpegURL", emptyMap(), 1080, selectedVideoHeight = 1080,
            alternatives = listOf(PlaybackStreamAlternative(lower, null, emptyMap(), 480, "active")),
            skipPlaybackProbe = true, providerAudioId = "active",
        )
        val headers = mapOf("Authorization" to "captured")
        assertEquals(playback.copy(headers = headers), playback.withHeadersFor(selected, headers))
        for (different in listOf(lower, "https://mirror.test/1080/master.m3u8", "https://cdn.example.test/other.m3u8")) {
            assertEquals(playback, playback.withHeadersFor(different, headers))
            assertEquals(playback, playback.mergeWith(playback.copy(url = different, headers = headers)))
        }
        assertEquals(playback, playback.mergeWith(playback.copy(providerAudioId = "other", headers = headers)))
    }
}
