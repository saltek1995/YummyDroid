package me.yummydroid.app.ui

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import me.yummydroid.app.data.downloadPlanVoiceKey
import me.yummydroid.app.playbackSourceVideo

class EpisodeActionTargetsTest {
    private val current = playbackSourceVideo(5, "CVH", 5, "")
    private val voice = current.downloadPlanVoiceKey

    @Test
    fun localFilesHaveNoSiteActionsOrManualMarksEvenInBulkSelections() {
        val local = current.copy(id = 0, episode = "4")
        val displayed = listOf(local, current)
        assertFalse(local.hasSiteEpisodeActions)
        assertFalse(current.copy(animeId = 0).hasSiteEpisodeActions)
        assertTrue(episodeMarkTargets(local, displayed, voice).isEmpty())
        assertEquals(
            mapOf(EpisodeMarkScope.Current to listOf(current)),
            episodeMarkTargets(current, displayed, voice),
        )
    }

    @Test
    fun earlierExcludesSelectedAndBulkEditsRespectVoiceAndPlayerOrder() {
        val first = current.copy(id = 1, episode = "1")
        val special = current.copy(id = 2, episode = "1.5")
        val next = current.copy(id = 6, episode = "6", player = "Kodik")
        val displayed = listOf(
            first, first.copy(id = 10, episode = "01.0"), special,
            current.copy(id = 3, episode = "3", dubbing = "Субтитры AniLibria"),
            current.copy(id = 4, episode = "4", dubbing = "Other"),
            current, next, next.copy(id = 7, episode = "7", animeId = 999),
        )
        val targets = episodeMarkTargets(current, displayed, voice)
        assertEquals(listOf(current), targets[EpisodeMarkScope.Current])
        assertEquals(listOf(first, special), targets[EpisodeMarkScope.Earlier])
        assertEquals(listOf(first, special, current), targets[EpisodeMarkScope.ThroughCurrent])
        assertEquals(listOf(first, special, current, next), targets[EpisodeMarkScope.All])
    }

    @Test
    fun fallbackVoiceCanOnlyChangeTheExplicitEpisodeAndFirstEpisodeHasNoEarlierOption() {
        val fallback = current.copy(id = 3, episode = "3", dubbing = "Other")
        val displayed = listOf(fallback, current, current.copy(id = 6, episode = "6"))
        assertEquals(
            mapOf(EpisodeMarkScope.Current to listOf(fallback)),
            episodeMarkTargets(fallback, displayed, voice),
        )
        assertFalse(EpisodeMarkScope.Earlier in episodeMarkTargets(current, displayed, voice))
        assertFalse(EpisodeMarkScope.ThroughCurrent in episodeMarkTargets(current, displayed, voice))
        assertEquals(setOf(EpisodeMarkScope.Current), episodeMarkTargets(current, listOf(current), voice).keys)
    }
}
