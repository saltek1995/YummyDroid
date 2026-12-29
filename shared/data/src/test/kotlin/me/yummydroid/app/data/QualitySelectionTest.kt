package me.yummydroid.app.data

import kotlin.test.Test
import kotlin.test.assertEquals

class QualitySelectionTest {
    @Test
    fun autoUsesPhysicalPixelsWithoutRoundingToAPresetOrChangingExplicitChoices() {
        val heights = listOf(2160, 900, 1080, 720)
        fun pick(height: Int?, preference: PreferredQuality = PreferredQuality.Auto) =
            heights.selectForPreferredQuality(preference, height = { it }, screenHeightPx = height)
        assertEquals(1080, pick(1080))
        assertEquals(900, pick(960))
        assertEquals(720, pick(500))
        assertEquals(2160, pick(1080, PreferredQuality.P2160))
        assertEquals(2160, pick(null))
        assertEquals(2160, pick(0))
        assertEquals(PreferredQuality.P1080, PreferredQuality.Auto.providerQuality(1200))
        assertEquals(PreferredQuality.P1440, PreferredQuality.P1440.providerQuality(720))
    }

    @Test
    fun normalizedSourceQualitiesCompareOnlyByResolutionHeight() {
        val qualities = listOf(
            SourceQuality(height = 1080, bitrate = 6_000_000),
            SourceQuality(height = 1080, bitrate = 2_500_000),
            SourceQuality(height = 720, bitrate = 1_500_000),
        ).normalizedSourceQualities()

        assertEquals(
            listOf(
                SourceQuality(height = 1080, bitrate = 0),
                SourceQuality(height = 720, bitrate = 0),
            ),
            qualities,
        )
    }

    @Test
    fun bestSourceQualitiesKeepUniqueKnownHeightsInDescendingOrder() {
        assertEquals(
            listOf(SourceQuality(1080), SourceQuality(720)),
            listOf(SourceQuality(720), SourceQuality(null, 500), SourceQuality(1080), SourceQuality(720, 100))
                .bestSourceQualityPerHeight(),
        )
    }

    @Test
    fun preferredQualitySelectsBestHeightWithoutExceedingWhenAvailable() {
        val selected = listOf(360, 720, 1080).selectForPreferredQuality(
            preferredQuality = PreferredQuality.P720,
            height = { it },
        )

        assertEquals(720, selected)
    }

    @Test
    fun preferredQualityFallsBackToNearestHigherHeightWhenNeeded() {
        val selected = listOf(1080, 1440).selectForPreferredQuality(
            preferredQuality = PreferredQuality.P720,
            height = { it },
        )

        assertEquals(1080, selected)
    }

    @Test
    fun autoQualitySelectsHighestHeight() {
        val selected = listOf(720, 1080, 480).selectForPreferredQuality(
            preferredQuality = PreferredQuality.Auto,
            height = { it },
        )

        assertEquals(1080, selected)
    }

    @Test
    fun bitrateBreaksTiesWithinSameHeight() {
        val selected = listOf(
            QualityCandidate(height = 720, bitrate = 900),
            QualityCandidate(height = 720, bitrate = 1_800),
        ).selectForPreferredQuality(
            preferredQuality = PreferredQuality.P720,
            height = { it.height },
            bitrate = { it.bitrate },
        )

        assertEquals(1_800, selected?.bitrate)
    }

    @Test
    fun downloadQualitiesDropAutoWhenConcreteHeightsAreSelected() {
        val normalized = normalizedDownloadQualities(
            listOf(PreferredQuality.Auto, PreferredQuality.P720, PreferredQuality.P1080, PreferredQuality.P720),
        )

        assertEquals(listOf(PreferredQuality.P1080, PreferredQuality.P720), normalized)
    }

    @Test
    fun downloadQualitiesUseAutoWhenNoConcreteHeightsAreSelected() {
        assertEquals(listOf(PreferredQuality.Auto), normalizedDownloadQualities(listOf(PreferredQuality.Auto)))
        assertEquals(listOf(PreferredQuality.Auto), normalizedDownloadQualities(emptyList()))
    }
}

private data class QualityCandidate(
    val height: Int,
    val bitrate: Int,
)
