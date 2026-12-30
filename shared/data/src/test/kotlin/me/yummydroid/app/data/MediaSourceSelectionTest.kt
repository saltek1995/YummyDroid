package me.yummydroid.app.data

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class MediaSourceSelectionTest {
    private val video = VideoVariant(
        id = 12L, animeId = 3L, player = "CVH", dubbing = "Studio", episode = "5",
        url = "https://cdn.test/episode.MP4?token=abc%2F123&cover=other.mpd#t=15",
        index = 5, durationSeconds = null, views = 0L,
    )
    private val direct = DownloadSourcePolicy.DirectMedia
    private val resolver = DownloadSourcePolicy.ProviderResolver
    private val mp4Resolver = DownloadSourcePolicy.Mp4ProviderResolver

    @Test
    fun bothWritersAcceptPublicPagesAndNormalizedMediaBeforeResolution() {
        for (link in listOf(
            video.url, "//cdn.test/master.M3U8?sig=foo%2Fbar", "/episode/stream.mpd", "//cdn.test/file.M4V",
            "https://player.test/embed?id=episode.mp4", "//kodikplayer.com/episode/12", "/iframeCVH.html?id=12",
        )) {
            val source = video.copy(url = link)
            assertTrue(source.supportsDownload(resolver), link)
            assertTrue(source.supportsDownload(mp4Resolver), link)
        }
        assertEquals("video/mp4", "episode.M4V".mimeTypeFromFileName())
        for (suffix in listOf("WEBM", "mkv")) {
            val source = video.copy(url = "//cdn.test/episode.$suffix?name=trailer.mp4")
            assertTrue(source.supportsDownload(resolver), suffix)
            assertFalse(source.supportsDownload(mp4Resolver), suffix)
        }
    }

    @Test
    fun neitherWriterOffersUnsafeSourcesOrUsesLocalDataToMakeThemEligible() {
        val invalid = listOf(
            "", "https://", "https://cdn.test/a b", "https://cdn.test/%GG", "http://cdn.test/episode.mp4",
            "file:///local.mp4", "content://downloads/episode", "javascript:alert(1)", "//host/share",
            "https://localhost/episode", "https://cdn.local./episode", "https://internal.localhost/episode",
            "//127.0.0.1/episode.mp4", "https://[::1]/episode", "https://user:pass@cdn.test/episode",
            "https://@cdn.test/episode", "https://cdn.test:0/episode", "https://cdn.test:65536/episode",
            "https://cdn.test/episode.wmv", "//cdn.test/ads/episode", "/ads/episode.mp4",
            "https://yummyplayer.me/player/12?poster=cover.mp4",
        ).map { video.copy(url = it) } + listOf(video.copy(player = "YouTube"), video.copy(player = "RUTUBE"))
        for (source in invalid) {
            val local = source.copy(localPlaybackUrl = "file:///saved.mp4", localBytes = 32)
            assertFalse(local.supportsDownload(resolver), source.url)
            assertFalse(local.supportsDownload(mp4Resolver), source.url)
        }
    }

    @Test
    fun bothClientsDiscoverProviderPagesAndExcludeExternalFramesAndAds() {
        val discovery = DownloadSourcePolicy.ProviderResolver
        val page = video.copy(url = "https://player.test/embed/12")
        assertTrue(page.supportsDownload(discovery))
        assertTrue(video.supportsDownload(discovery))
        assertTrue(page.copy(player = "Unknown").supportsDownload())
        assertFalse(page.copy(player = "Yummy").supportsDownload(discovery))
        assertFalse(page.copy(player = "YouTube").supportsDownload(discovery))
        assertTrue(page.copy(url = "https://cdn.test/episode.mpd").supportsDownload())
        assertFalse(page.copy(url = "https://cdn.test/ads/clip.mp4").supportsDownload(discovery))
    }

    @Test
    fun signedUrlsRetainTheirExactPathQueryAndFragment() {
        for (link in listOf(
            video.url, "https://cdn.test/episode.mpd?sig=abc", "http://cdn.test/main.M3U8?sig=ads%2Ffile.webm",
            "https://cdn.test/episode.M4V?token=abc%2Fdef",
        )) {
            val source = video.copy(url = link)
            assertEquals(link, source.directPlaybackUrl())
            assertEquals(link, source.directDownloadUrl())
            assertTrue(source.supportsDownload(direct))
        }
        for (extension in listOf("webm", "mkv", "mov", "avi", "wmv", "mpg", "mpeg")) {
            val source = video.copy(url = "https://cdn.test/file.$extension?token=filename.mp4")
            assertEquals(source.url, source.directPlaybackUrl())
            assertNull(source.directDownloadUrl())
        }
    }

    @Test
    fun pagesAndNonMediaUrlsNeverBecomeDirectThroughMetadata() {
        for (link in listOf(
            "https://player.test/watch?url=https://cdn.test/episode.mp4", "https://player.test/page#episode.m3u8",
            "https://player.test/movie.mp4/index.html", "https://cdn.test/ads/clip.mp4",
            "https://user@cdn.test/movie.mp4", "https://@cdn.test/movie.mp4", "https://cdn.test:65536/video.mp4",
            "//cdn.test/movie.mp4", "file:///C:/movie.mp4", "content://local/file.mp4", "javascript:movie.mp4",
        )) {
            val source = video.copy(
                url = link, localPlaybackUrl = "file:///local.mp4", sourceQualities = listOf(SourceQuality(1080)),
            )
            assertNull(source.directPlaybackUrl(), link)
            assertFalse(source.supportsDownload(direct), link)
        }
        for (service in listOf("YouTube", "RUTUBE")) {
            val external = video.copy(player = service, localPlaybackUrl = "file:///download.mp4")
            assertNull(external.directPlaybackUrl())
            assertNull(external.directDownloadUrl())
        }
    }

    @Test
    fun interactiveProviderIsNeverAFileCandidateEvenWithDirectMedia() {
        val page = video.copy(id = 6L, url = "https://player.test/embed")
        val frame = page.copy(id = 7L, player = "Yummy", url = "//yummyplayer.me/player/3/5")
        val available = listOf(
            page, frame, video, video.copy(id = 10L, dubbing = "Other"), video.copy(id = 11L, episode = "6"),
        )
        assertTrue(available.downloadCandidatesFor(page, direct).isEmpty())
        assertEquals(listOf(page), available.downloadCandidatesFor(page, resolver))
        assertTrue(available.downloadCandidatesFor(frame, resolver).isEmpty())
        assertFalse(frame.supportsDownload(resolver))
        assertFalse(frame.supportsDownload(direct))
        assertFalse(frame.copy(url = "https://yummyplayer.me.example.org/player/3/5").supportsDownload(resolver))
        assertFalse(frame.copy(url = "//cdn.test/episode.webm").supportsDownload(resolver))
        for (name in listOf("Плеер Yummy", "YummyPlayer", "Yummy Player")) {
            val file = frame.copy(player = name, url = "https://cdn.test/episode.mp4")
            assertEquals(file.url, file.directPlaybackUrl())
            assertNull(file.directDownloadUrl())
            assertTrue(DownloadSourcePolicy.entries.none(file::supportsDownload))
        }
        val known = video.copy(sourceQualities = listOf(SourceQuality(720)))
        assertTrue(known.canMaybeProvideDownloadQuality(PreferredQuality.P720, direct))
        assertFalse(known.canMaybeProvideDownloadQuality(PreferredQuality.P1080, direct))
    }

    @Test
    fun anAddressRefreshRequiresAnUnambiguousMatchForTheSameSiteVideo() {
        val refreshed = video.copy(url = "https://cdn.test/episode.mp4?token=renewed")
        val mirror = video.copy(url = "https://mirror.test/episode.mp4")
        assertEquals(listOf(video), listOf(mirror, video).downloadCandidatesFor(video))
        assertEquals(listOf(refreshed), listOf(refreshed, refreshed).downloadCandidatesFor(video))
        assertTrue(listOf(mirror, refreshed).downloadCandidatesFor(video).isEmpty())
        assertTrue(listOf(refreshed.copy(id = 0)).downloadCandidatesFor(video.copy(id = 0)).isEmpty())
    }

    @Test
    fun explicitStaticQualitiesBelongToOneVideoAndPreserveSignedLinks() {
        val body = """
            <video>
              <source src="playlist.m3u8">
              <source label="720p" src="/e5.mp4?token=a%2Fb&amp;id=5">
              <source label="720p" src="/mirror.mp4">
              <source label="480p" src="/low.mp4">
              <source label="1080p" src="/ads/clip.mp4">
            </video>
            <video src="/episode-6-1080p.mp4"></video>
        """.trimIndent()
        val base = "https://cdn.test/watch/5"
        val auto = assertNotNull(body.selectPageMedia(base, PreferredQuality.Auto))
        assertEquals("https://cdn.test/watch/playlist.m3u8", auto.selected.url)
        val fixed = assertNotNull(body.selectPageMedia(base, PreferredQuality.P720))
        assertEquals(4, fixed.sources.size)
        assertEquals(listOf(SourceQuality(720), SourceQuality(480)), fixed.availableQualities)
        assertEquals("https://cdn.test/e5.mp4?token=a%2Fb&id=5", fixed.selected.url)
        assertNull("<html>sign in</html>".selectPageMedia(base, PreferredQuality.Auto))
    }
}
