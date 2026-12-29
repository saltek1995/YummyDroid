package me.yummydroid.app.ui

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import me.yummydroid.app.data.ResolvedSubtitleTrack
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody

class DesktopHlsSubtitlesTest {
    @Test
    fun selectedRemotePlaylistAttachesAsTimedWebVttBytes() = runBlocking {
        val track = ResolvedSubtitleTrack(
            "https://cdn.test/subs/en.m3u8", headers = mapOf("Referer" to "https://player.test/watch"),
        )
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            assertEquals("https://player.test/watch", request.header("Referer"))
            val body = when (request.url.encodedPath) {
                "/subs/en.m3u8" -> "#EXTM3U\n#EXT-X-TARGETDURATION:5\n#EXTINF:5,\na.vtt\n#EXTINF:5,\nb.vtt\n#EXT-X-ENDLIST"
                "/subs/a.vtt" -> "WEBVTT\n\n00:00:01.000 --> 00:00:02.000\nFirst"
                "/subs/b.vtt" -> "WEBVTT\n\n00:00:01.000 --> 00:00:02.000\nSecond"
                else -> error("Unexpected subtitle request")
            }
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body(body.toResponseBody()).build()
        }.build()
        val document = track.loadDocument(client)
        assertEquals("text/vtt", document.mimeType)
        assertEquals("vtt", document.extension)
        val text = document.bytes.decodeToString()
        assertTrue(text.startsWith("WEBVTT\n\n00:00:01.000 --> 00:00:02.000\nFirst"))
        assertTrue("00:00:06.000 --> 00:00:07.000\nSecond" in text)
    }
}
