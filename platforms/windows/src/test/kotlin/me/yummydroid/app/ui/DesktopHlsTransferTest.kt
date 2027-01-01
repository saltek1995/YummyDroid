package me.yummydroid.app.ui

import java.io.IOException
import java.net.URI
import java.nio.ByteBuffer
import java.nio.file.Files
import java.nio.file.StandardOpenOption.CREATE_NEW
import kotlin.test.assertFailsWith
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import me.yummydroid.app.data.AllohaHttpTelemetryDescriptor
import me.yummydroid.app.data.AllohaSessionDescriptor
import me.yummydroid.app.data.PlaybackProvider
import me.yummydroid.app.data.ResolvedVideoStream
import me.yummydroid.app.data.DownloadBandwidthLimiter
import me.yummydroid.app.data.HlsCheckpoint
import me.yummydroid.app.data.NoOpDownloadBandwidthLimiter
import me.yummydroid.app.data.PreferredQuality
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.asResponseBody
import okio.Buffer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DesktopHlsTransferTest {
    @get:Rule val folder = TemporaryFolder()
    private val source = URI("https://cdn.example.test/video/main.m3u8?token=private")
    private val target get() = folder.root.toPath().resolve("episode.mp4")
    private val partial get() = folder.root.resolve("episode.mp4.hls.part")
    private val mux get() = folder.root.resolve("episode.mp4.hls.mux")
    private val media = """
        #EXTM3U
        #EXTINF:3.75,
        a.ts?token=private
        #EXTINF:2,
        b.ts
        #EXT-X-ENDLIST
    """.trimIndent()
    private val ranged = """
        #EXTM3U
        #EXT-X-MAP:URI="video.mp4",BYTERANGE="4@0"
        #EXTINF:2,
        #EXT-X-BYTERANGE:5@4
        video.mp4
        #EXT-X-ENDLIST
    """.trimIndent()
    private val mp4 = ByteBuffer.allocate(24).putInt(16).put("ftypisom".encodeToByteArray()).array()

    @Test
    fun resumeAcceptsOnlyPlausibleCheckpointsAndLeavesThePartialFileIntact() {
        partial.writeText("first")
        val identity = folder.root.resolve("episode.mp4.hls.identity")
        val saved = HlsCheckpoint(1, "sha256:" + "a".repeat(64), completed = 1, bytes = 5, total = -1)
        fun progress(checkpoint: HlsCheckpoint): Pair<Long, Long>? {
            identity.writeText(Json.encodeToString(checkpoint))
            return desktopHlsPartialProgress(target)
        }

        assertEquals(5L to -1L, progress(saved))
        assertEquals(5L to 5L, progress(saved.copy(total = 5)))
        assertNull(progress(saved.copy(version = 2)))
        assertNull(progress(saved.copy(signature = "unknown")))
        assertNull(progress(saved.copy(completed = 0)))
        assertNull(progress(saved.copy(bytes = 0)))
        assertNull(progress(saved.copy(bytes = 6)))
        assertNull(progress(saved.copy(total = 4)))
        assertNull(progress(saved.copy(total = downloadLimit + 1)))
        assertEquals("first", partial.readText())
    }

    @Test
    fun interruptedPartRestartsAtItsBoundaryWithoutPersistingUrls() = runBlocking {
        val requests = mutableListOf<String>()
        var interrupted = true
        val client = offlineClient { request ->
            requests += request.url.encodedPath
            when (request.url.encodedPath) {
                "/video/main.m3u8" -> response(request, media)
                "/video/a.ts" -> response(request, "first")
                "/video/b.ts" -> if (interrupted) response(request, "truncated", length = 20)
                    else response(request, "last")
                else -> error("Unexpected request")
            }
        }
        assertFailsWith<IOException> { transfer(client) }
        assertEquals(5L to -1L, desktopHlsPartialProgress(target))
        assertFalse(folder.root.listFiles()!!.any { it.readText().contains("private") })
        interrupted = false
        val progress = mutableListOf<Pair<Long, Long>>()
        val saved = transfer(client, { bytes, total -> progress += bytes to total }, expectedStarts = setOf(5L)) { data, fragmented, duration ->
            assertEquals("firstlast", data)
            assertFalse(fragmented)
            assertEquals(5750L, duration)
            mp4
        }
        assertEquals(listOf("/video/main.m3u8", "/video/a.ts", "/video/b.ts", "/video/main.m3u8", "/video/b.ts"), requests)
        assertEquals(5L to -1L, progress.first())
        assertEquals(9L to 9L, progress.last())
        assertArrayEquals(mp4, saved.readBytes())
        assertNull(desktopHlsPartialProgress(target))
        assertEquals(listOf(saved), folder.root.listFiles()!!.toList())
    }

    @Test
    fun selectsOneMasterVariantAndDownloadsExactInitAndMediaRanges() = runBlocking {
        val master = """
            #EXTM3U
            #EXT-X-STREAM-INF:BANDWIDTH=400000,RESOLUTION=640x360
            low.m3u8
            #EXT-X-STREAM-INF:BANDWIDTH=800000,RESOLUTION=1920x1080
            full/index.m3u8
        """.trimIndent()
        val ranges = mutableListOf<String>()
        val client = offlineClient { request ->
            when (request.url.encodedPath) {
                "/video/main.m3u8" -> response(request, master)
                "/video/full/index.m3u8" -> response(request, ranged)
                "/video/full/video.mp4" -> {
                    val range = requireNotNull(request.header("Range"))
                    ranges += range
                    if (range == "bytes=0-3") response(request, "init", 206, "bytes 0-3/9")
                    else response(request, "media", 206, "bytes 4-8/9", length = -1)
                }
                else -> error("Unexpected request")
            }
        }
        val progress = mutableListOf<Pair<Long, Long>>()
        val chunks = mutableListOf<Long>()
        val limiter = object : DownloadBandwidthLimiter {
            override suspend fun throttle(bytes: Long) { chunks += bytes }
        }
        transfer(client, { bytes, total -> progress += bytes to total }, limiter = limiter) { data, fragmented, duration ->
            assertEquals("initmedia", data)
            assertTrue(fragmented)
            assertEquals(2000L, duration)
            mp4
        }
        assertEquals(listOf("bytes=0-3", "bytes=4-8"), ranges)
        assertEquals(listOf(4L, 5L), chunks)
        assertEquals(4L to 9L, progress.first())
        assertEquals(9L to 9L, progress.last())
    }

    @Test
    fun qualityOverrideSelects720pWhileAutoSelectsBestMasterVariant() = runBlocking {
        val master = """
            #EXTM3U
            #EXT-X-STREAM-INF:BANDWIDTH=400000,RESOLUTION=640x360
            360.m3u8
            #EXT-X-STREAM-INF:BANDWIDTH=800000,RESOLUTION=1280x720
            720.m3u8
            #EXT-X-STREAM-INF:BANDWIDTH=1200000,RESOLUTION=1920x1080
            1080.m3u8
        """.trimIndent()
        val requests = mutableListOf<String>()
        val client = offlineClient { request ->
            requests += request.url.encodedPath
            when (request.url.encodedPath) {
                "/video/main.m3u8" -> response(request, master)
                "/video/720.m3u8", "/video/1080.m3u8" -> response(request, "#EXTM3U\n#EXTINF:1,\npart.ts\n#EXT-X-ENDLIST")
                "/video/part.ts" -> response(request, "part")
                else -> error("Unexpected request")
            }
        }
        assertFailsWith<IOException> { transfer(client, quality = PreferredQuality.P480) }
        assertEquals(listOf("/video/main.m3u8"), requests)
        assertFalse(Files.exists(target))
        suspend fun checkSelection(quality: PreferredQuality, playlist: String) {
            requests.clear()
            transfer(client, quality = quality) { data, _, _ ->
                assertEquals("part", data)
                mp4
            }
            assertEquals(playlist, requests[requests.lastIndex - 1])
            assertTrue(Files.isRegularFile(target))
        }
        checkSelection(PreferredQuality.P720, "/video/720.m3u8")
        Files.delete(target)
        checkSelection(PreferredQuality.Auto, "/video/1080.m3u8")
    }

    @Test
    fun changedPlanOrTruncatedInputCannotReuseTheCheckpoint() = runBlocking {
        checkCheckpointRestart(media.replace("private", "new"))
        Files.delete(target)
        checkCheckpointRestart(media) {
            partial.writeText("x")
            assertNull(desktopHlsPartialProgress(target))
        }
    }

    private suspend fun checkCheckpointRestart(retryPlaylist: String, beforeRetry: () -> Unit = {}) {
        var retry = false
        val client = offlineClient { request ->
            when (request.url.encodedPath) {
                "/video/main.m3u8" -> response(request, if (retry) retryPlaylist else media)
                "/video/a.ts" -> response(request, if (retry) "new" else "old")
                else -> if (retry) response(request, "end") else throw IOException("offline interruption")
            }
        }
        assertFailsWith<IOException> { transfer(client) }
        assertEquals(3L to -1L, desktopHlsPartialProgress(target))
        beforeRetry()
        retry = true
        transfer(client) { data, _, _ ->
            assertEquals("newend", data)
            mp4
        }
        assertTrue(Files.isRegularFile(target))
    }

    @Test
    fun cancellationKeepsCompletedInputAndInvalidMediaDiscardsIt() = runBlocking {
        var parts = 0
        val client = offlineClient { request ->
            if (request.url.encodedPath.endsWith(".m3u8")) response(request, media)
            else response(request, "data").also { parts++ }
        }
        assertFailsWith<CancellationException> {
            transfer(client) { _, _, _ -> throw CancellationException("pause") }
        }
        assertEquals(8L to -1L, desktopHlsPartialProgress(target))
        assertFalse(mux.exists())
        assertFailsWith<InvalidHlsMedia> {
            transfer(client) { _, _, _ -> throw InvalidHlsMedia(IOException("invalid stream")) }
        }
        assertEquals(2, parts)
        assertNull(desktopHlsPartialProgress(target))
        assertTrue(folder.root.listFiles()!!.isEmpty())
        assertFailsWith<InvalidHlsMedia> { transfer(client) { _, _, _ -> "bad".encodeToByteArray() } }
        assertTrue(folder.root.listFiles()!!.isEmpty())
    }

    @Test
    fun rejectsIgnoredOrIncorrectRangesEncodedBodiesAndOversizedData() = runBlocking {
        val invalid = listOf<(Request) -> Response>(
            { response(it, "init") },
            { response(it, "init", 206, "bytes 1-4/9") },
            { response(it, "init", 206, "bytes 0-3/3") },
            { response(it, "ini", 206, "bytes 0-3/9", length = -1) },
            { response(it, "init", 206, "bytes 0-3/9").newBuilder().addHeader("Content-Range", "bytes 0-3/9").build() },
            { response(it, "init", 206, "bytes 0-3/9").newBuilder().header("Content-Encoding", "gzip").build() },
            { response(it, "init", 206, "bytes 0-3/9").newBuilder()
                .body(Buffer().writeUtf8("html").asResponseBody("text/html".toMediaType(), -1)).build() },
        )
        for (answer in invalid) {
            val client = offlineClient { request ->
                if (request.header("Range") == null) response(request, ranged) else answer(request)
            }
            assertFailsWith<IOException> { transfer(client) }
            assertTrue(folder.root.listFiles()!!.isEmpty())
        }
        val oversized = offlineClient { request ->
            if (request.url.encodedPath.endsWith(".m3u8")) response(request, media)
            else response(request, "x", length = 64 * 1024 * 1024L + 1)
        }
        assertFailsWith<IOException> { transfer(oversized) }
        assertTrue(folder.root.listFiles()!!.isEmpty())
    }

    @Test
    fun rejectsUnresolvedResponsesNestedMastersLocalUrlsAndLongPlaylistsBeforeFetchingMedia() = runBlocking {
        var calls = 0
        val nested = "#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=100000\nnext.m3u8"
        val invalid = listOf<(Request) -> Response>(
            { response(it, "", 302).newBuilder().header("Location", "https://redirect.example.test/file").build() },
            { response(it, media.replace("b.ts", "https://127.0.0.1/secret.ts")) },
            { response(it, media.replace("a.ts", "https://private.local/secret.ts")) },
            { response(it, "#EXTM3U\n#" + "x".repeat(1024 * 1024), length = -1) },
            { response(it, media, 206, "bytes 0-4/9") },
        )
        for (answer in invalid) {
            val client = offlineClient { calls++; answer(it) }
            assertFailsWith<IOException> { transfer(client) }
        }
        assertEquals(invalid.size, calls)
        val client = offlineClient { calls++; response(it, nested) }
        assertFailsWith<IOException> { transfer(client) }
        assertEquals(invalid.size + 2, calls)
        assertTrue(folder.root.listFiles()!!.isEmpty())
    }

    @Test
    fun unsupportedPlaylistAndOversizedPlanFailBeforeAnyPartRequest() = runBlocking {
        val tooLarge = "#EXTM3U\n" + "#EXTINF:1,\n#EXT-X-BYTERANGE:67108864@0\na.ts\n".repeat(513) + "#EXT-X-ENDLIST"
        val client = offlineClient { request ->
            assertEquals(source.toString(), request.url.toString())
            response(request, tooLarge)
        }
        assertFailsWith<IOException> { transfer(client) }
        val live = offlineClient { request -> response(request, media.substringBefore("#EXT-X-ENDLIST")) }
        assertFailsWith<InvalidHlsMedia> { transfer(live) }
        assertTrue(folder.root.listFiles()!!.isEmpty())
    }

    @Test
    fun refusesToReplaceForeignStagingFiles() = runBlocking {
        mux.writeText("keep")
        val client = offlineClient { request -> response(request, media) }
        assertFailsWith<IOException> { transfer(client) }
        assertEquals("keep", mux.readText())
        assertFalse(partial.exists())
        assertFalse(Files.exists(target))
    }

    @Test
    fun neverOverwritesDestinationAndDiscardOnlyRemovesScratch() = runBlocking {
        val client = offlineClient { request ->
            if (request.url.encodedPath.endsWith(".m3u8")) response(request, media) else response(request, "data")
        }
        assertFailsWith<IOException> {
            transfer(client) { _, _, _ ->
                Files.writeString(target, "keep", CREATE_NEW)
                mp4
            }
        }
        assertFalse(mux.exists())
        assertTrue(partial.exists())
        discardDesktopHlsPartial(target)
        assertEquals("keep", Files.readString(target))
        assertEquals(listOf(target.toFile()), folder.root.listFiles()!!.toList())
    }

    private fun allohaStream(url: String): ResolvedVideoStream {
        val telemetry = AllohaHttpTelemetryDescriptor(
            "https://player.test/", emptyMap(), "private", "player.test", "file-57",
            environment = JsonObject(emptyMap()), statInfo = JsonObject(emptyMap()), pageEpochMs = 0,
        )
        return ResolvedVideoStream(
            url, "application/x-mpegURL", emptyMap(), selectedVideoHeight = 1080,
            provider = PlaybackProvider.Alloha, providerAudioId = "dub",
            sessionDescriptor = AllohaSessionDescriptor(
                "wss://player.test/socket", emptyMap(), "{}", null, null, null, emptySet(), telemetry = telemetry,
            ),
        )
    }

    private fun playlist(prefix: String) = buildString {
        appendLine("#EXTM3U")
        appendLine("#EXT-X-MAP:URI=\"$prefix/init.mp4\"")
        for (index in 1..20) appendLine("#EXTINF:4,\n$prefix/$index.m4s")
        appendLine("#EXT-X-ENDLIST")
    }

    @Test
    fun renewedAllohaUrlsVerifyTheSavedPrefixBeforeResumingAtSixtyFivePercent() = runBlocking {
        val requests = mutableListOf<String>()
        var stage = 0
        val client = offlineClient { request ->
            val name = request.url.pathSegments.last()
            requests += name
            when {
                name == "main.m3u8" -> response(request, playlist("private-$stage"))
                stage == 0 && name == "14.m4s" || stage == 1 -> response(request, "denied", 403)
                else -> response(request, name)
            }
        }
        val stream = allohaStream(source.toString())
        val prefix = "init.mp4" + (1..13).joinToString("") { "$it.m4s" }
        assertFailsWith<IOException> { transfer(client, stream = stream) }
        assertEquals(prefix, partial.readText())
        val checkpoint = folder.root.resolve("episode.mp4.hls.identity")
        val saved = checkpoint.readText()
        assertFalse(saved.contains("private"))
        stage = 1
        requests.clear()
        assertFailsWith<IOException> { transfer(client, stream = stream.copy(sessionDescriptor = null)) }
        assertEquals(listOf("main.m3u8"), requests)
        assertEquals(prefix, partial.readText())
        assertEquals(saved, checkpoint.readText())
        requests.clear()
        assertFailsWith<IOException> { transfer(client, stream = stream) }
        assertEquals(listOf("main.m3u8", "init.mp4"), requests)
        assertEquals(prefix, partial.readText())
        assertEquals(saved, checkpoint.readText())
        stage = 2
        requests.clear()
        transfer(client, stream = stream) { data, fragmented, _ ->
            assertTrue(fragmented)
            assertEquals(prefix + (14..20).joinToString("") { "$it.m4s" }, data)
            mp4
        }
        assertEquals(listOf("main.m3u8", "init.mp4", "1.m4s", "13.m4s") + (14..20).map { "$it.m4s" }, requests)
        assertNull(desktopHlsPartialProgress(target))
    }

    private suspend fun transfer(
        client: OkHttpClient,
        progress: (Long, Long) -> Unit = { _, _ -> },
        quality: PreferredQuality = PreferredQuality.Auto,
        limiter: DownloadBandwidthLimiter = NoOpDownloadBandwidthLimiter,
        expectedStarts: Set<Long>? = null,
        stream: ResolvedVideoStream = ResolvedVideoStream(source.toString(), "application/x-mpegURL", emptyMap()),
        remux: suspend (String, Boolean, Long) -> ByteArray = { _, _, _ -> mp4 },
    ) = transferDesktopHlsLocked(source, target, client, progress, quality, limiter, stream) { input, output, fragmented, duration, starts ->
        if (expectedStarts != null) assertEquals(expectedStarts, starts)
        val data = ByteBuffer.allocate(input.size().toInt())
        while (data.hasRemaining()) check(input.read(data) > 0)
        val result = ByteBuffer.wrap(remux(data.array().decodeToString(), fragmented, duration))
        while (result.hasRemaining()) output.write(result)
    }

    private fun offlineClient(answer: (Request) -> Response): OkHttpClient = OkHttpClient.Builder()
        .addInterceptor { chain ->
            assertFalse(chain.call().isCanceled())
            assertEquals("identity", chain.request().header("Accept-Encoding"))
            answer(chain.request())
        }.build()

    private fun response(
        request: Request,
        data: String,
        code: Int = 200,
        range: String? = null,
        length: Long = data.encodeToByteArray().size.toLong(),
    ): Response = Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(code).message("offline")
        .body(Buffer().writeUtf8(data).asResponseBody(contentLength = length))
        .apply { range?.let { header("Content-Range", it) } }.build()
}
