package me.yummydroid.app.data

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PlayerMetadataTest {
    private val base = "https://site.test/"
    private val inspector = PlayerMetadataInspector(
        SubtitleMetadataParser({ base }, VIDEO_RESOLVER_JSON),
        PlaybackRequestHeaders({ base }) { null },
    ) { base }

    private fun inspect(body: String, url: String = "https://media.test/video/manifest"): PlayerMetadataCapture {
        val document = PlayerMetadataDocument(
            url, body.trimIndent(), mapOf("Cookie" to "fixture", "Range" to "bytes=0-9"),
        )
        return inspector.inspect(document, "https://player.test/", base, PreferredQuality.P720)
    }

    @Test
    fun aSelfReferencingVideoUsesTheUrlFormatWhenItsBodyIsNotAManifest() {
        val url = "https://media.test/video/episode.mp4"
        val playback = requireNotNull(inspect("""{"file":"$url"}""", url).playback)
        assertEquals(url, playback.url)
        assertEquals("video/mp4", playback.mimeType)
    }

    @Test
    fun adPlaylistsProduceNoPlaybackOrSubtitleMetadata() {
        val body = """<VAST><MediaFile>https://media.test/video/clip.mp4</MediaFile></VAST>"""
        assertEquals(PlayerMetadataCapture(), inspect(body))
    }

    @Test
    fun hlsCapturesBothRemoteSubtitlesAndClosedCaptionsWithFilteredHeaders() {
        val capture = inspect("""
            #EXTM3U
            #EXT-X-MEDIA:TYPE=SUBTITLES,GROUP-ID="sub",LANGUAGE="en",NAME="English",URI="sub/index.m3u8"
            #EXT-X-MEDIA:TYPE=CLOSED-CAPTIONS,GROUP-ID="cc",LANGUAGE="ru",NAME="Russian",INSTREAM-ID="CC1"
        """)
        val track = capture.subtitles.single()
        assertEquals("https://media.test/video/sub/index.m3u8", track.uri)
        assertEquals("fixture", track.headers["Cookie"])
        assertFalse("Range" in track.headers)
        assertTrue(capture.hasEmbeddedSubtitles)
        assertEquals("CC1", capture.embeddedSubtitles.single().id)
    }

    @Test
    fun unnamedClosedCaptionsStillSignalEmbeddedSubtitles() {
        val capture = inspect("#EXTM3U\n#EXT-X-MEDIA:TYPE=CLOSED-CAPTIONS")
        assertTrue(capture.hasEmbeddedSubtitles)
        assertTrue(capture.embeddedSubtitles.isEmpty())
    }

    @Test
    fun dashAndRuntimeCaptionsAreDetectedWithoutExternalTracks() {
        val dash = inspect("""<MPD><Period><AdaptationSet contentType="text" id="cc" lang="en"/></Period></MPD>""")
        val runtime = inspect("""{"subtitles":[{"id":"cc","language":"en","label":"English"}]}""")
        for (capture in listOf(dash, runtime)) {
            assertTrue(capture.hasEmbeddedSubtitles)
            assertEquals("cc", capture.embeddedSubtitles.single().id)
            assertTrue(capture.subtitles.isEmpty())
        }
        assertFalse(inspect("""{"subtitles":[]}""").hasEmbeddedSubtitles)
    }
}
