package me.yummydroid.app.ui

import java.io.IOException
import java.nio.ByteBuffer
import java.nio.file.Files
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import me.yummydroid.app.data.DownloadBandwidthLimiter
import me.yummydroid.app.data.DownloadOrigin
import me.yummydroid.app.data.DownloadSourceCoolingDown
import me.yummydroid.app.data.DownloadSourceCooldowns
import me.yummydroid.app.data.MAX_DASH_MANIFEST_BYTES
import me.yummydroid.app.data.NoOpDownloadBandwidthLimiter
import me.yummydroid.app.data.PreferredQuality
import me.yummydroid.app.data.ResolvedPlayback
import me.yummydroid.app.data.ResolvedVideoStream
import me.yummydroid.app.data.VideoVariant
import me.yummydroid.app.data.withDownloadSource
import me.yummydroid.app.media.FragmentedMp4Fixture.audio
import me.yummydroid.app.media.FragmentedMp4Fixture.movie
import me.yummydroid.app.media.FragmentedMp4Fixture.video
import me.yummydroid.app.media.fragmentBoxes
import me.yummydroid.app.media.required
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DesktopDashTransferTest {
    @get:Rule val folder = TemporaryFolder()
    private val target get() = folder.root.toPath().resolve("episode.mp4")
    private val stream = ResolvedVideoStream(
        "https://cdn.example.test/video/main.mpd?token=private", "application/dash+xml",
        mapOf("Referer" to "https://source.example.test/", "Range" to "bytes=999-", "If-Range" to "stale"),
        providerAudioId = "selected",
    )
    private val manifest = """
        <MPD type="static" mediaPresentationDuration="PT0.13S"><Period>
          <AdaptationSet mimeType="video/mp4">
            <Representation codecs="avc1.4d4028" width="1920" height="1036">
              <SegmentTemplate initialization="picture.mp4" media="picture-${'$'}Number${'$'}.m4s" timescale="90000" startNumber="1">
                <SegmentTimeline><S d="11700"/></SegmentTimeline>
              </SegmentTemplate>
            </Representation>
          </AdaptationSet>
          <AdaptationSet mimeType="audio/mp4" id="other">
            <Representation><BaseURL>wrong.m4a</BaseURL></Representation>
          </AdaptationSet>
          <AdaptationSet mimeType="audio/mp4" id="selected">
            <Representation codecs="mp4a.40.2" audioSamplingRate="48000">
              <SegmentList><Initialization sourceURL="sound.mp4"/><SegmentURL media="sound.m4s"/></SegmentList>
            </Representation>
          </AdaptationSet>
        </Period></MPD>
    """.trimIndent()
    private val parts = mapOf(
        "picture.mp4" to movie(width = 1920, height = 1036),
        "picture-1.m4s" to video(),
        "sound.mp4" to movie(audio = true, video = false),
        "sound.m4s" to audio(),
    )

    @Test
    fun combinesSelectedTracksIntoOneSeekableMp4AndKeepsRequestContext() = runBlocking {
        val requests = mutableListOf<String>()
        val progress = mutableListOf<Pair<Long, Long>>()
        var throttled = 0L
        val limiter = object : DownloadBandwidthLimiter {
            override suspend fun throttle(bytes: Long) { throttled += bytes }
        }
        val saved = transferDesktopDashLocked(stream, target, client(requests), PreferredQuality.P1080, limiter) { done, total ->
            progress += done to total
            if (total == 0L) assertFalse(Files.exists(target))
        }
        assertEquals(listOf("main.mpd") + parts.keys, requests)
        val size = parts.values.sumOf { it.size.toLong() }
        assertEquals(size, throttled)
        assertEquals(listOf(size to 0L, size to size), progress.takeLast(2))
        val boxes = ByteBuffer.wrap(saved.readBytes()).fragmentBoxes()
        assertEquals(listOf("ftyp", "mdat", "moov"), boxes.map { it.type })
        val movie = boxes.required("moov").fragmentBoxes()
        val tracks = movie.filter { it.type == "trak" }
        val sampleCounts = tracks.map { track ->
            val media = track.data.fragmentBoxes().required("mdia").fragmentBoxes()
            val table = media.required("minf").fragmentBoxes().required("stbl").fragmentBoxes()
            table.required("co64").getInt(4)
        }
        assertEquals(listOf(3, 1), sampleCounts)
        assertEquals(listOf(saved), folder.root.listFiles()!!.toList())
    }

    @Test
    fun splitHlsResumesOnlySelectedAudioAfterRefusalAndKeepsOtherFormatsUntilPublication() = runBlocking {
        val source = stream.copy(
            url = "https://cdn.example.test/video/main.m3u8?token=private", mimeType = "application/x-mpegURL",
        )
        val item = VideoVariant(
            id = 1, animeId = 7, player = "Player", dubbing = "Voice", episode = "1", url = source.url,
            index = 1, durationSeconds = null, views = 0,
        )
        val target = folder.root.resolve(desktopMp4FileName(item, PreferredQuality.P1080))
        val direct = folder.root.resolve(target.name + ".part").apply { writeText("old direct") }
        val dash = folder.root.resolve(target.name + ".dash-video.hls.part").apply { writeText("old DASH") }
        val master = """
            #EXTM3U
            #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="dub",NAME="other",DEFAULT=YES,URI="other.m3u8"
            #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="dub",NAME="selected",URI="sound.m3u8"
            #EXT-X-STREAM-INF:BANDWIDTH=4000000,RESOLUTION=1920x1036,AUDIO="dub"
            picture.m3u8
        """.trimIndent()
        fun playlist(init: String, segment: String) = """
            #EXTM3U
            #EXT-X-MAP:URI="$init"
            #EXTINF:0.13,
            $segment?token=private
            #EXT-X-ENDLIST
        """.trimIndent()
        val requests = mutableListOf<String>()
        var denied = true
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val name = request.url.pathSegments.last()
            requests += name
            assertEquals(source.url, request.tag(DownloadOrigin::class.java)?.url.toString())
            assertEquals("https://source.example.test/", request.header("Referer"))
            assertEquals("identity", request.header("Accept-Encoding"))
            assertNull(request.header("Range"))
            assertNull(request.header("If-Range"))
            val body = when (name) {
                "main.m3u8" -> master.encodeToByteArray()
                "picture.m3u8" -> playlist("picture.mp4", "picture-1.m4s").encodeToByteArray()
                "sound.m3u8" -> playlist("sound.mp4", "sound.m4s").encodeToByteArray()
                else -> parts.getValue(name)
            }
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).message("offline")
                .code(if (denied && name == "sound.m4s") 403 else 200).body(body.toResponseBody()).build()
        }.build()
        var now = 1_000L
        var deadline = 0L
        val cooldown = DownloadSourceCooldowns({ deadline }, { _, until -> deadline = until }, { now })
        suspend fun download() = cooldown.withDownloadSource(item) {
            transferResolvedDesktopMp4(
                ResolvedPlayback(item, source), folder.root, client, PreferredQuality.P1080, NoOpDownloadBandwidthLimiter,
            ) { _, total -> if (total == 0L) assertFalse(target.exists()) }
        }
        val failure = assertFailsWith<DownloadSourceCoolingDown> { download() }
        assertEquals(403, failure.statusCode)
        assertFalse(cooldown.isAvailable(item))
        val playlists = listOf("main.m3u8", "picture.m3u8", "sound.m3u8")
        assertEquals(playlists + parts.keys, requests)
        assertFalse(target.exists())
        assertEquals("old direct", direct.readText())
        assertEquals("old DASH", dash.readText())
        val prefix = parts.filterKeys { it != "sound.m4s" }.values.sumOf { it.size.toLong() }
        assertEquals(prefix to -1L, desktopMp4PartialProgress(item, folder.root, PreferredQuality.P1080))
        assertFalse(folder.root.listFiles()!!.any { it.readText().contains("private") })
        now = deadline
        requests.clear()
        denied = false
        val saved = download()
        assertEquals(playlists + "sound.m4s", requests)
        assertEquals(target, saved)
        val boxes = ByteBuffer.wrap(saved.readBytes()).fragmentBoxes()
        assertEquals(listOf("ftyp", "mdat", "moov"), boxes.map { it.type })
        assertEquals(2, boxes.required("moov").fragmentBoxes().count { it.type == "trak" })
        assertEquals(listOf(target), folder.root.listFiles()!!.filterNot { it.name.endsWith(".lock") })
    }

    @Test
    fun resumesBothTracksFromCommittedPartsWithoutSavingSignedUrls() = runBlocking {
        val requests = mutableListOf<String>()
        assertFailsWith<IOException> {
            transfer(client(requests) { name -> if (name == "sound.m4s") throw IOException("offline") else parts.getValue(name) })
        }
        val prefix = parts.filterKeys { it != "sound.m4s" }.values.sumOf { it.size.toLong() }
        assertEquals(prefix to -1L, desktopDashPartialProgress(target))
        assertFalse(Files.exists(target))
        assertFalse(folder.root.listFiles()!!.any { it.readText().contains("private") })
        requests.clear()
        transfer(client(requests))
        assertEquals(listOf("main.mpd", "sound.m4s"), requests)
        assertNull(desktopDashPartialProgress(target))
    }

    @Test
    fun refusesWholeFileForByteRangeAndRetriesOnlyThatAudioRange() = runBlocking {
        val last = audio().lastIndex
        val xml = manifest.replace("media=\"sound.m4s\"", "media=\"sound.m4s\" mediaRange=\"0-$last\"")
        val requests = mutableListOf<String>()
        assertFailsWith<IOException> {
            transfer(client(requests, xml, audioLastByte = last, ignoreRange = true))
        }
        assertFalse(Files.exists(target))
        requests.clear()
        transfer(client(requests, xml, audioLastByte = last))
        assertEquals(listOf("main.mpd", "sound.m4s"), requests)
    }

    @Test
    fun cancellationBeforeIndexingRetainsOnlyCheckpointsAndDiscardCleansBothTracks() = runBlocking {
        assertFailsWith<CancellationException> {
            transferDesktopDashLocked(stream, target, client(), PreferredQuality.Auto, NoOpDownloadBandwidthLimiter) { _, total ->
                if (total == 0L) throw CancellationException("paused")
            }
        }
        assertFalse(Files.exists(target))
        assertEquals(parts.values.sumOf { it.size.toLong() }, desktopDashPartialProgress(target)?.first)
        discardDesktopDashPartial(target)
        assertTrue(folder.root.listFiles()!!.isEmpty())
    }

    @Test
    fun rejectsInvalidOrProtectedMediaAndDiscardsUnusableCheckpoints() = runBlocking {
        for (replacement in listOf(
            "picture.mp4" to movie(),
            "picture.mp4" to movie(type = "encv"),
            "picture-1.m4s" to video().copyOf(10),
            "sound.mp4" to movie(),
        )) {
            val resources = parts + replacement
            assertFailsWith<InvalidHlsMedia> { transfer(client(bytes = resources::getValue)) }
            assertTrue(folder.root.listFiles()!!.isEmpty())
        }
    }

    @Test
    fun rejectsUnsafeOrOversizedManifestAndUnavailableQualityBeforeRequestingMedia() = runBlocking {
        for (xml in listOf(
            manifest.replace("<Period>", "<Period><ContentProtection/>"),
            manifest.replace("picture.mp4", "https://other.example.test/init.mp4"),
            "x".repeat(MAX_DASH_MANIFEST_BYTES.toInt() + 1),
            manifest,
        )) {
            val requests = mutableListOf<String>()
            val quality = if (xml == manifest) PreferredQuality.P720 else PreferredQuality.Auto
            assertFailsWith<IOException> { transfer(client(requests, xml), quality) }
            assertEquals(listOf("main.mpd"), requests)
            assertTrue(folder.root.listFiles()!!.isEmpty())
        }
    }

    @Test
    fun existingTargetIsNeverReplaced() = runBlocking {
        Files.writeString(target, "existing")
        val requests = mutableListOf<String>()
        assertFailsWith<IOException> { transfer(client(requests)) }
        assertTrue(requests.isEmpty())
        assertEquals("existing", Files.readString(target))
    }

    @Test
    fun targetCreatedDuringTransferIsNeverReplaced() = runBlocking {
        assertFailsWith<IOException> {
            transferDesktopDashLocked(stream, target, client(), PreferredQuality.Auto, NoOpDownloadBandwidthLimiter) { _, total ->
                if (total == 0L) Files.writeString(target, "other")
            }
        }
        assertEquals("other", Files.readString(target))
        assertFalse(folder.root.listFiles()!!.any { it.name.endsWith(".mux") })
    }

    private suspend fun transfer(client: OkHttpClient, quality: PreferredQuality = PreferredQuality.Auto) =
        transferDesktopDashLocked(stream, target, client, quality, NoOpDownloadBandwidthLimiter) { _, _ -> }

    private fun client(
        requests: MutableList<String> = mutableListOf(),
        xml: String = manifest,
        audioLastByte: Int? = null,
        ignoreRange: Boolean = false,
        bytes: (String) -> ByteArray = parts::getValue,
    ) = OkHttpClient.Builder().addInterceptor { chain ->
        val request = chain.request()
        assertEquals(stream.url, request.tag(DownloadOrigin::class.java)?.url.toString())
        assertEquals("https://source.example.test/", request.header("Referer"))
        assertEquals("identity", request.header("Accept-Encoding"))
        assertNull(request.header("If-Range"))
        val name = request.url.pathSegments.last()
        requests += name
        val last = audioLastByte?.takeIf { name == "sound.m4s" }
        assertEquals(last?.let { "bytes=0-$it" }, request.header("Range"))
        val body = if (name == "main.mpd") xml.encodeToByteArray() else bytes(name)
        Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("OK").apply {
            if (last != null && !ignoreRange) code(206).header("Content-Range", "bytes 0-$last/${last + 1}")
        }.body(body.toResponseBody()).build()
    }.build()
}
