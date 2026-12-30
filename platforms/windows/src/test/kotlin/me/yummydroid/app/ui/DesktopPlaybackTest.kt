package me.yummydroid.app.ui

import java.io.IOException
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlinx.coroutines.*
import me.yummydroid.app.data.PreferredQuality
import me.yummydroid.app.data.ResolvedVideoStream
import me.yummydroid.app.data.UnsupportedDownloadFormat
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import me.yummydroid.app.data.VideoVariant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DesktopPlaybackTest {
    private fun video(url: String, player: String = "Player") = VideoVariant(
        id = 42, animeId = 7, player = player, dubbing = "Voice", episode = "1",
        url = url, index = 1, durationSeconds = null, views = 0,
    )

    @Test
    fun browserOffersOnlyAPublicPageAndOfflinePlaybackStaysLocal() {
        val page = video("https://stream.test/1?token=secret")
        assertEquals(PlayerBrowserTarget(me.yummydroid.app.animePageLink(page.animeId), true), page.playerBrowserTarget(false))
        val external = video("https://www.youtube.com/embed/abcdefghijk", "YouTube")
        assertEquals(PlayerBrowserTarget("https://www.youtube.com/watch?v=abcdefghijk", false), external.playerBrowserTarget(false))
        assertNull(external.copy(url = page.url).playerBrowserTarget(false))
        assertNull(page.playerBrowserTarget(true))
        assertNull(external.playerBrowserTarget(true))
    }

    @Test
    fun signedMp4IsPreservedAndOnlyThePathDeterminesDirectTransfer() {
        val direct = video("https://cdn.example.test/path/part.MP4?sig=abc%2F123#t=10")
        assertEquals(direct.url, desktopPlaybackSource(direct).toString())
        assertTrue(canDownloadDesktopVideo(direct))
        assertEquals("YummyDroid-7-42.mp4", desktopMp4FileName(direct))
        for (page in listOf("embed?id=film.mp4", "player#file.mp4", "video.mp4/index.html", "stream.m3u8", "a.mpd")) {
            val source = video("https://example.test/$page")
            assertEquals(source.url, desktopPlaybackSource(source).toString())
            assertEquals(page in setOf("stream.m3u8", "a.mpd"), desktopDownloadSource(source) != null)
            assertTrue(canDownloadDesktopVideo(source))
        }
    }

    @Test
    fun providerCannotSelectALocalFileOrSupplyUnsafeUrls() {
        assertEquals("https://example.test/video.mp4", desktopPlaybackSource(video("//example.test/video.mp4")).toString())
        for (url in listOf(
            "", "//127.0.0.1/video.mp4", "//host/share", "https://user@old.yummyani.me/1.mp4", "http://example.test/movie.mp4",
            "file:///C:/movie.mp4", """\\host\share\movie.mp4""", "javascript:alert(1)",
            "https://localhost/movie.mp4", "https://internal.localhost/movie.mp4",
            "https://127.0.0.1/movie.mp4", "https://[::1]/movie.mp4", "https://media.local./movie.mp4",
            "https://user@example.test/movie.mp4", "https://@example.test/movie.mp4",
            """https://example.test\@other.test/movie.mp4""", "https://example.test/\r\nmovie.mp4",
            "https://example.test:99999/video.mp4",
        )) {
            val source = video(url).copy(localPlaybackUrl = "file:///C:/movie.mp4")
            assertNull(url, desktopPlaybackSource(source))
            assertFalse(url, canDownloadDesktopVideo(source))
            assertFalse(url, canDownloadDesktopVideo(video(url.replace("movie.mp4", "movie.m3u8"))))
        }
    }

    @Test
    fun manifestsAndResolvablePagesAreCandidatesButOnlyManifestsAreDirect() {
        val direct = video("https://cdn.example.test/path/part.M3U8?sig=abc%2F123")
        val page = video("https://cdn.example.test/player?file=part.m3u8").copy(id = 43)
        assertEquals(direct.url, desktopDownloadSource(direct).toString())
        assertNull(desktopDownloadSource(page))
        assertEquals(listOf(direct, page), DesktopEpisodeSources(7L, listOf(direct, page)).downloads)
        val yummy = video("https://yummyplayer.me/player/7/1", "Yummy").copy(id = 44)
        assertFalse(canDownloadDesktopVideo(yummy))
        assertFalse(canDownloadDesktopVideo(yummy.copy(url = direct.url)))
        assertEquals(listOf(direct), DesktopEpisodeSources(7L, listOf(yummy, direct)).downloads)
        assertFalse(canDownloadDesktopVideo(video("https://yummyplayer.me/player/7", "Yummy")))
        assertFalse(canDownloadDesktopVideo(video("https://cdn.example.test/video.wmv")))
    }

    @Test
    fun downloadPickerKeepsProviderAlternativesButRequiresMp4CompatibleDirectFiles() {
        val page = video("https://player.test/episode")
        val manifest = video("//cdn.test/stream.mpd").copy(id = 43)
        val nativeOnly = video("//cdn.test/file.webm").copy(id = 44)
        val local = video("https://internal.local/episode").copy(id = 45)
        val sources = DesktopEpisodeSources(7L, listOf(page, nativeOnly, manifest, local))
        assertEquals(listOf(page, manifest), sources.downloads)
        assertEquals(listOf(page, nativeOnly, manifest, local), sources.catalog.videos)
    }

    @Test
    fun providerDiscoveryAndTransferRequireTheSameSupportedContainer() {
        val stream = ResolvedVideoStream("https://cdn.test/media", null, emptyMap())
        for (type in listOf("video/webm", "video/x-matroska", "text/html", null)) {
            assertFailsWith<UnsupportedDownloadFormat> { stream.copy(mimeType = type).requireDesktopDownloadFormat() }
        }
        assertFailsWith<UnsupportedDownloadFormat> {
            stream.copy(url = "https://cdn.test/file.mp4", mimeType = "video/webm").requireDesktopDownloadFormat()
        }
        for (type in listOf("video/mp4; codecs=avc1", "application/dash+xml", "application/vnd.apple.mpegurl")) {
            val resolved = stream.copy(mimeType = type)
            assertEquals(resolved, resolved.requireDesktopDownloadFormat())
        }
        for (extension in listOf("m3u8", "mpd", "m4v", "mp4")) {
            val resolved = stream.copy(url = "https://cdn.test/episode.$extension?token=short")
            assertEquals(resolved, resolved.requireDesktopDownloadFormat())
        }
    }

    @Test
    fun externalServicesUseValidatedPublicWatchLinks() {
        val embedded = video("https://www.youtube.com/embed/abcdefghijk?autoplay=1", "YouTube")
        assertEquals("https://www.youtube.com/watch?v=abcdefghijk", desktopPlaybackSource(embedded).toString())
        assertNull(desktopPlaybackSource(video("https://example.test/redirect.mp4", "YouTube")))
        val id = "0123456789abcdef0123456789abcdef"
        val rutube = video("https://rutube.ru/play/embed/$id", "RUTUBE")
        assertEquals("https://rutube.ru/video/$id/", desktopPlaybackSource(rutube).toString())
    }

    @Test
    fun playerRetainsTheChoiceOfProviderOnFailureAndStopsAcceptingEventsOnBack() = runBlocking {
        val page = video("https://player.example.test/embed", "Alloha")
        val alternate = video("https://cdn.example.test/1.mp4").copy(id = 43)
        val player = DesktopPlayback()
        val progress = mutableListOf<Long>()
        val job = launch(start = CoroutineStart.UNDISPATCHED) {
            player.playEpisodes("Title", DesktopEpisodePlayback(DesktopEpisodeQueue(listOf(page, alternate), 0), emptyMap()), 1000) { _, time, _ -> progress += time }
        }
        val open = assertNotNull(player.session)
        assertEquals(page, open.initial)
        assertEquals(2, open.videos.size)
        assertEquals(1000L, open.resume(page))
        open.record(alternate, 2000, 3000)
        open.record(alternate, 4000, 3000)
        open.finished.complete(null)
        open.record(alternate, 2100, 3000)
        job.join()
        assertEquals(listOf(2000L), progress)
        assertNull(player.session)
        assertNull(player.completedVideoId)
    }

    @Test
    fun onlyExplicitEndCompletesAnEpisodeAndCancellationDropsTheSurface() = runBlocking {
        val page = video("https://player.example.test/embed")
        val player = DesktopPlayback()
        suspend fun start() = launch(start = CoroutineStart.UNDISPATCHED) {
            player.playEpisodes("Title", DesktopEpisodePlayback(DesktopEpisodeQueue(listOf(page), 0), emptyMap()), 0) { _, _, _ -> error("no progress") }
        }
        val job = start()
        assertNotNull(player.session).finished.complete(page.id)
        job.join()
        assertEquals(page.id, player.completedVideoId)
        val next = start()
        val cancelled = assertNotNull(player.session)
        next.cancelAndJoin()
        assertNull(player.session)
        assertNull(player.completedVideoId)
        assertFalse(cancelled.finished.complete(page.id))
    }

    @Test
    fun rateLimitsPreserveTheSourceDeadline() = runBlocking {
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(429).message("Wait")
                .header("Retry-After", "90").body("".toResponseBody()).build()
        }.build()
        val before = System.currentTimeMillis()
        val failure = assertFailsWith<me.yummydroid.app.data.PlaybackHttpException> {
            resolveDesktopMedia(video("https://player.test/1"), PreferredQuality.Auto, client)
        }
        assertEquals(429, failure.statusCode)
        assertTrue(assertNotNull(failure.retryAtEpochMs) >= before + 90_000L)
    }

    @Test
    fun staticPlayerAndDownloadUseOnlyAnActualMediaSource() = runBlocking<Unit> {
        val page = video("https://player.example.test/video", "Alloha")
        var html = """<video><source src="https://cdn.example.test/episode.mp4" type="video/mp4"></video>"""
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body(html.toResponseBody()).build()
        }.build()
        assertTrue(canDownloadDesktopVideo(page))
        val resolved = resolveDesktopMedia(page, PreferredQuality.Auto, client)
        assertEquals("https://cdn.example.test/episode.mp4", resolved.url)
        html = "<html>Empty</html>"
        assertFailsWith<IOException> { resolveDesktopMedia(page, PreferredQuality.Auto, client) }
        html = """<video src="file:///C:/other.mp4"></video>"""
        assertFailsWith<IOException> { resolveDesktopMedia(page, PreferredQuality.Auto, client) }
    }

    @Test
    fun downloadChecksTheContainerBeforePublishingAFile() {
        val mp4 = byteArrayOf(0, 0, 0, 24) + "ftypisom".encodeToByteArray() + ByteArray(4)
        assertTrue(hasDesktopMp4Header(mp4, 1024))
        assertTrue(hasDesktopMp4Header(mp4, -1))
        assertFalse(hasDesktopMp4Header(mp4, 24))
        assertFalse(hasDesktopMp4Header(mp4.copyOf(8), 1024))
        assertFalse(hasDesktopMp4Header("<html>sign in</html>".encodeToByteArray(), 1024))
        assertFalse(hasDesktopMp4Header(byteArrayOf(0, 0, 0, 24) + "ftypavif".encodeToByteArray() + ByteArray(4), 1024))
    }
}
