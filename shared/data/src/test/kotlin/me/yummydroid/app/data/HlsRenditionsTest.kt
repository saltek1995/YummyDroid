package me.yummydroid.app.data

import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody

class HlsRenditionsTest {
    private val base = "https://media.example.test/v/master.m3u8"
    private val master = """
        #EXTM3U
        #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="dub",STABLE-RENDITION-ID="a",NAME="First",LANGUAGE="ru",DEFAULT=YES,URI="first.m3u8"
        #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="dub",STABLE-RENDITION-ID="b",NAME="Second",LANGUAGE="ru",URI="second.m3u8"
        #EXT-X-MEDIA:TYPE=SUBTITLES,GROUP-ID="subs",NAME="English",URI="subs.m3u8"
        #EXT-X-STREAM-INF:BANDWIDTH=2000000,RESOLUTION=1280x720,AUDIO="dub",SUBTITLES="subs",CLOSED-CAPTIONS=NONE
        video.m3u8
    """.trimIndent()

    @Test
    fun bothPlatformsSelectOnlyTheRequestedRendition() {
        for ((id, audio) in listOf("b" to "second", "Second" to "second", null to "first")) {
            val selected = master.downloadHlsVariants(base, id)
            assertEquals(selected, offlineHlsVariants(master, base, allowSeparate = true, audioId = id))
            assertEquals("https://media.example.test/v/$audio.m3u8", selected.single().audioPlaylistUrl)
        }
        for (id in listOf("ru", "unavailable")) {
            assertFailsWith<IOException> { master.downloadHlsVariants(base, id) }
            assertFailsWith<IOException> { offlineHlsVariants(master, base, allowSeparate = true, audioId = id) }
        }
        assertFailsWith<IOException> { master.singleFileHlsVariants(base) }
        val inBand = master.replace(",URI=\"first.m3u8\"", "").replace(",URI=\"second.m3u8\"", "")
        assertNull(inBand.singleFileHlsVariants(base).single().audioPlaylistUrl)
        assertNull(offlineHlsVariants(inBand, base).single().audioPlaylistUrl)
    }

    @Test
    fun invalidSplitTrackAddressesFailBeforeFetchingEitherPlaylist() = runBlocking {
        val stream = ResolvedVideoStream(base, "application/x-mpegURL", emptyMap())
        for (picture in listOf("first.m3u8", "https://127.0.0.1/private.m3u8")) {
            val requests = mutableListOf<String>()
            val playlist = master.replace("video.m3u8", picture)
            val client = OkHttpClient.Builder().addInterceptor { chain ->
                requests += chain.request().url.toString()
                Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                    .code(200).message("OK").body(playlist.toResponseBody()).build()
            }.build()
            val failure = assertFailsWith<IOException> {
                client.downloadMediaPlaylist(
                    stream, PreferredQuality.P720,
                    variants = { text, url -> text.downloadHlsVariants(url, null) },
                )
            }
            assertEquals("Invalid HLS picture or audio address", failure.message)
            assertEquals(listOf(base), requests)
        }
    }

    @Test
    fun splitAudioFailureNeverFetchesTheDefaultDubOrLowerQuality() = runBlocking {
        val requests = mutableListOf<String>()
        var duration = "5.000"
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val file = chain.request().url.pathSegments.last()
            requests += file
            val body = when (file) {
                "master.m3u8" -> master + "\n#EXT-X-STREAM-INF:BANDWIDTH=800000,RESOLUTION=640x360\nlow.m3u8"
                "video.m3u8" -> track("video", "5.000")
                "second.m3u8" -> track("audio", duration)
                else -> error("Unselected rendition requested: $file")
            }
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(200).message("OK").body(body.toResponseBody()).build()
        }.build()
        val stream = ResolvedVideoStream(base, "application/x-mpegURL", emptyMap(), providerAudioId = "b")
        suspend fun load() = client.downloadMediaPlaylist(
            stream, PreferredQuality.P720,
            variants = { text, url -> text.downloadHlsVariants(url, stream.providerAudioId) },
        )
        val plan = assertNotNull(load().separateTracks)
        assertNotNull(plan.audio)
        assertEquals(720, plan.height)
        assertEquals(5_000_000L, plan.durationUs)
        duration = "5.251"
        assertFailsWith<IOException> { load() }
        assertEquals(List(2) { listOf("master.m3u8", "video.m3u8", "second.m3u8") }.flatten(), requests)
    }

    private fun track(name: String, duration: String) = """
        #EXTM3U
        #EXT-X-TARGETDURATION:6
        #EXT-X-MAP:URI="$name-init.mp4"
        #EXTINF:$duration,
        $name.m4s
        #EXT-X-ENDLIST
    """.trimIndent()
}
