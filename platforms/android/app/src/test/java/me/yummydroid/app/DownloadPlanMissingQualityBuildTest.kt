package me.yummydroid.app

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class DownloadPlanMissingQualityBuildTest {
    @Test
    fun emptyQualitySelectionReportsEveryEpisodeAsMissingQuality() {
        val episodes = listOf(planEpisode(1), planEpisode(2, episode = "2"))
        val result = testDownloadPlan(episodes, voices = listOf(episodes.first()), qualities = emptyList())

        assertEquals(2, result.totalEpisodes)
        assertEquals(0, result.selectedVoiceCount)
        assertEquals(2, result.missingSelectedQuality)
        assertEquals(0, result.scheduledCount)
        assertTrue(result.plan.qualityNames.isEmpty())
    }
}
