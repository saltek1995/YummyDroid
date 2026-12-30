package me.yummydroid.app.data

import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer

class MediaDownloadRequestsTest {
    private class RotatingSession(private val allowed: Set<Int>) : PlaybackSessionDescriptor, PlaybackRuntimeSession {
        var opens = 0
        var closes = 0
        val requests = mutableListOf<String>()

        override fun open(client: OkHttpClient): PlaybackRuntimeSession = apply { opens++ }
        override fun permitsMediaOrigin(url: HttpUrl) = url.port in allowed
        override fun requestHeaders(url: String): Map<String, String> {
            check(opens == closes + 1)
            requests += url
            return mapOf("Accepts-Controls" to "part-${requests.size}", "Authorizations" to "Bearer live")
        }

        override fun update(state: PlaybackRuntimeState) = error("No playback progress during a download")
        override fun seek(positionMs: Long) = error("Unexpected seek")
        override fun ended() = error("A download must not mark the episode as watched")
        override fun close() { closes++ }
    }

    @Test
    fun productionTransportRejectsPrivateAndDowngradedMediaDestinations() {
        val origin = "https://cdn.test/video/movie.mp4".toHttpUrl()
        assertTrue(origin.permitsVideoRedirect("../media/movie.mp4"))
        assertTrue(origin.permitsVideoRedirect("https://media.test/episode"))
        val client = publicVideoDownloadClient()
        assertTrue(!client.followSslRedirects)
        assertTrue(client.dns.lookup("127.0.0.1").isEmpty())
        for (invalid in listOf(
            "http://cdn.test/file", "https://user:pass@cdn.test/file", "https://127.0.0.1/private",
            "https://192.168.0.1/config", "https://host.local/file", "https://localhost/file", "https://[::1]/file",
        )) {
            assertTrue(!origin.permitsVideoRedirect(invalid))
            val request = okhttp3.Request.Builder().url(invalid).build()
            assertFailsWith<IOException> { client.newCall(request).execute().close() }
        }
        assertTrue(!origin.permitsVideoRedirect(null))
        assertTrue(!origin.permitsVideoRedirect("file:///private"))
    }

    @Test
    fun transferHonoursCookieRotationAndDeletionWithoutSharingStateOrCrossingOrigins() = runBlocking {
        MockWebServer().use { origin ->
            MockWebServer().use { cdn ->
                val stream = ResolvedVideoStream(
                    origin.url("/vod/master.m3u8").toString(), "application/x-mpegURL",
                    mapOf("Cookie" to "sid=initial; lang=ru"),
                    sessionDescriptor = RotatingSession(setOf(origin.port, cdn.port)),
                    provider = PlaybackProvider.Alloha,
                )
                origin.enqueue(MockResponse().addHeader("Set-Cookie", "sid=updated; Path=/vod"))
                origin.enqueue(MockResponse().setResponseCode(302).addHeader("Location", cdn.url("/vod/part")))
                cdn.enqueue(MockResponse().addHeader("Set-Cookie", "sid=other; Path=/vod"))
                origin.enqueue(MockResponse().addHeader("Set-Cookie", "sid=; Max-Age=0; Path=/vod"))
                repeat(3) { origin.enqueue(MockResponse()) }
                val client = defaultVideoDownloadClient()
                client.withDownloadSession(stream) {
                    for (path in listOf("/vod/master.m3u8", "/vod/1", "/vod/2", "/vod/3", "/other/4")) {
                        withCancellableResponse(stream.downloadRequest(origin.url(path).toString())) { assertEquals(200, it.code) }
                    }
                }
                client.withDownloadSession(stream) {
                    withCancellableResponse(stream.downloadRequest(stream.url)) { assertEquals(200, it.code) }
                }
                assertNull(cdn.takeRequest().getHeader("Cookie"))
                val initial = "sid=initial; lang=ru"
                val updated = "sid=updated; lang=ru"
                assertEquals(listOf(initial, updated, updated, "lang=ru", initial, initial),
                    List(6) { origin.takeRequest().getHeader("Cookie") })
            }
        }
    }

    @Test
    fun downloadRefreshesCredentialsOnApprovedHopsAndNeverSendsThemToOtherHosts() = runBlocking {
        MockWebServer().use { origin ->
            MockWebServer().use { cdn ->
                MockWebServer().use { other ->
                    val session = RotatingSession(setOf(origin.port, cdn.port))
                    origin.enqueue(MockResponse().setResponseCode(302).addHeader("Location", cdn.url("/vod.m3u8")))
                    cdn.enqueue(MockResponse().setBody("#EXTM3U\n#EXTINF:8,\npart.ts\n#EXT-X-ENDLIST"))
                    cdn.enqueue(MockResponse().setResponseCode(206).setBody("abc"))
                    cdn.enqueue(MockResponse().setResponseCode(302).addHeader("Location", other.url("/other")))
                    other.enqueue(MockResponse().setBody("public"))
                    val stream = ResolvedVideoStream(
                        origin.url("/stream.m3u8").toString(), "application/x-mpegURL",
                        mapOf("Cookie" to "private", "accepts-controls" to "expired", "Authorizations" to "expired"),
                        sessionDescriptor = session,
                    )
                    val client = defaultVideoDownloadClient()
                    client.withDownloadSession(stream) {
                        val playlist = downloadMediaPlaylist(stream, PreferredQuality.Auto)
                        val part = playlist.text.toHlsSingleFilePlan(playlist.url, 200).segments.single()
                        withCancellableResponse(stream.downloadRequest(part.url, 1L..3L)) { assertEquals(206, it.code) }
                        withCancellableResponse(stream.downloadRequest(cdn.url("/next").toString())) { assertEquals(200, it.code) }
                    }
                    assertEquals(1, session.opens)
                    assertEquals(1, session.closes)
                    assertEquals(4, session.requests.size)
                    assertEquals("part-1", origin.takeRequest().getHeader("Accepts-Controls"))
                    for (n in 2..4) {
                        val request = cdn.takeRequest()
                        assertEquals(listOf("part-$n"), request.headers.values("Accepts-Controls"))
                        assertEquals("Bearer live", request.getHeader("Authorizations"))
                        assertNull(request.getHeader("Cookie"))
                        if (n == 3) assertEquals("bytes=1-3", request.getHeader("Range"))
                    }
                    val untrusted = other.takeRequest()
                    for (name in listOf("Accepts-Controls", "Authorizations", "Cookie")) assertNull(untrusted.getHeader(name))
                    client.withDownloadSession(stream.copy(sessionDescriptor = null)) { assertSame(client, this) }
                }
            }
        }
    }

    @Test
    fun fifthFragmentRefusalClosesSessionAndResumesFromCommittedPrefixAfterDeadline() = runBlocking {
        MockWebServer().use { server ->
            val session = RotatingSession(setOf(server.port))
            val stream = ResolvedVideoStream(
                server.url("/movie.m3u8").toString(), "application/x-mpegURL", emptyMap(), sessionDescriptor = session,
            )
            val video = VideoVariant(
                id = 1, animeId = 20, player = "Alloha", dubbing = "Studio", episode = "1",
                url = stream.url, index = 1, durationSeconds = null, views = 0,
            )
            val playlist = buildString {
                appendLine("#EXTM3U")
                appendLine("#EXT-X-MAP:URI=\"init.mp4\"")
                for (i in 1..5) appendLine("#EXTINF:4,\n$i.m4s")
                appendLine("#EXT-X-ENDLIST")
            }
            server.enqueue(MockResponse().setBody(playlist))
            for (part in 0..4) server.enqueue(MockResponse().setBody("part-$part"))
            server.enqueue(MockResponse().setResponseCode(403).addHeader("Retry-After", "360"))
            server.enqueue(MockResponse().setBody(playlist))
            server.enqueue(MockResponse().setBody("part-5"))
            var clock = 1_000L
            var deadline = 0L
            val cooldowns = DownloadSourceCooldowns({ deadline }, { _, until -> deadline = until }, { clock })
            val client = defaultVideoDownloadClient()
            var saved: HlsCheckpoint? = null
            val file = java.io.ByteArrayOutputStream()
            suspend fun attempt() = cooldowns.withDownloadSource(video) {
                client.withDownloadSession(stream) {
                    val media = downloadMediaPlaylist(stream, PreferredQuality.Auto)
                    val plan = media.text.toHlsSingleFilePlan(media.url, 0)
                    val parts = listOfNotNull(plan.initUrl) + plan.segments.map { it.url }
                    val cursor = ClientHlsTransfer(plan)
                    if (saved != null) assertTrue(cursor.restore(saved, file.size().toLong()))
                    cursor.writeRemaining(
                        append = { index, committed ->
                            assertEquals(committed, file.size().toLong())
                            withCancellableResponse(stream.downloadRequest(parts[index])) {
                                assertEquals(200, it.code)
                                file.write(it.body.bytes())
                            }
                            file.size().toLong()
                        },
                        persist = { saved = it },
                    )
                }
            }
            val refused = assertFailsWith<DownloadSourceCoolingDown> { attempt() }
            assertEquals(403, refused.statusCode)
            assertEquals(361_000L, deadline)
            assertEquals(5, saved?.completed)
            assertEquals(1, session.closes)
            clock = deadline - 1
            assertNull(assertFailsWith<DownloadSourceCoolingDown> { attempt() }.statusCode)
            assertEquals(7, server.requestCount)
            assertEquals(1, session.opens)
            clock = deadline
            assertEquals(36L, attempt())
            assertEquals(2, session.closes)
            assertEquals((0..5).joinToString("") { "part-$it" }, file.toString("UTF-8"))
            assertEquals(9, server.requestCount)
            assertEquals(listOf(stream.url, server.url("/5.m4s").toString()), session.requests.takeLast(2))
        }
    }

    @Test
    fun cancellationAndRefusalCloseTheSessionBeforeAnyRetry() = runBlocking {
        MockWebServer().use { server ->
            val session = RotatingSession(setOf(server.port))
            val stream = ResolvedVideoStream(server.url("/master").toString(), null, emptyMap(), sessionDescriptor = session)
            val client = defaultVideoDownloadClient()
            assertFailsWith<CancellationException> {
                client.withDownloadSession(stream) { throw CancellationException() }
            }
            assertEquals(1, session.closes)
            for (status in listOf(403, 429)) {
                server.enqueue(MockResponse().setResponseCode(status))
                withContext(DownloadSourceRequestPolicy()) {
                    val failure = assertFailsWith<DownloadTransferFailure> {
                        client.withDownloadSession(stream) { downloadMediaPlaylist(stream, PreferredQuality.Auto) }
                    }
                    assertEquals(status, failure.statusCode)
                    assertEquals(session.opens, session.closes)
                }
            }
            assertEquals(3, session.closes)
            assertEquals(2, server.requestCount)
        }
    }

    @Test
    fun redirectsUseTheFinalDirectoryAndScopeCredentialsToTheirOrigin() = runBlocking {
        MockWebServer().use { origin ->
            MockWebServer().use { cdn ->
                origin.enqueue(MockResponse().setResponseCode(302).addHeader("Location", cdn.url("/show/master.m3u8")))
                cdn.enqueue(MockResponse().setBody("#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=200,RESOLUTION=1280x720\n720/index.m3u8"))
                cdn.enqueue(MockResponse().setResponseCode(302).addHeader("Location", "/edge/vod.m3u8"))
                cdn.enqueue(MockResponse().setBody("#EXTM3U\n#EXT-X-ALLOW-CACHE:YES\n#EXTINF:8,\npart.ts\n#EXT-X-ENDLIST"))
                cdn.enqueue(MockResponse().setResponseCode(206).setBody("abc"))
                val stream = ResolvedVideoStream(
                    origin.url("/signed/master.m3u8").toString(), "application/x-mpegURL",
                    mapOf("Referer" to "https://player.test/", "User-Agent" to "TestBrowser", "Cookie" to "id=private",
                        "Authorization" to "Bearer private", "Authorizations" to "private", "Accepts-Controls" to "private",
                        "Range" to "bytes=8-", "If-Range" to "old"),
                )
                val client = defaultVideoDownloadClient()
                val media = client.downloadMediaPlaylist(stream, PreferredQuality.P720)
                assertEquals(cdn.url("/edge/vod.m3u8").toString(), media.url)
                val segment = media.text.toHlsSingleFilePlan(media.url, 200).segments.single()
                client.withCancellableResponse(stream.downloadRequest(segment.url, 1L..3L)) { assertEquals(206, it.code) }
                val initial = origin.takeRequest()
                assertEquals("id=private", initial.getHeader("Cookie"))
                assertNull(initial.getHeader("Range"))
                val paths = listOf("/show/master.m3u8", "/show/720/index.m3u8", "/edge/vod.m3u8", "/edge/part.ts")
                for (path in paths) {
                    val request = cdn.takeRequest()
                    assertEquals(path, request.path)
                    assertEquals("https://player.test/", request.getHeader("Referer"))
                    assertEquals("TestBrowser", request.getHeader("User-Agent"))
                    assertEquals("identity", request.getHeader("Accept-Encoding"))
                    assertEquals(if (path.endsWith(".ts")) "bytes=1-3" else null, request.getHeader("Range"))
                    for (header in listOf("If-Range", "Cookie", "Authorization", "Authorizations", "Accepts-Controls")) {
                        assertNull(request.getHeader(header), header)
                    }
                }
            }
        }
    }

    @Test
    fun accessDenialStopsTheCurrentDownloadAndDoesNotExposeTheSignedUrl() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setResponseCode(403).setBody("private"))
            val stream = ResolvedVideoStream(server.url("/media.m3u8?secret=private").toString(), null, emptyMap())
            val client = defaultVideoDownloadClient()
            withContext(DownloadSourceRequestPolicy()) {
                val failure = assertFailsWith<DownloadTransferFailure> { client.downloadMediaPlaylist(stream, PreferredQuality.Auto) }
                assertEquals(403, failure.statusCode)
                assertTrue("private" !in failure.message.orEmpty())
                assertSame(failure, assertFailsWith<IOException> { client.downloadMediaPlaylist(stream, PreferredQuality.Auto) })
            }
            assertEquals(1, server.requestCount)
        }
    }

    @Test
    fun croppedFilmsUseTheSameFormatAsDashWithoutChangingPlaybackResolution() {
        val variants = "#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=300,RESOLUTION=1920x1036\nfilm.m3u8"
            .hlsVariants("https://cdn.test/master.m3u8")
        val source = DownloadQualityInfo("https://cdn.test/master.m3u8")
        assertEquals(1036, variants.selectDownloadVariant(PreferredQuality.P1080, source)?.height)
        assertFailsWith<IOException> { variants.selectDownloadVariant(PreferredQuality.P720, source) }
    }
}
