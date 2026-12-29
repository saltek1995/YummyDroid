package me.yummydroid.app.data

import kotlin.test.Test
import kotlin.test.assertSame

class OfflineEpisodeCatalogTest {
    @Test
    fun emptyDownloadsKeepTheOriginalOnlineCatalog() {
        val first = VideoVariant(
            id = 1, animeId = 1, episode = "0001", player = "CVH", dubbing = "A",
            url = "", index = 0, durationSeconds = null, views = 0,
        )
        val online = listOf(first, first.copy(episode = "2,50", player = "Kodik", dubbing = "B"))
        assertSame(online, online.withOfflineDownloads(emptyList()))
    }
}
