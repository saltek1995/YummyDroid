package me.yummydroid.app.data

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class CvhPlaylistSelectionTest {
    @Test
    fun missingIframeSeasonDoesNotRejectSeasonTwoPlaylistItem() {
        assertTrue(
            cvhPlaylistItemMatchesEpisode(
                requestedSeason = null,
                requestedEpisode = 5,
                itemSeason = 2,
                itemEpisode = 5,
            ),
        )
    }

    @Test
    fun explicitIframeSeasonStillFiltersPlaylistItem() {
        assertFalse(
            cvhPlaylistItemMatchesEpisode(
                requestedSeason = 1,
                requestedEpisode = 5,
                itemSeason = 2,
                itemEpisode = 5,
            ),
        )
    }

    @Test
    fun differentEpisodeIsRejectedWhenSeasonIsMissing() {
        assertFalse(
            cvhPlaylistItemMatchesEpisode(
                requestedSeason = null,
                requestedEpisode = 5,
                itemSeason = 2,
                itemEpisode = 6,
            ),
        )
    }

    @Test
    fun missingEpisodeAfterPlaylistEndIsUnavailable() {
        val items = (1..13).map { CvhItemDto(episode = it, voiceStudio = "Studio") }
        assertNull(items.selectCvhItem(season = 1, episode = 14, priorityVoices = listOf("Studio")))
    }

    @Test
    fun studioNamesAreNeverMatchedByPrefixOrByGenericTranslationType() {
        val studio = CvhItemDto(vkId = "studio", episode = 1, voiceStudio = "Studio", voiceType = "Озвучка")
        val larger = studio.copy(vkId = "larger", voiceStudio = "Studio Plus")
        val otherSubs = studio.copy(vkId = "other", voiceType = "Субтитры", voiceStudio = "Other")
        val subs = studio.copy(vkId = "subs", voiceType = "Субтитры")
        fun select(vararg items: CvhItemDto, name: String) = items.toList().selectCvhItem(null, 1, listOf(name))

        assertNull(select(larger, name = "Studio"))
        assertNull(select(studio, name = "Studio Plus"))
        assertNull(select(studio, otherSubs, name = "Субтитры Studio"))
        assertNull(select(studio, larger, name = "Озвучка"))
        assertNull(select(studio, name = "StudioDUB"))
        assertEquals(studio, select(subs, larger, studio, name = "Озвучка Studio"))
        assertEquals(subs, select(studio, otherSubs, subs, name = "Субтитры Studio"))
        assertEquals(subs, select(subs, name = "Subtitles Studio"))
        assertEquals(larger, select(studio, larger, name = "STUDIO-Plus"))
    }

    @Test
    fun providerNameForTheSelectedStudioHasPriorityOverItsDisplayName() {
        val older = CvhItemDto(vkId = "legacy", episode = 1, voiceStudio = "AniLibria")
        val current = older.copy(vkId = "current", voiceStudio = "AniLiberty")
        val names = listOf("AniLiberty", "Озвучка AniLibria")
        assertEquals(current, listOf(older, current).selectCvhItem(null, 1, names))
        assertNull(listOf(older, current).selectCvhItem(null, 1, emptyList()))
        assertNull(listOf(current, current.copy(vkId = "duplicate")).selectCvhItem(null, 1, names))
    }

    @Test
    fun sparsePlaylistOnlyMatchesTheRequestedEpisodeAndSeason() {
        val items = listOf(
            CvhItemDto(vkId = "previous", episode = 13, season = 1),
            CvhItemDto(vkId = "other-season", episode = 14, season = 2),
            CvhItemDto(vkId = "next", episode = 15, season = 1),
        )
        assertNull(items.selectCvhItem(season = 1, episode = 14, priorityVoices = emptyList()))
        assertEquals("next", items.selectCvhItem(season = 1, episode = 15, priorityVoices = emptyList())?.vkId)
    }
}
