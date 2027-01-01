package me.yummydroid.app.data

import java.io.IOException
import java.net.InetAddress
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import okhttp3.Dns
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okhttp3.ResponseBody.Companion.asResponseBody
import okio.Buffer

class ClientHlsSubtitlesTest {
    private val source = ResolvedSubtitleTrack(
        "https://cdn.test/subs/playlist.m3u8?key=a%2Bb", "Signs", "en",
        headers = mapOf("Authorization" to "Bearer abc", "X-Token" to "abc", "Referer" to "https://player.test/watch?id=2"),
    )
    private val cue = "WEBVTT\n\n00:00:00.500 --> 00:00:01.250 line:15%\nHello\n"

    @Test
    fun subtitleRequestsUseThePlayingSessionWithoutCarryingItAcrossRedirects() = runBlocking {
        okhttp3.mockwebserver.MockWebServer().use { socket ->
            socket.enqueue(okhttp3.mockwebserver.MockResponse().withWebSocketUpgrade(object : okhttp3.WebSocketListener() {}))
            val descriptor = AllohaSessionDescriptor(
                socket.url("/socket").toString(), emptyMap(), """{"type":"playback_start"}""",
                "live", "guard", null, setOf("cdn.test"),
            )
            descriptor.open(OkHttpClient()).use { session ->
                val track = source.copy(headers = source.headers + ("accepts-controls" to "expired"))
                val result = track.loadRemoteSubtitle(client { request ->
                    if (request.url.host == "cdn.test") {
                        assertEquals("live", request.header("Accepts-Controls"))
                        assertEquals("Bearer guard", request.header("Authorizations"))
                        if (request.url.encodedPath.endsWith(".m3u8")) {
                            request.reply("#EXTM3U\n#EXTINF:2,\npart.vtt\n#EXT-X-ENDLIST")
                        } else request.redirect("https://other.test/part.vtt")
                    } else {
                        assertEquals(null, request.header("Accepts-Controls"))
                        assertEquals(null, request.header("Authorizations"))
                        assertEquals(null, request.header("Authorization"))
                        request.reply(cue)
                    }
                }, session)
                assertTrue("Hello" in result.text)
            }
        }
    }

    @Test
    fun masterProvidesTheTrackNameAndScopesStreamCredentialsBeforeMaterialization() = runBlocking {
        val master = """
            #EXTM3U
            #EXT-X-MEDIA:TYPE=SUBTITLES,GROUP-ID="subs",NAME="Signs",LANGUAGE="en",URI="subs/signs.m3u8"
            #EXT-X-MEDIA:TYPE=SUBTITLES,GROUP-ID="subs",NAME="Other",LANGUAGE="fr",URI="https://other.test/fr.m3u8"
            #EXT-X-STREAM-INF:BANDWIDTH=2000000,RESOLUTION=1280x720,SUBTITLES="subs"
            720/index.m3u8
        """.trimIndent()
        val processor = ResolvedStreamPostProcessor(
            client { it.reply(master) },
            SubtitleMetadataParser({ "https://player.test/" }, Json),
            PlaybackSubtitleMaterializer { tracks, fallback, _ ->
                assertTrue(fallback.isEmpty())
                tracks
            },
        )
        val media = ResolvedVideoStream("https://cdn.test/main/master.m3u8", "application/x-mpegURL", source.headers)
        val tracks = processor.process(media).subtitles
        val signs = tracks.single { it.language == "en" }
        assertEquals("Signs", signs.label)
        assertEquals("https://cdn.test/main/subs/signs.m3u8", signs.uri)
        assertEquals(source.headers, signs.headers)
        assertEquals(mapOf("Referer" to "https://player.test/"), tracks.single { it.language == "fr" }.headers)
    }

    @Test
    fun redirectedPlaylistResolvesSignedSegmentsPreservesSettingsAndCountsEmptyIntervals() = runBlocking {
        val playlist = """
            #EXTM3U
            #EXT-X-VERSION:3
            #EXT-X-TARGETDURATION:6
            #EXT-X-MEDIA-SEQUENCE:0
            #EXTINF:5.250,
            ../captions/a.vtt?key=a%2Bb
            #EXTINF:3.000,
            blank.vtt
            #EXTINF:6.000,
            //other.test/c.vtt
            #EXT-X-ENDLIST
        """.trimIndent()
        val style = "STYLE\n::cue { color: lime; }"
        val body = source.loadRemoteSubtitle(client { request ->
            if (request.url.host == "cdn.test") {
                assertEquals("Bearer abc", request.header("Authorization"))
                assertEquals("abc", request.header("X-Token"))
            } else {
                assertEquals(setOf("Referer"), request.headers.names())
                assertEquals("https://player.test/", request.header("Referer"))
            }
            when (request.url.toString()) {
                source.uri -> request.redirect("/vod/en/tracks.m3u8")
                "https://cdn.test/vod/en/tracks.m3u8" -> request.reply(playlist)
                "https://cdn.test/vod/captions/a.vtt?key=a%2Bb" -> request.reply(cue.replace("WEBVTT", "WEBVTT\n\n$style"))
                "https://cdn.test/vod/en/blank.vtt" -> request.reply("WEBVTT\n\n")
                "https://other.test/c.vtt" -> request.reply(
                    "WEBVTT\nX-TIMESTAMP-MAP=LOCAL:01:00:00.000,MPEGTS:742500\n\n$style\n\n" +
                        "01:00:00.500 --> 01:00:01.250 line:15%\nLater\n",
                )
                else -> error("Unexpected subtitle request")
            }
        })
        assertEquals("text/vtt", body.mimeType)
        assertEquals(1, body.text.lines().count { it == "WEBVTT" })
        assertEquals(1, body.text.lines().count { it == "STYLE" })
        assertTrue("00:00:08.750 --> 00:00:09.500 line:15%\nLater" in body.text)
        assertFalse("X-TIMESTAMP-MAP" in body.text)
    }

    @Test
    fun shortLocalSegmentsShiftOnceAndAbsoluteCuesAtTheBoundaryAreNotDuplicated() = runBlocking {
        val playlist = "#EXTM3U\n#EXTINF:6,\na.vtt\n#EXTINF:6,\nb.vtt\n#EXT-X-ENDLIST"
        suspend fun render(first: String, second: String) = source.loadRemoteSubtitle(client { request ->
            request.reply(when (request.url.pathSegments.last()) {
                "a.vtt" -> first
                "b.vtt" -> second
                else -> playlist
            })
        }).text
        assertTrue("00:00:06.500 --> 00:00:07.250 line:15%" in render(cue, cue))
        val crossing = "00:00:05.000 --> 00:00:07.000\nAcross"
        for (map in listOf("", "\nX-TIMESTAMP-MAP=LOCAL:00:00:00.000,MPEGTS:0")) {
            val first = "WEBVTT$map\n\n$crossing"
            val text = render(first, "$first\n\n00:00:08.000 --> 00:00:09.000\nAbsolute")
            assertEquals(1, text.lines().count { it == "Across" })
            assertTrue("00:00:08.000 --> 00:00:09.000\nAbsolute" in text)
        }
    }

    @Test
    fun playlistEndpointMayReturnDirectWebVttAndASecretNeverFollowsARedirect() = runBlocking {
        val body = source.loadRemoteSubtitle(client { request ->
            if (request.url.host == "cdn.test") request.redirect("https://edge.test/subtitle")
            else {
                assertEquals(setOf("Referer"), request.headers.names())
                request.reply(cue)
            }
        })
        assertEquals(cue.trim(), body.text.trim())
    }

    @Test
    fun fourSubtitleRedirectsMayResolveButAFifthCannotFetchTheTarget() = runBlocking {
        val paths = mutableListOf<String>()
        suspend fun load(redirects: Int) = source.loadRemoteSubtitle(client { request ->
            paths += request.url.encodedPath
            if (paths.size <= redirects) request.redirect("hop-" + paths.size) else request.reply(cue)
        })

        assertEquals(cue.trim(), load(4).text.trim())
        val permitted = listOf("/subs/playlist.m3u8", "/subs/hop-1", "/subs/hop-2", "/subs/hop-3", "/subs/hop-4")
        assertEquals(permitted, paths)
        paths.clear()
        val failure = assertFailsWith<IllegalArgumentException> { load(5) }
        assertEquals("Too many subtitle redirects", failure.message)
        assertEquals(permitted, paths)
    }

    @Test
    fun subtitlePreparationCachesOptionalFailuresButPropagatesCancellation() = runBlocking {
        val requested = mutableListOf<String>()
        val next = "https://cdn.test/subs/next.vtt"
        val preparation = SubtitlePreparation(this) { uri, _ ->
            requested += uri
            if (uri == source.uri) throw IOException("Subtitle unavailable")
            throw CancellationException("Switched track")
        }
        withSubtitlePreparation(preparation) {
            assertNull(preparation.response(source.uri, source.headers))
            assertNull(preparation.response(source.uri, source.headers))
            val cancelled = assertFailsWith<CancellationException> { preparation.response(next, emptyMap()) }
            assertEquals("Switched track", cancelled.message)
        }
        assertEquals(listOf(source.uri, next), requested)
        assertFalse(preparation.contains(source.uri, source.headers))
    }

    @Test
    fun unsafeAndMalformedPlaylistsAreRejectedBeforeAnySegmentRequest() = runBlocking {
        val invalid = listOf(
            "<html>error</html>", "#EXTM3U\nmissing-duration.vtt", "#EXTM3U\n#EXTINF:-1,\na.vtt",
            "#EXTM3U\n#EXTINF:4,\na.vtt\n#EXTINF:4,", "#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=1\nvideo.m3u8",
            "#EXTM3U\n" + "#EXTINF:1,\na.vtt\n".repeat(2049),
        ) + listOf("http://cdn.test/s", "https://127.0.0.1/s", "https://a:b@cdn.test/s", "file:///s").map {
            "#EXTM3U\n#EXTINF:5,\ngood.vtt\n#EXTINF:5,\n$it"
        }
        for (playlist in invalid) {
            assertFailsWith<IllegalArgumentException> {
                source.loadRemoteSubtitle(client { request ->
                    assertEquals(source.uri, request.url.toString())
                    request.reply(playlist)
                })
            }
        }
        assertFailsWith<IllegalArgumentException> {
            source.loadRemoteSubtitle(client { request ->
                assertEquals(source.uri, request.url.toString())
                request.redirect("http://cdn.test/subtitle")
            })
        }
        Unit
    }

    @Test
    fun invalidOrEmptySegmentsAndCombinedByteOverflowNeverPublishAPartialTrack() = runBlocking {
        val playlist = "#EXTM3U\n#EXTINF:6,\na.vtt\n#EXTINF:6,\nb.vtt\n#EXT-X-ENDLIST"
        val reversed = cue + "\n00:00:04.000 --> 00:00:03.000\nInvalid"
        for (last in listOf("WEBVTT\n\ninvalid", "<html>forbidden</html>", playlist, "", "WEBVTT\n\n", reversed)) {
            assertFailsWith<IllegalArgumentException> {
                source.loadRemoteSubtitle(client { request ->
                    request.reply(when (request.url.pathSegments.last()) {
                        "a.vtt" -> if (last == "WEBVTT\n\n") last else cue
                        "b.vtt" -> last
                        else -> playlist
                    })
                })
            }
        }
        val large = cue + "a".repeat(1024 * 1024)
        assertFailsWith<IllegalArgumentException> {
            source.loadRemoteSubtitle(client { request ->
                when (request.url.pathSegments.last()) {
                    "a.vtt" -> request.reply(large)
                    "b.vtt" -> request.reply("").newBuilder().body(Buffer().writeUtf8(large).asResponseBody()).build()
                    else -> request.reply(playlist)
                }
            })
        }
        Unit
    }

    @Test
    fun cancellationPropagatesAndPublicDnsExcludesLocalNetworks() = runBlocking {
        val dns = object : Dns {
            override fun lookup(hostname: String) =
                listOf("127.0.0.1", "10.0.0.1", "169.254.1.1", "100.64.1.1", "203.0.113.8").map(InetAddress::getByName)
        }
        assertEquals(listOf("203.0.113.8"), dns.publicMediaDns().lookup("cdn.test").map { it.hostAddress })
        assertFailsWith<CancellationException> {
            source.loadRemoteSubtitle(client { request ->
                if (request.url.toString() == source.uri) request.reply("#EXTM3U\n#EXTINF:5,\na.vtt")
                else throw CancellationException("Selected another track")
            })
        }
        Unit
    }

    private fun client(reply: (Request) -> Response) =
        OkHttpClient.Builder().addInterceptor { reply(it.request()) }.build()

    private fun Request.reply(text: String): Response =
        Response.Builder().request(this).protocol(Protocol.HTTP_1_1).code(200).message("OK")
            .body(text.toResponseBody()).build()

    private fun Request.redirect(location: String): Response =
        reply("").newBuilder().code(302).header("Location", location).build()
}
