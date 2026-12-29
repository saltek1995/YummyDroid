package me.yummydroid.app.data

import java.io.File
import java.io.IOException
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody

class DashDownloadsTest {
    private val video = VideoVariant(
        id = 12, animeId = 23, player = "test", dubbing = "voice", episode = "1",
        url = "https://cdn.example/show/main.mpd", index = 0, durationSeconds = 12, views = 0,
    )
    private val stream = ResolvedVideoStream(video.url, "application/dash+xml", mapOf("Referer" to "https://site.example/"))
    private val manifest = """
        <MPD type="static" mediaPresentationDuration="PT12S"><Period>
          <AdaptationSet mimeType="video/mp4"><Representation height="720">
            <SegmentList>
              <Initialization sourceURL="init.mp4"/>
              <SegmentURL media="a.m4s"/><SegmentURL media="b.m4s"/>
            </SegmentList>
          </Representation></AdaptationSet>
          <AdaptationSet mimeType="audio/mp4"><Representation>
            <BaseURL>audio.m4a</BaseURL>
          </Representation></AdaptationSet>
        </Period></MPD>
    """.trimIndent()

    @Test
    fun manifestCanResolveMissingQualityMetadataWithoutRelaxingDirectFileRequirements() = runBlocking {
        val direct = video.copy(id = 13, url = "https://cdn.example/video.mp4")
        val playbacks = resolveDownloadPlaybacks(video, listOf(video, direct), PreferredQuality.P720) { candidate, _ ->
            if (candidate == video) stream else stream.copy(url = direct.url, mimeType = "video/mp4")
        }
        assertEquals(listOf(ResolvedPlayback(video, stream)), playbacks)
    }

    @Test
    fun pausedDownloadResumesAtLastCommittedResourceAndPublishesOnlyAfterRemux() = withStorage { root, storage ->
        val requested = mutableListOf<String>()
        val client = client { request ->
            assertEquals("https://site.example/", request.header("Referer"))
            val name = request.url.pathSegments.last()
            requested += name
            if (name == "main.mpd") manifest else name
        }
        var paused = false
        val target = storage.targetFile(video, "mp4", "720p")
        assertFailsWith<IllegalStateException> {
            client.downloadDashVideo(
                storage, video, stream, PreferredQuality.P720,
                { if (it.downloadedBytes >= "init.mp4a.m4s".length) paused = true },
                { paused }, { false }, NoOpDownloadBandwidthLimiter,
            )
        }
        assertFalse(target.exists())
        assertEquals(listOf("main.mpd", "init.mp4", "a.m4s"), requested)
        val state = root.walk().single { it.extension == "state" }
        assertFalse(state.readText().contains("https:"))
        val progress = mutableListOf<Float>()
        val published = client.downloadDashVideo(
            storage, video, stream, PreferredQuality.P720, { progress += it.fraction },
            { false }, { true }, NoOpDownloadBandwidthLimiter,
        ) { picture, sound, output, height, duration, _ ->
            assertEquals(720, height)
            assertEquals(12_000_000L, duration)
            assertFalse(target.exists())
            assertEquals("init.mp4a.m4sb.m4s", picture.readText())
            assertEquals("audio.m4a", sound?.readText())
            output.writeBytes(ByteArray(MIN_COMPLETED_VIDEO_BYTES.toInt()))
        }
        assertEquals(listOf("main.mpd", "init.mp4", "a.m4s", "main.mpd", "b.m4s", "audio.m4a"), requested)
        assertEquals(target, published)
        assertEquals(1f, progress.last())
        assertTrue(progress.dropLast(1).all { it < 1f })
        assertEquals(listOf(target), root.walk().filter { it.isFile }.toList())
    }

    @Test
    fun failedRemuxNeverRegistersPartialOutputAndExplicitRemovalClearsCheckpoints() = withStorage { root, storage ->
        val client = client { request -> if (request.url.toString() == video.url) manifest else "bytes" }
        assertFailsWith<IOException> {
            client.downloadDashVideo(
                storage, video, stream, PreferredQuality.Auto, {}, { false }, { true }, NoOpDownloadBandwidthLimiter,
            ) { _, _, output, _, _, _ ->
                output.writeBytes(ByteArray(MIN_COMPLETED_VIDEO_BYTES.toInt()))
                throw IOException("Unsupported codec")
            }
        }
        assertFalse(root.walk().any { it.isFile })
        var removed = false
        assertFailsWith<IllegalStateException> {
            client.downloadDashVideo(
                storage, video, stream, PreferredQuality.Auto, { removed = true }, { removed }, { true },
                NoOpDownloadBandwidthLimiter,
            )
        }
        assertFalse(root.walk().any { it.isFile })
    }

    @Test
    fun requestedRangesCannotBecomeWholeFileResponses() = withStorage { root, storage ->
        val requested = mutableListOf<String?>()
        val client = client { request ->
            requested += request.header("Range")
            if (request.url.toString() == video.url) manifest.replace("sourceURL=", "range=\"0-3\" sourceURL=") else "data"
        }
        assertFailsWith<IOException> {
            client.downloadDashVideo(
                storage, video, stream, PreferredQuality.Auto, {}, { false }, { true }, NoOpDownloadBandwidthLimiter,
            )
        }
        assertEquals(listOf(null, "bytes=0-3"), requested)
        assertFalse(root.walk().any { it.extension == "mp4" })
    }

    @Test
    fun protectedOrOversizedManifestNeverRequestsAnyMedia() = withStorage { root, storage ->
        for (blocked in listOf(
            manifest.replace("<Period>", "<Period><ContentProtection/>"),
            manifest.replace("a.m4s", "https://foreign.example/a.m4s"),
            manifest.replace("a.m4s\"", "a.m4s\" mediaRange=\"0-67108864\""),
            "x".repeat(MAX_DASH_MANIFEST_BYTES.toInt() + 1),
        )) {
            var attempts = 0
            val client = client { attempts++; blocked }
            assertFailsWith<IOException> {
                client.downloadDashVideo(
                    storage, video, stream, PreferredQuality.Auto, {}, { false }, { true }, NoOpDownloadBandwidthLimiter,
                )
            }
            assertEquals(1, attempts)
            assertFalse(root.walk().any { it.isFile })
        }
    }

    @Test
    fun completedExplicitQualityReusesOnlyThePublishedFileWithoutFetchingAnExpiredManifest() = withStorage { root, storage ->
        val target = storage.targetFile(video, "mp4", "720p")
        target.writeBytes(ByteArray(MIN_COMPLETED_VIDEO_BYTES.toInt()))
        File(target.parentFile, target.name + ".dash-1.part").writeText("old")
        File(target.parentFile, target.name + ".dash-1.part.state").writeText("old")
        File(target.parentFile, target.name + ".mux.part").writeText("old")
        val progress = mutableListOf<Float>()
        val cached = client { error("Cache hit must not request a manifest") }.downloadDashVideo(
            storage, video, stream, PreferredQuality.P720, { progress += it.fraction },
            { false }, { true }, NoOpDownloadBandwidthLimiter,
        )
        assertEquals(target, cached)
        assertEquals(listOf(1f), progress)
        assertEquals(listOf(target), root.walk().filter { it.isFile }.toList())
    }

    @Test
    fun truncatedByteRangeRollsBackToTheLastCheckpointAndResumesWithTheExactRange() = withStorage { root, storage ->
        val xml = """
            <MPD><Period><AdaptationSet mimeType="video/mp4"><Representation height="720">
              <BaseURL>clip.mp4</BaseURL>
              <SegmentList><Initialization range="0-3"/><SegmentURL mediaRange="4-7"/></SegmentList>
            </Representation></AdaptationSet></Period></MPD>
        """.trimIndent()
        val ranges = mutableListOf<String?>()
        var short = true
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val range = request.header("Range")
            ranges += range
            val payload = when (range) {
                null -> xml
                "bytes=0-3" -> "init"
                "bytes=4-7" -> if (short) "ab" else "abcd"
                else -> error("Unexpected range $range")
            }
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).message("OK")
                .code(if (range == null) 200 else 206)
                .apply { if (range != null) header("Content-Range", "bytes " + range.substringAfter('=') + "/8") }
                .body(payload.toResponseBody()).build()
        }.build()
        assertFailsWith<IOException> {
            client.downloadDashVideo(
                storage, video, stream, PreferredQuality.P720, {}, { false }, { true }, NoOpDownloadBandwidthLimiter,
            )
        }
        assertEquals("init", root.walk().single { it.extension == "part" }.readText())
        short = false
        val target = client.downloadDashVideo(
            storage, video, stream, PreferredQuality.P720, {}, { false }, { true }, NoOpDownloadBandwidthLimiter,
        ) { picture, audio, output, _, _, _ ->
            assertEquals("initabcd", picture.readText())
            assertEquals(null, audio)
            output.writeBytes(ByteArray(MIN_COMPLETED_VIDEO_BYTES.toInt()))
        }
        assertEquals(listOf(null, "bytes=0-3", "bytes=4-7", null, "bytes=4-7"), ranges)
        assertEquals(listOf(target), root.walk().filter { it.isFile }.toList())
    }

    @Test
    fun pausingWithinASegmentKeepsOnlyCommittedBytesAndChangedUrlsInvalidateResume() = withStorage { root, storage ->
        var paused = false
        val interrupted = client { request ->
            when (request.url.pathSegments.last()) {
                "main.mpd" -> manifest
                "init.mp4" -> "old-init"
                "a.m4s" -> "x".repeat(600 * 1024)
                else -> error("Unexpected media request")
            }
        }
        assertFailsWith<IllegalStateException> {
            interrupted.downloadDashVideo(
                storage, video, stream, PreferredQuality.Auto,
                { if (it.downloadedBytes > 512 * 1024) paused = true },
                { paused }, { false }, NoOpDownloadBandwidthLimiter,
            )
        }
        assertEquals("old-init", root.walk().single { it.extension == "part" }.readText())
        val requested = mutableListOf<String>()
        val changed = client { request ->
            val name = request.url.pathSegments.last()
            requested += name
            if (name == "main.mpd") manifest.replace("a.m4s", "new.m4s") else name
        }
        val target = changed.downloadDashVideo(
            storage, video, stream, PreferredQuality.Auto, {}, { false }, { true }, NoOpDownloadBandwidthLimiter,
        ) { picture, _, output, _, _, _ ->
            assertEquals("init.mp4new.m4sb.m4s", picture.readText())
            output.writeBytes(ByteArray(MIN_COMPLETED_VIDEO_BYTES.toInt()))
        }
        assertEquals(listOf("main.mpd", "init.mp4", "new.m4s", "b.m4s", "audio.m4a"), requested)
        assertEquals(listOf(target), root.walk().filter { it.isFile }.toList())
    }

    @Test
    fun interruptedRemuxCannotPublishAnOldOutputFile() = withStorage { root, storage ->
        val target = storage.targetFile(video, "mp4", "720p")
        File(target.parentFile, target.name + ".mux.part").writeBytes(ByteArray(MIN_COMPLETED_VIDEO_BYTES.toInt()))
        val client = client { request -> if (request.url.toString() == video.url) manifest else "bytes" }
        assertFailsWith<IOException> {
            client.downloadDashVideo(
                storage, video, stream, PreferredQuality.Auto, {}, { false }, { true }, NoOpDownloadBandwidthLimiter,
            ) { _, _, output, _, _, _ -> assertFalse(output.exists()) }
        }
        assertFalse(root.walk().any { it.isFile })
    }

    private fun client(body: (Request) -> String) = OkHttpClient.Builder().addInterceptor { chain ->
        val request = chain.request()
        Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("OK")
            .body(body(request).toResponseBody()).build()
    }.build()

    private fun withStorage(block: suspend (File, OfflineAnimeStorage) -> Unit) = runBlocking {
        val root = Files.createTempDirectory("dash-offline").toFile()
        try {
            block(root, OfflineAnimeStorage(root))
        } finally {
            root.deleteRecursively()
        }
    }
}
