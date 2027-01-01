package me.yummydroid.app

import kotlin.test.Test
import kotlin.test.assertEquals
import me.yummydroid.app.data.PreferredQuality
import me.yummydroid.app.data.matchingVoiceKey

class DownloadPlanPriorityTest {
    @Test
    fun missingQualityNeverSubstitutesAnotherVoiceOrResolution() {
        val firstVoice720 = planEpisode(1, quality = 720)
        val secondVoice1080 = planEpisode(2, player = "Kodik", dubbing = "Voice B", quality = 1080)

        val result = testDownloadPlan(
            videos = listOf(firstVoice720, secondVoice1080),
            voices = listOf(firstVoice720, secondVoice1080),
        )

        assertEquals(0, result.scheduledCount)
        assertEquals(1, result.missingQualityCoverage.count)
    }

    @Test
    fun multipleQualitiesRequireAnExplicitChoice() {
        val low = planEpisode(1, player = "Kodik", quality = 720)
        val high = planEpisode(2, quality = 1080)

        val result = testDownloadPlan(
            videos = listOf(low, high),
            voices = listOf(high),
            qualities = listOf(PreferredQuality.P720, PreferredQuality.P1080),
        )

        assertEquals(0, result.scheduledCount)
        assertEquals(0, result.plan.items.size)
    }

    @Test
    fun sourcePriorityWinsForUnsortedCandidatesWithSameVoiceAndQuality() {
        val lowerPriority = planEpisode(1, player = "Kodik")
        val higherPriority = planEpisode(2, player = "CVH")

        val result = testDownloadPlan(
            videos = listOf(lowerPriority, higherPriority),
            voices = listOf(higherPriority),
        )

        assertEquals(higherPriority.id, result.plan.items.single().videoId)
    }

    @Test
    fun episodeRangesRestrictSelectedVoiceWithoutChangingVoicePriority() {
        val voiceA = (1L..3L).map { planEpisode(it, episode = it.toString()) }
        val voiceB = (1L..3L).map { planEpisode(it + 3, episode = it.toString(), player = "Kodik", dubbing = "Voice B") }

        val result = testDownloadPlan(
            videos = voiceA + voiceB,
            voices = listOf(voiceA.first(), voiceB.first()),
            episodeSelectionsByVoice = mapOf(
                voiceA.first().matchingVoiceKey to parseDownloadEpisodeSelection("1-2").selection,
                voiceB.first().matchingVoiceKey to parseDownloadEpisodeSelection("3").selection,
            ),
        )

        assertEquals(listOf(voiceA[0].id, voiceA[1].id, voiceB[2].id), result.plan.items.map { it.videoId })
        assertEquals(0, result.excludedByEpisodeSelection)
    }

    @Test
    fun downloadVoiceCoveragesKeepSiteVoiceOrder() {
        val siteFirstShort = planEpisode(1, player = "Alloha", dubbing = "Voice B")
        val siteSecondLong1 = planEpisode(2)
        val siteSecondLong2 = planEpisode(3, episode = "2")

        val coverages = buildDownloadVoiceCoverages(
            videos = listOf(siteFirstShort, siteSecondLong1, siteSecondLong2),
            acceptableQualities = listOf(PreferredQuality.P1080),
        )

        assertEquals(
            listOf(siteFirstShort.matchingVoiceKey, siteSecondLong1.matchingVoiceKey),
            coverages.map { it.voiceKey },
        )
    }
}
