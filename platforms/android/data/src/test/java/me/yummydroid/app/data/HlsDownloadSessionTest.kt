package me.yummydroid.app.data

import java.io.File
import java.io.IOException
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer

internal fun testAllohaHlsStream(url: String): ResolvedVideoStream {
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

class HlsDownloadSessionTest {
    private fun playlist(prefix: String) = buildString {
        appendLine("#EXTM3U")
        appendLine("#EXT-X-MAP:URI=\"$prefix/init.mp4\"")
        for (index in 1..20) appendLine("#EXTINF:4,\n$prefix/$index.m4s")
        appendLine("#EXT-X-ENDLIST")
    }

    @Test
    fun allohaResumeSurvivesASecondRefusalDuringVerification() = withTarget { target ->
        MockWebServer().use { server ->
            val client = defaultVideoDownloadClient().newBuilder().addInterceptor { chain ->
                val request = chain.request()
                assertEquals("cdn.test", request.url.host)
                val local = request.newBuilder().url(server.url(request.url.encodedPath)).build()
                chain.proceed(local).newBuilder().request(request).build()
            }.build()
            val stream = testAllohaHlsStream("https://cdn.test/master.m3u8")
            val limiter = NoOpDownloadBandwidthLimiter
            fun attempt() = runBlocking {
                val resolved = client.resolveHlsDownloadPlan(stream, PreferredQuality.Auto)
                assertTrue(resolved.renewal != null)
                val session = HlsDownloadSession(target, resolved.plan, "1080p", "Voice")
                session.prepareResume(resolved.renewal, client, stream, limiter)
                client.writeHlsDownload(session, stream, {}, { false }, limiter)
                session.complete()
            }
            fun payload(data: String) = server.enqueue(MockResponse().setBody(data))
            payload(playlist("private-1"))
            payload("init")
            for (i in 1..13) payload("fragment-$i")
            server.enqueue(MockResponse().setResponseCode(403))
            assertFailsWith<IOException> { attempt() }
            val prefix = "init" + (1..13).joinToString("") { "fragment-$it" }
            val temp = target.partFile()
            assertEquals(prefix, temp.readText())
            val saved = temp.hlsStateFile().readText()
            assertFalse(saved.contains("private"))
            payload(playlist("missing-info"))
            runBlocking {
                val incomplete = stream.copy(sessionDescriptor = null)
                val refreshed = client.resolveHlsDownloadPlan(incomplete, PreferredQuality.Auto)
                assertTrue(refreshed.renewal == null)
                val session = HlsDownloadSession(target, refreshed.plan, "1080p", "Voice")
                assertFailsWith<IOException> { session.prepareResume(refreshed.renewal, client, incomplete, limiter) }
            }
            assertEquals(prefix, temp.readText())
            assertEquals(saved, temp.hlsStateFile().readText())
            payload(playlist("private-2"))
            payload("init")
            server.enqueue(MockResponse().setResponseCode(403))
            assertFailsWith<IOException> { attempt() }
            assertEquals(prefix, temp.readText())
            assertEquals(saved, temp.hlsStateFile().readText())
            payload(playlist("private-3"))
            payload("init")
            payload("fragment-1")
            payload("fragment-13")
            for (i in 14..20) payload("fragment-$i")
            attempt()
            val requests = List(server.requestCount) { server.takeRequest().path }
            assertEquals(listOf("/master.m3u8", "/private-3/init.mp4", "/private-3/1.m4s", "/private-3/13.m4s") +
                (14..20).map { "/private-3/$it.m4s" }, requests.takeLast(11))
            assertEquals(prefix + (14..20).joinToString("") { "fragment-$it" }, target.readText())
            assertFalse(temp.hlsStateFile().exists())
        }
    }

    private val plan = HlsSingleFilePlan(
        mediaSequence = 0, initUrl = "https://example.test/init", outputExtension = "mp4", variantBandwidth = 0,
        segments = (0..2).map { HlsMediaSegment("https://example.test/$it", null, 6.0) },
    )

    private fun withTarget(action: (File) -> Unit) {
        val root = Files.createTempDirectory("hls-checkpoint").toFile()
        try { action(File(root, "episode.mp4")) } finally { root.deleteRecursively() }
    }

    private fun HlsDownloadSession.write(vararg chunks: String) = runBlocking {
        var next = 0
        val stop = IOException("Simulated interruption")
        try {
            writeRemaining {
                val chunk = chunks.getOrNull(next++) ?: throw stop
                temp.appendText(chunk)
                chunk.length
            }
        } catch (failure: IOException) {
            if (failure !== stop) throw failure
        }
    }

    private fun checkpoint(target: File): HlsDownloadSession {
        val session = HlsDownloadSession(target, plan, "720p", "Voice")
        session.prepareResume()
        session.write("init", "segment")
        return session
    }

    @Test
    fun singleHlsKeepsAnOlderDirectTransferUntilItPublishes() = withTarget { file ->
        MockWebServer().use { server ->
            val storage = OfflineAnimeStorage(file.parentFile!!)
            val video = VideoVariant(
                id = 12, animeId = 23, player = "test", dubbing = "voice", episode = "1",
                url = server.url("/media.m3u8").toString(), index = 0, durationSeconds = 12, views = 0,
            )
            val stream = ResolvedVideoStream(video.url, "application/x-mpegURL", emptyMap(), selectedVideoHeight = 720)
            val target = storage.targetFile(video, "mp4", "720p")
            val legacy = target.partFile().apply { writeText("direct media") }
            val identity = File(legacy.parentFile, "${legacy.name}.identity").apply { writeText("direct identity") }
            val playlist = """
                #EXTM3U
                #EXT-X-MAP:URI="init.mp4"
                #EXTINF:12,
                segment.m4s
                #EXT-X-ENDLIST
            """.trimIndent()
            val client = defaultVideoDownloadClient()
            fun attempt() = runBlocking {
                OfflineVideoTransfer(
                    client, storage, video, stream, PreferredQuality.P720, {}, { false }, { false }, NoOpDownloadBandwidthLimiter,
                ).download()
            }
            server.enqueue(MockResponse().setBody(playlist))
            server.enqueue(MockResponse().setBody("init"))
            server.enqueue(MockResponse().setResponseCode(503))
            assertFailsWith<TransientDownloadFailure> { attempt() }
            assertEquals("direct media", legacy.readText())
            assertEquals("direct identity", identity.readText())
            assertFalse(target.exists())
            server.enqueue(MockResponse().setBody(playlist))
            server.enqueue(MockResponse().setBody("segment"))
            assertEquals(target, attempt())
            assertEquals("initsegment", target.readText())
            assertFalse(legacy.exists())
            assertFalse(identity.exists())
            assertEquals(
                listOf("/media.m3u8", "/init.mp4", "/segment.m4s", "/media.m3u8", "/segment.m4s"),
                List(server.requestCount) { server.takeRequest().path },
            )
        }
    }

    @Test
    fun initializationOnlyResumesWithoutRequestingItAgain() = withTarget { target ->
        HlsDownloadSession(target, plan, "720p", "Voice").apply {
            prepareResume()
            write("init")
        }
        val resumed = HlsDownloadSession(target, plan, "", "")
        resumed.prepareResume()
        assertEquals(0, resumed.nextSegmentIndex)
        assertEquals(null, resumed.pendingInitUrl())
        assertFailsWith<IOException> { resumed.complete() }
        assertFalse(target.exists())
        resumed.write("a", "b", "c")
        resumed.complete()
        assertEquals("initabc", target.readText())
    }

    @Test
    fun resumeTruncatesUncommittedTailAndRetainsCompletedSegments() = withTarget { target ->
        checkpoint(target).temp.appendText("uncommitted partial segment")
        val resumed = HlsDownloadSession(target, plan, "720p", "Voice")
        resumed.prepareResume()
        assertEquals("initsegment", resumed.temp.readText())
        assertEquals(1, resumed.nextSegmentIndex)
        assertEquals(null, resumed.pendingInitUrl())
        resumed.write("second")
        assertFailsWith<IOException> { resumed.complete() }
        assertFalse(target.exists())
        resumed.write("third")
        resumed.complete()
        assertEquals("initsegmentsecondthird", target.readText())
        assertFalse(resumed.temp.hlsStateFile().exists())
    }

    @Test
    fun shrinkingAfterCheckpointValidationDoesNotPadThePartial() = withTarget { target ->
        val partial = checkpoint(target).temp
        val shrinking = object : File(partial.path) {
            override fun length(): Long {
                val before = super.length()
                partial.writeText("init")
                return before
            }
        }
        val resumed = HlsDownloadSession(target, plan, "", "", temp = shrinking)
        assertFailsWith<IOException> { resumed.prepareResume() }
        assertEquals("init", partial.readText())
        assertTrue(partial.hlsStateFile().isFile)
    }

    @Test
    fun longPlainPlaylistSignatureStillRestoresTheCommittedSegment() = withTarget { target ->
        val url = "https://example.test/segment?token=" + "a".repeat(4096)
        val single = plan.copy(initUrl = null, segments = listOf(HlsMediaSegment(url, null, 6.0)))
        val temp = target.partFile()
        temp.writeText("one")
        temp.hlsStateFile().writeText("0||mp4|0|$url@6.0@@@\ntrue\n1\n3")
        val resumed = HlsDownloadSession(target, single, "", "")
        resumed.prepareResume()
        assertEquals(1, resumed.nextSegmentIndex)
        assertEquals("one", temp.readText())
    }

    @Test
    fun missingOrTruncatedPayloadRestartsInsteadOfSkippingSegments() = withTarget { target ->
        val truncated = checkpoint(target)
        truncated.temp.writeText("init")
        assertRestarted(target, "truncated payload")

        val missing = checkpoint(target)
        assertTrue(missing.temp.delete())
        assertRestarted(target, "missing payload")
    }

    @Test fun legacyCheckpointWithoutByteCountRestarts() = rejectLegacyCheckpoint("true\n1")
    @Test fun negativeLegacySegmentIndexRestarts() = rejectLegacyCheckpoint("true\n-1\n11")
    @Test fun legacySegmentPastThePlaylistRestarts() = rejectLegacyCheckpoint("true\n99\n11")
    @Test fun legacyMediaWithoutInitializationRestarts() = rejectLegacyCheckpoint("false\n1\n11")
    @Test fun negativeLegacyByteCountRestarts() = rejectLegacyCheckpoint("true\n1\n-1")
    @Test fun emptyLegacyInitializationRestarts() = rejectLegacyCheckpoint("true\n0\n0")
    @Test fun strayLegacyBytesBeforeInitializationRestart() = rejectLegacyCheckpoint("false\n0\n11")
    @Test fun legacyByteCountPastThePayloadRestarts() = rejectLegacyCheckpoint("true\n1\n12")

    private fun rejectLegacyCheckpoint(state: String) = withTarget { target ->
        val payload = target.partFile()
        val checkpoint = payload.hlsStateFile()
        payload.writeText("initsegment")
        checkpoint.writeText("${plan.signature()}\n$state")
        assertRestarted(target, state)
        assertFalse(checkpoint.exists(), "A rejected checkpoint must not survive the next restart")
        assertRestarted(target, "reopened after rejecting $state")
    }

    private fun assertRestarted(target: File, reason: String) {
        val resumed = HlsDownloadSession(target, plan, "720p", "Voice")
        resumed.prepareResume()
        assertEquals(0, resumed.nextSegmentIndex, reason)
        assertEquals(plan.initUrl, resumed.pendingInitUrl(), reason)
        assertEquals(0L, resumed.temp.length(), reason)
    }

    @Test
    fun failedPublicationKeepsCheckpointForRetry() = withTarget { target ->
        val session = checkpoint(target)
        session.write("second", "third")
        target.mkdirs()
        File(target, "block-replacement").writeText("occupied")
        assertFailsWith<IOException> { session.complete() }
        assertTrue(session.temp.hlsStateFile().exists())
        assertEquals("initsegmentsecondthird", session.temp.readText())
    }

    @Test
    fun legacyCheckpointResumesAndNewWritesExcludeSignedUrls() = withTarget { target ->
        val url = "https://example.test/segment?token=private"
        val single = plan.copy(initUrl = null, segments = listOf(HlsMediaSegment(url, null, 6.0)))
        val temp = target.partFile()
        temp.writeText("one")
        temp.hlsStateFile().writeText("0||mp4|0|$url@6.0@@@\ntrue\n1\n3")
        val resumed = HlsDownloadSession(target, single, "", "")
        resumed.prepareResume()
        assertEquals(1, resumed.nextSegmentIndex)
        val large = single.copy(segments = List(1_000) { single.segments.first().copy(url = "$url&part=$it") })
        val session = HlsDownloadSession(target, large, "", "")
        session.prepareResume()
        assertEquals(0, session.nextSegmentIndex)
        session.write("one")
        assertEquals(80L, temp.hlsStateFile().length())
        assertFalse(temp.hlsStateFile().readText().contains("token"))
    }

    @Test
    fun redirectedPlaylistsDownloadOnlyTheRequestedInitializationAndMediaRanges() = withTarget { target ->
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setResponseCode(302).setHeader("Location", "/master/index.m3u8"))
            server.enqueue(MockResponse().setBody("#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=500\nvariant.m3u8"))
            server.enqueue(MockResponse().setResponseCode(302).setHeader("Location", "/media/index.m3u8"))
            server.enqueue(MockResponse().setBody("""
                #EXTM3U
                #EXT-X-MAP:URI="video.mp4",BYTERANGE="2@0"
                #EXT-X-BYTERANGE:3@2
                video.mp4
                #EXT-X-BYTERANGE:2
                video.mp4
                #EXT-X-ENDLIST
            """.trimIndent()))
            val parts = mapOf("0-1" to "ab", "2-4" to "cde", "5-6" to "fg")
            parts.forEach { (range, payload) ->
                server.enqueue(MockResponse().setResponseCode(206)
                    .setHeader("Content-Range", "bytes $range/7").setBody(payload))
            }
            val stream = ResolvedVideoStream(server.url("/entry").toString(), null, emptyMap())
            val client = defaultVideoDownloadClient()
            runBlocking {
                val resolved = client.resolveHlsDownloadPlan(stream, PreferredQuality.Auto)
                val session = HlsDownloadSession(target, resolved.plan, "", "")
                session.prepareResume()
                client.writeHlsDownload(session, stream, {}, { false }, NoOpDownloadBandwidthLimiter)
                session.complete()
            }
            assertEquals("abcdefg", target.readText())
            assertEquals(7, server.requestCount)
            assertEquals(listOf("/entry", "/master/index.m3u8", "/master/variant.m3u8", "/media/index.m3u8"),
                List(4) { server.takeRequest().path })
            parts.keys.forEach { range ->
                val request = server.takeRequest()
                assertEquals("/media/video.mp4", request.path)
                assertEquals("bytes=$range", request.getHeader("Range"))
            }
        }
    }

    @Test
    fun redirectedPlaylistsDoNotForwardCredentialsToAnotherOriginOrItsChildren() = withTarget { target ->
        MockWebServer().use { origin ->
            MockWebServer().use { cdn ->
                origin.enqueue(MockResponse().setResponseCode(302).setHeader("Location", cdn.url("/media/index.m3u8")))
                cdn.enqueue(MockResponse().setBody("#EXTM3U\n#EXTINF:5,\npart.ts\n#EXT-X-ENDLIST"))
                cdn.enqueue(MockResponse().setBody("video"))
                val stream = ResolvedVideoStream(
                    origin.url("/entry").toString(), null,
                    mapOf("Authorization" to "Bearer test", "Cookie" to "test=1", "User-Agent" to "TestPlayer"),
                )
                val client = defaultVideoDownloadClient()
                runBlocking {
                    val plan = client.resolveHlsDownloadPlan(stream, PreferredQuality.Auto).plan
                    val session = HlsDownloadSession(target, plan, "", "")
                    session.prepareResume()
                    client.writeHlsDownload(session, stream, {}, { false }, NoOpDownloadBandwidthLimiter)
                    session.complete()
                }
                val initial = origin.takeRequest()
                assertEquals("Bearer test", initial.getHeader("Authorization"))
                assertEquals("test=1", initial.getHeader("Cookie"))
                assertEquals(2, cdn.requestCount)
                repeat(2) {
                    val request = cdn.takeRequest()
                    assertEquals(null, request.getHeader("Cookie"))
                    assertEquals(null, request.getHeader("Authorization"))
                    assertEquals("TestPlayer", request.getHeader("User-Agent"))
                }
            }
        }
    }

    @Test
    fun temporarySegmentFailureReturnsToTheSchedulerAfterOneRequest() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setResponseCode(503))
            server.enqueue(MockResponse().setBody("next attempt"))
            val stream = ResolvedVideoStream(server.url("/segment").toString(), null, emptyMap())
            assertFailsWith<TransientDownloadFailure> {
                defaultVideoDownloadClient().downloadUrlBytes(stream.url, stream, NoOpDownloadBandwidthLimiter)
            }
            assertEquals(1, server.requestCount)
        }
    }

    @Test
    fun rangeRequestsRejectIgnoredMismatchedAndOversizedResponses() = runBlocking {
        MockWebServer().use { server ->
            val client = defaultVideoDownloadClient()
            for (response in listOf(
                MockResponse().setBody("abcde"),
                MockResponse().setResponseCode(206).setBody("bc"),
                MockResponse().setResponseCode(206).setHeader("Content-Range", "bytes 0-1/5").setBody("ab"),
                MockResponse().setResponseCode(206).setHeader("Content-Range", "bytes 1-2/5").setChunkedBody("bcd", 1),
            )) {
                server.enqueue(response)
                assertFailsWith<IOException> {
                    val stream = ResolvedVideoStream(server.url("/video").toString(), null, emptyMap())
                    client.downloadUrlBytes(stream.url, stream, NoOpDownloadBandwidthLimiter, 1L..2L)
                }
            }
            assertEquals(4, server.requestCount)
        }
    }

    @Test
    fun encryptionIvChangesInvalidateCheckpointIdentity() {
        val first = plan.copy(segments = listOf(plan.segments[0].copy(
            encryption = HlsEncryption("AES-128", "https://example.test/key", byteArrayOf(1)),
        )))
        val second = first.copy(segments = listOf(first.segments[0].copy(
            encryption = first.segments[0].encryption!!.copy(iv = byteArrayOf(2)),
        )))
        assertNotEquals(first.signature(), second.signature())
    }
}
