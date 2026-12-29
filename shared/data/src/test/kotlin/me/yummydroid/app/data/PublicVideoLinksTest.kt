package me.yummydroid.app.data

import java.util.Locale
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class PublicVideoLinksTest {
    @Test
    fun publicVideoPagesDiscardIframeParametersAndRejectUntrustedUrls() {
        val id = "0123456789abcdef0123456789abcdef"
        assertEquals(
            "RUTUBE" to "https://rutube.ru/video/$id/",
            "//rutube.ru/play/embed/$id?autoplay=1".publicVideoLink(),
        )
        assertEquals("VK Video" to "https://vkvideo.ru/video8_9", "https://vkvideo.ru/video8_9".publicVideoLink())
        listOf(
            "https://vk.com.evil.test/video8_9",
            "https://evil.test@vk.com/video8_9",
            "https://vk.com/video_ext.php?oid=-7&id=123%26redirect",
            "https://vk.com:8443/video8_9",
            "https://rutube.ru/link/$id",
            "https://rutube.ru/video/abc",
            "https://youtube.com/redirect?q=https://other.test/",
            "intent://youtube.com/watch?v=abc_123-xyz",
        ).forEach { assertNull(it.publicVideoLink(), it) }
    }

    @Test
    fun detailsKeepTheExactEpisodeTimestampIndependentOfTheFormattedText() {
        val details = AnimeDto(episodes = EpisodesDto(nextDate = 1_800_000_123L)).toDetails(Locale.ENGLISH)
        assertEquals(1_800_000_123L, details.nextEpisodeAtSeconds)
        assertEquals(0L, AnimeDto().toDetails(Locale.ENGLISH).nextEpisodeAtSeconds)
    }
}
