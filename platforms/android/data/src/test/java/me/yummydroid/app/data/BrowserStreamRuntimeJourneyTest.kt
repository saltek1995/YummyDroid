package me.yummydroid.app.data

import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.runBlocking
import okhttp3.Request

class BrowserStreamRuntimeJourneyTest {
    private val video = VideoVariant(
        id = 42, animeId = 7, player = "Alloha", dubbing = "Studio", episode = "2",
        url = "https://media.alloha.test/episode/master.m3u8", index = 2, durationSeconds = 1200, views = 0,
    )

    @Test
    fun directMasterUsesDisplayHeightAndSurvivesHostLoggingFailure() = runBlocking {
        val timings = mutableListOf<String>()
        val host = object : PlaybackBrowserHost {
            override val dispatcher = Dispatchers.Unconfined
            override fun newPage(): PlaybackPage = error("Direct media must not open a browser")
            override fun logTiming(message: String) {
                timings += message
                throw IOException("log unavailable")
            }
        }
        val requests = mutableListOf<String>()
        val client = interceptedTestClient { request ->
            requests += request.url.toString()
            request.fixtureResponse(
                """
                #EXTM3U
                #EXT-X-STREAM-INF:BANDWIDTH=4000000,RESOLUTION=1920x1080
                high.m3u8
                #EXT-X-STREAM-INF:BANDWIDTH=1500000,RESOLUTION=1280x720
                medium.m3u8
                """.trimIndent(),
                "application/x-mpegURL",
            )
        }
        val runtime = BrowserStreamRuntime(host, client)
        val result = runtime.resolve(video, screenHeightPx = 800)

        assertEquals(PlaybackProvider.Alloha, result.provider)
        assertEquals("https://media.alloha.test/episode/medium.m3u8", result.url)
        assertEquals(720, result.selectedVideoHeight)
        assertEquals(1080, result.maxVideoHeight)
        assertEquals(listOf(video.url), requests)
        assertTrue(timings.single().matches(Regex("""domainsMs=\d+ streamMs=\d+ postprocessMs=\d+""")))
    }

    @Test
    fun hostlessRuntimeRejectsBootstrapButStillResolvesDirectMediaWithoutProbing() = runBlocking {
        val runtime = BrowserStreamRuntime(null, interceptedTestClient { error("Unexpected request to ${it.url}") })
        assertFalse(runtime.available)
        assertFailsWith<UnsupportedAllohaBootstrap> {
            runtime.resolve(video.copy(url = "https://player.alloha.test/episode/2"))
        }
        val direct = video.copy(url = "//media.alloha.test/episode/2.mp4")
        val result = runtime.resolve(direct)
        assertEquals("https:${direct.url}", result.url)
        assertEquals("video/mp4", result.mimeType)
    }

    @Test
    fun subtitleRequestIsSharedWithinOneResolutionAndClosedWhenItReturns() = runBlocking {
        val requests = mutableListOf<Request>()
        val client = interceptedTestClient { request ->
            requests += request
            request.fixtureResponse("WEBVTT\n\n", "text/vtt")
        }
        val runtime = BrowserStreamRuntime(null, client)
        val uri = "https://captions.test/episode/2.vtt"
        val headers = mapOf("X-Track" to "English")
        lateinit var preparation: SubtitlePreparation
        val stream = ResolvedVideoStream(video.url, "application/x-mpegURL", emptyMap())
        val result = runtime.withSubtitlePreparation {
            preparation = assertNotNull(currentCoroutineContext()[SubtitlePreparation])
            val response = assertNotNull(preparation.response(uri, headers))
            assertEquals("WEBVTT\n\n", response.bodyString())
            assertSame(response, preparation.response(uri, headers))
            stream
        }

        assertSame(stream, result)
        assertNull(currentCoroutineContext()[SubtitlePreparation])
        assertFailsWith<CancellationException> { preparation.response(uri, headers) }
        assertEquals(uri, requests.single().url.toString())
        assertEquals("English", requests.single().header("X-Track"))
    }
}
