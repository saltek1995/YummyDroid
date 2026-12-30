package me.yummydroid.app.data

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.assertFailsWith
import kotlin.test.assertSame
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody

class VideoStreamResolverTest {
    @Test
    fun youtubeOpensTheEpisodeAndPlaylistWithoutProbingOrDownloadingIt() = runBlocking {
        val video = timeoutVideo("Плеер YouTube", "https://youtube.com/embed/m5CO8P0E-RM?list=PLabc_12&autoplay=1")
        val watch = "https://www.youtube.com/watch?v=m5CO8P0E-RM"
        assertEquals("$watch&list=PLabc_12", video.youtubeWatchUrl())
        assertEquals(watch, video.copy(player = "", url = "//youtu.be/m5CO8P0E-RM").youtubeWatchUrl())
        assertEquals(watch, video.copy(url = watch).youtubeWatchUrl())
        assertFalse(video.supportsDownload())
        assertTrue(listOf(video).downloadCandidatesFor(video).isEmpty())
        val resolver = VideoStreamResolver(client = OkHttpClient.Builder().addInterceptor { error("Network") }.build())
        assertFailsWith<java.io.IOException> { resolver.resolve(video) }
        val downloaded = video.copy(localPlaybackUrl = "file:///local.mp4")
        assertFalse(downloaded.isExternalYouTube)
        assertNull(downloaded.youtubeWatchUrl())
    }

    @Test
    fun youtubeOnlyOpensValidatedVideoLinks() {
        for (url in listOf(
            "https://youtube.com.evil.test/embed/m5CO8P0E-RM",
            "https://youtube.com@other.test/embed/m5CO8P0E-RM",
            "https://youtube.com/redirect?q=https://other.test/",
            "https://youtube.com/embed/m5CO8P0E-RM%26v=abcdefghijk",
            "https://www.youtube.com:8443/watch?v=m5CO8P0E-RM",
            "intent://youtube.com/watch?v=m5CO8P0E-RM",
        )) assertNull(timeoutVideo("YouTube", url).youtubeWatchUrl(), url)
        assertFalse(timeoutVideo("Kodik", "https://cdn.test/episode.mp4?ref=youtube.com").isExternalYouTube)
    }

    @Test
    fun rutubeEpisodesUseOnlyPublicLinksAndNeverEnterAutomaticPlaybackOrDownloads() = runBlocking {
        val id = "0123456789abcdef0123456789abcdef"
        val video = timeoutVideo("Player", "//rutube.ru/play/embed/$id?autoplay=1&redirect=https://other.test/")
        val publicUrl = "https://rutube.ru/video/$id/"
        assertTrue(video.isExternalVideo)
        assertFalse(video.isExternalYouTube)
        assertEquals("RUTUBE", video.externalVideoService)
        assertEquals(publicUrl, video.externalVideoUrl())
        assertEquals(publicUrl, video.copy(url = publicUrl).externalVideoUrl())
        assertFalse(video.supportsDownload())
        assertTrue(listOf(video).downloadCandidatesFor(video).isEmpty())
        val client = OkHttpClient.Builder().addInterceptor { error("Unexpected network request") }.build()
        val resolver = VideoStreamResolver(siteDomainResolver = SiteDomainResolver(client), client = client)
        assertFailsWith<java.io.IOException> { resolver.resolve(video) }
        for (invalidUrl in listOf(
            "https://rutube.ru@other.test/video/$id/", "https://rutube.ru.evil.test/video/$id/",
            "https://rutube.ru:8443/video/$id/", "https://rutube.ru/video/short/",
            "https://youtu.be/m5CO8P0E-RM", "https://vkvideo.ru/video8_9",
        )) assertNull(video.copy(player = "Плеер RUTUBE", url = invalidUrl).externalVideoUrl(), invalidUrl)
        assertFalse(video.copy(localPlaybackUrl = "file:///local.mp4").isExternalVideo)
        assertFalse(video.copy(url = "https://cdn.test/video.mp4?ref=rutube.ru").isExternalVideo)
        assertFalse(video.copy(url = "https://vkvideo.ru/video8_9").isExternalVideo)
    }

    @Test
    fun yummyRetainsStudioAndSubtitleSelectionWhenTheListingHasNoDirectUrl() = runBlocking {
        val requests = mutableListOf<String>()
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            requests += request.url.toString()
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                .code(200).message("OK").body("[]".toResponseBody("application/json".toMediaTypeOrNull())).build()
        }.build()
        val resolver = VideoStreamResolver(client = client)
        val url = "//yummyplayer.me/player/5029/1?default_audio=original&default_subs=84&parent_origin=*"
        val video = timeoutVideo("Плеер Yummy", url)
        val stream = resolver.resolve(video)
        assertEquals(listOf("https:$url", "https://yummyplayer.me/api/v1/media/5029/episodes"), requests)
        assertEquals(PlaybackProvider.Yummy, video.playbackProvider())
        assertEquals(PlaybackProvider.Yummy, stream.provider)
        assertEquals("https:$url", stream.url)
        assertEquals("text/html", stream.mimeType)
        assertTrue(stream.runtimeMetadataResolved)
        assertTrue(stream.availableQualities.isEmpty())
        val other = video.copy(id = 9, player = "Kodik", url = "https://example.test/other")
        assertTrue(listOf(video, other).downloadCandidatesFor(video).isEmpty())
        assertTrue(listOf(video, other).downloadQualityCandidatesFor(video, true).isEmpty())
        assertFalse(video.supportsDownload(DownloadSourcePolicy.DirectMedia))
        assertEquals(other, listOf(video, other).siteDefaultVideo())
    }

    @Test
    fun nativeMediaWinsEvenIfTheProviderNormallyUsesAnIframe() = runBlocking {
        val resolver = VideoStreamResolver(client = OkHttpClient.Builder().addInterceptor { error("Network") }.build())
        val video = timeoutVideo("YummyPlayer", "//cdn.example.test/episode.m3u8?access=1")
        val stream = resolver.resolve(video)
        assertFalse(stream.isYummyFrame)
        assertEquals("https://cdn.example.test/episode.m3u8?access=1", stream.url)
        assertEquals("application/x-mpegURL", stream.mimeType)
        assertFalse(video.supportsDownload())
    }

    @Test
    fun directYummyContainersUseNativePlaybackAndIgnoreSignedQueryFormats() = runBlocking {
        val requests = mutableListOf<String>()
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            requests += request.url.toString()
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                .code(200).message("OK").body("<html><script src='/player.js'></script></html>".toResponseBody("text/html".toMediaTypeOrNull())).build()
        }.build()
        val resolver = VideoStreamResolver(siteDomainResolver = SiteDomainResolver(client), client = client)
        for ((extension, type) in mapOf("WEBM" to "video/webm", "m4v" to "video/mp4", "mkv" to "video/x-matroska")) {
            val url = "//cdn.test/episode.$extension?token=signature.m3u8&path=other.mpd"
            val video = timeoutVideo("YummyPlayer", url)
            val stream = resolver.resolve(video)
            assertFalse(video.supportsDownload())
            assertFalse(stream.isYummyFrame)
            assertEquals(PlaybackProvider.Yummy, stream.provider)
            assertEquals("https:$url", stream.url)
            assertEquals(type, stream.mimeType)
            assertFalse(stream.isHlsStream())
            assertFalse(stream.isDashStream())
            assertEquals(if (extension == "m4v") "mp4" else extension.lowercase(), stream.directDownloadExtension())
        }
        assertTrue(requests.isEmpty())
        val frame = timeoutVideo("YummyPlayer", "//yummyplayer.me/player/5029/1?poster=cover.webm")
        assertFalse(frame.supportsDownload())
        assertFalse(frame.supportsDownload(DownloadSourcePolicy.DirectMedia))
        assertTrue(resolver.resolve(frame).isYummyFrame)
        val explicitPort = frame.copy(player = "Player", url = "https://yummyplayer.me:443/player/5029/1")
        assertFalse(explicitPort.supportsDownload())
        assertTrue(resolver.resolve(explicitPort).isYummyFrame)
        assertEquals(listOf("https:${frame.url}", "https://yummyplayer.me/player/5029/1"), requests)
        assertEquals(PlaybackProvider.Yummy, frame.copy(player = "Yummy Player", url = "//cdn.test/a.mkv").playbackProvider())
        assertEquals(PlaybackProvider.Unknown, frame.copy(player = "Player", url = "//other.test/?ref=yummyplayer.me").playbackProvider())
    }

    @Test
    fun yummyOnlyLoadsTrustedEpisodeFrames() = runBlocking {
        val resolver = VideoStreamResolver(client = OkHttpClient.Builder().addInterceptor { error("Network") }.build())
        for (url in listOf(
            "http://yummyplayer.me/player/1/1", "https://yummyplayer.me:8443/player/1/1",
            "https://yummyplayer.me.example.org/player/1/1", "https://yummyplayer.me/player/?url=other",
            "https://yummyplayer.me@other.test/player/1/1",
        )) {
            assertFailsWith<java.io.IOException> { resolver.resolve(timeoutVideo("YummyPlayer", url)) }
        }
    }

    @Test
    fun unavailableSiteRootsAreNotAdvertisedAsVerifiedMirrors() = runBlocking {
        val requests = mutableListOf<String>()
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            requests += request.url.host
            val status = when (request.url.host) {
                "blocked.test" -> 403
                "missing.test" -> 404
                else -> 200
            }
            response(request, "", "text/html", status)
        }.build()
        val resolver = SiteDomainResolver(client, listOf("https://blocked.test", "https://missing.test", "https://ok.test"))
        assertEquals("https://ok.test/", resolver.checkReachableBaseUrl())
        assertEquals(listOf("blocked.test", "missing.test", "ok.test"), requests)
        resolver.updateCandidates(listOf("https://blocked.test"))
        assertNull(resolver.checkReachableBaseUrl())
    }

    @Test
    fun allohaKeepsTheSelectedAudioAndIgnoresMirrorsAndOtherTracks() {
        val body = """{
          "hlsSource":[
            {"label":"dub one","default":true,"audioId":"opaque:audio-01","quality":{"720":"https://cdn.test/one.m3u8 or https://mirror.test/one.m3u8"}},
            {"label":"dub two","default":false,"audioId":73,"quality":{"720":"https://cdn.test/two.m3u8"}},
            {"label":"no id","quality":{"720":"https://cdn.test/unknown.m3u8"}}
          ]
        }"""
        val playback = assertNotNull(inspectMetadataBody(
            url = "https://alloha.yani.tv/player-data", body = body,
            sourceUrl = "https://alloha.yani.tv/player", preferredQuality = PreferredQuality.P720,
        ).playback)
        assertEquals("opaque:audio-01", playback.providerAudioId)
        assertEquals("https://cdn.test/one.m3u8", playback.url)
        val resolved = playback.toStream(emptyList(), emptyList(), false)
        assertEquals("opaque:audio-01", resolved.providerAudioId)
        assertTrue(resolved.alternatives.isEmpty())
        for (url in listOf("https://mirror.test/one.m3u8", "https://cdn.test/two.m3u8", "https://cdn.test/unknown.m3u8")) {
            assertEquals(playback, playback.withHeadersFor(url, mapOf("Authorization" to "other")))
        }
        val merged = playback.mergeWith(playback.copy(providerAudioId = null))
        assertEquals(playback.providerAudioId, merged.providerAudioId)
    }

    @Test
    fun allohaCurrentSourceAudioIdWinsDuplicateConfigUrlAndNestedQualityInheritsIt() {
        val streams = """{
            "currentSource":{"audioId":"current-opaque","quality":{"720":{"file":"https://cdn.test/video.m3u8"}}},
            "hlsSource":[{"audioId":"stale-config","quality":{"720":"https://cdn.test/video.m3u8"}}]
        }""".extractAllohaRuntimeStreams("https://alloha.yani.tv/player")
        assertEquals(1, streams.size)
        assertEquals("current-opaque", streams.single().providerAudioId)
        assertEquals(720, streams.single().height)
    }

    @Test
    fun relativePlayerUsesTheDefaultSiteWithoutAnExtraProbe() = runBlocking {
        val requests = mutableListOf<Request>()
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            requests += chain.request()
            response(chain.request(), "restricted", "text/plain", if (chain.request().method == "HEAD") 403 else 429)
        }.build()
        val domains = SiteDomainResolver(client, listOf("https://site.example.test/"))
        val resolver = VideoStreamResolver(siteDomainResolver = domains, client = client)
        val failure = assertFailsWith<SourceHttpRestricted> {
            resolver.resolve(timeoutVideo("Generic", "/player"))
        }
        assertEquals(429, failure.statusCode)
        assertEquals(listOf("GET"), requests.map { it.method })
        assertEquals("https://site.example.test/player", requests.single().url.toString())
    }

    @Test
    fun rateLimitStopsAfterOneRequestWithoutWebViewOrSiteFallback() = runBlocking {
        for (code in listOf(429)) {
            for (source in listOf("/iframeCVH?anime_id=5500&episode=14", "https://media.example.test/player")) {
                var requests = 0
                val client = OkHttpClient.Builder().addInterceptor { chain ->
                    requests++
                    response(chain.request(), "restricted", "text/plain", code)
                }.build()
                val domain = "https://active.example.test/"
                val domains = SiteDomainResolver(client, listOf("https://first.example.test/", domain))
                domains.markAvailable(domain)
                val resolver = VideoStreamResolver(siteDomainResolver = domains, client = client)
                val failure = assertFailsWith<SourceHttpRestricted> {
                    resolver.resolve(timeoutVideo("CVH", source))
                }
                assertEquals(code, failure.statusCode)
                assertTrue(failure.suppressed.isEmpty())
                assertEquals(domain, domains.cachedOrDefaultBaseUrl())
                assertEquals(1, requests)
            }
        }
    }

    @Test
    fun forbiddenRelativePlayerCannotMoveToAnotherSiteMirror() = runBlocking {
        val requests = mutableListOf<String>()
        val first = "https://first.example.test/"
        val second = "https://second.example.test/"
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            requests += request.url.toString()
            if (request.url.host == "first.example.test") {
                response(request, "forbidden", "text/plain", 403)
            } else {
                response(request, "<video src=\"https://cdn.example.test/episode.mp4\"></video>", "text/html")
            }
        }.build()
        val domains = SiteDomainResolver(client, listOf(second, first)).apply { markAvailable(first) }
        val failure = assertFailsWith<java.io.IOException> {
            VideoStreamResolver(siteDomainResolver = domains, client = client).resolve(timeoutVideo("Generic", "/player"))
        }
        assertTrue("403" in failure.message.orEmpty())
        assertEquals(listOf("${first}player"), requests)
        assertEquals(first, domains.cachedOrDefaultBaseUrl())
    }

    @Test
    fun absoluteSitePlayerKeepsItsOwnOriginEvenWhenAnotherDomainIsActive() = runBlocking {
        val first = "https://first.example.test/"
        val second = "https://second.example.test/"
        val requests = mutableListOf<String>()
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            requests += chain.request().url.toString()
            response(chain.request(), "restricted", "text/plain", 429)
        }.build()
        val domains = SiteDomainResolver(client, listOf(first, second)).apply { markAvailable(first) }
        val resolver = VideoStreamResolver(siteDomainResolver = domains, client = client)
        val url = "${second}player?sig=a%2Fb"
        assertFailsWith<SourceHttpRestricted> { resolver.resolve(timeoutVideo("Generic", url)) }
        assertEquals(listOf(url), requests)
        assertEquals(first, domains.cachedOrDefaultBaseUrl())
    }

    @Test
    fun externalForbiddenPlayerIsNotRepeatedForEverySiteMirror() = runBlocking {
        var requests = 0
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            requests++
            response(chain.request(), "forbidden", "text/plain", 403)
        }.build()
        val first = "https://first.example.test/"
        val domains = SiteDomainResolver(client, listOf(first, "https://second.example.test/"))
            .apply { markAvailable(first) }
        val failure = assertFailsWith<java.io.IOException> {
            VideoStreamResolver(siteDomainResolver = domains, client = client)
                .resolve(timeoutVideo("Generic", "https://external.example.test/player"))
        }
        assertTrue("403" in failure.message.orEmpty())
        assertEquals(1, requests)
    }

    @Test
    fun restrictedDiscoveryRejectsSubsequentRequestsLocally() {
        val policy = PlaybackResolveRequestPolicy()
        assertFailsWith<SourceHttpRestricted> { policy.onResponse(429) }
        assertFailsWith<SourceHttpRestricted> { policy.beforeRequest() }
    }

    @Test
    fun providerCooldownStopsResolutionWithoutWebViewFallbackOrInvalidatingSiteDomain() = runBlocking {
        val domain = "https://active.example.test/"
        for (source in listOf("/iframeCVH?anime_id=5500&episode=14", "https://media.example.test/player")) {
            var requests = 0
            val client = OkHttpClient.Builder().addInterceptor { chain ->
                requests++
                response(chain.request(), "Forbidden", "text/plain", 403)
            }.build()
            val domains = SiteDomainResolver(client, listOf("https://first.example.test/", domain))
            domains.markAvailable(domain)
            val cooldown = DownloadSourceCoolingDown(300_000L)
            val policy = object : HttpRequestPolicy() {
                override fun beforeRequest() { if (requests > 0) throw cooldown }
                override fun onResponse(statusCode: Int) { if (statusCode == 403) throw cooldown }
            }
            val resolver = VideoStreamResolver(siteDomainResolver = domains, client = client)

            val failure = assertFailsWith<DownloadSourceCoolingDown> {
                withContext(policy) { resolver.resolve(timeoutVideo("CVH", source)) }
            }

            assertSame(cooldown, failure)
            assertTrue(failure.suppressed.isEmpty(), "A paused provider must not launch WebView fallback")
            assertEquals(domain, domains.cachedOrDefaultBaseUrl())
            assertEquals(domain, domains.activeBaseUrl())
            assertEquals(1, requests)
        }
    }

    @Test
    fun domainProbeDoesNotConvertProviderCooldownIntoAnUnreachableDomain() = runBlocking {
        var requests = 0
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            requests++
            response(chain.request(), "Forbidden", "text/plain", 403)
        }.build()
        val cooldown = DownloadSourceCoolingDown(300_000L)
        val policy = object : HttpRequestPolicy() {
            override fun beforeRequest() = Unit
            override fun onResponse(statusCode: Int) { throw cooldown }
        }
        val domains = SiteDomainResolver(client, listOf("https://site.example.test/"))

        val failure = assertFailsWith<DownloadSourceCoolingDown> {
            withContext(policy) { domains.activeBaseUrl() }
        }

        assertSame(cooldown, failure)
        assertEquals(1, requests)
    }

    @Test
    fun changedDomainsRejectThePreviousProbeAndRemovedProviderResults() = runBlocking {
        val previous = "https://old.example.test/"
        val replacement = "https://new.example.test/"
        val requests = mutableListOf<String>()
        lateinit var resolver: SiteDomainResolver
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            requests += request.url.toString()
            if (request.url.toString() == previous) resolver.updateCandidates(listOf(replacement))
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                .code(200).message("OK").body("".toResponseBody()).build()
        }.build()
        resolver = SiteDomainResolver(client, listOf(previous))

        assertEquals(replacement, resolver.activeBaseUrl())
        assertEquals(listOf(previous, replacement), requests)
        resolver.markAvailable(previous)
        assertEquals(replacement, resolver.cachedOrDefaultBaseUrl())
        assertFalse(resolver.isKnownSiteHost("old.example.test"))
        assertTrue(resolver.isKnownSiteHost("new.example.test"))
        assertEquals(listOf(replacement), resolver.orderedBaseUrlsFor("/anime/1"))
        assertEquals(2, requests.size)
    }

    private val metadataInspector = PlayerMetadataInspector(
        subtitleMetadataParser = SubtitleMetadataParser(
            fallbackSiteBaseUrl = { TEST_SITE_BASE_URL },
            json = VIDEO_RESOLVER_JSON,
        ),
        playbackRequestHeaders = PlaybackRequestHeaders(
            fallbackSiteBaseUrl = { TEST_SITE_BASE_URL },
            cookieProvider = PlaybackCookieProvider { null },
        ),
        fallbackSiteBaseUrl = { TEST_SITE_BASE_URL },
    )

    @Test
    fun onlyKnownPlayerMetadataEndpointsAreInspected() {
        assertTrue(metadataInspector.isInspectableUrl("https://alloha.yani.tv/movies/123"))
        assertTrue(metadataInspector.isInspectableUrl("https://alloha.yani.tv/playlist/6a8d259b6bd5b6b609329cf9e0f0c3"))
        assertTrue(metadataInspector.isInspectableUrl("https://cdn.allohastream.test/player/123"))
        assertFalse(metadataInspector.isInspectableUrl("https://alloha.yani.tv/assets/player.js"))
        assertFalse(metadataInspector.isInspectableUrl("https://example.test/movies/123"))
        assertFalse(metadataInspector.isInspectableUrl("not a URL"))
        assertTrue(metadataInspector.isInspectableUrl("https://vkvd615.okcdn.ru/?type=1&sig=test"))
        assertFalse(metadataInspector.isInspectableUrl("https://vkvd615.okcdn.ru/?type=0&sig=test"))
        assertFalse(metadataInspector.isInspectableUrl("https://vkvd615.okcdn.ru/segment?type=1"))
        assertFalse(metadataInspector.isInspectableUrl("https://vkvd615.okcdn.ru.example.test/?type=1"))
        assertFalse(metadataInspector.isInspectableUrl("https://example.test/?type=1"))
    }

    @Test
    fun vkExtensionlessDashKeepsManifestInsteadOfAudioOrVideoSegment() {
        val url = "https://vkvd615.okcdn.ru/?type=1&sig=test"
        val capture = inspectMetadataBody(
            url = url,
            sourceUrl = "$TEST_SITE_BASE_URL/iframeVK.html?id=-1_2",
            body = """
                <MPD xmlns="urn:mpeg:dash:schema:mpd:2011" type="static">
                  <Period>
                    <AdaptationSet mimeType="audio/mp4"><Representation id="audio">
                      <BaseURL>https://cdn.example.test/audio.mp4</BaseURL>
                    </Representation></AdaptationSet>
                    <AdaptationSet mimeType="video/mp4"><Representation id="video" height="720">
                      <BaseURL>https://cdn.example.test/video.mp4</BaseURL>
                    </Representation></AdaptationSet>
                  </Period>
                </MPD>
            """.trimIndent(),
        )
        assertEquals(url, capture.playback?.url)
        assertEquals("application/dash+xml", capture.playback?.mimeType)
        assertEquals(720, capture.playback?.maxVideoHeight)
        assertEquals(PlaybackProvider.Vk, timeoutVideo("Плеер VK", url).playbackProvider())
    }

    @Test
    fun extensionlessHlsManifestResponseIsCapturedAsPlayback() {
        val url = "https://alloha.yani.tv/playlist/6a8d259b6bd5b6b609329cf9e0f0c3"
        val body = """
            #EXTM3U
            #EXT-X-VERSION:3
            #EXT-X-STREAM-INF:BANDWIDTH=2400000,RESOLUTION=1920x1080
            chunklist_1080.m3u8
        """.trimIndent()

        val capture = inspectMetadataBody(
            url = url,
            body = body,
            sourceUrl = "https://alloha.yani.tv/?translation=210&season=1&episode=14",
        )
        val playback = capture.playback

        assertNotNull(playback)
        assertEquals(url, playback.url)
        assertEquals("application/x-mpegURL", playback.mimeType)
        assertEquals(1080, playback.maxVideoHeight)
    }

    @Test
    fun allohaRuntimeQualityMapHonorsRequestedQuality() {
        val capture = inspectMetadataBody(
            url = "https://alloha.yani.tv/?translation=210&season=1&episode=14",
            body = """
                {
                  "hlsSource": [
                    {
                      "quality": {
                        "360": "39https://cdn.example.test/360/master.m3u8 or https://mirror.example.test/360/master.m3u8",
                        "720": "https://cdn.example.test/720/master.m3u8",
                        "1080": "https://cdn.example.test/1080/master.m3u8"
                      }
                    }
                  ]
                }
            """.trimIndent(),
            sourceUrl = "https://alloha.yani.tv/?translation=210&season=1&episode=14",
            preferredQuality = PreferredQuality.P360,
        )

        val playback = capture.playback

        assertNotNull(playback)
        assertEquals("https://cdn.example.test/360/master.m3u8", playback.url)
        assertEquals(360, playback.selectedVideoHeight)
        assertEquals(listOf(1080, 720, 360), playback.availableQualities.mapNotNull(SourceQuality::height))
        assertEquals(setOf(720, 1080), playback.alternatives.map { it.videoHeight }.toSet())
        assertTrue(playback.alternatives.none { "mirror.example.test" in it.url })
        assertTrue(playback.skipPlaybackProbe)
    }

    @Test
    fun allohaRuntimeQualityMapReadsNestedStreamValues() {
        val capture = inspectMetadataBody(
            url = "https://alloha.yani.tv/?translation=79&season=1&episode=1",
            body = """
                {
                  "sources": [
                    {
                      "quality": {
                        "360p": [
                          {"file": "39https://cdn.example.test/360/master.m3u8"},
                          {"src": "https://mirror.example.test/360/master.m3u8"}
                        ],
                        "480": {"url": "https://cdn.example.test/480/master.m3u8"},
                        "720": {"hls": "https://cdn.example.test/720/master.m3u8"},
                        "1080": "https://cdn.example.test/1080/master.m3u8"
                      }
                    }
                  ]
                }
            """.trimIndent(),
            sourceUrl = "https://alloha.yani.tv/?translation=79&season=1&episode=1",
            preferredQuality = PreferredQuality.P1080,
        )

        val playback = capture.playback

        assertNotNull(playback)
        assertEquals("https://cdn.example.test/1080/master.m3u8", playback.url)
        assertEquals(1080, playback.selectedVideoHeight)
        assertEquals(listOf(1080, 720, 480, 360), playback.availableQualities.mapNotNull(SourceQuality::height))
        assertEquals(setOf(360, 480, 720), playback.alternatives.map { it.videoHeight }.toSet())
        assertEquals("https://cdn.example.test/360/master.m3u8", playback.alternatives.single { it.videoHeight == 360 }.url)
        assertTrue(playback.skipPlaybackProbe)
    }

    @Test
    fun allohaRuntimeStateKeepsTextTrackSubtitles() {
        val capture = inspectMetadataBody(
            url = "https://alloha.yani.tv/?translation=79&season=1&episode=1",
            body = """
                {
                  "hlsSource": [
                    {
                      "quality": {
                        "480": "https://cdn.example.test/480/master.m3u8"
                      },
                      "textTracks": [
                        {
                          "src": "https://cdn.example.test/subtitles/russian-signs.vtt",
                          "label": "Russian signs",
                          "srclang": "ru",
                          "kind": "subtitles"
                        }
                      ]
                    }
                  ]
                }
            """.trimIndent(),
            sourceUrl = "https://alloha.yani.tv/?translation=79&season=1&episode=1",
        )

        val subtitle = capture.subtitles.single()

        assertEquals("https://cdn.example.test/subtitles/russian-signs.vtt", subtitle.uri)
        assertEquals("Russian signs", subtitle.label)
        assertEquals("ru", subtitle.language)
        assertTrue(capture.embeddedSubtitles.isEmpty())
    }

    @Test
    fun allohaRuntimeStateKeepsEmbeddedTextTrackMetadata() {
        val capture = inspectMetadataBody(
            url = "https://alloha.yani.tv/?translation=79&season=1&episode=1",
            body = """
                {
                  "hlsSource": [
                    {
                      "quality": {
                        "480": "https://cdn.example.test/480/master.m3u8"
                      }
                    }
                  ],
                  "textTracks": [
                    {
                      "id": "sub-ru",
                      "label": "Russian signs",
                      "srclang": "ru",
                      "kind": "subtitles"
                    }
                  ]
                }
            """.trimIndent(),
            sourceUrl = "https://alloha.yani.tv/?translation=79&season=1&episode=1",
        )

        val embeddedSubtitle = capture.embeddedSubtitles.single()

        assertTrue(capture.hasEmbeddedSubtitles)
        assertEquals("sub-ru", embeddedSubtitle.id)
        assertEquals("Russian signs", embeddedSubtitle.label)
        assertEquals("ru", embeddedSubtitle.language)
    }

    @Test
    fun allohaRuntimeProgressiveStreamCanSkipManifestProbe() {
        val capture = inspectMetadataBody(
            url = "https://alloha.yani.tv/?translation=210&season=1&episode=14",
            body = """
                {
                  "source": {
                    "quality": {
                      "480": "https://cdn.example.test/video-480.mp4"
                    }
                  }
                }
            """.trimIndent(),
            sourceUrl = "https://alloha.yani.tv/?translation=210&season=1&episode=14",
        )

        val playback = capture.playback

        assertNotNull(playback)
        assertEquals("https://cdn.example.test/video-480.mp4", playback.url)
        assertTrue(playback.skipPlaybackProbe)
    }

    @Test
    fun allohaRuntimeStateWithoutQualityDoesNotPromoteInternalHlsUrl() {
        val capture = inspectMetadataBody(
            url = "https://alloha.yani.tv/?translation=210&season=1&episode=14",
            body = """
                {
                  "hlsSource": [
                    {
                      "url": "https://cdn.example.test/protected/master.m3u8"
                    }
                  ],
                  "textTracks": []
                }
            """.trimIndent(),
            sourceUrl = "https://alloha.yani.tv/?translation=210&season=1&episode=14",
        )

        assertEquals(null, capture.playback)
    }

    @Test
    fun capturedManifestUrlDropsAllohaNumericProtectionPrefix() {
        val capture = inspectMetadataBody(
            url = "39https://cdn.example.test/360/master.m3u8",
            body = """
                #EXTM3U
                #EXT-X-VERSION:3
                #EXT-X-STREAM-INF:BANDWIDTH=900000,RESOLUTION=640x360
                chunklist.m3u8
            """.trimIndent(),
            sourceUrl = "https://alloha.yani.tv/?translation=210&season=1&episode=14",
        )
        val playback = capture.playback

        assertNotNull(playback)
        assertEquals("https://cdn.example.test/360/master.m3u8", playback.url)
        assertEquals("application/x-mpegURL", playback.mimeType)
        assertTrue(playback.skipPlaybackProbe)
    }

    @Test
    fun concreteProviderResolutionDoesNotProbeResolvedCdnStream() = runBlocking {
        val requestedUrls = mutableListOf<String>()
        val client = OkHttpClient.Builder()
            .addInterceptor(
                Interceptor { chain ->
                    val request = chain.request()
                    requestedUrls += request.url.toString()
                    when (request.url.toString()) {
                        KODIK_SOURCE_URL -> response(request, KODIK_IFRAME_HTML, "text/html")
                        "https://kodikplayer.com/ftor" -> response(request, KODIK_FTOR_RESPONSE, "application/json")
                        KODIK_STREAM_URL -> error("Resolved CDN stream must be left to the player")
                        else -> response(request, "missing", "text/plain", code = 404)
                    }
                },
            )
            .build()
        val siteDomainResolver = SiteDomainResolver(client = client, candidates = listOf(TEST_SITE_BASE_URL))
            .apply { markAvailable(TEST_SITE_BASE_URL) }
        val runtime = VideoStreamResolver(
            context = null,
            siteDomainResolver = siteDomainResolver,
            client = client,
        )

        val stream = runtime.resolve(
            video = matchingVideoVariant(dubbing = "AniLibria", player = "Kodik").copy(url = KODIK_SOURCE_URL),
            preferredQuality = PreferredQuality.P720,
        )

        assertEquals(KODIK_STREAM_URL, stream.url)
        assertEquals(listOf(KODIK_SOURCE_URL, "https://kodikplayer.com/ftor"), requestedUrls)
        assertTrue(stream.skipPlaybackProbe)
    }

    @Test
    fun hlsClosedCaptionMetadataIsCapturedForEmbeddedSubtitleNames() {
        val capture = inspectMetadataBody(
            url = "https://cdn.example.test/master.m3u8",
            body = """
                #EXTM3U
                #EXT-X-MEDIA:TYPE=CLOSED-CAPTIONS,GROUP-ID="cc",NAME="Signs",LANGUAGE="ru",INSTREAM-ID="CC1"
                #EXT-X-STREAM-INF:BANDWIDTH=2400000,RESOLUTION=1920x1080,CLOSED-CAPTIONS="cc"
                chunklist_1080.m3u8
            """.trimIndent(),
            sourceUrl = "https://alloha.yani.tv/?translation=210&season=1&episode=14",
        )

        val embeddedSubtitles = capture.embeddedSubtitles

        assertTrue(capture.hasEmbeddedSubtitles)
        assertEquals(1, embeddedSubtitles.size)
        assertEquals("CC1", embeddedSubtitles.single().id)
        assertEquals("Signs", embeddedSubtitles.single().label)
        assertEquals("ru", embeddedSubtitles.single().language)
    }

    @Test
    fun dashTextAdaptationSetMetadataIsCapturedForEmbeddedSubtitleNames() {
        val capture = inspectMetadataBody(
            url = "https://cdn.example.test/video.mpd",
            body = """
                <?xml version="1.0" encoding="UTF-8"?>
                <MPD xmlns="urn:mpeg:dash:schema:mpd:2011" type="static">
                    <Period>
                        <AdaptationSet id="video" contentType="video" mimeType="video/mp4">
                            <Representation id="video-720" height="720" />
                        </AdaptationSet>
                        <AdaptationSet id="subs" contentType="text" lang="ru">
                            <Label>Signs</Label>
                            <Representation id="subs-ru" mimeType="text/vtt" codecs="wvtt" />
                        </AdaptationSet>
                    </Period>
                </MPD>
            """.trimIndent(),
            sourceUrl = "https://cvh.example/player",
        )

        val embeddedSubtitles = capture.embeddedSubtitles

        assertTrue(capture.hasEmbeddedSubtitles)
        assertEquals(1, embeddedSubtitles.size)
        assertEquals("subs", embeddedSubtitles.single().id)
        assertEquals("Signs", embeddedSubtitles.single().label)
        assertEquals("ru", embeddedSubtitles.single().language)
    }

    @Test
    fun jsonEncodedSubtitleListKeepsTrackLabel() {
        val capture = inspectMetadataBody(
            url = "https://alloha.yani.tv/player-data",
            body = """
                {
                  "subtitle": "[{\"file\":\"https:\/\/cdn.example.test\/subs\/signs.vtt\",\"label\":\"Signs\",\"language\":\"ru\"}]"
                }
            """.trimIndent(),
            sourceUrl = "https://alloha.yani.tv/?translation=210&season=1&episode=14",
        )

        val subtitle = capture.subtitles.single()

        assertEquals("https://cdn.example.test/subs/signs.vtt", subtitle.uri)
        assertEquals("Signs", subtitle.label)
        assertEquals("ru", subtitle.language)
    }

    @Test
    fun hlsRelativeSubtitlePlaylistKeepsManifestNameAndLanguage() {
        val capture = inspectMetadataBody(
            url = "https://cdn.example.test/video/master.m3u8",
            body = """
                #EXTM3U
                #EXT-X-MEDIA:TYPE=SUBTITLES,GROUP-ID="subs",NAME="Signs",LANGUAGE="ru",URI="subs/signs.m3u8"
                #EXT-X-STREAM-INF:BANDWIDTH=2400000,RESOLUTION=1920x1080,SUBTITLES="subs"
                chunklist_1080.m3u8
            """.trimIndent(),
            sourceUrl = "https://alloha.yani.tv/?translation=210&season=1&episode=14",
        )

        val subtitle = capture.subtitles.single()

        assertEquals("https://cdn.example.test/video/subs/signs.m3u8", subtitle.uri)
        assertEquals("Signs", subtitle.label)
        assertEquals("ru", subtitle.language)
        assertEquals("application/x-mpegURL", subtitle.mimeType)
    }

    @Test
    fun structuredExtensionlessSubtitleEndpointKeepsMetadata() {
        val capture = inspectMetadataBody(
            url = "https://alloha.yani.tv/player-data",
            body = """
                {
                  "subtitles": [
                    {
                      "file": "https://cdn.example.test/track?id=ru",
                      "label": "Russian signs",
                      "language": "ru"
                    }
                  ]
                }
            """.trimIndent(),
            sourceUrl = "https://alloha.yani.tv/?translation=210&season=1&episode=14",
        )

        val subtitle = capture.subtitles.single()

        assertEquals("https://cdn.example.test/track?id=ru", subtitle.uri)
        assertEquals("Russian signs", subtitle.label)
        assertEquals("ru", subtitle.language)
    }

    @Test
    fun ordinaryVideoAndPosterUrlsDoNotCreateSubtitleTracks() {
        val capture = inspectMetadataBody(
            url = "https://player.example.test/metadata",
            body = """
                {
                  "source": "https://cdn.example.test/video/master.m3u8",
                  "poster": "https://cdn.example.test/posters/title.jpg"
                }
            """.trimIndent(),
            sourceUrl = "https://player.example.test/embed/1",
        )

        assertTrue(capture.subtitles.isEmpty())
    }

    @Test
    fun sourceResolveTimeoutsMatchProviderFlowCost() {
        assertEquals(
            RUNTIME_SOURCE_RESOLVE_TIMEOUT_MS,
            timeoutVideo(player = "Плеер VK", url = "$TEST_SITE_BASE_URL/iframeVK.html?id=-1_2").sourceResolveTimeoutMs(),
        )
        assertEquals(
            SOURCE_RESOLVE_TIMEOUT_MS,
            timeoutVideo(player = "Kodik", url = "https://kodik.example/player").sourceResolveTimeoutMs(),
        )
        assertEquals(
            CVH_SOURCE_RESOLVE_TIMEOUT_MS,
            timeoutVideo(player = "CVH", url = "https://iframecvh.example/player").sourceResolveTimeoutMs(),
        )
        assertEquals(
            RUNTIME_SOURCE_RESOLVE_TIMEOUT_MS,
            timeoutVideo(player = "Alloha", url = "https://alloha.yani.tv/?translation=210").sourceResolveTimeoutMs(),
        )
        assertTrue(RUNTIME_SOURCE_RESOLVE_TIMEOUT_MS > STREAM_WEBVIEW_RESOLVE_TIMEOUT_MS)
    }

    private fun inspectMetadataBody(
        url: String,
        body: String,
        sourceUrl: String,
        preferredQuality: PreferredQuality = PreferredQuality.Auto,
    ): PlayerMetadataCapture {
        return metadataInspector.inspect(
            document = PlayerMetadataDocument(url, body, emptyMap()),
            sourceUrl = sourceUrl,
            siteBaseUrl = TEST_SITE_BASE_URL,
            preferredQuality = preferredQuality,
        )
    }

    private fun timeoutVideo(player: String, url: String): VideoVariant {
        return VideoVariant(
            id = 1,
            animeId = 5500,
            player = player,
            dubbing = "AniLibria",
            episode = "14",
            url = url,
            index = 14,
            durationSeconds = 1_400,
            views = 1,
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

    private companion object {
        const val TEST_SITE_BASE_URL = "https://ru.yummyani.me"
        const val KODIK_SOURCE_URL = "https://kodikplayer.com/video/episode-14"
        const val KODIK_STREAM_URL = "https://cdn.example.test/video/720p/master.m3u8"
        val KODIK_IFRAME_HTML = """
            <script>
                var domain = "kodikplayer.com";
                var d_sign = "domain-sign";
                var pd = "kodikplayer.com";
                var pd_sign = "player-sign";
                var ref = "$TEST_SITE_BASE_URL/";
                var ref_sign = "referer-sign";
                vInfo.type = 'seria';
                vInfo.id = '42';
                vInfo.hash = 'episode-hash';
            </script>
        """.trimIndent()
        const val KODIK_FTOR_RESPONSE = """{"link":"$KODIK_STREAM_URL"}"""
    }
}
