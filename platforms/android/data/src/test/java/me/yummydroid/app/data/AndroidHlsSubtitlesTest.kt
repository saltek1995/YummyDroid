package me.yummydroid.app.data

import java.io.File
import java.net.URI
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody

class AndroidHlsSubtitlesTest {
    @Test
    fun extensionlessPlaylistIsPublishedAsOneLocalTrackAndReusedWithoutRequests() = runBlocking {
        val directory = Files.createTempDirectory("hls-subtitle-cache").toFile()
        val requests = mutableListOf<String>()
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            assertEquals("track", request.header("X-Token"))
            requests += request.url.encodedPath
            val body = when (request.url.encodedPath) {
                "/en/track" -> "#EXTM3U\n#EXT-X-TARGETDURATION:5\n#EXTINF:5,\na.vtt\n#EXTINF:5,\nb.vtt\n#EXT-X-ENDLIST"
                "/en/a.vtt" -> "WEBVTT\n\n"
                "/en/b.vtt" -> "WEBVTT\n\n00:00:01.000 --> 00:00:02.000\nCaption"
                else -> error("Unexpected subtitle request")
            }
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body(body.toResponseBody()).build()
        }.build()
        val materializer = SubtitleTrackMaterializer(
            context = null, client = client, cacheDir = directory, cacheFileUri = { it.toURI().toString() },
        )
        val track = ResolvedSubtitleTrack(
            "https://cdn.test/en/track", "Signs", "en", "application/x-mpegURL", mapOf("X-Token" to "track"),
        )
        try {
            repeat(2) {
                val local = materializer.validateTracks(listOf(track), mapOf("X-Token" to "fallback")).single()
                assertEquals("Signs", local.label)
                assertEquals("en", local.language)
                assertEquals("text/vtt", local.mimeType)
                assertTrue(local.headers.isEmpty())
                val text = File(URI(local.uri)).readText()
                assertTrue("00:00:06.000 --> 00:00:07.000\nCaption" in text)
            }
            assertEquals(listOf("/en/track", "/en/a.vtt", "/en/b.vtt"), requests)
        } finally {
            directory.deleteRecursively()
        }
    }
}
