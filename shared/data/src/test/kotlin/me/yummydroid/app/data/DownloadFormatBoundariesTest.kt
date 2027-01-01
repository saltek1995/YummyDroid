package me.yummydroid.app.data

import java.io.IOException
import java.nio.ByteBuffer
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody

class DownloadFormatBoundariesTest {
    private val page = VideoVariant(
        id = 4, animeId = 12, player = "Player", dubbing = "Studio", episode = "1",
        url = "https://player.test/embed", index = 1, durationSeconds = null, views = 0,
    )

    @Test
    fun unnamedYummyFramesRemainPlaybackOnlyWhenTheHostIsMixedCase() {
        val frame = page.copy(url = "//YummyPlayer.ME/player/12/1")
        assertEquals(PlaybackRoute.YummyFrame, frame.playbackRequest()?.route)
        assertTrue(frame.isPlaybackOnlySource)
        for (policy in DownloadSourcePolicy.entries) assertFalse(frame.supportsDownload(policy))

        val other = page.copy(url = "//yummyplayer.me.example.test/player/12/1")
        assertEquals(PlaybackRoute.Page, other.playbackRequest()?.route)
        assertTrue(other.supportsDownload())
    }

    @Test
    fun dashInitializationCanNameTheRenditionButCannotDependOnASegment() {
        fun plan(token: String) = parseDashDownloadPlan(
            """
                <MPD mediaPresentationDuration="PT2S"><Period><AdaptationSet mimeType="video/mp4">
                  <Representation id="main" height="720" bandwidth="1000000">
                    <SegmentTemplate duration="2" initialization="init-$token.mp4" media="part.m4s"/>
                  </Representation>
                </AdaptationSet></Period></MPD>
            """.trimIndent(),
            "https://cdn.test/index.mpd".toHttpUrl(), PreferredQuality.P720,
        )

        assertEquals("https://cdn.test/init-main.mp4", plan("\$RepresentationID\$").video.initUrl)
        for (token in listOf("\$Number\$", "\$Time\$", "\$RepresentationID%03d\$", "\$Unknown\$")) {
            assertFailsWith<IOException>(token) { plan(token) }
        }
    }

    @Test
    fun signedAudioFragmentsRequireAnAudioTrackAndAnInitializationMap() {
        val url = "https://cdn.test/media.m3u8"
        val map = "#EXT-X-MAP:URI=\"init.mp4\"\n"
        fun playlist(extension: String) = "#EXTM3U\n${map}#EXTINF:2,\npart.$extension?name=part.m4s\n#EXT-X-ENDLIST"

        for (extension in listOf("M4A", "cmfa")) {
            val text = playlist(extension)
            val audio = DownloadMediaPlaylist(url, text, null).separateTrack(audio = true).second
            assertEquals(2_000L, audio.durationMs)
            assertEquals("https://cdn.test/part.$extension?name=part.m4s", audio.parts.last().url)
            assertFailsWith<IOException>(extension) { offlineHlsPlan(text, url) }
            assertFailsWith<IOException>(extension) {
                DownloadMediaPlaylist(url, text.replace(map, ""), null).separateTrack(audio = true)
            }
        }
        for (extension in listOf("mkv", "webm", "mp3")) {
            assertFailsWith<IOException>(extension) { offlineHlsPlan(playlist(extension), url) }
        }
    }

    @Test
    fun truncatedVersionOneTrackCannotReadDimensionsFromTheNextBox() = runBlocking {
        fun box(type: String, data: ByteArray): ByteArray =
            ByteBuffer.allocate(8 + data.size).putInt(8 + data.size).put(type.encodeToByteArray()).put(data).array()

        val fileType = box("ftyp", "isom".encodeToByteArray() + ByteArray(4))
        val media = box("mdia", box("hdlr", ByteArray(8) + "vide".encodeToByteArray()))
        val header = ByteBuffer.allocate(96).put(0, 1.toByte()).putInt(88, 1280 shl 16).putInt(92, 720 shl 16).array()
        val stream = ResolvedVideoStream("https://cdn.test/movie.mp4", "video/mp4", emptyMap())
        suspend fun probe(size: Int): Int? {
            val file = fileType + box("moov", box("trak", box("tkhd", header.copyOf(size)) + media))
            val client = OkHttpClient.Builder().addInterceptor { chain ->
                Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                    .header("Content-Type", "video/mp4").body(file.toResponseBody()).build()
            }.build()
            return stream.withDownloadFileHeight(page, client).selectedVideoHeight
        }

        assertEquals(720, probe(96))
        for (size in listOf(0, 84, 95)) {
            assertFailsWith<InvalidDirectTransfer>("tkhd size $size") { probe(size) }
        }
    }
}
