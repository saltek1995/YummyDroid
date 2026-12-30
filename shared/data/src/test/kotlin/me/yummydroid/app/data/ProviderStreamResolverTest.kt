package me.yummydroid.app.data

import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer

class ProviderStreamResolverTest {
    @Test
    fun clientEntryPointRoutesProviderRequestsWithoutFetchingMediaOrSiteRoots() = runBlocking {
        val requests = mutableListOf<String>()
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val path = request.url.encodedPath
            requests += path
            when (path) {
                "/video/episode-14" -> response(request, KODIK_IFRAME_HTML, "text/html")
                "/ftor" -> response(request, KODIK_FTOR_RESPONSE, "application/json")
                "/api/video/episode-14" -> response(request, AKSOR_RESPONSE, "application/json")
                "/shell.php" -> response(request, SIBNET_IFRAME_HTML, "text/html")
                "/api/v1/player/sv/playlist" -> response(request, CVH_PLAYLIST_RESPONSE, "application/json")
                "/api/v1/player/sv/video/selected-vk-id" -> response(request, CVH_VIDEO_RESPONSE, "application/json")
                else -> error("Unexpected request $path")
            }
        }.build()

        suspend fun resolve(player: String, url: String): ResolvedVideoStream =
            resolveClientStream(video(player, "MiraiDUB").copy(url = url), PreferredQuality.P720, client)

        val kodik = resolve("Kodik", KODIK_SOURCE_URL)
        assertEquals(PlaybackProvider.Kodik, kodik.provider)
        assertEquals("https://cdn.example.test/video/720p/master.m3u8", kodik.url)
        assertEquals("https://kodikplayer.com/", kodik.headers["Referer"])
        assertEquals("https://cdn.example.test/aksor/720p.mp4", resolve("Aksor", AKSOR_SOURCE_URL).url)
        assertEquals("https://video.sibnet.ru/v/14/video_1080p.mp4?token=abc", resolve("Sibnet", SIBNET_SOURCE_URL).url)
        val cvh = resolve("CVH", CVH_SOURCE_URL.removePrefix(TEST_SITE_BASE_URL))
        assertEquals(PlaybackProvider.Cvh, cvh.provider)
        assertEquals(720, cvh.selectedVideoHeight)
        assertEquals(listOf(1080, 720, 480), cvh.availableQualities.map { it.height })
        assertEquals("https://player.cdnvideohub.com", cvh.headers["Origin"])
        assertEquals("https://cdn.example.test/cvh/720p.mp4", cvh.url)
        assertEquals(listOf("https://cdn.example.test/cvh/master.m3u8", "https://cdn.example.test/cvh/master.mpd"),
            cvh.alternatives.map { it.url })
        assertTrue(cvh.alternatives.all { it.headers == cvh.headers })
        assertEquals(6, requests.size)

        val auto = ClientStreamResolver(client, screenHeightPx = 800)
        val cvhAuto = auto.resolve(video("CVH", "MiraiDUB").copy(url = CVH_SOURCE_URL.removePrefix(TEST_SITE_BASE_URL)))
        assertEquals("https://cdn.example.test/cvh/720p.mp4", cvhAuto.url)
        val aksorAuto = auto.resolve(video("Aksor", "MiraiDUB").copy(url = AKSOR_SOURCE_URL))
        assertEquals("https://cdn.example.test/aksor/720p.mp4", aksorAuto.url)
        assertEquals(9, requests.size)
    }

    @Test
    fun aksorApiKeepsEncodedVideoIdInsideOnePathSegment() = runBlocking {
        val requests = mutableListOf<Request>()
        val resolver = resolver { request ->
            requests += request
            response(request, AKSOR_RESPONSE, "application/json")
        }
        resolver.resolveAksor("https://player.aksor.tv/video/episode%2F14%3Fx%23part/",
            TEST_SITE_BASE_URL, PreferredQuality.P720)
        assertEquals(1, requests.size)
        assertEquals("/api/video/episode%2F14%3Fx%23part", requests.single().url.encodedPath)
        assertEquals(null, requests.single().url.query)
    }

    @Test
    fun kodikProviderErrorIsReportedWithoutAnApiRequest() = runBlocking {
        var requests = 0
        val resolver = resolver { request ->
            requests++
            response(request, """<div class="promo-error-box"><div class="message">Video is unavailable in this country</div><div class="error-code">Error code: n</div></div>""", "text/html")
        }
        val failure = kotlin.test.assertFailsWith<java.io.IOException> {
            resolver.resolveKodik(KODIK_SOURCE_URL, TEST_SITE_BASE_URL, PreferredQuality.Auto)
        }
        assertEquals("Kodik: Video is unavailable in this country", failure.message)
        assertEquals(1, requests)
    }

    @Test
    fun playerMetadataFetchReturnsReusableResponseInSingleRequest() = runBlocking {
        var requestCount = 0
        val resolver = resolver { request ->
            requestCount += 1
            response(request, "{\"quality\":720}", "application/json; charset=utf-8")
        }

        val response = resolver.getResponse(
            url = "https://alloha.yani.tv/playlist/episode-14",
            headers = emptyMap(),
        )

        assertEquals(1, requestCount)
        assertTrue(response.isSuccessful)
        assertEquals("application/json", response.mimeType)
        assertEquals("UTF-8", response.encoding)
        assertEquals("{\"quality\":720}", response.bodyString())
    }

    @Test
    fun kodikUsesIframeParametersAndFtorResponse() = runBlocking {
        val requests = mutableListOf<Request>()
        val resolver = resolver { request ->
            requests += request
            when (request.url.toString()) {
                KODIK_SOURCE_URL -> response(request, KODIK_IFRAME_HTML, "text/html")
                "https://kodikplayer.com/ftor" -> response(request, KODIK_FTOR_RESPONSE, "application/json")
                else -> response(request, "missing", "text/plain", code = 404)
            }
        }

        val stream = resolver.resolveKodik(
            sourceUrl = KODIK_SOURCE_URL,
            siteBaseUrl = TEST_SITE_BASE_URL,
            preferredQuality = PreferredQuality.P720,
        )

        assertEquals("https://cdn.example.test/video/720p/master.m3u8", stream.url)
        assertEquals("application/x-mpegURL", stream.mimeType)
        assertEquals(720, stream.maxVideoHeight)
        assertEquals(720, stream.selectedVideoHeight)
        assertEquals(listOf(720), stream.availableQualities.mapNotNull(SourceQuality::height))
        assertTrue(stream.skipPlaybackProbe)
        assertEquals(listOf("GET", "POST"), requests.map { it.method })
        assertTrue(requests.last().bodyText().contains("id=42"))
        assertTrue(requests.last().bodyText().contains("hash=episode-hash"))
        assertEquals("XMLHttpRequest", requests.last().header("X-Requested-With"))
    }

    @Test
    fun kodikIgnoresErrorTemplateInsideConditionalScript() = runBlocking {
        val requests = mutableListOf<Request>()
        val resolver = resolver { request ->
            requests += request
            when (request.url.toString()) {
                KODIK_SOURCE_URL -> response(request, "$KODIK_IFRAME_HTML\n$KODIK_CONDITIONAL_ERROR_TEMPLATE", "text/html")
                "https://kodikplayer.com/ftor" -> response(request, KODIK_FTOR_RESPONSE, "application/json")
                else -> response(request, "missing", "text/plain", code = 404)
            }
        }

        val stream = resolver.resolveKodik(KODIK_SOURCE_URL, TEST_SITE_BASE_URL, PreferredQuality.Auto)

        assertEquals("https://cdn.example.test/video/720p/master.m3u8", stream.url)
        assertEquals(listOf("GET", "POST"), requests.map { it.method })
    }

    @Test
    fun kodikSelectsRequestedQualityFromFtorLinks() = runBlocking {
        val resolver = resolver { request ->
            when (request.url.toString()) {
                KODIK_SOURCE_URL -> response(request, KODIK_IFRAME_HTML, "text/html")
                "https://kodikplayer.com/ftor" -> response(
                    request,
                    kodikFtorLinksResponse(
                        360 to "https://cdn.example.test/video/360p/master.m3u8",
                        480 to "https://cdn.example.test/video/480p/master.m3u8",
                        720 to "https://cdn.example.test/video/720p/master.m3u8",
                    ),
                    "application/json",
                )
                else -> response(request, "missing", "text/plain", code = 404)
            }
        }

        val stream = resolver.resolveKodik(
            sourceUrl = KODIK_SOURCE_URL,
            siteBaseUrl = TEST_SITE_BASE_URL,
            preferredQuality = PreferredQuality.P480,
        )

        assertEquals("https://cdn.example.test/video/480p/master.m3u8", stream.url)
        assertEquals(480, stream.maxVideoHeight)
        assertEquals(480, stream.selectedVideoHeight)
        assertEquals(listOf(720, 480, 360), stream.availableQualities.mapNotNull(SourceQuality::height))
    }

    @Test
    fun aksorSelectsRequestedQualityFromApiResponse() = runBlocking {
        val requests = mutableListOf<Request>()
        val resolver = resolver { request ->
            requests += request
            response(request, AKSOR_RESPONSE, "application/json")
        }

        val stream = resolver.resolveAksor(
            sourceUrl = AKSOR_SOURCE_URL,
            siteBaseUrl = TEST_SITE_BASE_URL,
            preferredQuality = PreferredQuality.P720,
        )

        assertEquals("https://cdn.example.test/aksor/720p.mp4", stream.url)
        assertEquals("video/mp4", stream.mimeType)
        assertEquals(720, stream.maxVideoHeight)
        assertEquals(720, stream.selectedVideoHeight)
        assertEquals(listOf(1080, 720, 480), stream.availableQualities.mapNotNull(SourceQuality::height))
        assertTrue(stream.skipPlaybackProbe)
        assertEquals("https://player.aksor.tv/api/video/episode-14", requests.single().url.toString())
        assertEquals("https://player.aksor.tv", requests.single().header("Origin"))
    }

    @Test
    fun aksorEscapesLiteralPathSpacesExactlyOnce() = runBlocking {
        val json = AKSOR_RESPONSE.replace("480p.mp4", "Episode 1%20MC.mp4")
        val resolver = resolver { request -> response(request, json, "application/json") }
        val stream = resolver.resolveAksor(AKSOR_SOURCE_URL, DEFAULT_SITE_BASE_URL, PreferredQuality.P480)
        assertEquals("https://cdn.example.test/aksor/Episode%201%20MC.mp4", stream.url)
    }

    @Test
    fun aksorSelectsLowerRequestedQualityFromApiResponse() = runBlocking {
        val resolver = resolver { request -> response(request, AKSOR_RESPONSE, "application/json") }

        val stream = resolver.resolveAksor(
            sourceUrl = AKSOR_SOURCE_URL,
            siteBaseUrl = TEST_SITE_BASE_URL,
            preferredQuality = PreferredQuality.P480,
        )

        assertEquals("https://cdn.example.test/aksor/480p.mp4", stream.url)
        assertEquals(480, stream.maxVideoHeight)
        assertEquals(480, stream.selectedVideoHeight)
        assertEquals(listOf(1080, 720, 480), stream.availableQualities.mapNotNull(SourceQuality::height))
    }

    @Test
    fun sibnetResolvesRelativePlayerSourceAgainstIframe() = runBlocking {
        var requestCount = 0
        val resolver = resolver { request ->
            requestCount += 1
            response(request, SIBNET_IFRAME_HTML, "text/html")
        }

        val stream = resolver.resolveSibnet(
            sourceUrl = SIBNET_SOURCE_URL,
            siteBaseUrl = TEST_SITE_BASE_URL,
        )

        assertEquals("https://video.sibnet.ru/v/14/video_1080p.mp4?token=abc", stream.url)
        assertEquals("video/mp4", stream.mimeType)
        assertEquals(1080, stream.maxVideoHeight)
        assertTrue(stream.skipPlaybackProbe)
        assertEquals(1, requestCount)
    }

    @Test
    fun cvhSelectsRequestedVoiceQualityAndBuildsPlaybackContext() = runBlocking {
        val requests = mutableListOf<Request>()
        val resolver = resolver { request ->
            requests += request
            when {
                request.url.encodedPath.endsWith("/playlist") -> response(
                    request,
                    CVH_PLAYLIST_RESPONSE,
                    "application/json",
                )
                request.url.encodedPath.endsWith("/selected-vk-id") -> response(
                    request,
                    CVH_VIDEO_RESPONSE,
                    "application/json",
                )
                else -> response(request, "missing", "text/plain", code = 404)
            }
        }

        val stream = resolver.resolveCvh(
            sourceUrl = CVH_SOURCE_URL,
            video = video(player = "CVH", dubbing = "MiraiDUB"),
            siteBaseUrl = TEST_SITE_BASE_URL,
            preferredQuality = PreferredQuality.P720,
        )

        assertEquals("https://cdn.example.test/cvh/720p.mp4", stream.url)
        assertEquals("video/mp4", stream.mimeType)
        assertEquals(720, stream.maxVideoHeight)
        assertEquals(720, stream.selectedVideoHeight)
        assertEquals("https://player.cdnvideohub.com", stream.headers["Origin"])
        assertEquals("https://player.cdnvideohub.com/", stream.headers["Referer"])
        assertEquals(listOf(1080, 720, 480), stream.availableQualities.mapNotNull(SourceQuality::height))
        assertTrue(stream.skipPlaybackProbe)
        assertEquals(2, requests.size)
        assertEquals("745", requests.first().url.queryParameter("pub"))
        assertEquals("5500", requests.first().url.queryParameter("id"))
        assertTrue(requests.last().url.encodedPath.endsWith("/selected-vk-id"))
    }

    @Test
    fun cvhSelectsRequested480Quality() = runBlocking {
        val resolver = resolver { request ->
            when {
                request.url.encodedPath.endsWith("/playlist") -> response(
                    request,
                    CVH_PLAYLIST_RESPONSE,
                    "application/json",
                )
                request.url.encodedPath.endsWith("/selected-vk-id") -> response(
                    request,
                    CVH_VIDEO_RESPONSE,
                    "application/json",
                )
                else -> response(request, "missing", "text/plain", code = 404)
            }
        }

        val stream = resolver.resolveCvh(
            sourceUrl = CVH_SOURCE_URL,
            video = video(player = "CVH", dubbing = "MiraiDUB"),
            siteBaseUrl = TEST_SITE_BASE_URL,
            preferredQuality = PreferredQuality.P480,
        )

        assertEquals("https://cdn.example.test/cvh/480p.mp4", stream.url)
        assertEquals("video/mp4", stream.mimeType)
        assertEquals(480, stream.maxVideoHeight)
        assertEquals(480, stream.selectedVideoHeight)
        assertEquals(listOf(1080, 720, 480), stream.availableQualities.mapNotNull(SourceQuality::height))
    }

    @Test
    fun cvhAutoPreservesHlsPreferenceAndIgnoresAdvertisedBackup() = runBlocking {
        var requests = 0
        val resolver = resolver { request ->
            requests++
            response(request, if (request.url.encodedPath.endsWith("/playlist")) {
                CVH_PLAYLIST_RESPONSE
            } else {
                CVH_VIDEO_RESPONSE
            }, "application/json")
        }
        val stream = resolver.resolveCvh(CVH_SOURCE_URL, video(player = "CVH", dubbing = "MiraiDUB"),
            TEST_SITE_BASE_URL, PreferredQuality.Auto)
        assertEquals("https://cdn.example.test/cvh/master.m3u8", stream.url)
        assertEquals("application/x-mpegURL", stream.mimeType)
        assertTrue(stream.alternatives.all { it.url.startsWith("https://cdn.example.test/cvh/") })
        assertEquals(2, requests)
        assertEquals("hls", CvhSourcesDto(hlsUrl = "hls").bestStream(PreferredQuality.Auto)?.url)
        assertEquals("dash", CvhSourcesDto(dashUrl = "dash").bestStream(PreferredQuality.Auto)?.url)
        assertEquals("application/dash+xml", stream.alternatives.first { it.url.endsWith(".mpd") }.mimeType)
    }

    @Test
    fun cvhMissingEpisodeStopsAtPlaylistWithoutDiscoveringAnotherVideo() = runBlocking {
        val requests = mutableListOf<String>()
        val resolver = resolver { request ->
            requests += request.url.encodedPath
            response(request, CVH_PLAYLIST_RESPONSE.replace("\"episode\":14", "\"episode\":13"), "application/json")
        }
        val error = assertFailsWith<IOException> {
            PlaybackRoute.Cvh.resolveAdaptively(browserAvailable = true, primary = {
                resolver.resolveCvh(CVH_SOURCE_URL, video("CVH", "MiraiDUB"), TEST_SITE_BASE_URL, PreferredQuality.Auto)
            }, discover = { error("Missing episode must not open the browser") })
        }
        assertTrue(error.message.orEmpty().contains("episode 14"))
        assertEquals(listOf("/api/v1/player/sv/playlist"), requests)
    }

    private fun resolver(responseFor: (Request) -> Response): ProviderStreamResolver {
        val client = OkHttpClient.Builder()
            .addInterceptor(Interceptor { chain -> responseFor(chain.request()) })
            .build()
        val headers = PlaybackRequestHeaders(
            fallbackSiteBaseUrl = { TEST_SITE_BASE_URL },
            cookieProvider = PlaybackCookieProvider { null },
        )
        return ProviderStreamResolver(
            client = client,
            playbackRequestHeaders = headers,
            subtitleMetadataParser = SubtitleMetadataParser(
                fallbackSiteBaseUrl = { TEST_SITE_BASE_URL },
                json = VIDEO_RESOLVER_JSON,
            ),
            fallbackSiteBaseUrl = { TEST_SITE_BASE_URL },
            json = VIDEO_RESOLVER_JSON,
        )
    }

    private fun response(
        request: Request,
        body: String,
        contentType: String,
        code: Int = 200,
    ): Response {
        return Response.Builder()
            .request(request)
            .protocol(Protocol.HTTP_1_1)
            .code(code)
            .message(if (code in 200..299) "OK" else "Error")
            .body(body.toResponseBody(contentType.toMediaTypeOrNull()))
            .build()
    }

    private fun Request.bodyText(): String {
        val buffer = Buffer()
        body?.writeTo(buffer)
        return buffer.readUtf8()
    }

    private fun kodikFtorLinksResponse(vararg links: Pair<Int, String>): String {
        val encodedLinks = links.joinToString(",") { (height, url) ->
            """"$height":[{"src":"$url","type":"application/x-mpegURL"}]"""
        }
        return """{"links":{$encodedLinks}}"""
    }

    private fun video(player: String, dubbing: String): VideoVariant {
        return VideoVariant(
            id = 1,
            animeId = 5500,
            player = player,
            dubbing = dubbing,
            episode = "14",
            url = CVH_SOURCE_URL,
            index = 14,
            durationSeconds = 1_400,
            views = 1,
        )
    }

    private companion object {
        const val TEST_SITE_BASE_URL = "https://ru.yummyani.me"
        const val KODIK_SOURCE_URL = "https://kodikplayer.com/video/episode-14"
        const val AKSOR_SOURCE_URL = "https://player.aksor.tv/video/episode-14/"
        const val SIBNET_SOURCE_URL = "https://video.sibnet.ru/shell.php?videoid=14"
        const val CVH_SOURCE_URL =
            "https://ru.yummyani.me/iframeCVH?anime_id=5500&episode=14&season=1&dubbing=MiraiDUB"

        val KODIK_IFRAME_HTML = """
            <script>
                var domain = "kodikplayer.com";
                var d_sign = "domain-sign";
                var pd = "kodikplayer.com";
                var pd_sign = "player-sign";
                var ref = "https://ru.yummyani.me/";
                var ref_sign = "referer-sign";
                vInfo.type = 'seria';
                vInfo.id = '42';
                vInfo.hash = 'episode-hash';
            </script>
        """.trimIndent()
        val KODIK_CONDITIONAL_ERROR_TEMPLATE = """
            <script>
                if (geoBlocked) {
                    document.write('<div class="promo-error-box"><div class="message">not active</div></div>');
                }
            </script>
        """.trimIndent()
        const val KODIK_FTOR_RESPONSE =
            """{"link":"https://cdn.example.test/video/720p/master.m3u8"}"""
        const val AKSOR_RESPONSE =
            """{"qualities":{"q1080":"https://cdn.example.test/aksor/1080p.mp4","q720":"https://cdn.example.test/aksor/720p.mp4","q480":"https://cdn.example.test/aksor/480p.mp4"}}"""
        const val SIBNET_IFRAME_HTML =
            """player = { src: "/v/14/video_1080p.mp4?token=abc" };"""
        val CVH_PLAYLIST_RESPONSE = """
            {
              "items": [
                {"vkId":"wrong-vk-id","voiceStudio":"AniDUB","season":1,"episode":14},
                {"vkId":"selected-vk-id","voiceStudio":"MiraiDUB","season":1,"episode":14}
              ]
            }
        """.trimIndent()
        val CVH_VIDEO_RESPONSE = """
            {
              "failoverHost": "backup.example.test",
              "sources": {
                "dashUrl": "https://cdn.example.test/cvh/master.mpd",
                "hlsUrl": "https://cdn.example.test/cvh/master.m3u8",
                "mpegFullHdUrl": "https://cdn.example.test/cvh/1080p.mp4",
                "mpegHighUrl": "https://cdn.example.test/cvh/720p.mp4",
                "mpegMediumUrl": "https://cdn.example.test/cvh/480p.mp4"
              }
            }
        """.trimIndent()
    }
}
