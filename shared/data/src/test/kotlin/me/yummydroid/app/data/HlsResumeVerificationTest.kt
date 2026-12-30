package me.yummydroid.app.data

import java.io.IOException
import java.nio.channels.FileChannel
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody

class HlsResumeVerificationTest {
    private val playlist = DownloadMediaPlaylist(
        "https://cdn.test/vod.m3u8",
        """
            #EXTM3U
            #EXT-X-MEDIA-SEQUENCE:20
            #EXT-X-MAP:URI="init.mp4"
            #EXTINF:4,
            a.m4s
            #EXTINF:4,
            b.m4s
            #EXTINF:4,
            c.m4s
            #EXT-X-ENDLIST
        """.trimIndent(),
        HlsVariant(1036, 800000, "https://cdn.test/vod.m3u8", 1920),
    )
    private val file = AllohaHttpTelemetryDescriptor(
        "https://player.test/", emptyMap(), "private", "player.test", "file-57",
        environment = JsonObject(emptyMap()), statInfo = JsonObject(emptyMap()), pageEpochMs = 0,
    )
    private val descriptor = AllohaSessionDescriptor(
        "wss://player.test/socket", emptyMap(), "{}", null, null, null, emptySet(), telemetry = file,
    )
    private val stream = ResolvedVideoStream(
        playlist.url, "application/x-mpegURL", emptyMap(), selectedVideoHeight = 1080,
        provider = PlaybackProvider.Alloha, providerAudioId = "dub", sessionDescriptor = descriptor,
    )
    private val renewal = requireNotNull(playlist.renewalFor(stream))
    private val plan = offlineHlsPlan(playlist.text, playlist.url)
    private val offsets = HlsContinuity(renewal.identity, 4, 7, 7)
    private val checkpoint = HlsCheckpoint(1, "old", 3, 10, -1, offsets)

    @Test
    fun splitRenewalBindsBothTimelinesButKeepsEachTrackAndItsByteChecksSeparate() = runBlocking {
        var generation = 1
        var soundSequence = 20
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val body = when (request.url.encodedPath) {
                "/vod.m3u8" -> """#EXTM3U
                    |#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="dub",NAME="dub",URI="sound.m3u8"
                    |#EXT-X-STREAM-INF:BANDWIDTH=800000,RESOLUTION=1920x1080,AUDIO="dub"
                    |video.m3u8""".trimMargin()
                "/video.m3u8" -> playlist.text
                "/sound.m3u8" -> playlist.text.replace(".mp4", ".m4a").replace(".m4s", ".cmfa")
                    .replace("SEQUENCE:20", "SEQUENCE:$soundSequence")
                else -> error("Unexpected media request")
            }
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body(body.replace("init.", "init-$generation.").toResponseBody()).build()
        }.build()
        suspend fun load(): HlsTrackRenewals = requireNotNull(client.downloadMediaPlaylist(
            stream, PreferredQuality.P1080, variants = { text, base -> text.downloadHlsVariants(base, "dub") },
        ).separateTracks?.hlsRenewals)
        val old = load()
        assertNotEquals(old[0].identity, old[1].identity)
        generation++
        val refreshed = load()
        assertTrue(refreshed[0].parts.first().url.endsWith("init-2.mp4"))
        assertTrue(refreshed[1].parts.first().url.endsWith("init-2.m4a"))
        soundSequence++
        val changed = load()
        for (index in 0..1) {
            assertEquals(old[index].identity, refreshed[index].identity)
            assertNotEquals(old[index].identity, changed[index].identity)
        }
    }

    @Test
    fun signedAddressesMayChangeButFileTrackRenditionAndTimelineMustAgree() {
        val moved = playlist.copy(url = "https://other.test/renewed/list.m3u8")
        assertEquals(renewal.identity, moved.renewalFor(stream)?.identity)
        for (different in listOf(
            stream.copy(providerAudioId = "alternate"),
            stream.copy(selectedVideoHeight = 720),
            stream.copy(sessionDescriptor = descriptor.copy(telemetry = file.copy(fileId = "another"))),
            stream.copy(sessionDescriptor = descriptor.copy(telemetry = file.copy(isTrailer = true))),
        )) assertNotEquals(renewal.identity, playlist.renewalFor(different)?.identity)
        val variant = requireNotNull(playlist.variant)
        for (different in listOf(
            playlist.copy(variant = variant.copy(bandwidth = 550000)),
            playlist.copy(variant = variant.copy(width = 1280, height = 720)),
            playlist.copy(text = playlist.text.replace("SEQUENCE:20", "SEQUENCE:21")),
            playlist.copy(text = playlist.text.replace("EXTINF:4", "EXTINF:5")),
            playlist.copy(text = playlist.text.replace("b.m4s", "#EXT-X-BYTERANGE:3@3\nb.m4s")),
        )) assertNotEquals(renewal.identity, different.renewalFor(stream)?.identity)
        assertNull(playlist.renewalFor(stream.copy(provider = PlaybackProvider.Unknown)))
        assertNull(playlist.renewalFor(stream.copy(providerAudioId = null)))
        assertNull(playlist.renewalFor(stream.copy(sessionDescriptor = null)))
        assertNull(playlist.copy(text = playlist.text.substringBefore("#EXT-X-ENDLIST")).renewalFor(stream))
        assertNull(playlist.copy(text = playlist.text.replace("a.m4s", "#EXT-X-DISCONTINUITY\na.m4s")).renewalFor(stream))
    }

    @Test
    fun exactPlanResumesWithoutNetworkAndInvalidRecordsNeverLaunchVerification() = runBlocking {
        val client = OkHttpClient.Builder().addInterceptor { error("Unexpected request") }.build()
        val cursor = ClientHlsTransfer(plan, 100, 1000)
        suspend fun resume(saved: HlsCheckpoint) = cursor.restoreForDownload(
            saved, 10, renewal, client, stream, NoOpDownloadBandwidthLimiter,
        ) { error("Unexpected disk read") }
        assertTrue(resume(checkpoint.copy(signature = plan.signature)))
        assertEquals(2, cursor.nextSegmentIndex)
        for (invalid in listOf(
            checkpoint.copy(continuity = null), checkpoint.copy(bytes = 11), checkpoint.copy(completed = 5),
            checkpoint.copy(continuity = offsets.copy(lastStart = 3)),
            checkpoint.copy(signature = plan.signature, continuity = offsets.copy(identity = "other")),
        )) {
            assertFalse(resume(invalid))
            assertEquals(0, cursor.nextSegmentIndex)
        }
    }

    @Test
    fun unavailableRenewalPreservesVerifiedMediaButDoesNotBlockExactOrFreshPlans() = runBlocking {
        val client = OkHttpClient.Builder().addInterceptor { error("Unexpected request") }.build()
        val cursor = ClientHlsTransfer(plan, 100, 1000)
        suspend fun resume(saved: HlsCheckpoint?) = cursor.restoreForDownload(
            saved, 10, null, client, stream, NoOpDownloadBandwidthLimiter,
        ) { error("Unexpected disk read") }
        assertFailsWith<IOException> { resume(checkpoint) }
        assertTrue(resume(checkpoint.copy(signature = plan.signature)))
        assertFalse(resume(null))
        assertFalse(resume(checkpoint.copy(bytes = 11)))
        assertFalse(resume(checkpoint.copy(continuity = null)))
    }

    @Test
    fun changedBytesAtEitherBoundaryRejectReuseAndShortResponsesKeepTheFileUntouched() = runBlocking {
        val path = Files.createTempFile("verified-hls", ".part")
        try {
            Files.write(path, "initAAABBB".encodeToByteArray())
            var replacement = ""
            val client = OkHttpClient.Builder().addInterceptor { chain ->
                val part = chain.request().url.pathSegments.last()
                val data = when (part) {
                    "init.mp4" -> "init"
                    "a.m4s" -> "AAA"
                    "b.m4s" -> "BBB"
                    else -> error("Uncommitted segment requested")
                }
                val body = when (replacement) {
                    part -> data.lowercase().replace("init", "INIT")
                    "short" -> data.dropLast(1)
                    else -> data
                }
                Response.Builder().request(chain.request()).code(200).message("OK")
                    .protocol(Protocol.HTTP_1_1).body(body.toResponseBody()).build()
            }.build()
            val cursor = ClientHlsTransfer(plan, 100, 1000)
            suspend fun resume() = cursor.restoreForDownload(
                checkpoint, 10, renewal, client, stream, NoOpDownloadBandwidthLimiter,
            ) { FileChannel.open(path) }
            for (part in listOf("init.mp4", "a.m4s", "b.m4s")) {
                replacement = part
                assertFalse(resume())
            }
            replacement = "short"
            assertFailsWith<IOException> { resume() }
            assertEquals("initAAABBB", Files.readString(path))
            replacement = ""
            assertTrue(resume())
            assertEquals(2, cursor.nextSegmentIndex)
        } finally {
            Files.deleteIfExists(path)
        }
    }
}
