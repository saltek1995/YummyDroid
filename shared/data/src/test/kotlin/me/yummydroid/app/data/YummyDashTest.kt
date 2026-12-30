package me.yummydroid.app.data

import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody

class YummyDashTest {
    private val video = VideoVariant(
        id = 1, animeId = 12, player = "Yummy", dubbing = "Studio", episode = "1",
        url = "https://yummyplayer.me/player/12/1?default_audio=42", index = 1, durationSeconds = null, views = 0,
    )
    private val manifest = "https://media.test/episode.mpd?version=1"
    private val description = """
        {"yummy_id":12,"episode":"1","status":"done","url":"$manifest","tracks":[
            {"type":"480","bytes":100},{"type":"720","bytes":110},{"type":"1080","bytes":0},
            {"type":"subs","id":"sub","studio":42,"bytes":10},
            {"type":"original","id":"first","bytes":20},
            {"type":"dub","id":"wrong","studio":420,"bytes":50},
            {"type":"voiceover","id":"selected","studio":42,"bytes":40}
        ]}
    """.trimIndent()
    private val mpd = """
        <MPD xmlns="urn:mpeg:dash:schema:mpd:2011" mediaPresentationDuration="PT6S"><Period>
          <AdaptationSet contentType="video">
            <SegmentTemplate duration="3" initialization="v.mp4" media="v-${'$'}Number${'$'}.m4s"/>
            <Representation id="v" height="720"/>
          </AdaptationSet>
          <AdaptationSet contentType="audio" id="42">
            <Role value="alias:original"/><Representation id="first"/>
          </AdaptationSet>
          <AdaptationSet mimeType="audio/mp4" id="11">
            <Role value="voiceover"/><Role value="alias:selected"/>
            <SegmentTemplate duration="3" initialization="chosen.mp4" media="a-${'$'}Number${'$'}.m4s"/>
            <Representation id="different"/>
          </AdaptationSet>
          <AdaptationSet contentType="text"><Representation id="text" mimeType="text/vtt"/></AdaptationSet>
        </Period></MPD>
    """.trimIndent()

    private fun client(info: String = description, xml: String = mpd) = OkHttpClient.Builder()
        .followRedirects(false)
        .addInterceptor { chain ->
            val request = chain.request()
            val path = request.url.encodedPath
            if (path != "/api/media/12/episodes/1") assertNull(request.header("X-Player-Token"))
            val body = when (path) {
                "/player/12/1" -> """<meta content='guest' name="yp-token"/>"""
                "/api/media/12/episodes/1" -> {
                    assertEquals("https://yummyplayer.me/api/media/12/episodes/1", request.url.toString())
                    assertEquals("guest", request.header("X-Player-Token"))
                    assertEquals("no-store", request.header("Cache-Control"))
                    assertEquals(video.url, request.header("Referer"))
                    info
                }
                "/episode.mpd" -> xml
                "/a-1.m4s" -> "audio"
                else -> error("Unexpected request")
            }
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200)
                .message("OK").body(body.toResponseBody()).build()
        }.build()

    @Test
    fun clearEpisodeResolvesWithoutBrowserAndOnlyTheChosenAudioReachesPlayback() = runBlocking {
        val client = client()
        val media = resolveClientStream(video, PreferredQuality.P720, client)
        assertEquals(manifest, media.url)
        assertEquals("alias:selected", media.providerAudioId)
        assertEquals(listOf(720), media.availableQualities.map { it.height })
        assertFalse(media.headers.containsKey("X-Player-Token"))
        val role = requireNotNull(media.provider.yummyDashAudioRole(media.providerAudioId))
        val playback = client.newBuilder().apply {
            interceptors().add(0, YummyDashAudioInterceptor(manifest, role))
        }.build()
        fun fetch(url: String) = playback.newCall(Request.Builder().url(url).build()).execute().use { it.body.string() }
        val xml = fetch(manifest)
        assertTrue("alias:selected" in xml && "text/vtt" in xml && "v.mp4" in xml)
        assertFalse("alias:original" in xml)
        assertEquals("audio", fetch("https://media.test/a-1.m4s"))
        assertNull(PlaybackProvider.Cvh.yummyDashAudioRole(role))
        assertNull(PlaybackProvider.Yummy.yummyDashAudioRole("42"))
    }

    @Test
    fun originalHasItsOwnRoleAndAmbiguousOrUnreadyStudiosNeverSubstituteAudio() {
        assertEquals("alias:original", description.yummyEpisodeMetadata("12", "1", "original")?.audioRole)
        assertNull(description.yummyEpisodeMetadata("13", "1", "42"))
        assertNull(description.yummyEpisodeMetadata("12", "2", "42"))
        assertNull(description.yummyEpisodeMetadata("12", "1", "4"))
        assertNull(description.replace("420,", "42,").yummyEpisodeMetadata("12", "1", "42"))
        assertNull(description.replace("40}", "0}").yummyEpisodeMetadata("12", "1", "42"))
    }

    @Test
    fun privateFormatIsMetadataOnlyAndNeverRequestsTheManifest() = runBlocking {
        val info = description.replaceFirst("{", """{"k":"internal",""")
        val item = requireNotNull(info.yummyEpisodeMetadata("12", "1", "42"))
        assertEquals(listOf(720, 480), item.qualities.map { it.height })
        assertNull(item.manifest)
        val client = client(info).newBuilder().apply {
            interceptors().add(0) { chain ->
                assertEquals("yummyplayer.me", chain.request().url.host)
                chain.proceed(chain.request())
            }
        }.build()
        assertFailsWith<PlayerLayoutChanged> { resolveClientStream(video, PreferredQuality.P720, client) }
        Unit
    }

    @Test
    fun downloadIntentRejectsBothFrameAndDirectProviderLinkBeforeAnyNetworkCall() = runBlocking {
        val client = OkHttpClient.Builder().addInterceptor { error("Unexpected network request") }.build()
        withContext(DownloadSourceRequestPolicy()) {
            for (item in listOf(video, video.copy(url = manifest))) {
                assertFailsWith<UnsupportedDownloadFormat> { resolveClientStream(item, PreferredQuality.P720, client) }
            }
        }
    }

    @Test
    fun protectedAmbiguousAndMissingAudioNeverReachEitherNativePlayer() {
        for (invalid in listOf(
            mpd.replace("alias:selected", "alias:other"),
            mpd.replace("alias:original", "alias:selected"),
            mpd.replace("<Period>", "<Period><ContentProtection/>"),
            mpd.replace("contentType=\"audio\"", ""),
        )) {
            assertFailsWith<IOException> { parseDashDocument(invalid, "alias:selected") }
        }
    }
}
