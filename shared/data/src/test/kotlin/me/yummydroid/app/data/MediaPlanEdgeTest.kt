package me.yummydroid.app.data

import java.io.IOException
import java.net.SocketTimeoutException
import java.time.format.DateTimeParseException
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.xml.sax.SAXException

class MediaPlanEdgeTest {
    private val hls = "https://cdn.test/video/master.m3u8"
    private val dash = "https://cdn.test/video/movie.mpd".toHttpUrl()
    private val video = VideoVariant(
        id = 4, animeId = 12, player = "Player A", dubbing = "Studio", episode = "2",
        url = hls, index = 2, durationSeconds = null, views = 0,
    )

    @Test
    fun equalHeightVariantsPreferTheDeclaredBandwidthRegardlessOfPlaylistOrder() {
        val variants = """
            #EXTM3U
            #EXT-X-STREAM-INF:RESOLUTION=1280x720
            unknown.m3u8
            #EXT-X-STREAM-INF:RESOLUTION=1280x720,BANDWIDTH=2000000
            known.m3u8
        """.trimIndent().hlsVariants(hls)

        assertEquals(listOf(0, 2_000_000), variants.map { it.bandwidth })
        assertEquals(variants.last(), variants.selectForQuality(PreferredQuality.Auto))
        assertEquals(variants.last(), variants.reversed().selectForQuality(PreferredQuality.P720))
    }

    @Test
    fun malformedSegmentDurationCannotInheritThePreviousDurationOrQualifyForRenewal() {
        val text = """
            #EXTM3U
            #EXT-X-MAP:URI="init.mp4"
            #EXTINF:2.5,
            a.m4s
            #EXTINF:unknown,
            b.m4s
            #EXT-X-ENDLIST
        """.trimIndent()
        val plan = text.toHlsSingleFilePlan(hls, 500_000)

        assertEquals(listOf(2.5, 0.0), plan.segments.map { it.durationSeconds })
        assertNull(plan.renewalTimeline())
        assertFailsWith<IOException> { offlineHlsPlan(text, hls) }
    }

    @Test
    fun initializationCannotPointAtAnotherManifestEvenWithASignedQuery() {
        val text = """
            #EXTM3U
            #EXT-X-MAP:URI="init.mp4?token=one"
            #EXTINF:2,
            part.m4s
            #EXT-X-ENDLIST
        """.trimIndent()
        assertEquals(2_000L, offlineHlsPlan(text, hls).durationMs)
        for (extension in listOf("M3U8", "mpd")) {
            assertFailsWith<IOException> { offlineHlsPlan(text.replace("init.mp4", "init.$extension"), hls) }
        }
    }

    @Test
    fun splitTrackRenewalsCannotSubstituteAudioForAnUnknownTrack() {
        val picture = HlsRenewal("video", listOf(OfflineHlsPart("https://cdn.test/part.cmfv", null, 2_000)))
        val sound = HlsRenewal("audio", listOf(OfflineHlsPart("https://cdn.test/part.cmfa", null, 2_000)))
        val renewals = HlsTrackRenewals(picture, sound)

        assertSame(picture, renewals[0])
        assertSame(sound, renewals[1])
        for (index in listOf(-1, 2)) assertFailsWith<IllegalStateException> { renewals[index] }
    }

    @Test
    fun dashRejectsAnUninitializedTemplateButCanUseAnotherRenditionAtTheRequestedHeight() {
        fun plan(extra: String) = parseDashDownloadPlan(
            """
                <MPD mediaPresentationDuration="PT2S"><Period><AdaptationSet mimeType="video/mp4">
                  <Representation height="720" bandwidth="2000000">
                    <SegmentTemplate duration="2" media="bad.m4s"/>
                  </Representation>
                  $extra
                </AdaptationSet></Period></MPD>
            """.trimIndent(),
            dash, PreferredQuality.P720,
        )

        val failure = assertFailsWith<IOException> { plan("") }
        assertEquals("Missing DASH initialization", failure.message)
        val chosen = plan("""
            <Representation height="720" bandwidth="1000000">
              <SegmentTemplate duration="2" initialization="init.mp4" media="good.m4s"/>
            </Representation>
        """.trimIndent())
        assertEquals(720, chosen.height)
        assertEquals("https://cdn.test/video/good.m4s", chosen.video.segments.single().url)
    }

    @Test
    fun malformedDashXmlAndPeriodTimingRetainDistinctFailureCauses() {
        val malformed = assertFailsWith<IOException> { parseDashDocument("<MPD><Period></MPD>") }
        assertIs<SAXException>(malformed.cause)

        val badTiming = assertFailsWith<IOException> {
            parseDashDownloadPlan("""<MPD><Period duration="two"/></MPD>""", dash, PreferredQuality.Auto)
        }
        assertIs<DateTimeParseException>(badTiming.cause)
    }

    @Test
    fun partialManifestIsRejectedBeforeSelectingAnAudioRole() {
        val client = OkHttpClient.Builder()
            .addInterceptor(YummyDashAudioInterceptor(dash.toString(), "alias:studio"))
            .addInterceptor { chain ->
                Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                    .code(206).message("Partial Content").header("Content-Range", "bytes 0-4/200")
                    .body("<MPD>".toResponseBody()).build()
            }.build()
        val failure = assertFailsWith<IOException> {
            client.newCall(Request.Builder().url(dash).build()).execute().close()
        }
        assertEquals("Expected a complete DASH manifest", failure.message)
    }

    @Test
    fun directWriterRejectsAnUnknownContainerEvenWhenThePayloadIsMp4() {
        val header = byteArrayOf(0, 0, 0, 16) + "ftypisom".encodeToByteArray() + ByteArray(4)
        assertTrue(hasDirectVideoHeader(header, 64, "mp4"))
        assertFalse(hasDirectVideoHeader(header, 64, "avi"))

        Response.Builder().request(Request.Builder().url("https://cdn.test/movie.avi").build())
            .protocol(Protocol.HTTP_1_1).code(200).message("OK")
            .header("Content-Type", "video/mp4").body(header.toResponseBody()).build().use { response ->
                response.validateDirectMediaType("mp4")
                assertFailsWith<InvalidDirectTransfer> { response.validateDirectMediaType("avi") }
            }
    }

    @Test
    fun downloadChecksBothEntryAndRedirectBeforeOpeningTheNextResource() {
        val transport = publicVideoDownloadClient()
        val intercepted = mutableListOf<String>()
        // Run each hop's policy against synthetic responses without opening a socket.
        val builder = transport.newBuilder()
        transport.networkInterceptors.forEach { builder.addInterceptor(it) }
        val client = builder.addInterceptor { chain ->
            val request = chain.request()
            intercepted += request.url.encodedPath
            val target = if (request.url.encodedPath == "/public") "/movie.mp4" else "https://localhost/private"
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                .code(302).message("Found").header("Location", target).body("".toResponseBody()).build()
        }.build()
        fun request(url: String) = client.newCall(Request.Builder().url(url).build()).execute().use { it.code }

        assertEquals(302, request("https://cdn.test/public"))
        assertFailsWith<IOException> { request("https://cdn.test/blocked") }
        assertFailsWith<IOException> { request("https://localhost/private") }
        assertEquals(listOf("/public", "/blocked"), intercepted)
    }

    @Test
    fun refreshedVideoIdsPreferTheOriginalProviderAmongEqualOfflineQualities() {
        fun recording(player: String, id: Long, name: String) = video.copy(
            player = player, id = id, episode = "02",
            localFiles = listOf(OfflineVideoFile("file:///$name.mp4", qualityTitle = "720p")),
        )
        val other = recording("Player B", 10, "other")
        val original = recording(video.player, 11, "original")

        val restored = listOf(video).withOfflineDownloads(listOf(other, original)).single()
        assertEquals("file:///original.mp4", restored.localPlaybackUrl)
        assertEquals(listOf("file:///original.mp4", "file:///other.mp4"), restored.offlineFiles.map { it.playbackUrl })
        assertEquals(video.url, restored.url)
    }

    @Test
    fun sourceDeadlineCancelsTheOutstandingRequestAndReportsATransportTimeout() {
        val scheduler = object : ScheduledThreadPoolExecutor(1) {
            override fun schedule(command: Runnable, delay: Long, unit: TimeUnit): ScheduledFuture<*> {
                val actual = if (unit.toMillis(delay) == SOURCE_RESOLVE_TIMEOUT_MS) 0L else delay
                return super.schedule(command, actual, unit)
            }
        }
        scheduler.asCoroutineDispatcher().use { dispatcher ->
            runBlocking(dispatcher) {
                var cancelled = false
                val resolver = PlaybackSourceResolver { _, _, _ ->
                    try {
                        awaitCancellation()
                    } finally {
                        cancelled = true
                    }
                }
                assertFailsWith<SocketTimeoutException> {
                    resolver.resolveBestPlayback(listOf(video), PreferredQuality.Auto, emptyList(), false)
                }
                assertTrue(cancelled)
            }
        }
    }
}
