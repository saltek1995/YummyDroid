package me.yummydroid.app.data

import java.util.Locale
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertSame

class EpisodeCatalogDataTest {
    @Test
    fun sourceAndEpisodeKeysAreDerivedAgainOnCopyAndCacheRead() {
        val source = VideoDto(
            number = "0001",
            data = VideoDataDto(player = "CVH", dubbing = "Озвучка A"),
        )
        val first = AnimeDto(videos = listOf(source)).toVideoVariants().single()
        val alternate = first.copy(episode = "2,50", player = "Kodik", dubbing = "Озвучка B")
        val encoded = Json.encodeToString(VideoVariant.serializer(), alternate)
        val decoded = Json.decodeFromString(VideoVariant.serializer(), encoded)
        assertFalse("episodeKey" in encoded || "labels" in encoded || "voiceKey" in encoded)
        assertEquals("1", first.matchingEpisodeKey)
        assertEquals("a", first.matchingVoiceKey)
        assertEquals("2.5", decoded.matchingEpisodeKey)
        assertEquals(2.5, decoded.episodeOrderValue())
        assertEquals("b", decoded.matchingVoiceKey)
        assertEquals("kodikb", decoded.matchingSourceKey)
        assertEquals(2, decoded.providerRank)
        val online = listOf(first, decoded)
        assertSame(online, online.withOfflineDownloads(emptyList()))
    }

    @Test
    fun galleryKeepsTheOriginalAndFallsBackOnlyWhenItIsMissing() {
        val details = AnimeDto(
            poster = PosterDto(fullsize = "//cdn.test/original.jpg", small = "//cdn.test/icon.jpg"),
            randomScreenshots = listOf(
                ScreenshotDto(ScreenshotSizesDto(full = "//cdn.test/1.jpg", small = "//cdn.test/1-small.jpg")),
                ScreenshotDto(ScreenshotSizesDto(full = " ", small = "//cdn.test/2.jpg")),
            ),
            videos = listOf(
                VideoDto(screenshot = "//cdn.test/1.jpg", preview = "//cdn.test/1-preview.jpg"),
                VideoDto(screenshot = "//cdn.test/3.jpg", poster = "//cdn.test/cover.jpg", preview = "//cdn.test/preview.jpg"),
                VideoDto(preview = "//cdn.test/4.jpg"),
            ),
        ).toDetails(Locale.ROOT)
        assertEquals("https://cdn.test/original.jpg", details.posterUrl)
        assertEquals((1..4).map { "https://cdn.test/$it.jpg" }, details.screenshots)
    }

    @Test
    fun screenshotScanStopsWhenTheVisibleGalleryIsFull() {
        var reads = 0
        val videos = object : AbstractList<VideoDto>() {
            override val size = 6000
            override fun get(index: Int): VideoDto {
                reads++
                return VideoDto(preview = "https://example.com/${index / 2}.jpg")
            }
        }
        val screenshots = AnimeDto(videos = videos).toDetails(Locale.ROOT).screenshots
        assertEquals(24, screenshots.size)
        assertEquals(47, reads)
    }
}
