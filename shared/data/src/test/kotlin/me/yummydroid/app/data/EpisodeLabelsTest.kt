package me.yummydroid.app.data

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.runBlocking

class EpisodeLabelsTest {
    @Test
    fun titlesWithoutAUsableMyAnimeListIdHaveNoEpisodeFlags() = runBlocking {
        assertEquals(EpisodeLabels(), loadEpisodeLabels(0L))
        assertEquals(EpisodeLabels(), loadEpisodeLabels(-1L))
    }
}
