package me.yummydroid.app.data

import java.io.File
import java.io.IOException
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.Buffer
import org.junit.Rule
import org.junit.rules.TemporaryFolder

class DirectDownloadIdentityTest {
    @get:Rule val folder = TemporaryFolder()
    private val client = OkHttpClient()
    private val limiter = object : DownloadBandwidthLimiter {
        override suspend fun throttle(bytes: Long) = Unit
    }
    private val mp4 = byteArrayOf(0, 0, 0, 16) + "ftypisom".encodeToByteArray() + ByteArray(4) +
        byteArrayOf(0, 0, 0, 16) + "mdat".encodeToByteArray() + ByteArray(8)
    private val replacement = mp4.copyOf().apply { this[lastIndex] = 9 }
    private val tail = byteArrayOf(0, 0, 0, 8) + "free".encodeToByteArray()

    @Test fun truncatedIdentityRestartsDirectTransferAndCompletedVideoIsReusedOffline() = runBlocking {
        val video = VideoVariant(
            id = 12, animeId = 23, player = "test", dubbing = "Studio", episode = "1",
            url = "https://cdn.example/video.mp4", index = 0, durationSeconds = 12, views = 0,
        )
        val source = ResolvedVideoStream(video.url, "video/mp4", emptyMap(), selectedVideoHeight = 720)
        val storage = OfflineAnimeStorage(folder.newFolder())
        val target = storage.targetFile(video, "mp4", "720p")
        val previous = DirectDownloadSession(target, "720p", "Studio")
        previous.temp.writeBytes(mp4)
        identity(previous).writeText("request\netag")
        val requests = mutableListOf<Request>()
        val offline = client.newBuilder().addInterceptor { chain ->
            val request = chain.request()
            requests += request
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body(replacement.toResponseBody()).build()
        }.build()
        val progress = mutableListOf<DownloadProgressInfo>()
        val transfer = OfflineVideoTransfer(
            offline, storage, video, source, PreferredQuality.P720, { progress += it }, { false }, { false }, limiter,
        )
        val bytes = replacement.size.toLong()
        val completed = DownloadProgressInfo(1f, bytes, bytes, 0L, "720p", "Studio")
        assertEquals(target, transfer.download())
        assertNull(requests.single().header("Range"))
        assertContentEquals(replacement, target.readBytes())
        assertEquals(completed, progress.last())
        assertFalse(identity(previous).exists())
        assertFalse(previous.temp.exists())

        progress.clear()
        assertEquals(target, transfer.download())
        assertEquals(1, requests.size)
        assertEquals(listOf(completed), progress)
    }

    @Test fun directRuntimeDoesNotRetryInsideTheQueuePermit() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setResponseCode(503))
            server.enqueue(MockResponse().setBody(Buffer().write(mp4)))
            val target = session().target
            assertFailsWith<TransientDownloadFailure> {
                defaultVideoDownloadClient().downloadDirectVideoRuntime(
                    target, stream(server), "", "", {}, { false }, { true }, limiter,
                )
            }
            assertEquals(1, server.requestCount)
            assertFalse(target.exists())
        }
    }

    @Test fun pauseKeepsTheDirectCheckpointAndRemovalDiscardsBothFilesBeforeAnyRequest() = runBlocking {
        val session = session()
        val source = ResolvedVideoStream("https://cdn.example/video.mp4", "video/mp4", emptyMap())
        session.temp.writeBytes(mp4)
        identity(session).writeText("request\netag\nresource\n32")
        val offline = OkHttpClient.Builder().addInterceptor { error("Cancelled transfer requested media") }.build()
        suspend fun cancel(discard: Boolean) {
            assertFailsWith<IllegalStateException> {
                offline.downloadDirectVideoRuntime(session.target, source, "", "", {}, { true }, { discard }, limiter)
            }
        }
        cancel(discard = false)
        assertContentEquals(mp4, session.temp.readBytes())
        assertTrue(identity(session).isFile)
        cancel(discard = true)
        assertFalse(session.temp.exists())
        assertFalse(identity(session).exists())
        assertFalse(session.target.exists())
    }

    @Test fun largeHtmlIsNeverPublishedEvenWhenServedAsVideo() = runBlocking {
        MockWebServer().use { server ->
            val session = session()
            val html = "<!doctype html><html>" + "x".repeat(300 * 1024)
            for (mime in listOf("video/mp4", "text/html", "application/octet-stream")) {
                server.enqueue(MockResponse().setBody(html).setHeader("Content-Type", mime).setHeader("ETag", "\"v1\""))
                assertFailsWith<InvalidDirectTransfer> { attempt(session, stream(server)) }
                assertFalse(session.target.exists())
                assertFalse(session.temp.exists())
                assertFalse(identity(session).exists())
            }
        }
    }

    @Test fun sameResourceResumesWithIfRangeAndRemovesIdentity() = runBlocking {
        MockWebServer().use { server ->
            val session = session()
            val stream = stream(server)
            interrupt(server, session, stream)
            server.enqueue(partial("\"v1\""))
            attempt(session, stream)
            val request = server.takeRequest()
            assertEquals("bytes=${mp4.size}-", request.getHeader("Range"))
            assertEquals("\"v1\"", request.getHeader("If-Range"))
            assertContentEquals(mp4 + tail, session.target.readBytes())
            assertFalse(identity(session).exists())
        }
    }

    @Test fun failedDirectAttemptLeavesLegacyHlsCheckpointUntilSuccessfulPublication() = runBlocking {
        MockWebServer().use { server ->
            val target = session().target
            val legacy = target.partFile().apply { writeText("previous HLS media") }
            val state = legacy.hlsStateFile().apply { writeText("previous HLS state") }
            val session = DirectDownloadSession(target, "", "")
            val stream = stream(server)
            interrupt(server, session, stream)
            assertEquals("previous HLS media", legacy.readText())
            assertEquals("previous HLS state", state.readText())
            server.enqueue(partial("\"v1\""))
            attempt(DirectDownloadSession(target, "", ""), stream)
            assertEquals("bytes=${mp4.size}-", server.takeRequest().getHeader("Range"))
            assertContentEquals(mp4 + tail, target.readBytes())
            assertFalse(legacy.exists())
            assertFalse(state.exists())
        }
    }

    @Test fun changedUrlOrHeadersRestartsWithoutRange() = runBlocking {
        for (changeHeaders in listOf(false, true)) {
            MockWebServer().use { server ->
                val session = session()
                val original = stream(server)
                interrupt(server, session, original)
                assertFalse(identity(session).readText().contains("secret"))
                val changed = if (changeHeaders) original.copy(headers = mapOf("Authorization" to "new-secret"))
                    else original.copy(url = server.url("/new.mp4").toString())
                server.enqueue(MockResponse().setBody(Buffer().write(replacement)).setHeader("ETag", "\"v2\""))
                attempt(session, changed)
                assertNull(server.takeRequest().getHeader("Range"))
                assertContentEquals(replacement, session.target.readBytes())
            }
        }
    }

    @Test fun changedOrMissingValidatorRejectsPartialAndStale416() = runBlocking {
        for (code in listOf(206, 416)) for (etag in listOf("\"v2\"", "W/\"v1\"", null)) {
            MockWebServer().use { server ->
                val session = session()
                val stream = stream(server)
                interrupt(server, session, stream)
                val response = if (code == 206) partial(etag) else MockResponse()
                    .setResponseCode(416).setHeader("Content-Range", "bytes */${mp4.size}")
                    .apply { etag?.let { setHeader("ETag", it) } }
                server.enqueue(response)
                expectFailure { attempt(session, stream) }
                server.takeRequest()
                assertFalse(session.target.exists())
                assertFalse(session.temp.exists())
                assertFalse(identity(session).exists())
                server.enqueue(MockResponse().setBody(Buffer().write(replacement)))
                attempt(session, stream)
                assertNull(server.takeRequest().getHeader("Range"))
                assertContentEquals(replacement, session.target.readBytes())
            }
        }
    }

    @Test fun fullResponseToIfRangeReplacesPartial() = runBlocking {
        MockWebServer().use { server ->
            val session = session()
            val stream = stream(server)
            interrupt(server, session, stream)
            server.enqueue(MockResponse().setBody(Buffer().write(replacement)).setHeader("ETag", "\"v2\""))
            attempt(session, stream)
            assertEquals("\"v1\"", server.takeRequest().getHeader("If-Range"))
            assertContentEquals(replacement, session.target.readBytes())
        }
    }

    @Test fun legacyThreeLineIdentityStillResumes() = runBlocking {
        MockWebServer().use { server ->
            val session = session()
            val stream = stream(server)
            interrupt(server, session, stream)
            val saved = identity(session)
            saved.writeText(saved.readLines().take(3).joinToString("\n"))
            server.enqueue(partial("\"v1\""))
            attempt(session, stream)
            assertEquals("bytes=${mp4.size}-", server.takeRequest().getHeader("Range"))
            assertContentEquals(mp4 + tail, session.target.readBytes())
        }
    }

    @Test fun aKnownTotalCannotBeShortenedByA416() = runBlocking {
        MockWebServer().use { server ->
            val session = session()
            val stream = stream(server)
            server.enqueue(MockResponse().setBody(Buffer().write(mp4 + tail)).setHeader("ETag", "\"v1\""))
            expectFailure {
                client.downloadDirectVideoAttempt(session, stream, { throw IOException("Interrupted") }, { false }, limiter)
            }
            server.takeRequest()
            session.temp.writeBytes(mp4)
            server.enqueue(MockResponse().setResponseCode(416)
                .setHeader("Content-Range", "bytes */${mp4.size}").setHeader("ETag", "\"v1\""))
            expectFailure { attempt(session, stream) }
            assertEquals("bytes=${mp4.size}-", server.takeRequest().getHeader("Range"))
            assertFalse(session.target.exists())
            assertFalse(session.temp.exists())
            assertFalse(identity(session).exists())
        }
    }

    @Test fun matchingValidatorAllowsAlreadyComplete416() = runBlocking {
        MockWebServer().use { server ->
            val session = session()
            val stream = stream(server)
            interrupt(server, session, stream)
            server.enqueue(MockResponse().setResponseCode(416)
                .setHeader("Content-Range", "bytes */${mp4.size}").setHeader("ETag", "\"v1\""))
            attempt(session, stream)
            assertContentEquals(mp4, session.target.readBytes())
            assertFalse(identity(session).exists())
        }
    }

    @Test fun changedRedirectDestinationRejectsSameEtag() = runBlocking {
        MockWebServer().use { server ->
            val session = session()
            val stream = stream(server)
            interrupt(server, session, stream)
            server.enqueue(MockResponse().setResponseCode(302).setHeader("Location", "/different.mp4"))
            server.enqueue(partial("\"v1\""))
            expectFailure { attempt(session, stream) }
            assertFalse(session.target.exists())
            assertFalse(session.temp.exists())
        }
    }

    @Test fun missingIdentityOrWeakEtagRestartsPartial() = runBlocking {
        for (etag in listOf(null, "W/\"v1\"")) {
            MockWebServer().use { server ->
                val session = session()
                val stream = stream(server)
                interrupt(server, session, stream, etag)
                server.enqueue(MockResponse().setBody(Buffer().write(replacement)))
                attempt(session, stream)
                assertNull(server.takeRequest().getHeader("Range"))
                assertContentEquals(replacement, session.target.readBytes())
            }
        }
    }

    @Test fun invalidSavedHeaderRestartsInsteadOfAppendingToAnErrorPage() = runBlocking {
        MockWebServer().use { server ->
            val session = session()
            val stream = stream(server)
            interrupt(server, session, stream)
            session.temp.writeText("<html>login required</html>".padEnd(mp4.size))
            server.enqueue(MockResponse().setBody(Buffer().write(replacement)))
            attempt(session, stream)
            assertNull(server.takeRequest().getHeader("Range"))
            assertContentEquals(replacement, session.target.readBytes())
            assertFalse(identity(session).exists())
        }
    }

    private fun session() = DirectDownloadSession(File(folder.newFolder(), "video.mp4"), "", "")
    private fun stream(server: MockWebServer) = ResolvedVideoStream(
        server.url("/video.mp4").toString(), "video/mp4", mapOf("Authorization" to "secret"),
    )
    private fun identity(session: DirectDownloadSession) = File(session.temp.parentFile, "${session.temp.name}.identity")
    private fun partial(etag: String?) = MockResponse().setResponseCode(206)
        .setHeader("Content-Range", "bytes ${mp4.size}-${mp4.size + tail.lastIndex}/${mp4.size + tail.size}")
        .setBody(Buffer().write(tail))
        .apply { etag?.let { setHeader("ETag", it) } }

    private suspend fun attempt(session: DirectDownloadSession, stream: ResolvedVideoStream) {
        client.downloadDirectVideoAttempt(session, stream, {}, { false }, limiter)
    }

    private suspend fun interrupt(
        server: MockWebServer, session: DirectDownloadSession, stream: ResolvedVideoStream, etag: String? = "\"v1\"",
    ) {
        server.enqueue(MockResponse().setChunkedBody(Buffer().write(mp4), mp4.size).apply { etag?.let { setHeader("ETag", it) } })
        expectFailure {
            client.downloadDirectVideoAttempt(session, stream, { progress ->
                if (progress.downloadedBytes == mp4.size.toLong()) throw IOException("Interrupted")
            }, { false }, limiter)
        }
        server.takeRequest()
        assertContentEquals(mp4, session.temp.readBytes())
    }

    private suspend fun expectFailure(block: suspend () -> Unit) {
        var failed = false
        try { block() } catch (_: IOException) { failed = true }
        assertTrue(failed, "Expected failed download")
    }
}
