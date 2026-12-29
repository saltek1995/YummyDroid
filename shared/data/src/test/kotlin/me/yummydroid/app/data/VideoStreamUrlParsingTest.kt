package me.yummydroid.app.data

import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class VideoStreamUrlParsingTest {
    @Test
    fun playerMetadataDetectionRecognizesSupportedMarkers() {
        listOf(
            "#EXTM3U\n#EXT-X-VERSION:3",
            "{\"file\":\"video.M3U8\"}",
            "{\"file\":\"video.mp4\"}",
            "{\"file\":\"video.mpd\"}",
            "{\"subtitle\":\"track.vtt\"}",
            "{\"captions\":[]}",
            "{\"textTracks\":[]}",
        ).forEach { body ->
            assertTrue(body.looksLikePlayerMetadataBody(), body)
        }
    }

    @Test
    fun playerMetadataDetectionIgnoresUnrelatedOrLateMarkers() {
        assertFalse("{\"status\":\"ok\"}".looksLikePlayerMetadataBody())
        assertFalse(("x".repeat(8192) + ".m3u8").looksLikePlayerMetadataBody())
    }

    @Test
    fun providerIframeDetectionUsesHostAndPathBoundaries() {
        assertTrue("https://kodikplayer.com/video/14".isKodikIframeUrl())
        assertTrue("https://edge.kodikplayer.com/video/14".isKodikIframeUrl())
        assertFalse("https://example.test/kodikplayer.com/video/14".isKodikIframeUrl())

        assertTrue("https://player.aksor.tv/video/14".isAksorIframeUrl())
        assertFalse("https://player.aksor.tv/embed/14".isAksorIframeUrl())

        assertTrue("https://video.sibnet.ru/shell.php?videoid=14".isSibnetIframeUrl())
        assertFalse("https://video.sibnet.ru/video/14".isSibnetIframeUrl())
    }

    @Test
    fun allohaDetectionUsesProviderHost() {
        assertTrue("https://alloha.yani.tv/embed/14".isAllohaIframeUrl())
        assertTrue("https://player.allohastream.example/embed/14".isAllohaIframeUrl())
        assertFalse("https://cdn.example.test/alloha/video.m3u8".isAllohaIframeUrl())
    }

    @Test
    fun siteHostRewriteKeepsEncodedPathQueryAndFragment() {
        assertEquals(
            "https://ru.yummyani.me/anime/title%2Fpart?episode=14#player",
            "https://old.yummyani.me/anime/title%2Fpart?episode=14#player"
                .rewriteKnownSiteHost("https://ru.yummyani.me/"),
        )
    }

    private val directUrl = "https://cdn.test/episode.mp4"

    @Test
    fun routeUsesTheActualResourceAndTrustedSiteHost() {
        val routes = mapOf(
            "https://kodikplayer.com/episode.mp4?token=1" to PlaybackRoute.Direct,
            "https://site.test/iframeVK.html" to PlaybackRoute.Vk,
            "https://site.test/iframeCVH.html" to PlaybackRoute.Cvh,
            "https://other.test/iframeVK.html" to PlaybackRoute.Page,
            "https://other.test/watch?poster=ad.mp4" to PlaybackRoute.Page,
            "https://video.sibnet.ru/shell.php?videoid=1" to PlaybackRoute.Sibnet,
            "https://alloha.yani.tv/player" to PlaybackRoute.Alloha,
            "https://kodikplayer.com/serial/123" to PlaybackRoute.Kodik,
            "https://player.aksor.tv/video/1" to PlaybackRoute.Aksor,
            "https://yummyplayer.me/player/5029/1" to PlaybackRoute.YummyFrame,
        )
        routes.forEach { (url, route) ->
            assertEquals(route, playbackRoute(url, PlaybackProvider.Unknown) { it == "site.test" }, url)
        }
        assertEquals(PlaybackRoute.Direct, playbackRoute(directUrl, PlaybackProvider.Yummy) { false })
        assertFailsWith<IOException> { playbackRoute("javascript:void(0)", PlaybackProvider.Unknown) { false } }
    }

    @Test
    fun filtersKnownAdvertisingWithoutMatchingSignedParameters() {
        for (url in listOf(
            "https://pubads.g.doubleclick.net/gampad/ads", "https://imasdk.googleapis.com/js/sdkloader/ima3.js",
            "https://cdn.test/AdS/video.mp4", "https://cdn.test/preroll.m3u8?x=3", "https://cdn.test/vast/clip.mpd",
        )) {
            assertTrue(PlaybackUrlPolicy.isAdvertising(url), url)
            assertFailsWith<IOException> { playbackRoute(url, PlaybackProvider.Unknown) { false } }
        }
        for (url in listOf(
            "https://notdoubleclick.net/episode.mp4", "https://doubleclick.net.cdn.test/episode.mp4",
            "https://cdn.test/downloads/episode.mp4?token=ads&ad=https://doubleclick.net/preroll.mp4",
            "https://cdn.test/ads/player.js", "https://imasdk.googleapis.com/other.js",
        )) assertFalse(PlaybackUrlPolicy.isAdvertising(url), url)
        assertNull("""<?xml version="1.0"?><VAST version="3"><MediaFile>https://cdn.test/clip.mp4</MediaFile></VAST>"""
            .pageStreamUrl(directUrl))
        assertNull("""{"preroll":"https://cdn.test/clip.mp4","preview":"https://cdn.test/s.mp4"}""".pageStreamUrl(directUrl))
        assertEquals(directUrl, """{"download":"https://cdn.test/episode.mp4"}""".pageStreamUrl(directUrl))
    }
}
