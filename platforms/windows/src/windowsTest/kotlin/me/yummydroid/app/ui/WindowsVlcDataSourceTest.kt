package me.yummydroid.app.ui

import java.io.File
import java.io.IOException
import java.net.InetAddress
import java.net.Proxy
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import me.yummydroid.app.data.ClientStreamResolver
import me.yummydroid.app.data.PreferredQuality
import me.yummydroid.app.data.ResolvedSubtitleTrack
import me.yummydroid.app.player.VideoPhase
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assume.assumeTrue
import me.yummydroid.app.data.PlaybackProvider
import me.yummydroid.app.data.PlaybackRuntimeSession
import me.yummydroid.app.data.PlaybackRuntimeState
import me.yummydroid.app.data.PlaybackSessionDescriptor
import me.yummydroid.app.player.VideoInput
import okhttp3.Dns
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate

class WindowsVlcDataSourceTest {
    private val local = OkHttpClient.Builder().proxy(Proxy.NO_PROXY).build()

    @Test fun hlsReportsDecodedHeightAndAllVariantsBelowTheRequestedCap() = withServer { server, client, url ->
        val vlc = windowsVlcDirectory(System.getProperty("jpackage.app-path"), System.getenv("ProgramFiles"))
        assumeTrue("Requires native VLC", vlc.resolve("libvlc.dll").isFile)
        val master = """
            #EXTM3U
            #EXT-X-VERSION:3
            #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="dub",NAME="Studio",DEFAULT=YES,AUTOSELECT=YES,URI="dub-660.m3u8"
            #EXT-X-STREAM-INF:BANDWIDTH=800000,RESOLUTION=854x480,CODECS="avc1.640016,mp4a.40.2",AUDIO="dub"
            track-480.m3u8
            #EXT-X-STREAM-INF:BANDWIDTH=1600000,RESOLUTION=1280x720,CODECS="avc1.64001f,mp4a.40.2",AUDIO="dub"
            track-720.m3u8
            #EXT-X-STREAM-INF:BANDWIDTH=400000,RESOLUTION=640x360,CODECS="avc1.640016,mp4a.40.2",AUDIO="dub"
            track-360.m3u8
        """.trimIndent() + "\n"
        val clips = listOf("track-720", "track-480", "track-360", "dub-660").associate { name ->
            "/$name.ts" to requireNotNull(javaClass.getResource("/media/native-quality/$name.mpegts")).readBytes()
        }
        val playlists = clips.keys.associate { path ->
            path.removeSuffix(".ts") + ".m3u8" to
                "#EXTM3U\n#EXT-X-VERSION:3\n#EXT-X-TARGETDURATION:6\n#EXTINF:6.0,\n$path\n#EXT-X-ENDLIST\n"
        } + ("/start" to master)
        val requested = CopyOnWriteArrayList<String>()
        server.dispatcher = object : okhttp3.mockwebserver.Dispatcher() {
            override fun dispatch(request: okhttp3.mockwebserver.RecordedRequest): MockResponse {
                val path = request.requestUrl?.encodedPath ?: return MockResponse().setResponseCode(400)
                requested.add(path)
                playlists[path]?.let {
                    return MockResponse().setHeader("Content-Type", "application/vnd.apple.mpegurl").setBody(it)
                }
                val clip = clips[path] ?: return MockResponse().setResponseCode(404)
                return MockResponse().setHeader("Content-Type", "video/mp2t").setBody(okio.Buffer().write(clip))
            }
        }
        val input = VideoInput(url, mimeType = "application/x-mpegURL", targetHeight = 1080)
        WindowsVlcEngine(input, mediaClient = client).use { engine ->
            engine.setVolume(0)
            engine.play()
            runBlocking {
                pictureAfter(engine, 0)
                pictureAfter(engine, engine.state.value.positionMs + 500)
            }
            val playing = engine.state.value
            assertEquals(720, playing.videoHeight)
            assertEquals(setOf(720, 480, 360), playing.videoQualities.map { it.height }.toSet())
            engine.pause()
            runBlocking { withTimeout(5_000) { engine.state.first { it.phase == VideoPhase.Paused } } }
            engine.seekTo(3_000)
            engine.play()
            val pixels = runBlocking { pictureAfter(engine, 3_300) }
            assertEquals(720, engine.state.value.videoHeight)
            assertTrue(pixels.all { (it and 0xff) > 200 && (it shr 8) < 0x3232 }, "Expected the blue 720p track")
        }
        assertTrue(requested.containsAll(listOf("/track-720.ts", "/dub-660.ts")), requested.toString())
        assertEquals(1, requested.count { it == "/start" }, requested.toString())
    }

    // Two local fMP4 HLS tracks: a moving 320x180 test pattern and silent AAC, at least six seconds.
    @Test fun cvhAutoDrawsMovingVideoWithSeparateAudioFromTheMaster() = withServer { server, client, url ->
        val path = System.getenv("YUMMYDROID_TEST_VLC_CVH")
        assumeTrue("Set YUMMYDROID_TEST_VLC_CVH to the split HLS fixture directory", !path.isNullOrBlank())
        val files = requireNotNull(File(requireNotNull(path)).listFiles()).filter { it.isFile }
            .associateBy { "/${it.name}" }
        val requested = CopyOnWriteArrayList<String>()
        val master = """
            #EXTM3U
            #EXT-X-VERSION:7
            #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="dub",NAME="Studio",DEFAULT=YES,AUTOSELECT=YES,URI="audio.m3u8"
            #EXT-X-STREAM-INF:BANDWIDTH=800000,CODECS="mp4a.40.2"
            standalone-audio.m3u8
            #EXT-X-STREAM-INF:BANDWIDTH=600000,RESOLUTION=320x180,CODECS="avc1.64000C,mp4a.40.2",AUDIO="dub"
            video.m3u8
        """.trimIndent() + "\n"
        server.dispatcher = object : okhttp3.mockwebserver.Dispatcher() {
            override fun dispatch(request: okhttp3.mockwebserver.RecordedRequest): MockResponse {
                val route = request.requestUrl?.encodedPath ?: return MockResponse().setResponseCode(400)
                requested.add(route)
                if (request.getHeader("Origin") != "https://player.cdnvideohub.com") return MockResponse().setResponseCode(403)
                val hls = "application/vnd.apple.mpegurl"
                if (route == "/start") return MockResponse().setHeader("Content-Type", hls).setBody(master)
                val file = files[route] ?: return MockResponse().setResponseCode(404)
                val type = when {
                    route.endsWith(".m3u8") -> hls
                    route.startsWith("/audio-") -> "audio/mp4"
                    else -> "video/mp4"
                }
                return MockResponse().setHeader("Content-Type", type).setBody(okio.Buffer().write(file.readBytes()))
            }
        }
        runBlocking { checkCvhVideo(client, url, "hlsUrl", 180, 0) }
        assertFalse("/standalone-audio.m3u8" in requested)
        for (track in listOf("video", "audio")) {
            assertTrue("/$track.m3u8" in requested && "/$track-init.mp4" in requested, requested.toString())
            assertTrue(requested.any { it.startsWith("/$track-") && it.endsWith(".m4s") }, requested.toString())
        }
    }

    @Test fun cvhProgressiveHasMovingPictureBothOnStartAndOnResume() = withServer { server, client, url ->
        val path = System.getenv("YUMMYDROID_TEST_VLC_CVH")
        assumeTrue("Set YUMMYDROID_TEST_VLC_CVH to the local CVH fixtures directory", !path.isNullOrBlank())
        val movie = File(path, "movie.mp4").readBytes()
        server.dispatcher = object : okhttp3.mockwebserver.Dispatcher() {
            override fun dispatch(request: okhttp3.mockwebserver.RecordedRequest): MockResponse {
                if (request.getHeader("Origin") != "https://player.cdnvideohub.com") return MockResponse().setResponseCode(403)
                return mp4Range(request, movie)
            }
        }
        runBlocking {
            checkCvhVideo(client, url, "mpegHighUrl", 720, 0)
            checkCvhVideo(client, url, "mpegHighUrl", 720, 1_250L, mixed = true)
        }
    }

    private fun mp4Range(request: okhttp3.mockwebserver.RecordedRequest, bytes: ByteArray): MockResponse {
        val response = MockResponse().setHeader("Content-Type", "video/mp4").setHeader("Accept-Ranges", "bytes")
        val range = request.getHeader("Range")?.removePrefix("bytes=")
        val start = range?.substringBefore('-')?.toIntOrNull() ?: 0
        val end = minOf(range?.substringAfter('-')?.toIntOrNull() ?: bytes.lastIndex, bytes.lastIndex)
        if (start !in 0..end) return response.setResponseCode(416).setHeader("Content-Range", "bytes */${bytes.size}")
        if (range != null) response.setResponseCode(206).setHeader("Content-Range", "bytes $start-$end/${bytes.size}")
        val length = end - start + 1
        if (request.method == "HEAD") return response.setHeader("Content-Length", length)
        return response.setBody(okio.Buffer().write(bytes, start, length))
    }

    private suspend fun checkCvhVideo(
        client: OkHttpClient, url: String, field: String, height: Int, start: Long, mixed: Boolean = false,
    ) {
        val sources = if (mixed) {
            """{"mpegHighUrl":"$url","mpegFullHdUrl":"$url-1080.mp4","hlsUrl":"$url-master.m3u8"}"""
        } else """{"$field":"$url"}"""
        val resolver = client.newBuilder().addInterceptor { chain ->
            val request = chain.request()
            val json = when (request.url.encodedPath) {
                "/api/v1/player/sv/playlist" -> """{"items":[{"episode":1,"voiceStudio":"Studio","vkId":"sample"}]}"""
                "/api/v1/player/sv/video/sample" -> """{"sources":$sources}"""
                "/start" -> return@addInterceptor chain.proceed(request)
                else -> error("Unexpected CVH request")
            }
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .header("Content-Type", "application/json").body(json.toResponseBody()).build()
        }.build()
        val video = me.yummydroid.app.data.VideoVariant(
            id = 1, animeId = 1, player = "CVH", dubbing = "Studio", episode = "1",
            url = "/iframeCVH?anime_id=1&episode=1", index = 1, durationSeconds = 6, views = 0,
        )
        val stream = ClientStreamResolver(resolver, screenHeightPx = 720).resolve(video)
        if (mixed) {
            for (native in listOf(false, true)) {
                val platform = ClientStreamResolver(resolver, nativeTrackSelection = native, screenHeightPx = 720)
                val auto = platform.resolve(video)
                assertEquals(PlaybackProvider.Cvh, auto.provider)
                assertEquals(url, auto.url)
                assertEquals(720, auto.selectedVideoHeight)
                assertEquals("video/mp4", auto.mimeType)
                assertEquals("$url-1080.mp4", platform.resolve(video, PreferredQuality.P1080).url)
            }
        }
        assertEquals(PlaybackProvider.Cvh, stream.provider)
        assertEquals(url, stream.url)
        assertEquals(height, stream.selectedVideoHeight)
        val input = VideoInput(stream.url, stream.headers, startMs = start, mimeType = stream.mimeType,
            provider = stream.provider, targetHeight = stream.selectedVideoHeight)
        WindowsVlcEngine(input, mediaClient = client).use { engine ->
            engine.setVolume(0)
            engine.play()
            val first = pictureAfter(engine, start)
            val next = pictureAfter(engine, engine.state.value.positionMs + 500)
            assertTrue(first != next, "CVH picture froze while the clock advanced")
            val delivered = engine.frames.presentedFrames
            engine.seekTo(3_000)
            val afterSeek = pictureAfter(engine, 3_300)
            val later = pictureAfter(engine, engine.state.value.positionMs + 450)
            assertTrue(engine.frames.presentedFrames > delivered + 1 && afterSeek != later,
                "CVH did not deliver moving video after the active player sought to 3 s")
        }
    }

    private suspend fun pictureAfter(engine: WindowsVlcEngine, position: Long): List<Int> {
        val ready = withTimeout(12_000) {
            engine.state.first { state ->
                when (state.phase) {
                    VideoPhase.Failed, VideoPhase.Ended -> true
                    VideoPhase.Playing -> state.positionMs > position && engine.frames.displayed
                    else -> false
                }
            }
        }
        assertEquals(VideoPhase.Playing, ready.phase,
            "Expected CVH video after $position ms. Got $ready, failure=${engine.failureKind}")
        return org.jetbrains.skia.Bitmap().use { bitmap ->
            assertTrue(bitmap.allocN32Pixels(160, 90, true))
            org.jetbrains.skia.Canvas(bitmap).use { canvas ->
                canvas.clear(0xff000000.toInt())
                engine.frames.draw(canvas, 160f, 90f)
            }
            List(16 * 9) { bitmap.getColor(it % 16 * 10 + 5, it / 16 * 10 + 5) and 0xffffff }
                .also { pixels -> assertTrue(pixels.any { it != 0 }, "CVH rendered a black frame") }
        }
    }

    @Test fun sessionHlsDecodesFromASecondOriginAndAttachesACapturedTrack() = withServer { server, transport, url ->
        val path = System.getenv("YUMMYDROID_TEST_VLC_HLS")
        assumeTrue("Set YUMMYDROID_TEST_VLC_HLS to a silent six-second transport stream", !path.isNullOrBlank())
        val clip = File(requireNotNull(path)).readBytes()
        val host = "other.example.test"
        val cdn = "https://$host:${server.port}"
        val session = RecordingVlcSession(host, server.port)
        val input = VideoInput(url, mapOf("Cookie" to "original"),
            sessionDescriptor = session, mimeType = "application/x-mpegURL", targetHeight = 720)
        val client = transport.newBuilder().addInterceptor { chain ->
            val request = chain.request()
            if (request.url.encodedPath != "/ru.vtt") return@addInterceptor chain.proceed(request)
            check(request.header("X-Live") != null && request.header("Cookie") == null)
            val text = "WEBVTT\n\n00:00:00.000 --> 00:00:05.000\nПроверка\n\n"
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body(text.toResponseBody()).build()
        }.build()
        server.dispatcher = object : okhttp3.mockwebserver.Dispatcher() {
            override fun dispatch(request: okhttp3.mockwebserver.RecordedRequest): MockResponse {
                if (request.getHeader("X-Live") == null) return MockResponse().setResponseCode(403)
                return when (request.requestUrl?.encodedPath) {
                    "/start" -> MockResponse().setBody("#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=400000,RESOLUTION=320x180\n$cdn/video.m3u8\n")
                    "/video.m3u8" -> MockResponse().setBody("#EXTM3U\n#EXT-X-VERSION:3\n#EXT-X-TARGETDURATION:6\n" +
                        "#EXT-X-MEDIA-SEQUENCE:0\n#EXTINF:6.0,\npart.ts\n#EXT-X-ENDLIST\n")
                    "/part.ts" -> MockResponse().setBody(okio.Buffer().write(clip)).setHeader("Content-Type", "video/mp2t")
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        WindowsVlcEngine(input, mediaClient = client).use { engine ->
            runBlocking {
                val track = ResolvedSubtitleTrack("$cdn/ru.vtt", "(rus) Full", "ru", "text/vtt")
                val requested = async(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) { engine.loadSubtitle(track) }
                assertFalse(requested.isCompleted)
                engine.play()
                withTimeout(12_000) {
                    while (!engine.frames.displayed || engine.state.value.positionMs <= 0L) {
                        assertFalse(engine.state.value.phase == VideoPhase.Failed,
                            "Failed before the first frame: ${engine.failureKind}, requests=${session.requests.size}, bytes=${engine.state.value.receivedBytes}")
                        delay(25)
                    }
                }
                assertEquals(6_000L, engine.state.value.receivedThroughMs)
                val file = withTimeout(5_000) { requested.await() }
                val id = engine.attachSubtitle(file.bytes, file.extension)
                assertTrue(id >= 0)
                assertEquals(id, engine.state.value.subtitleId)
                assertTrue(session.requests.any { it.endsWith("/part.ts") })
                assertTrue(session.requests.any { it.endsWith("/ru.vtt") })
            }
        }
    }

    @Test
    fun progressiveInputWithoutALeasePreservesHeadersHeadAndByteRanges() = withServer { server, client, url ->
        val input = VideoInput(url, mapOf("Cookie" to "private", "Origin" to "https://player.test",
            "User-Agent" to "browser", "Range" to "bytes=6-", "Host" to "foreign.test", "Accept-Encoding" to "gzip"),
            mimeType = "video/mp4")
        WindowsVlcDataSource(input, client = client).use { source ->
            assertFalse(source.location.endsWith(".m3u8"))
            server.enqueue(MockResponse().setHeader("Content-Length", "12"))
            local.newCall(Request.Builder().url(source.location).head().build()).execute().use {
                assertEquals(200, it.code)
                assertEquals("12", it.header("Content-Length"))
            }
            assertEquals(416, fetch(source.location, "bytes=2-3,6-7").use { it.code })
            server.enqueue(MockResponse().setResponseCode(206).setHeader("Content-Range", "bytes 2-4/12").setBody("abc"))
            fetch(source.location, "bytes=2-4").use {
                assertEquals(206, it.code)
                assertEquals("abc", it.body.string())
            }
            for (method in listOf("HEAD", "GET")) {
                val request = checkNotNull(server.takeRequest(5, TimeUnit.SECONDS))
                assertEquals(method, request.method)
                assertEquals("private", request.getHeader("Cookie"))
                assertEquals("https://player.test", request.getHeader("Origin"))
                assertEquals("browser", request.getHeader("User-Agent"))
                assertEquals("identity", request.getHeader("Accept-Encoding"))
                assertEquals(if (method == "GET") "bytes=2-4" else null, request.getHeader("Range"))
                // HTTP/2 carries the host in :authority, HTTP/1.1 uses Host.
                assertEquals("media.example.test", request.requestUrl?.host)
                assertEquals(server.port, request.requestUrl?.port)
            }
            assertEquals(3L, source.receivedBytes)
            assertNull(source.failure)
        }
    }

    @Test
    fun extensionlessHlsScopesChildRequestsAndClearsRecoveredNetworkErrors() = withServer { server, client, url ->
        val input = VideoInput(url, mapOf("Cookie" to "private", "Referer" to "https://player.test/page?token=private"))
        WindowsVlcDataSource(input, client = client).use { source ->
            server.enqueue(MockResponse().setResponseCode(503))
            assertEquals(503, fetch(source.location).use { it.code })
            assertTrue(checkNotNull(source.failure).isTransientSourceFailure)
            server.enqueue(MockResponse().setBody("#EXTM3U\n#EXTINF:5,\nhttps://other.example.test:${server.port}/clip.ts"))
            val part = fetch(source.location).use { it.body.string().lines().last() }
            assertTrue(part.startsWith("http://127.0.0.1:"))
            assertNull(source.failure)
            server.enqueue(MockResponse().setBody("video"))
            assertEquals("video", fetch(part).use { it.body.string() })
            repeat(2) { assertEquals("private", server.takeRequest().getHeader("Cookie")) }
            val child = server.takeRequest()
            assertNull(child.getHeader("Cookie"))
            assertEquals("https://player.test/", child.getHeader("Referer"))
        }
    }

    @Test
    fun cvhReturnsOriginalFailureAndKeepsLaterRangesOnTheSameHost() = withServer { server, client, url ->
        val input = VideoInput(url, mapOf("Cookie" to "private", "Authorization" to "secret",
            "Origin" to "https://player.test", "X-Captured" to "private"),
            provider = PlaybackProvider.Cvh)
        WindowsVlcDataSource(input, client = client).use { source ->
            server.enqueue(MockResponse().setResponseCode(503))
            repeat(2) { server.enqueue(MockResponse().setResponseCode(206).setBody("abc")) }
            assertEquals(503, fetch(source.location, "bytes=0-2").use { it.code })
            assertEquals(503, source.failure?.httpStatusCode)
            assertEquals(1, server.requestCount)
            for (range in listOf("bytes=0-2", "bytes=3-5")) {
                assertEquals("abc", fetch(source.location, range).use { it.body.string() })
            }
            assertEquals(3, server.requestCount)
            for (index in 0..2) {
                val request = checkNotNull(server.takeRequest(5, TimeUnit.SECONDS))
                assertEquals("media.example.test", request.requestUrl?.host)
                assertEquals(server.port, request.requestUrl?.port)
                assertEquals("/start?secret=0", request.path)
                assertEquals(if (index == 2) "bytes=3-5" else "bytes=0-2", request.getHeader("Range"))
                assertEquals("https://player.test", request.getHeader("Origin"))
                assertEquals("private", request.getHeader("Cookie"))
                assertEquals("secret", request.getHeader("Authorization"))
                assertEquals("private", request.getHeader("X-Captured"))
            }
            assertNull(source.failure)
        }
    }

    @Test
    fun cvhRestrictionIsPreservedForPlaybackPolicy() = withServer { server, client, url ->
        val input = VideoInput(url, provider = PlaybackProvider.Cvh)
        WindowsVlcDataSource(input, client = client).use { source ->
            server.enqueue(MockResponse().setResponseCode(403).setBody("8"))
            assertEquals(502, fetch(source.location).use { it.code })
            val failure = checkNotNull(source.failure)
            assertEquals(429, failure.httpStatusCode)
            assertTrue(failure.sessionRejected)
            assertFalse(failure.isTransientSourceFailure)
            assertEquals(1, server.requestCount)
        }
    }

    @Test
    fun yummyDashOnlyRegistersTheChosenVoiceForVlc() = withServer { server, client, url ->
        val input = VideoInput(url, provider = PlaybackProvider.Yummy, providerAudioId = "alias:studio",
            mimeType = "application/dash+xml")
        WindowsVlcDataSource(input, client = client).use { source ->
            val xml = """
                <MPD xmlns="urn:mpeg:dash:schema:mpd:2011"><Period>
                  <AdaptationSet contentType="video"><Representation id="720"><BaseURL>video.mp4</BaseURL></Representation></AdaptationSet>
                  <AdaptationSet contentType="audio"><Role value="alias:original"/>
                    <Representation id="a"><BaseURL>a.mp4</BaseURL></Representation></AdaptationSet>
                  <AdaptationSet contentType="audio"><Role value="alias:studio"/>
                    <Representation id="b"><BaseURL>b.mp4</BaseURL></Representation></AdaptationSet>
                </Period></MPD>
            """.trimIndent()
            server.enqueue(MockResponse().setBody(xml))
            val filtered = fetch(source.location).use { it.body.string() }
            assertTrue("alias:studio" in filtered)
            assertFalse("alias:original" in filtered)
            server.enqueue(MockResponse().setBody(xml.replace("alias:studio", "alias:third")))
            assertEquals(502, fetch(source.location).use { it.code })
        }
    }

    @Test
    fun dashUsesScopedRelativeResourcesAndOnlyAcceptsNumbersForSegmentTemplates() = withServer { server, client, url ->
        val input = VideoInput(url, mapOf("Cookie" to "secret"), mimeType = "application/dash+xml")
        WindowsVlcDataSource(input, client = client).use { source ->
            assertTrue(source.location.endsWith(".mpd"))
            val number = "\$Number\$"
            val id = "\$RepresentationID\$"
            server.enqueue(MockResponse().setBody("""
                <MPD xmlns="urn:mpeg:dash:schema:mpd:2011"><Period><AdaptationSet>
                  <SegmentTemplate initialization="https://other.example.test:${server.port}/init.mp4"
                      media="$id-$number.m4s?secret=1"/>
                  <Representation id="720"><BaseURL>streams/</BaseURL></Representation>
                </AdaptationSet></Period></MPD>
            """.trimIndent()))
            val mpd = fetch(source.location).use { it.body.string() }
            assertFalse("example.test" in mpd || "secret" in mpd)
            val init = mpd.substringAfter("initialization=\"").substringBefore('"')
            val media = mpd.substringAfter("media=\"").substringBefore('"')
            assertTrue(media.startsWith("http://127.0.0.1:"))
            assertEquals(404, fetch(media.replace(number, "other.test")).use { it.code })
            server.enqueue(MockResponse().setBody("init"))
            server.enqueue(MockResponse().setBody("video"))
            assertEquals("init", fetch(init).use { it.body.string() })
            assertEquals("video", fetch(media.replace(number, "42")).use { it.body.string() })
            assertEquals(3, server.requestCount)
            assertEquals("secret", server.takeRequest().getHeader("Cookie"))
            assertNull(server.takeRequest().getHeader("Cookie"))
            val part = server.takeRequest()
            assertEquals("/streams/720-42.m4s?secret=1", part.path)
            assertEquals("secret", part.getHeader("Cookie"))
            for (xml in listOf(
                """<!DOCTYPE MPD [<!ENTITY x SYSTEM "file:///private">]><MPD>&x;</MPD>""",
                """<MPD><BaseURL>https://127.0.0.1/private</BaseURL></MPD>""",
            )) {
                server.enqueue(MockResponse().setBody(xml))
                assertEquals(502, fetch(source.location).use { it.code })
            }
            assertEquals(5, server.requestCount)
        }
    }

    @Test
    fun renewsHeadersForEachPlaylistAndRangeAndPreservesRelativeLinksAfterRedirects() = fixture { server, source, session ->
        server.enqueue(MockResponse().setResponseCode(302).setHeader("Location", "/live/index.m3u8"))
        server.enqueue(MockResponse().setBody("""
            #EXTM3U
            #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="a",NAME="Audio",URI="audio?secret=1"
            #EXT-X-STREAM-INF:BANDWIDTH=440000,AUDIO="a"
            video?secret=2
        """.trimIndent()))
        server.enqueue(MockResponse().setBody("""
            #EXTM3U
            #EXT-X-MAP:URI="../init.mp4?secret=3"
            #EXTINF:4,
            segment.m4s?secret=4
        """.trimIndent()))
        server.enqueue(MockResponse().setBody("init"))
        repeat(2) {
            server.enqueue(MockResponse().setResponseCode(206).setHeader("Content-Range", "bytes 2-4/10").setBody("abc"))
        }

        assertTrue(source.location.startsWith("http://127.0.0.1:"))
        val master = fetch(source.location).use { it.body.string() }
        val variant = fetch(master.lines().last()).use { it.body.string() }
        for (text in listOf(master, variant)) {
            assertFalse("secret" in text || "example.test" in text)
            assertTrue("URI=\"http://127.0.0.1:" in text)
        }
        val init = variant.substringAfter("URI=\"").substringBefore('"')
        assertEquals("init", fetch(init).use { it.body.string() })
        repeat(2) {
            fetch(variant.lines().last(), "bytes=2-4").use { response ->
                assertEquals(206, response.code)
                assertEquals("bytes 2-4/10", response.header("Content-Range"))
                assertEquals("abc", response.body.string())
            }
        }
        val expected = listOf("/start?secret=0", "/live/index.m3u8", "/live/video?secret=2", "/init.mp4?secret=3",
            "/live/segment.m4s?secret=4", "/live/segment.m4s?secret=4")
        for ((index, path) in expected.withIndex()) {
            val request = checkNotNull(server.takeRequest(5, TimeUnit.SECONDS))
            assertEquals(path, request.path)
            assertEquals("base", request.getHeader("Cookie"))
            assertEquals("request-${index + 1}", request.getHeader("X-Live"))
            assertEquals(if (index >= 4) "bytes=2-4" else null, request.getHeader("Range"))
        }
        assertEquals(expected.size, session.requests.size)
    }

    @Test
    fun reportsUpstreamRestrictionWithoutExposingTheResponseOrItsHeaders() = fixture { server, source, _ ->
        server.enqueue(MockResponse().setResponseCode(429).setHeader("Retry-After", "12")
            .setHeader("Set-Cookie", "session=private").setBody("private"))
        val started = System.currentTimeMillis()
        fetch(source.location).use {
            assertEquals(429, it.code)
            assertNull(it.header("Set-Cookie"))
            assertTrue(it.body.string().isEmpty())
        }
        val failure = checkNotNull(source.failure)
        assertEquals(429, failure.httpStatusCode)
        assertTrue(checkNotNull(failure.retryAtEpochMs) >= started + 12_000L)
        assertFalse(failure.isTransientSourceFailure)
        assertEquals("HTTP 429", failure.safeMessage())
        server.enqueue(MockResponse().setResponseCode(503).setHeader("Retry-After", "30"))
        fetch(source.location).use { assertEquals(503, it.code) }
        val extended = checkNotNull(source.failure)
        assertEquals(429, extended.httpStatusCode)
        assertTrue(checkNotNull(extended.retryAtEpochMs) >= started + 30_000L)
    }

    @Test
    fun liveHeadersFollowAnApprovedPlaylistAndSegmentWithoutForwardingTheOriginalCookie() = withServer { server, client, url ->
        val session = RecordingVlcSession("other.example.test", server.port)
        val input = VideoInput(url, mapOf("Cookie" to "original"), mimeType = "application/x-mpegURL")
        val other = "https://other.example.test:${server.port}"
        server.enqueue(MockResponse().setBody("#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=400000\n$other/child.m3u8"))
        server.enqueue(MockResponse().setBody("#EXTM3U\n#EXTINF:5,\npart.ts"))
        server.enqueue(MockResponse().setBody("media"))
        WindowsVlcDataSource(input, session, client).use { source ->
            val child = fetch(source.location).use { it.body.string().lines().last() }
            val segment = fetch(child).use { it.body.string().lines().last() }
            assertEquals("media", fetch(segment).use { it.body.string() })
        }
        assertEquals("original", server.takeRequest().getHeader("Cookie"))
        for (index in 2..3) {
            val resource = server.takeRequest()
            assertEquals("request-$index", resource.getHeader("X-Live"))
            assertNull(resource.getHeader("Cookie"))
        }
    }

    @Test
    fun redirectLoopEndsAtTheLimitAndDoesNotPoisonTheNextManifest() = fixture { server, source, _ ->
        repeat(6) { server.enqueue(MockResponse().setResponseCode(302).setHeader("Location", "/loop")) }
        server.enqueue(MockResponse().setBody("#EXTM3U\n# a comment\n#EXTINF:5,\npart.ts"))
        assertEquals(502, fetch(source.location).use { it.code })
        assertEquals(6, server.requestCount)
        val manifest = fetch(source.location).use { it.body.string() }
        assertFalse("a comment" in manifest)
        assertTrue("#EXTINF:5," in manifest)
    }

    @Test
    fun refusesArbitraryTargetsAndDoesNotForwardSecretsAcrossOrigins() = fixture { server, source, session ->
        for (target in listOf(source.location + "?url=https://other.example.test", source.location + "/anything")) {
            assertEquals(404, fetch(target).use { it.code })
        }
        assertEquals(0, server.requestCount)
        server.enqueue(MockResponse().setBody("#EXTM3U\n#EXTINF:5,\npart.ts"))
        server.enqueue(MockResponse().setResponseCode(302)
            .setHeader("Location", "https://other.example.test:${server.port}/cdn.ts"))
        server.enqueue(MockResponse().setBody("data"))
        val segment = fetch(source.location).use { it.body.string().lines().last() }
        assertEquals("data", fetch(segment).use { it.body.string() })
        repeat(2) { assertEquals("base", server.takeRequest().getHeader("Cookie")) }
        val redirected = server.takeRequest()
        assertNull(redirected.getHeader("Cookie"))
        assertNull(redirected.getHeader("X-Live"))
        assertEquals(2, session.requests.size)
        server.enqueue(MockResponse().setBody("#EXTM3U\n#EXTINF:5,\nhttps://127.0.0.1/private"))
        assertEquals(502, fetch(source.location).use { it.code })
        assertEquals(4, server.requestCount)
    }

    @Test
    fun hlsProgressRequiresContiguousDeliveredVideoAndAudioInTheCurrentSeek() = fixture { server, source, _ ->
        server.enqueue(MockResponse().setBody(
            "#EXTM3U\n#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"ru\",URI=\"audio.m3u8\"\n" +
                "#EXT-X-STREAM-INF:BANDWIDTH=400000,AUDIO=\"ru\"\nvideo.m3u8"))
        val master = fetch(source.location).use { it.body.string() }
        fun track(playlist: String, name: String, seconds: Int): List<String> {
            server.enqueue(MockResponse().setBody("#EXTM3U\n" +
                (1..3).joinToString("") { "#EXTINF:$seconds,\n$name$it.ts\n" } + "#EXT-X-ENDLIST"))
            return fetch(playlist).use { it.body.string().lines().filter { line -> line.startsWith("http") } }
        }
        val sound = track(master.substringAfter("URI=\"").substringBefore('"'), "a", 3)
        val picture = track(master.lines().last(), "v", 4)
        fun send(url: String) {
            server.enqueue(MockResponse().setBody("abc"))
            assertEquals("abc", fetch(url).use { it.body.string() })
            // The client can finish reading before the HTTP worker finishes closing its output.
            runBlocking { withTimeout(2_000) { while (source.loading) delay(5) } }
        }
        send(picture[0])
        assertNull(source.segments.throughMs(0))
        send(sound[0])
        send(sound[2])
        assertEquals(3_000L, source.segments.throughMs(500))
        send(sound[1])
        assertEquals(4_000L, source.segments.throughMs(500))
        send(picture[1])
        assertEquals(8_000L, source.segments.throughMs(500))
        source.segments.seek()
        assertNull(source.segments.throughMs(500))
        send(picture[2])
        send(sound[2])
        assertNull(source.segments.throughMs(500))
        assertEquals(9_000L, source.segments.throughMs(8_500))
    }

    private fun fetch(location: String, range: String? = null) = local.newCall(
        Request.Builder().url(location).apply { if (range != null) header("Range", range) }.build(),
    ).execute()

    private fun fixture(block: (MockWebServer, WindowsVlcDataSource, RecordingVlcSession) -> Unit) =
        withServer { server, client, url ->
            val session = RecordingVlcSession()
            val input = VideoInput(url, headers = mapOf("Cookie" to "base", "x-live" to "stale"),
                sessionDescriptor = session, mimeType = "application/x-mpegURL")
            WindowsVlcDataSource(input, session, client).use { block(server, it, session) }
        }

    private fun withServer(block: (MockWebServer, OkHttpClient, String) -> Unit) {
        val host = "media.example.test"
        val cert = HeldCertificate.Builder().addSubjectAlternativeName(host)
            .addSubjectAlternativeName("other.example.test").build()
        val serverTls = HandshakeCertificates.Builder().heldCertificate(cert).build()
        val clientTls = HandshakeCertificates.Builder().addTrustedCertificate(cert.certificate).build()
        val loopback = InetAddress.getLoopbackAddress()
        val client = local.newBuilder().dns(object : Dns {
            override fun lookup(hostname: String) = listOf(loopback)
        }).sslSocketFactory(clientTls.sslSocketFactory(), clientTls.trustManager).build()
        MockWebServer().use { server ->
            server.useHttps(serverTls.sslSocketFactory(), false)
            server.start(loopback, 0)
            block(server, client, "https://$host:${server.port}/start?secret=0")
        }
    }
}

internal class RecordingVlcSession(
    private val additionalHost: String? = null,
    private val additionalPort: Int = 443,
) : PlaybackSessionDescriptor, PlaybackRuntimeSession {
    override fun permitsMediaOrigin(url: okhttp3.HttpUrl): Boolean =
        url.isHttps && url.host == additionalHost && url.port == additionalPort
    var requestFailure: IOException? = null
    val requests = CopyOnWriteArrayList<String>()
    val states = CopyOnWriteArrayList<PlaybackRuntimeState>()
    val events = CopyOnWriteArrayList<String>()

    override fun open(client: OkHttpClient): PlaybackRuntimeSession {
        events.add("open")
        return this
    }

    override fun requestHeaders(url: String): Map<String, String> {
        requestFailure?.let { throw it }
        requests.add(url)
        return mapOf("X-Live" to "request-${requests.size}")
    }

    override fun update(state: PlaybackRuntimeState) { states.add(state) }
    override fun seek(positionMs: Long) { events.add("seek $positionMs") }
    override fun ended() { events.add("ended") }
    override fun playbackError(errorCode: String) { events.add("error") }
    override fun close() { events.add("close") }
}
