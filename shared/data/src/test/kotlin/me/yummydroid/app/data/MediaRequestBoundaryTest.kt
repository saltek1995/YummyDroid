package me.yummydroid.app.data

import java.io.IOException
import java.nio.channels.FileChannel
import java.nio.file.Files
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

class MediaRequestBoundaryTest {
    private val dash = ResolvedVideoStream("https://cdn.test/movie.mpd", "application/dash+xml", emptyMap())
    private val hls = ResolvedVideoStream("https://cdn.test/movie.m3u8", "application/x-mpegURL", emptyMap())

    @Test
    fun episodesWithoutVideoIdsStillRequireAQualitySharedByBoth() = runBlocking {
        val first = VideoVariant(
            id = 0, animeId = 12, player = "Source A", dubbing = "Studio", episode = "1",
            url = "https://player.test/watch?id=1", index = 1, durationSeconds = null, views = 0,
            sourceQualities = listOf(SourceQuality(720), SourceQuality(1080)),
        )
        val next = first.copy(
            episode = "2", index = 2, url = "https://player.test/watch?id=2",
            sourceQualities = listOf(SourceQuality(720)),
        )
        val common = resolveAvailableDownloadQualities(first, listOf(first, next), allEpisodes = true) { _, _ ->
            error("Both episodes have cached quality information")
        }
        assertEquals(listOf(PreferredQuality.P720), common)
    }

    @Test
    fun emptyReadsNeverWaitAndClockRollbackStartsANewBandwidthWindow() = runBlocking {
        var now = 1_000L
        val waits = mutableListOf<Long>()
        val limiter = DownloadSpeedLimiter({ 10L }, { now }) { wait ->
            waits += wait
            now += wait
        }
        limiter.throttle(10)
        limiter.throttle(0)
        now = 500
        limiter.throttle(10)
        now += 250
        limiter.throttle(1)
        assertEquals(listOf(750L), waits)
    }

    @Test
    fun interruptedFirstTransferKeepsActualProgressAndSignalsARetry() = runBlocking {
        val plan = DirectTransferPlan(startingBytes = 0, totalBytes = 100, checkpoint = null)
        val progress = mutableListOf<Long>()
        var stored = 0
        assertFailsWith<TransientDownloadFailure> {
            plan.copyBody(
                ByteArray(75).inputStream(), buffer = ByteArray(50),
                write = { _, count -> stored += count },
                onProgress = { _, written -> progress += written },
            )
        }
        assertEquals(75, stored)
        assertEquals(listOf(50L, 75L), progress)
    }

    @Test
    fun dashRejectsRedirectingClientsAndAmbiguousOriginsBeforeRequestingTheManifest() = runBlocking {
        val client = OkHttpClient.Builder().addInterceptor { error("Unexpected manifest request") }.build()
        val fixedOrigin = client.newBuilder().followRedirects(false).build()
        assertFailsWith<IOException> { client.fetchDashDownloadPlan(dash, PreferredQuality.Auto) }
        for (url in listOf("https://viewer@cdn.test/movie.mpd", dash.url + "#track")) {
            assertFailsWith<IOException> { fixedOrigin.fetchDashDownloadPlan(dash.copy(url = url), PreferredQuality.Auto) }
        }
    }

    @Test
    fun dashRequiresAWholeIdentityResponseBeforeExpandingEscapedTemplateNames() = runBlocking {
        val xml = """
            <MPD mediaPresentationDuration="PT2S"><Period><AdaptationSet mimeType="video/mp4">
              <Representation id="hd" height="720" bandwidth="1000000">
                <SegmentTemplate duration="2" initialization="init.mp4" media="cost$$-${'$'}Number${'$'}.m4s"/>
              </Representation>
            </AdaptationSet></Period></MPD>
        """.trimIndent()
        suspend fun load(name: String, value: String) = OkHttpClient.Builder().followRedirects(false)
            .addInterceptor { reply(it.request(), xml).header(name, value).build() }
            .build().fetchDashDownloadPlan(dash, PreferredQuality.P720)

        assertEquals("https://cdn.test/cost$-1.m4s", load("Content-Encoding", "identity").video.segments.single().url)
        for ((key, value) in listOf("Content-Range" to "bytes 0-19/200", "Content-Encoding" to "gzip")) {
            val failure = assertFailsWith<IOException> { load(key, value) }
            assertEquals("Unexpected DASH manifest response", failure.message)
        }
    }

    @Test
    fun joiningHlsFragmentsRequiresOneStableInitializationRange() {
        val map = "#EXT-X-MAP:URI=\"file.mp4\",BYTERANGE=\"32@0\""
        fun plan(second: String) = """
            #EXTM3U
            $map
            #EXTINF:2,
            first.m4s
            $second
            #EXTINF:2,
            next.m4s
            #EXT-X-ENDLIST
        """.trimIndent().completeHlsDownloadPlan(hls.url, 1_000_000)
        assertEquals(0L..31L, plan(map).initRange)
        assertFailsWith<IOException> { plan(map.replace("32@0", "32@64")) }
        assertFailsWith<IOException> { plan("#EXT-X-MAP:BYTERANGE=\"32@0\"") }
    }

    @Test
    fun timedCmafVideoCannotBeUsedAsAudioOrReplacedByASubtitleSegment() {
        val text = """
            #EXTM3U
            #EXT-X-MAP:URI="init.mp4"
            #EXT-X-PROGRAM-DATE-TIME:2026-01-01T10:00:00Z
            #EXTINF:1.75,
            part.cmfv
            #EXT-X-ENDLIST
        """.trimIndent()
        val playlist = DownloadMediaPlaylist(hls.url, text, null)
        assertEquals(1_750L, playlist.separateTrack(audio = false).second.durationMs)
        assertFailsWith<IOException> { playlist.separateTrack(audio = true) }
        assertFailsWith<IOException> { offlineHlsPlan(text.replace("part.cmfv", "part.vtt"), hls.url) }
    }

    @Test
    fun renewedHlsRequiresExactRangesEvenWhenTheReturnedBytesMatch() = runBlocking {
        val url = "https://cdn.test/renewed.mp4"
        val parts = listOf(OfflineHlsPart(url, 20L..23L, 0), OfflineHlsPart(url, 24L..26L, 1000))
        val renewal = HlsRenewal("episode", parts)
        val saved = HlsCheckpoint(1, "old", 2, 7, 7, HlsContinuity("episode", 4, 7, 4))
        val cursor = ClientHlsTransfer(OfflineHlsPlan(parts, true, 1000, "new"), 100, 1000)
        val path = Files.createTempFile("ranged-hls", ".part")
        try {
            Files.writeString(path, "initAAA")
            suspend fun resume(lastRange: String): Boolean {
                val client = OkHttpClient.Builder().addInterceptor { chain ->
                    val request = chain.request()
                    val (bytes, range) = when (request.header("Range")) {
                        "bytes=20-23" -> "init" to "bytes 20-23/100"
                        "bytes=24-26" -> "AAA" to lastRange
                        else -> error("Unexpected verification range")
                    }
                    reply(request, bytes).code(206).header("Content-Range", range).build()
                }.build()
                return cursor.restoreForDownload(saved, 7, renewal, client, hls, NoOpDownloadBandwidthLimiter) {
                    FileChannel.open(path)
                }
            }
            assertFailsWith<IOException> { resume("bytes 25-27/100") }
            assertEquals(0L, cursor.committed)
            assertEquals("initAAA", Files.readString(path))
            assertTrue(resume("bytes 24-26/100"))
            assertEquals(7L, cursor.committed)
        } finally {
            Files.deleteIfExists(path)
        }
    }

    private fun reply(request: Request, text: String) = Response.Builder().request(request)
        .protocol(Protocol.HTTP_1_1).code(200).message("OK").body(text.encodeToByteArray().toResponseBody())
}
