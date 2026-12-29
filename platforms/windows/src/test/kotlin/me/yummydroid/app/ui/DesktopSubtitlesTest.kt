package me.yummydroid.app.ui

import kotlin.test.*
import kotlinx.coroutines.runBlocking
import me.yummydroid.app.data.ResolvedSubtitleTrack
import me.yummydroid.app.data.subtitleRequestHeaders
import me.yummydroid.app.data.withSubtitleRequestHeaders
import okhttp3.*
import okhttp3.ResponseBody.Companion.toResponseBody

class DesktopSubtitlesTest {
    private val source = ResolvedSubtitleTrack("https://cdn.test/sub.srt?key=a%2Bb", "Русский", "ru")
    private fun localClient(
        body: String, status: Int = 200, expectedHeaders: Map<String, String> = emptyMap(),
    ) = OkHttpClient.Builder().addInterceptor { chain ->
        val request = chain.request()
        assertEquals(source.uri, request.url.toString())
        assertEquals(expectedHeaders, request.headers.names().associateWith { request.header(it)!! })
        Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(status)
            .message("test").body(body.toResponseBody()).build()
    }.build()

    @Test
    fun trackContextTakesPrecedenceAndEmptyTracksUseTheOriginalStream() = runBlocking {
        val media = "https://cdn.test:443/movie.mp4"
        val fallback = mapOf("Referer" to "https://player.test/watch", "Cookie" to "media=abc")
        val explicit = mapOf("Origin" to "https://player.test", "X-Provider-Token" to "subtitles")
        val body = "1\n00:00:01,000 --> 00:00:03,000\nHello\n"
        source.copy(headers = explicit + ("Range" to "bytes=123-"))
            .withSubtitleRequestHeaders(media, fallback)
            .loadDocument(localClient(body, expectedHeaders = explicit))
        source.withSubtitleRequestHeaders(media, fallback)
            .loadDocument(localClient(body, expectedHeaders = fallback))
        Unit
    }

    @Test
    fun crossOriginTracksAndRedirectsNeverReceiveProviderSecrets() {
        val context = mapOf(
            "Referer" to "https://player.test/watch?token=secret", "User-Agent" to "player",
            "cOokie" to "session=abc", "Authorization" to "Bearer token", "Authorizations" to "guard",
            "Accepts-Controls" to "session", "X-Provider-Token" to "secret",
        )
        val expected = mapOf("Referer" to "https://player.test/", "User-Agent" to "player")
        for (other in listOf("https://cdn.test.example/video", "https://cdn.test:8443/video", "http://cdn.test/video")) {
            assertEquals(expected, source.withSubtitleRequestHeaders(other, context).headers)
            assertEquals(expected, source.copy(headers = context).withSubtitleRequestHeaders(other, emptyMap()).headers)
            assertEquals(expected, context.subtitleRequestHeaders(source.uri, other))
        }
    }

    @Test
    fun pageTracksUseTheValidatedDocumentParser() = runBlocking {
        val document = source.loadDocument(localClient("1\n00:00:01,000 --> 00:00:03,000\nПривет\n"))
        assertEquals("vtt", document.extension)
        val text = document.bytes.decodeToString()
        assertTrue(text.startsWith("WEBVTT") && text.contains("Привет"))
    }

    @Test
    fun invalidLocationsAndResponsesCannotReachThePlayer() = runBlocking {
        for (url in listOf("file:///data", "http://cdn.test/x", "https://127.0.0.1/x")) {
            assertFailsWith<IllegalArgumentException> { ResolvedSubtitleTrack(url).loadDocument(localClient("")) }
        }
        for (body in listOf("", "<html>error</html>", "x".repeat(MAX_LOCAL_SUBTITLE_BYTES + 1))) {
            assertFailsWith<IllegalArgumentException> { source.loadDocument(localClient(body)) }
        }
        assertFailsWith<IllegalArgumentException> { source.loadDocument(localClient("error", 403)) }
        Unit
    }
}
