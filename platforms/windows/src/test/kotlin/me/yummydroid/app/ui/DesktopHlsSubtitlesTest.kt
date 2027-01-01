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
        val referrer = "https://player.test/watch"
        val track = ResolvedSubtitleTrack("https://cdn.test/subs/en.m3u8", headers = mapOf("Referer" to referrer))
        val cue = "WEBVTT\n\n00:00:01.000 --> 00:00:02.000\n"
        val resources = mapOf(
            "/subs/en.m3u8" to "#EXTM3U\n#EXT-X-TARGETDURATION:5\n#EXTINF:5,\na.vtt\n#EXTINF:5,\nb.vtt\n#EXT-X-ENDLIST",
            "/subs/a.vtt" to cue + "First",
            "/subs/b.vtt" to cue + "Second",
        )
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            assertEquals(referrer, request.header("Referer"))
            val body = resources.getValue(request.url.encodedPath)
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
