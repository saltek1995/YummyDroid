package me.yummydroid.app.data

import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer

class MediaDownloadRequestsTest {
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
