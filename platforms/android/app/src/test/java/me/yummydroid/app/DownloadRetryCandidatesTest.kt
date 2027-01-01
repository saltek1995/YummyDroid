package me.yummydroid.app

import kotlin.test.Test
import kotlin.test.assertEquals
import me.yummydroid.app.data.DownloadSourcePolicy
import me.yummydroid.app.data.PreferredQuality

class DownloadRetryCandidatesTest {
    @Test
    fun retryKeepsTheRequestedVideoEvenWhenAnotherSourceHasTheSameVoiceEpisodeAndQuality() {
        val requested = planEpisode(1, player = "CVH")
        val alternate = planEpisode(2, player = "Kodik")
        val wrongQuality = planEpisode(3, player = "Aksor", quality = 720)
        val otherVoice = planEpisode(4, player = "Alloha", dubbing = "Voice B")
        val otherEpisode = planEpisode(5, episode = "2", player = "Sibnet")

        val candidates = listOf(wrongQuality, otherVoice, alternate, otherEpisode, requested)
            .downloadRetryCandidatesFor(requested, PreferredQuality.P1080, DownloadSourcePolicy.ProviderResolver)

        assertEquals(listOf(requested), candidates)
        assertEquals(
            "Voice A \u2022 CVH \u2022 1080p",
            candidates.single().downloadTaskSubtitle("1080p", "Voice A"),
        )
    }

    @Test
    fun onlyTheRequestedVideoMayDeferUnknownQualityToTheRuntimeCheck() {
        val requested = planEpisode(1, player = "CVH")
        val unknownQuality = planEpisode(2, player = "Kodik")
            .copy(sourceQualities = emptyList())

        val refreshed = requested.copy(sourceQualities = emptyList())
        val candidates = listOf(unknownQuality, refreshed)
            .downloadRetryCandidatesFor(requested, PreferredQuality.P1080, DownloadSourcePolicy.ProviderResolver)

        assertEquals(listOf(refreshed), candidates)
    }
}
