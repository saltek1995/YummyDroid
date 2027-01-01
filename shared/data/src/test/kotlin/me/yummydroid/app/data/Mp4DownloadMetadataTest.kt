package me.yummydroid.app.data

import java.io.IOException
import java.nio.ByteBuffer
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody

class Mp4DownloadMetadataTest {
    private val video = VideoVariant(
        id = 14, animeId = 4, player = "Sibnet", dubbing = "Studio", episode = "1",
        url = "https://video.sibnet.ru/shell.php?videoid=14", index = 1, durationSeconds = null, views = 0,
    )
    private val stream = ResolvedVideoStream(
        "https://cdn.test/video.mp4", "video/mp4", mapOf("Referer" to video.url),
        provider = PlaybackProvider.Sibnet,
    )
    private val fileType = box("ftyp", "isom".encodeToByteArray() + ByteArray(4))

    @Test
    fun unlabelledSibnetFileYieldsOneQualityAndCannotChangeItOnRenewal() = runBlocking {
        var file = fileType + box("moov", track("soun") + track("vide", 1920, 1036))
        val client = client { request ->
            if (request.url.host == "video.sibnet.ru") {
                val html = """<script>player.src([{src: "https://cdn.test/video.mp4"}])</script>"""
                response(request, html.encodeToByteArray(), type = "text/html")
            } else {
                assertEquals("cdn.test", request.url.host)
                assertEquals("bytes=0-32767", request.header("Range"))
                response(request, file)
            }
        }
        suspend fun resolve(candidate: VideoVariant, quality: PreferredQuality): ResolvedVideoStream =
            resolveClientStream(candidate, quality, client).withDownloadFileHeight(candidate, client)
        val options = resolveSampledDownloadQualities(setOf(video.downloadPlanVoiceKey), listOf(video), resolve = ::resolve)
        assertEquals(listOf(PreferredQuality.P1080), options[video.downloadPlanVoiceKey])
        val playback = resolveDownloadPlaybacks(video, listOf(video), PreferredQuality.P1080, resolve = ::resolve).single()
        assertEquals(1080, playback.stream.selectedVideoHeight)
        assertEquals(video.id, playback.video.id)
        file = fileType + box("moov", track("vide", 1280, 720))
        assertFailsWith<IOException> {
            resolveDownloadPlaybacks(video, listOf(video), PreferredQuality.P1080, resolve = ::resolve)
        }
        Unit
    }

    @Test
    fun extendedSizeAndTailIndexUseBoundedRangesAndKeepTheSourceContext() = runBlocking {
        val payload = 5_000_000_000L
        val head = fileType + ByteBuffer.allocate(16).putInt(1).put("mdat".encodeToByteArray()).putLong(payload).array()
        val tail = box("moov", track("vide", 1280, 720, version = 1) + track("soun"))
        val offset = fileType.size + payload
        val total = offset + tail.size
        val requests = mutableListOf<String?>()
        val client = client { request ->
            requests += request.header("Range")
            assertEquals(video.url, request.header("Referer"))
            assertEquals("identity", request.header("Accept-Encoding"))
            assertEquals(PlaybackProvider.Sibnet, request.tag(DownloadOrigin::class.java)?.provider)
            if (requests.size == 1) {
                response(request, head.copyOf(32768), "bytes 0-32767/$total")
            } else {
                assertEquals("\"v1\"", request.header("If-Range"))
                response(request, tail, "bytes $offset-${total - 1}/$total")
            }
        }
        assertEquals(720, stream.withDownloadFileHeight(video, client).selectedVideoHeight)
        assertEquals(listOf("bytes=0-32767", "bytes=$offset-${total - 1}"), requests.toList())
    }

    @Test
    fun largeSampleTablesReuseWindowsAndOnlyTheMeasuredHeightIsOffered() = runBlocking {
        val movie = box("moov", track("vide", 1280, 720, padding = 40000) + track("soun", padding = 40000))
        val file = fileType + box("mdat", ByteArray(60000)) + movie
        val ranges = mutableListOf<LongRange>()
        val client = client { request ->
            val start = request.header("Range")!!.substringAfter('=').substringBefore('-').toInt()
            val end = minOf(start + 32767, file.lastIndex)
            ranges += start.toLong()..end.toLong()
            response(request, file.copyOfRange(start, end + 1), "bytes $start-$end/${file.size}")
        }
        val cached = video.copy(sourceQualities = listOf(SourceQuality(1080)))
        val stale = stream.copy(maxVideoHeight = 1080, availableQualities = cached.sourceQualities)
        val options = resolveSampledDownloadQualities(setOf(video.downloadPlanVoiceKey), listOf(cached)) { source, _ ->
            stale.withDownloadFileHeight(source, client)
        }
        assertEquals(listOf(PreferredQuality.P720), options[video.downloadPlanVoiceKey])
        assertTrue(cached.canMaybeProvideDownloadQuality(PreferredQuality.P720))
        assertEquals(3, ranges.size)
        assertEquals(60024L, ranges[1].first)
        assertTrue(ranges.sumOf { it.last - it.first + 1 } <= 4L * 32768)
    }

    @Test
    fun extraRangesAreNeverRequestedWithoutAUsableValidator() = runBlocking {
        val head = (fileType + box("mdat", ByteArray(40000))).copyOf(32768)
        for (invalid in listOf("W/\"weak\"", "unquoted", "\"" + "a".repeat(1024) + "\"")) {
            var attempts = 0
            val client = client { request ->
                attempts++
                response(request, head, "bytes 0-32767/50000", tag = invalid)
            }
            assertFailsWith<InvalidDirectTransfer> { stream.withDownloadFileHeight(video, client) }
            assertEquals(1, attempts)
        }
    }

    @Test
    fun unknownTrackHeaderVersionCannotReuseVersionZeroDimensions() = runBlocking {
        suspend fun probe(version: Int): Int? {
            val movie = fileType + box("moov", track("vide", 640, 360, version = version))
            return stream.withDownloadFileHeight(video, client { response(it, movie) }).selectedVideoHeight
        }

        assertEquals(360, probe(0))
        for (unsupported in listOf(2, 255)) {
            assertFailsWith<InvalidDirectTransfer> { probe(unsupported) }
        }
    }

    @Test
    fun multipleVideoTracksInvalidLengthsAndAudioOnlyFilesCannotSetQuality() = runBlocking {
        val track = track("vide", 640, 360)
        val bad = listOf(
            box("moov", track + track), box("moov", track("soun")), box("mdat", track),
            box("moov", track("vide", 1, 0)),
            box("moov", track).dropLast(1).toByteArray(),
            ByteBuffer.allocate(16).putInt(1).put("moov".encodeToByteArray()).putLong(Long.MAX_VALUE).array(),
            box("moov", ByteArray(4)), box("free", ByteArray(0)).apply { this[3] = 4 },
        )
        for (contents in bad) {
            assertFailsWith<InvalidDirectTransfer> {
                stream.withDownloadFileHeight(video, client { response(it, fileType + contents) })
            }
        }
    }

    @Test
    fun malformedPartialResponseAndChangedFileFailBeforeTransfer() = runBlocking {
        val first = (fileType + box("mdat", ByteArray(40000))).copyOf(32768)
        val tail = box("moov", track("vide", 1280, 720))
        val total = 40024 + tail.size
        for (issue in listOf("incorrect start", "changed size", "new tag", "full response", "no tag", "weak", "different file", "html")) {
            var attempts = 0
            val client = client { request ->
                if (++attempts == 1) response(request, first, "bytes 0-32767/$total")
                else when (issue) {
                    "incorrect start" -> response(request, tail, "bytes 0-${tail.lastIndex}/$total")
                    "changed size" -> response(request, tail, "bytes 40024-${total - 1}/${total + 1}")
                    "new tag" -> response(request, tail, "bytes 40024-${total - 1}/$total", tag = "\"v2\"")
                    "no tag" -> response(request, tail, "bytes 40024-${total - 1}/$total")
                        .newBuilder().removeHeader("ETag").build()
                    "weak" -> response(request, tail, "bytes 40024-${total - 1}/$total", tag = "W/\"v1\"")
                    "different file" -> response(
                        request.newBuilder().url("https://cdn.test/other.mp4").build(), tail, "bytes 40024-${total - 1}/$total",
                    )
                    "full response" -> response(request, tail)
                    else -> response(request, tail, "bytes 40024-${total - 1}/$total", type = "text/html")
                }
            }
            assertFailsWith<InvalidDirectTransfer> { stream.withDownloadFileHeight(video, client) }
            assertEquals(2, attempts)
        }
    }

    @Test
    fun serverRefusalReachesTheSharedCooldownWithoutAnotherRequest() = runBlocking {
        var attempts = 0
        var deadline = 0L
        val cooldown = DownloadSourceCooldowns(read = { deadline }, write = { _, value -> deadline = value })
        val client = client { request ->
            attempts++
            response(request, ByteArray(0)).newBuilder().code(403).build()
        }
        repeat(2) {
            assertFailsWith<DownloadSourceCoolingDown> {
                cooldown.withDownloadSource(video) { stream.withDownloadFileHeight(video, client) }
            }
        }
        assertEquals(1, attempts)
        assertTrue(deadline > 0L)
    }

    @Test
    fun knownHeightsOriginalFilesAndManifestsNeedNoExtraRequest() = runBlocking {
        val client = client { error("Unexpected file probe") }
        val original = video.copy(url = stream.url)
        assertSame(stream, stream.withDownloadFileHeight(original, client))
        for (labelled in listOf(
            stream.copy(selectedVideoHeight = 720), stream.copy(url = "https://cdn.test/720p/file.mp4"),
            stream.copy(mimeType = "application/dash+xml"), stream.copy(mimeType = "application/x-mpegURL"),
            stream.copy(mimeType = "video/webm"),
        )) {
            assertSame(labelled, labelled.withDownloadFileHeight(video, client))
        }
        assertFailsWith<InvalidDirectTransfer> {
            stream.copy(url = "https://cdn.test/ads/spot.mp4").withDownloadFileHeight(video, client)
        }
        Unit
    }

    private fun track(type: String, width: Int = 0, height: Int = 0, version: Int = 0, padding: Int = 0): ByteArray {
        val header = ByteBuffer.allocate(if (version == 1) 96 else 84)
        header.put(0, version.toByte())
        header.putInt(header.capacity() - 8, width shl 16)
        header.putInt(header.capacity() - 4, height shl 16)
        val handler = box("hdlr", ByteArray(8) + type.encodeToByteArray())
        return box("trak", box("tkhd", header.array()) + box("mdia", handler + box("minf", ByteArray(padding))))
    }

    private fun box(type: String, bytes: ByteArray): ByteArray =
        ByteBuffer.allocate(bytes.size + 8).putInt(bytes.size + 8).put(type.encodeToByteArray()).put(bytes).array()

    private fun client(serve: (Request) -> Response) = OkHttpClient.Builder().addInterceptor { serve(it.request()) }.build()

    private fun response(
        request: Request,
        bytes: ByteArray,
        range: String? = null,
        type: String = "video/mp4",
        tag: String = "\"v1\"",
    ) = Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(if (range == null) 200 else 206)
        .header("Content-Type", type).header("ETag", tag)
        .apply { range?.let { header("Content-Range", it) } }.message("test").body(bytes.toResponseBody()).build()
}
