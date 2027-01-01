package me.yummydroid.app.data

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import me.yummydroid.app.data.WebViewStreamResolverTest.DiscoveryBrowser

class WebViewSubtitleCaptureTest {
    private val page = "https://alloha.example/embed/1"

    @Test
    fun bridgeIgnoresBlankUrlsAndKeepsTheOriginalCacheGeneration() = runBlocking {
        withTimeout(5_000) {
            val browser = DiscoveryBrowser()
            val cache = SubtitleCache()
            val session = launch { browser.resolve(page, cache) }
            val config = browser.loaded.await()
            cache.generation++

            val track = "https://cdn.test/episode.vtt"
            config.message("captureResponse", listOf(" ", "text/vtt", "WEBVTT\n"))
            config.message("captureResponse", listOf(track, "text/vtt", "WEBVTT\n"))
            assertEquals(listOf(Body(track, "text/vtt", "WEBVTT\n", 7L)), cache.bodies)
            session.cancelAndJoin()
            browser.closed.await()
        }
    }

    @Test
    fun declaredSubtitlePlaylistIsValidatedWithMediaHeadersAndNotFetchedTwice() = runBlocking {
        withTimeout(5_000) {
            val browser = DiscoveryBrowser()
            val cache = SubtitleCache()
            val result = async { browser.resolve(page, cache) }
            val config = browser.loaded.await()
            val manifest = "https://cdn.test/master.m3u8"
            val playlist = "https://cdn.test/sub/index.m3u8"
            val body = """
                #EXTM3U
                #EXT-X-MEDIA:TYPE=SUBTITLES,GROUP-ID="sub",LANGUAGE="en",NAME="English",URI="sub/index.m3u8"
                #EXT-X-STREAM-INF:BANDWIDTH=400000,SUBTITLES="sub"
                video.m3u8
            """.trimIndent()
            config.message("captureResponse", listOf(manifest, "application/x-mpegURL", body))
            withContext(browser.dispatcher) { assertFalse(browser.closed.isCompleted) }
            val headers = mapOf("X-Media" to "fixture", "Range" to "bytes=0-9")
            val response = config.intercept(PageRequest(playlist, "GET", headers))

            assertTrue(response?.body?.isEmpty() == true)
            val track = cache.validated.single()
            assertEquals(playlist, track.uri)
            assertEquals("fixture", track.headers["X-Media"])
            assertFalse("Range" in track.headers)
            val nonce = requireNotNull(config.documentScript).substringAfter("__yummyCaptureNonce = \"").substringBefore('"')
            val session = readySession(page, nonce)
            config.message("captureSession", listOf(session))
            browser.handoff.await()
            config.message("handoffSession", listOf(session))
            val stream = result.await()
            assertEquals(manifest, stream.url)
            assertTrue(stream.subtitles.any { it.uri == "file:///validated.vtt" })
        }
    }

    private data class Body(val url: String, val type: String?, val body: String, val generation: Long)

    private class SubtitleCache : CapturedSubtitleCache {
        override var generation = 7L
        val bodies = mutableListOf<Body>()
        val validated = mutableListOf<ResolvedSubtitleTrack>()

        override fun materializeCapturedBody(
            url: String, contentType: String?, body: String, cacheGeneration: Long,
        ): ResolvedSubtitleTrack? {
            bodies += Body(url, contentType, body, cacheGeneration)
            return null
        }

        override suspend fun validateTracks(
            tracks: List<ResolvedSubtitleTrack>, headers: Map<String, String>, cacheGeneration: Long,
        ): List<ResolvedSubtitleTrack> {
            validated += tracks
            return listOf(ResolvedSubtitleTrack("file:///validated.vtt"))
        }

        override suspend fun prepareTracks(
            tracks: List<ResolvedSubtitleTrack>, headers: Map<String, String>, defer: Boolean,
        ) = error("Unexpected subtitle preparation")
    }
}
