package me.yummydroid.app.data

import java.io.File
import java.net.URI
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking

class AndroidHlsSubtitlesTest {
    @Test
    fun extensionlessPlaylistIsPublishedAsOneLocalTrackAndReusedWithoutRequests() = runBlocking {
        val directory = Files.createTempDirectory("hls-subtitle-cache").toFile()
        val requests = mutableListOf<String>()
        val client = interceptedTestClient { request ->
            assertEquals("track", request.header("X-Token"))
            requests += request.url.encodedPath
            val body = when (request.url.encodedPath) {
                "/en/track" -> "#EXTM3U\n#EXT-X-TARGETDURATION:5\n#EXTINF:5,\na.vtt\n#EXTINF:5,\nb.vtt\n#EXT-X-ENDLIST"
                "/en/a.vtt" -> "WEBVTT\n\n"
                "/en/b.vtt" -> "WEBVTT\n\n00:00:01.000 --> 00:00:02.000\nCaption"
                else -> error("Unexpected subtitle request")
            }
            request.fixtureResponse(body)
        }
        val materializer = SubtitleTrackMaterializer(
            context = null, client = client, cacheDir = directory, cacheFileUri = { it.toURI().toString() },
        )
        val track = ResolvedSubtitleTrack(
            "https://cdn.test/en/track", "Signs", "en", "application/x-mpegURL", mapOf("X-Token" to "track"),
        )
        suspend fun loadTrack(): ResolvedSubtitleTrack =
            materializer.validateTracks(listOf(track), mapOf("X-Token" to "fallback")).single()

        try {
            val first = loadTrack()
            assertEquals("Signs", first.label)
            assertEquals("en", first.language)
            assertEquals("text/vtt", first.mimeType)
            assertTrue(first.headers.isEmpty())
            val file = File(URI(first.uri))
            val text = file.readText()
            assertTrue("00:00:06.000 --> 00:00:07.000\nCaption" in text)
            val reused = loadTrack()
            assertEquals(first.uri, reused.uri)
            assertEquals(first.label, reused.label)
            assertEquals(first.language, reused.language)
            assertEquals(first.mimeType, reused.mimeType)
            assertTrue(reused.headers.isEmpty())
            assertEquals(text, file.readText())
            assertEquals(listOf("/en/track", "/en/a.vtt", "/en/b.vtt"), requests)
        } finally {
            directory.deleteRecursively()
        }
    }
}
