package me.yummydroid.app.data

import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking

class AdaptivePlaybackTest {
    private val stream = ResolvedVideoStream("https://cdn.test/episode.mp4", "video/mp4", emptyMap())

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
        assertEquals(PlaybackRoute.Direct, playbackRoute(stream.url, PlaybackProvider.Yummy) { false })
        assertFailsWith<IOException> { playbackRoute("javascript:void(0)", PlaybackProvider.Unknown) { false } }
    }

    @Test
    fun browserRunsOnlyAfterRecoverableFailure() = runBlocking {
        var discoveries = 0
        suspend fun discover(): ResolvedVideoStream { discoveries++; return stream }
        for (route in listOf(PlaybackRoute.Page, PlaybackRoute.Kodik, PlaybackRoute.Sibnet, PlaybackRoute.Aksor)) {
            val before = discoveries
            assertSame(stream, route.resolveAdaptively(true, { stream }, ::discover))
            for (failure in listOf(IOException("404"), SourceHttpRestricted(429), CancellationException())) {
                val thrown = assertFailsWith<Exception> { route.resolveAdaptively(true, { throw failure }, ::discover) }
                assertSame(failure, thrown)
            }
            assertFailsWith<PlayerLayoutChanged> {
                route.resolveAdaptively(false, { throw PlayerLayoutChanged("missing") }, ::discover)
            }
            assertEquals(before, discoveries)
            assertSame(stream, route.resolveAdaptively(true, { throw PlayerLayoutChanged("missing") }, ::discover))
            assertEquals(before + 1, discoveries)
        }
    }

    @Test
    fun providerRestrictionsWinOverFallbackAndAllohaDoesNotRepeatSession() = runBlocking {
        assertFailsWith<IOException> {
            PlaybackRoute.Alloha.resolveAdaptively(true, { throw IOException("session failed") }, { error("retry") })
        }
        assertSame(stream, PlaybackRoute.Alloha.resolveAdaptively(true, { throw UnsupportedAllohaBootstrap() }, { stream }))
        assertSame(stream, PlaybackRoute.Cvh.resolveAdaptively(true, { throw IOException("layout") }, { stream }))
        assertFailsWith<SourceHttpRestricted> {
            PlaybackRoute.Page.resolveAdaptively(true, { throw PlayerLayoutChanged("layout") }, { throw SourceHttpRestricted(429) })
        }
        Unit
    }

    @Test
    fun manifestSurvivesSubsequentMp4SegmentCapture() {
        val manifest = CapturedPlayback("https://cdn.test/index.mpd", "application/dash+xml", emptyMap(), null)
        val segment = CapturedPlayback("https://cdn.test/video-init.mp4", "video/mp4", emptyMap(), null)
        assertSame(manifest, manifest.mergeWith(segment))
        assertSame(manifest, segment.mergeWith(manifest))
    }

    @Test
    fun filtersKnownAdvertisingWithoutMatchingSignedParameters() {
        for (url in listOf(
            "https://pubads.g.doubleclick.net/gampad/ads", "https://imasdk.googleapis.com/js/sdkloader/ima3.js",
            "https://cdn.test/AdS/video.mp4", "https://cdn.test/preroll.m3u8?x=3", "https://cdn.test/vast/clip.mpd",
        )) {
            assertTrue(PlayerWebPolicy.isAdvertising(url), url)
            assertFailsWith<IOException> { playbackRoute(url, PlaybackProvider.Unknown) { false } }
        }
        for (url in listOf(
            "https://notdoubleclick.net/episode.mp4", "https://doubleclick.net.cdn.test/episode.mp4",
            "https://cdn.test/downloads/episode.mp4?token=ads&ad=https://doubleclick.net/preroll.mp4",
            "https://cdn.test/ads/player.js", "https://imasdk.googleapis.com/other.js",
        )) assertFalse(PlayerWebPolicy.isAdvertising(url), url)
        assertNull("""<?xml version="1.0"?><VAST version="3"><MediaFile>https://cdn.test/clip.mp4</MediaFile></VAST>"""
            .pageStreamUrl(stream.url))
        assertNull("""{"preroll":"https://cdn.test/clip.mp4","preview":"https://cdn.test/s.mp4"}""".pageStreamUrl(stream.url))
        assertEquals(stream.url, """{"download":"https://cdn.test/episode.mp4"}""".pageStreamUrl(stream.url))
    }
}
