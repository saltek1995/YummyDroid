package me.yummydroid.app.data

import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody

class ClientStreamResolverTest {
    private val video = VideoVariant(
        id = 1, animeId = 2, player = "Player", dubbing = "Studio", episode = "1",
        url = "https://player.test/show/1", index = 1, durationSeconds = null, views = 0,
    )

    @Test
    fun directAndExternalLinksDoNotContactAnyHost() = runBlocking {
        val client = OkHttpClient.Builder().addInterceptor { error("No network expected") }.build()
        for (extension in listOf("mp4", "m3u8", "mpd", "mkv", "avi")) {
            val url = "//cdn.test/720p/file.$extension?token=abc%2Fdef"
            val stream = resolveClientStream(video.copy(url = url), PreferredQuality.Auto, client)
            assertEquals("https:$url", stream.url)
            assertEquals(720, stream.maxVideoHeight)
        }
        for (url in listOf("https://youtu.be/abcd", "https://cdn.test/ads/spot.mp4", "file:///local.mp4")) {
            assertFailsWith<IOException> {
                resolveClientStream(video.copy(url = url), PreferredQuality.Auto, client)
            }
        }
    }

    @Test
    fun sessionMasterWaitsForRuntimeEvenWithAScreenTargetAndScopesUncachedCaptions() = runBlocking {
        var requests = 0
        val client = client { request -> requests++; response(request, "#EXTM3U") }
        val descriptor = AllohaSessionDescriptor(
            "wss://player.test/socket", emptyMap(), "{}", null, null, null, setOf("cdn.test"),
        )
        val processor = ResolvedStreamPostProcessor(
            client, SubtitleMetadataParser({ "https://player.test" }, kotlinx.serialization.json.Json), null,
        )
        val stream = ResolvedVideoStream(
            "https://cdn.test/master.m3u8", "application/x-mpegURL",
            mapOf("Cookie" to "private", "User-Agent" to "playback"),
            subtitles = listOf(ResolvedSubtitleTrack("https://cdn.test/ru.vtt"), ResolvedSubtitleTrack("https://other.test/en.vtt")),
            sessionDescriptor = descriptor, skipPlaybackProbe = true, runtimeMetadataResolved = true,
        )
        val result = processor.process(stream, playbackHeight = 1080)
        assertEquals(0, requests)
        assertEquals(stream.url, result.url)
        assertTrue(result.sessionDescriptor === descriptor)
        assertEquals(stream.headers, result.subtitles.first().headers)
        assertEquals(mapOf("User-Agent" to "playback"), result.subtitles.last().headers)
    }

    @Test
    fun screenAwareAutoStartsWithTheChosenMediaPlaylistAndRetainsOtherQualities() = runBlocking {
        val master = video.copy(url = "https://cdn.test/media/master.m3u8")
        val body = """
            #EXTM3U
            #EXT-X-STREAM-INF:BANDWIDTH=400000,RESOLUTION=640x360
            low.m3u8
            #EXT-X-STREAM-INF:BANDWIDTH=10000000,RESOLUTION=3840x2160
            uhd.m3u8
            #EXT-X-STREAM-INF:BANDWIDTH=3000000,RESOLUTION=1920x1080
            full.m3u8?sig=abc%2Fdef
        """.trimIndent()
        val requests = mutableListOf<String>()
        val client = client { request ->
            requests += request.url.toString()
            response(request, body)
        }
        val stream = resolveClientStream(master, PreferredQuality.Auto, client, screenHeightPx = 1080)
        assertEquals(master.url, requests.single())
        assertEquals("https://cdn.test/media/full.m3u8?sig=abc%2Fdef", stream.url)
        assertEquals(1080, stream.selectedVideoHeight)
        assertEquals(listOf(2160, 1080, 360), stream.availableQualities.map { it.height })
        val manual = resolveClientStream(master, PreferredQuality.P2160, client, screenHeightPx = 1080)
        assertEquals("https://cdn.test/media/uhd.m3u8", manual.url)
        val native = ClientStreamResolver(client, nativeTrackSelection = true, screenHeightPx = 1080)
        assertEquals(master.url, native.resolve(master).url)
        assertEquals(2, requests.size)
    }

    @Test
    fun masterWithAnExternalAudioGroupMustKeepItsAudio() = runBlocking {
        val master = video.copy(url = "https://cdn.test/master.m3u8")
        val body = """
            #EXTM3U
            #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="en",NAME="en",URI="eng.m3u8"
            #EXT-X-STREAM-INF:BANDWIDTH=8000000,RESOLUTION=3840x2160,AUDIO="en"
            uhd.m3u8
            #EXT-X-STREAM-INF:BANDWIDTH=3000000,RESOLUTION=1920x1080,AUDIO="en"
            full.m3u8
        """.trimIndent()
        val stream = resolveClientStream(master, PreferredQuality.Auto, client { response(it, body) }, screenHeightPx = 1080)
        assertEquals(master.url, stream.url)
        assertEquals(1080, stream.selectedVideoHeight)
    }

    @Test
    fun autoChoosesTheActualPageSourceForThisDisplay() = runBlocking {
        val page = """<video><source height="2160" src="high.mp4"><source height="1080" src="full.mp4"></video>"""
        val resolver = ClientStreamResolver(client { response(it, page) }, screenHeightPx = 1080)
        assertEquals("https://player.test/show/full.mp4", resolver.resolve(video).url)
        assertEquals("https://player.test/show/high.mp4", resolver.resolve(video, PreferredQuality.P2160).url)
    }

    @Test
    fun staticPageKeepsQualityMirrorsAndTracksWithoutEagerRequests() = runBlocking {
        val requests = mutableListOf<Request>()
        val page = """
            <video>
                <source height="1080" src="high.mp4">
                <source height="720" src="mid.mp4">
                <source height="720" src="https://mirror.test/mid.webm">
                <track kind="subtitles" srclang="ru" label="Signs" src="signs.vtt">
            </video>
        """.trimIndent()
        val client = client { request ->
            requests += request
            response(request, page)
        }
        val stream = resolveClientStream(video, PreferredQuality.P720, client)
        assertEquals(video.url, requests.single().url.toString())
        assertEquals("https://player.test/show/mid.mp4", stream.url)
        assertEquals(720, stream.selectedVideoHeight)
        assertEquals(listOf(1080, 720), stream.availableQualities.map { it.height })
        assertEquals("https://player.test", stream.headers["Origin"])
        assertEquals(emptyList(), stream.alternatives)
        assertEquals("https://player.test/show/signs.vtt", stream.subtitles.single().uri)
        assertEquals("ru", stream.subtitles.single().language)
    }

    @Test
    fun withoutBrowserAFrameMustSupplyPlayableMediaBeforeReachingDecoder() = runBlocking {
        for (url in listOf("https://yummyplayer.me/player/5029/1", "/iframeVK.html", "https://alloha.test/episode")) {
            val frame = video.copy(url = url)
            val client = client { response(it, """<video src="https://media.test/episode.mp4"></video>""") }
            val stream = resolveClientStream(frame, PreferredQuality.Auto, client)
            assertEquals("https://media.test/episode.mp4", stream.url)
            assertEquals("video/mp4", stream.mimeType)
            val dynamic = client { response(it, """<script src="/player.js"></script>""") }
            assertFailsWith<PlayerLayoutChanged> {
                resolveClientStream(frame, PreferredQuality.Auto, dynamic)
            }
        }
    }

    @Test
    fun browserAdapterOwnsInteractiveFramesAndRecoversDynamicPagesOnly() = runBlocking {
        val events = mutableListOf<String>()
        val discovered = ResolvedVideoStream(
            url = "https://media.test/episode.mp4", mimeType = "video/mp4",
            headers = emptyMap(), skipPlaybackProbe = true,
        )
        val browser = object : PlaybackBrowser {
            override val available = true

            override suspend fun discover(
                sourceUrl: String,
                siteBaseUrl: String,
                preferredQuality: PreferredQuality,
                waitForRuntimeSubtitles: Boolean,
            ): ResolvedVideoStream {
                events += "discover:$preferredQuality:$waitForRuntimeSubtitles"
                return discovered.copy(headers = mapOf("Referer" to sourceUrl))
            }

            override suspend fun bootstrapAlloha(
                sourceUrl: String,
                siteBaseUrl: String,
                preferredQuality: PreferredQuality,
            ): ResolvedVideoStream {
                events += "bootstrap"
                throw UnsupportedAllohaBootstrap()
            }

            override suspend fun withSubtitlePreparation(block: suspend () -> ResolvedVideoStream): ResolvedVideoStream {
                events += "prepare"
                return block()
            }

            override fun reportAllohaTimings(domainsMs: Long, streamMs: Long, postprocessMs: Long) {
                events += "completed"
            }
        }
        var player = "https://yummyplayer.me/player/5029/1?default_audio=491"
        val client = client { request ->
            events += request.url.encodedPath
            when (request.url.encodedPath) {
                "/player/5029/1" -> response(request, """<script src="/player.js"></script>""")
                "/api/v1/media/5029/episodes" -> response(request, """[
                    {"episode":"2","status":"ready","dubs":[{"studio":491,"status":"ready","player":"/wrong.mp4"}]},
                    {"episode":"1","status":"ready","dubs":[
                        {"studio":4910,"status":"ready","player":"/wrong-voice.mp4"},
                        {"studio":491,"status":"ready","player":"$player"}
                    ]}
                ]""")
                "/static" -> response(request, """<video src="media.mp4"></video>""")
                "/dynamic" -> response(request, """<script src="/player.js"></script>""")
                "/restricted" -> response(request, "", 429)
                else -> error("Unexpected network request")
            }
        }
        val resolver = ClientStreamResolver(client, browser = browser)
        val frame = resolver.resolve(video.copy(url = "https://yummyplayer.me/player/5029/1"))
        assertTrue(frame.isYummyFrame)
        assertEquals("https://player.test/media.mp4", resolver.resolve(video.copy(url = "https://player.test/static")).url)
        val dynamicPage = "https://player.test/dynamic"
        val stream = resolver.resolve(video.copy(url = dynamicPage), PreferredQuality.P720, waitForRuntimeSubtitles = false)
        assertEquals(dynamicPage, stream.headers["Referer"])
        assertFailsWith<SourceHttpRestricted> {
            resolver.resolve(video.copy(url = "https://player.test/restricted"))
        }
        resolver.resolve(video.copy(url = "https://alloha.test/episode"), PreferredQuality.Auto, waitForRuntimeSubtitles = false)
        assertEquals(
            listOf("/player/5029/1", "/static", "/dynamic", "discover:P720:false", "/restricted", "prepare", "bootstrap", "discover:Auto:true", "completed"),
            events,
        )
        val episode = video.copy(url = player, player = "Yummy")
        val download = DownloadSourceCooldowns(read = { 0L }, write = { _, _ -> error("Unexpected restriction") })
        suspend fun resolveMedia() = download.withDownloadSource(episode) {
            resolver.resolve(episode, PreferredQuality.P720, waitForRuntimeSubtitles = false)
        }
        assertTrue(!episode.supportsDownload())
        events.clear()
        assertTrue(resolver.resolve(episode).isYummyFrame)
        assertFailsWith<UnsupportedDownloadFormat> { resolveMedia() }
        assertEquals(listOf("/player/5029/1", "/api/v1/media/5029/episodes"), events)
        for (invalid in listOf("blob:https://media.test/1", "https://media.test/ads/spot.m3u8",
            "https://media.test/file.mp4?default_audio=4910", "https://media.test/manifest.bmp",
            "https://127.0.0.1/video.mp4", "https://media.test/frame?file=.mp4")) {
            player = invalid
            assertTrue(resolver.resolve(episode).isYummyFrame)
        }
        for (extension in listOf("mp4", "m3u8", "mpd")) {
            player = "https://media.test/720p/episode.$extension"
            assertFailsWith<UnsupportedDownloadFormat> { resolveMedia() }
            resolver.resolve(episode).let { stream ->
                assertEquals(player, stream.url)
                assertEquals(episode.url, stream.headers["Referer"])
                assertEquals("491", stream.providerAudioId)
                assertEquals(PlaybackProvider.Yummy, stream.provider)
                assertTrue(!stream.isBrowserFrame)
            }
        }
        assertTrue(events.chunked(2).all { it == listOf("/player/5029/1", "/api/v1/media/5029/episodes") })
        val refreshed = episode.copy(url = episode.url + "&parent_origin=new")
        assertTrue(refreshed.matchesDownloadSource(episode))
        assertTrue(!episode.copy(url = episode.url.replace("491", "4910")).matchesDownloadSource(episode))
        assertTrue(!episode.copy(url = frame.url).matchesDownloadSource(episode))
    }

    @Test
    fun failedPagesRetainHttpStatusAndServerCooldownAndStopAfterOneRequest() = runBlocking {
        for (status in listOf(403, 404, 429, 503)) {
            var requests = 0
            val client = client { request ->
                requests++
                response(request, "", status).newBuilder().header("Retry-After", "90").build()
            }
            val startedAt = System.currentTimeMillis()
            val failure = assertFailsWith<PlaybackHttpException> {
                resolveClientStream(video, PreferredQuality.Auto, client)
            }
            assertEquals(status, failure.statusCode)
            assertTrue(requireNotNull(failure.retryAtEpochMs) >= startedAt + 90_000)
            assertEquals(1, requests)
        }
    }

    @Test
    fun oversizedPageIsRejectedBeforeScanningForMedia() = runBlocking {
        val client = client { response(it, """<video src="a.mp4"></video>""" + "x".repeat(2 * 1024 * 1024)) }
        val failure = assertFailsWith<IOException> { resolveClientStream(video, PreferredQuality.Auto, client) }
        assertTrue(failure.message.orEmpty().contains("2 MiB"))
    }

    private fun client(serve: (Request) -> Response): OkHttpClient = OkHttpClient.Builder()
        .addInterceptor { serve(it.request()) }.build()

    private fun response(request: Request, body: String, code: Int = 200): Response =
        Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(code)
            .message("test").body(body.toResponseBody()).build()
}
