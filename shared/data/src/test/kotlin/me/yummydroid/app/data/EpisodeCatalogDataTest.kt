package me.yummydroid.app.data

import java.util.Locale
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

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
        assertEquals(mapOf("https://cdn.test/1.jpg" to "https://cdn.test/1-small.jpg"), details.screenshotFallbacks)
    }

    @Test
    fun unsafeAndMalformedOriginalsDoNotHideUsableGalleryFramesOrBecomeDecoderInputs() {
        val details = AnimeDto(
            poster = PosterDto(fullsize = "file:///private", small = "//images.test/cover"),
            randomScreenshots = listOf(
                ScreenshotDto(ScreenshotSizesDto("https://127.0.0.1/image", "//images.test/1.jpg")),
                ScreenshotDto(ScreenshotSizesDto("https://user:pass@images.test/private", "/2.jpg")),
                ScreenshotDto(ScreenshotSizesDto("content://private/3", "http://images.test/3")),
                ScreenshotDto(ScreenshotSizesDto("//images.test/4.jpg#fragment", "//images.test/4-small.jpg?sig=secret")),
                ScreenshotDto(ScreenshotSizesDto("//images.test/4.jpg", "file:///private")),
            ),
            videos = listOf(VideoDto(screenshot = "invalid", preview = "//images.test/5.jpg")),
        ).toDetails(Locale.ROOT)
        assertEquals("https://images.test/cover", details.posterUrl)
        assertEquals(
            listOf("https://images.test/1.jpg", DEFAULT_SITE_BASE_URL + "2.jpg", "https://images.test/4.jpg", "https://images.test/5.jpg"),
            details.screenshots,
        )
        assertEquals(mapOf("https://images.test/4.jpg" to "https://images.test/4-small.jpg?sig=secret"), details.screenshotFallbacks)
        assertFalse("secret" in Json.encodeToString(AnimeDetails.serializer(), details))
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
