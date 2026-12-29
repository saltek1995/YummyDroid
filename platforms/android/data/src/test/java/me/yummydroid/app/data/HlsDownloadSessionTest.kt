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
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer

class HlsDownloadSessionTest {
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
    fun missingOrTruncatedPayloadRestartsInsteadOfSkippingSegments() {
        for (missing in listOf(false, true)) withTarget { target ->
            val initial = checkpoint(target)
            if (missing) assertTrue(initial.temp.delete()) else initial.temp.writeText("init")
            val resumed = HlsDownloadSession(target, plan, "720p", "Voice")
            resumed.prepareResume()
            assertEquals(0, resumed.nextSegmentIndex)
            assertEquals(plan.initUrl, resumed.pendingInitUrl())
            assertEquals(0L, resumed.temp.length())
        }
    }

    @Test
    fun legacyInvalidAndOutOfRangeCheckpointsRestartSafely() {
        for (state in listOf("true\n1", "true\n-1\n11", "true\n99\n11", "false\n1\n11", "true\n1\n-1",
            "true\n0\n0", "false\n0\n11")) {
            withTarget { target ->
                val initial = checkpoint(target)
                initial.temp.hlsStateFile().writeText("${plan.signature()}\n$state")
                val resumed = HlsDownloadSession(target, plan, "720p", "Voice")
                resumed.prepareResume()
                assertEquals(0, resumed.nextSegmentIndex, state)
                assertEquals(plan.initUrl, resumed.pendingInitUrl(), state)
                assertEquals(0L, resumed.temp.length(), state)
            }
        }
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
            """.trimIndent()))
            val parts = mapOf("0-1" to "ab", "2-4" to "cde", "5-6" to "fg")
            parts.forEach { (range, payload) ->
                server.enqueue(MockResponse().setResponseCode(206)
                    .setHeader("Content-Range", "bytes $range/7").setBody(payload))
            }
            val stream = ResolvedVideoStream(server.url("/entry").toString(), null, emptyMap())
            val repository = YummyAnimeRepository()
            runBlocking {
                val resolved = repository.resolveHlsDownloadPlan(stream, PreferredQuality.Auto)
                val session = HlsDownloadSession(target, resolved.plan, "", "")
                session.prepareResume()
                repository.writeHlsDownload(session, stream, {}, { false }, NoOpDownloadBandwidthLimiter)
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
                cdn.enqueue(MockResponse().setBody("#EXTM3U\n#EXTINF:5,\npart.ts"))
                cdn.enqueue(MockResponse().setBody("video"))
                val stream = ResolvedVideoStream(
                    origin.url("/entry").toString(), null,
                    mapOf("Authorization" to "Bearer test", "Cookie" to "test=1", "User-Agent" to "TestPlayer"),
                )
                val repository = YummyAnimeRepository()
                runBlocking {
                    val plan = repository.resolveHlsDownloadPlan(stream, PreferredQuality.Auto).plan
                    val session = HlsDownloadSession(target, plan, "", "")
                    session.prepareResume()
                    repository.writeHlsDownload(session, stream, {}, { false }, NoOpDownloadBandwidthLimiter)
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
                YummyAnimeRepository().downloadUrlBytes(stream.url, stream, NoOpDownloadBandwidthLimiter)
            }
            assertEquals(1, server.requestCount)
        }
    }

    @Test
    fun rangeRequestsRejectIgnoredMismatchedAndOversizedResponses() = runBlocking {
        MockWebServer().use { server ->
            val repository = YummyAnimeRepository()
            for (response in listOf(
                MockResponse().setBody("abcde"),
                MockResponse().setResponseCode(206).setBody("bc"),
                MockResponse().setResponseCode(206).setHeader("Content-Range", "bytes 0-1/5").setBody("ab"),
                MockResponse().setResponseCode(206).setHeader("Content-Range", "bytes 1-2/5").setChunkedBody("bcd", 1),
            )) {
                server.enqueue(response)
                assertFailsWith<IOException> {
                    val stream = ResolvedVideoStream(server.url("/video").toString(), null, emptyMap())
                    repository.downloadUrlBytes(stream.url, stream, NoOpDownloadBandwidthLimiter, 1L..2L)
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
