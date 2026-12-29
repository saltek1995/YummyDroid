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
