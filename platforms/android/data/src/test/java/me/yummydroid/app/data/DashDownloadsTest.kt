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
import okhttp3.MediaType.Companion.toMediaType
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
    fun separateHlsAudioRefusalKeepsBothTracksAndRetriesOnlyMissingMedia() = withStorage { root, storage ->
        val source = stream.copy(
            url = "https://cdn.example/show/main.m3u8", mimeType = "application/x-mpegURL", providerAudioId = "selected",
        )
        val master = """
            #EXTM3U
            #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="dub",NAME="other",DEFAULT=YES,URI="other.m3u8"
            #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="dub",NAME="selected",URI="sound.m3u8"
            #EXT-X-STREAM-INF:BANDWIDTH=4000000,RESOLUTION=1280x720,AUDIO="dub"
            picture.m3u8
        """.trimIndent()
        fun playlist(name: String) = """
            #EXTM3U
            #EXT-X-MAP:URI="$name.mp4"
            #EXTINF:12,
            $name.m4s?token=private
            #EXT-X-ENDLIST
        """.trimIndent()
        val requested = mutableListOf<String>()
        var denied = true
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val name = request.url.pathSegments.last()
            requested += name
            assertEquals(source.url, request.tag(DownloadOrigin::class.java)?.url.toString())
            assertEquals("https://site.example/", request.header("Referer"))
            val body = when (name) {
                "main.m3u8" -> master
                "picture.m3u8", "sound.m3u8" -> playlist(name.substringBefore('.'))
                "picture.mp4", "picture.m4s", "sound.mp4", "sound.m4s" -> name
                else -> error("Unexpected request $name")
            }
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).message("offline")
                .code(if (denied && name == "sound.m4s") 429 else 200).body(body.toResponseBody()).build()
        }.build()
        val target = storage.targetFile(video, "mp4", "720p")
        val dash = File(target.parentFile, target.name + ".dash-0.part").apply { writeText("prior DASH") }
        val progress = mutableListOf<Float>()
        suspend fun download() = OfflineVideoTransfer(
            client, storage, video, source, PreferredQuality.P720, { progress += it.fraction },
            { false }, { false }, NoOpDownloadBandwidthLimiter,
        ) { picture, audio, output, height, duration, _ ->
            assertFalse(target.exists())
            assertEquals("picture.mp4picture.m4s", picture.readText())
            assertEquals("sound.mp4sound.m4s", audio?.readText())
            assertEquals(720, height)
            assertEquals(12_000_000L, duration)
            output.writeBytes(ByteArray(MIN_COMPLETED_VIDEO_BYTES.toInt()))
        }.download()
        val failure = assertFailsWith<DownloadTransferFailure> { download() }
        assertEquals(429, failure.statusCode)
        val playlists = listOf("main.m3u8", "picture.m3u8", "sound.m3u8")
        assertEquals(playlists + listOf("picture.mp4", "picture.m4s", "sound.mp4", "sound.m4s"), requested)
        assertFalse(target.exists())
        assertEquals("prior DASH", dash.readText())
        val states = root.walk().filter { it.extension == "state" }.toList()
        assertEquals(2, states.size)
        assertTrue(states.none { it.readText().contains("private") })
        denied = false
        requested.clear()
        assertEquals(target, download())
        assertEquals(playlists + "sound.m4s", requested)
        assertEquals(1f, progress.last())
        assertTrue(progress.dropLast(1).all { it < 1f })
        assertEquals(listOf(target), root.walk().filter { it.isFile }.toList())
    }

    @Test
    fun renewedHlsUrlsVerifyBothTracksAndSkipCommittedInteriorAfterRefusal() = withStorage { root, storage ->
        val source = testAllohaHlsStream("https://cdn.test/master.m3u8")
        val master = """
            #EXTM3U
            #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="audio",NAME="dub",URI="sound.m3u8"
            #EXT-X-STREAM-INF:BANDWIDTH=4000000,RESOLUTION=1920x1080,AUDIO="audio"
            picture.m3u8
        """.trimIndent()
        val requests = mutableListOf<String>()
        var generation = 1
        fun playlist(name: String) = buildString {
            appendLine("#EXTM3U")
            appendLine("#EXT-X-MAP:URI=\"$name.mp4?v=$generation\"")
            for (i in 1..4) appendLine("#EXTINF:3,\n$name-$i.m4s?v=$generation")
            appendLine("#EXT-X-ENDLIST")
        }
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val name = request.url.pathSegments.last()
            val body = when (name) {
                "master.m3u8" -> master
                "sound.m3u8", "picture.m3u8" -> playlist(name.substringBefore('.'))
                else -> {
                    assertEquals("$generation", request.url.queryParameter("v"))
                    requests += name
                    name
                }
            }
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).message("offline")
                .code(if (generation == 1 && name == "sound-4.m4s") 403 else 200).body(body.toResponseBody()).build()
        }.build()
        suspend fun download() = OfflineVideoTransfer(
            http, storage, video, source, PreferredQuality.P1080, {}, { false }, { false }, NoOpDownloadBandwidthLimiter,
        ) { picture, audio, output, height, _, _ ->
            fun bytes(name: String) = "$name.mp4" + (1..4).joinToString("") { "$name-$it.m4s" }
            assertEquals(bytes("picture"), picture.readText())
            assertEquals(bytes("sound"), audio?.readText())
            assertEquals(1080, height)
            output.writeBytes(ByteArray(MIN_COMPLETED_VIDEO_BYTES.toInt()))
        }.download()
        assertEquals(403, assertFailsWith<DownloadTransferFailure> { download() }.statusCode)
        assertEquals(2, root.walk().count { it.extension == "state" })
        requests.clear()
        generation++
        val target = download()
        assertEquals(
            listOf("picture.mp4", "picture-1.m4s", "picture-4.m4s", "sound.mp4", "sound-1.m4s", "sound-3.m4s", "sound-4.m4s"),
            requests,
        )
        assertEquals(listOf(target), root.walk().filter { it.isFile }.toList())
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
            OfflineVideoTransfer(
                client, storage, video, stream, PreferredQuality.P720,
                { if (it.downloadedBytes >= "init.mp4a.m4s".length) paused = true },
                { paused }, { false }, NoOpDownloadBandwidthLimiter,
            ).download()
        }
        assertFalse(target.exists())
        assertEquals(listOf("main.mpd", "init.mp4", "a.m4s"), requested)
        val state = root.walk().single { it.extension == "state" }
        assertFalse(state.readText().contains("https:"))
        val progress = mutableListOf<Float>()
        val published = OfflineVideoTransfer(
            client, storage, video, stream, PreferredQuality.P720, { progress += it.fraction },
            { false }, { true }, NoOpDownloadBandwidthLimiter,
        ) { picture, sound, output, height, duration, _ ->
            assertEquals(720, height)
            assertEquals(12_000_000L, duration)
            assertFalse(target.exists())
            assertEquals("init.mp4a.m4sb.m4s", picture.readText())
            assertEquals("audio.m4a", sound?.readText())
            output.writeBytes(ByteArray(MIN_COMPLETED_VIDEO_BYTES.toInt()))
        }.download()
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
            OfflineVideoTransfer(
                client, storage, video, stream, PreferredQuality.Auto, {}, { false }, { true }, NoOpDownloadBandwidthLimiter,
            ) { _, _, output, _, _, _ ->
                output.writeBytes(ByteArray(MIN_COMPLETED_VIDEO_BYTES.toInt()))
                throw IOException("Unsupported codec")
            }.download()
        }
        assertFalse(root.walk().any { it.isFile })
        var removed = false
        assertFailsWith<IllegalStateException> {
            OfflineVideoTransfer(
                client, storage, video, stream, PreferredQuality.Auto, { removed = true }, { removed }, { true },
                NoOpDownloadBandwidthLimiter,
            ).download()
        }
        assertFalse(root.walk().any { it.isFile })
    }

    @Test
    fun remuxOutputCannotOverwriteEitherInputThroughAnAlias() = withStorage { root, _ ->
        val picture = File(root, "picture.mp4").apply { writeText("picture") }
        val audio = File(root, "audio.m4a").apply { writeText("audio") }
        for (input in listOf(picture, audio)) {
            val alias = File(File(root, "."), input.name)
            assertFailsWith<IllegalArgumentException> { remuxDash(picture, audio, alias, 720, null) { false } }
        }
        assertEquals("picture", picture.readText())
        assertEquals("audio", audio.readText())
    }

    @Test
    fun errorDocumentsAndEncodedResponsesNeverBecomeTrackBytes() = withStorage { root, storage ->
        for ((mime, encoding) in listOf("text/html" to "identity", "application/json" to "identity", "video/mp4" to "gzip")) {
            val requested = mutableListOf<String>()
            val http = OkHttpClient.Builder().addInterceptor { chain ->
                val request = chain.request()
                val name = request.url.pathSegments.last()
                requested += name
                val response = Response.Builder().request(request).protocol(Protocol.HTTP_1_1).message("OK").code(200)
                if (name == "main.mpd") response.body(manifest.toResponseBody())
                else response.header("Content-Encoding", encoding).body("refused".toResponseBody(mime.toMediaType()))
                response.build()
            }.build()
            assertFailsWith<IOException> {
                OfflineVideoTransfer(
                    http, storage, video, stream, PreferredQuality.P720, {}, { false }, { true }, NoOpDownloadBandwidthLimiter,
                ).download()
            }
            assertEquals(listOf("main.mpd", "init.mp4"), requested)
            assertFalse(root.walk().any { it.isFile && it.length() > 0L && it.extension != "state" })
        }
    }

    @Test
    fun requestedRangesCannotBecomeWholeFileResponses() = withStorage { root, storage ->
        val requested = mutableListOf<String?>()
        val client = client { request ->
            requested += request.header("Range")
            if (request.url.toString() == video.url) manifest.replace("sourceURL=", "range=\"0-3\" sourceURL=") else "data"
        }
        assertFailsWith<IOException> {
            OfflineVideoTransfer(
                client, storage, video, stream, PreferredQuality.Auto, {}, { false }, { true }, NoOpDownloadBandwidthLimiter,
            ).download()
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
                OfflineVideoTransfer(
                    client, storage, video, stream, PreferredQuality.Auto, {}, { false }, { true }, NoOpDownloadBandwidthLimiter,
                ).download()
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
        val cached = OfflineVideoTransfer(
            client { error("Cache hit must not request a manifest") }, storage, video, stream, PreferredQuality.P720, { progress += it.fraction },
            { false }, { true }, NoOpDownloadBandwidthLimiter,
        ).download()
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
            OfflineVideoTransfer(
                client, storage, video, stream, PreferredQuality.P720, {}, { false }, { true }, NoOpDownloadBandwidthLimiter,
            ).download()
        }
        assertEquals("init", root.walk().single { it.extension == "part" }.readText())
        short = false
        val target = OfflineVideoTransfer(
            client, storage, video, stream, PreferredQuality.P720, {}, { false }, { true }, NoOpDownloadBandwidthLimiter,
        ) { picture, audio, output, _, _, _ ->
            assertEquals("initabcd", picture.readText())
            assertEquals(null, audio)
            output.writeBytes(ByteArray(MIN_COMPLETED_VIDEO_BYTES.toInt()))
        }.download()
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
            OfflineVideoTransfer(
                interrupted, storage, video, stream, PreferredQuality.Auto,
                { if (it.downloadedBytes > 512 * 1024) paused = true },
                { paused }, { false }, NoOpDownloadBandwidthLimiter,
            ).download()
        }
        assertEquals("old-init", root.walk().single { it.extension == "part" }.readText())
        val requested = mutableListOf<String>()
        val changed = client { request ->
            val name = request.url.pathSegments.last()
            requested += name
            if (name == "main.mpd") manifest.replace("a.m4s", "new.m4s") else name
        }
        val target = OfflineVideoTransfer(
            changed, storage, video, stream, PreferredQuality.Auto, {}, { false }, { true }, NoOpDownloadBandwidthLimiter,
        ) { picture, _, output, _, _, _ ->
            assertEquals("init.mp4new.m4sb.m4s", picture.readText())
            output.writeBytes(ByteArray(MIN_COMPLETED_VIDEO_BYTES.toInt()))
        }.download()
        assertEquals(listOf("main.mpd", "init.mp4", "new.m4s", "b.m4s", "audio.m4a"), requested)
        assertEquals(listOf(target), root.walk().filter { it.isFile }.toList())
    }

    @Test
    fun interruptedRemuxCannotPublishAnOldOutputFile() = withStorage { root, storage ->
        val target = storage.targetFile(video, "mp4", "720p")
        File(target.parentFile, target.name + ".mux.part").writeBytes(ByteArray(MIN_COMPLETED_VIDEO_BYTES.toInt()))
        val client = client { request -> if (request.url.toString() == video.url) manifest else "bytes" }
        assertFailsWith<IOException> {
            OfflineVideoTransfer(
                client, storage, video, stream, PreferredQuality.Auto, {}, { false }, { true }, NoOpDownloadBandwidthLimiter,
            ) { _, _, output, _, _, _ -> assertFalse(output.exists()) }.download()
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
