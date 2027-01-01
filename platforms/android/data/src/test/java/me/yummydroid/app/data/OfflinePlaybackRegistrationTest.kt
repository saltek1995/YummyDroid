package me.yummydroid.app.data

import kotlin.test.Test
import kotlin.test.assertEquals

class OfflinePlaybackRegistrationTest {
    private val first = VideoVariant(
        id = 11, animeId = 7, player = "CVH", dubbing = "North Studio", episode = "1",
        url = "https://media.example.test/1.mp4", index = 1, durationSeconds = null, views = 0,
    )

    @Test
    fun selectedSourceRepresentsItsVoiceWithoutReorderingTheRemainingVoices() {
        val lastAlphabetically = first.copy(id = 12, dubbing = "Zulu")
        val alternate = first.copy(id = 13, player = "Kodik", dubbing = "north-studio")
        val other = first.copy(id = 14, dubbing = "Alpha")
        val videos = listOf(lastAlphabetically, alternate, other, first)

        assertEquals(listOf(lastAlphabetically, first, other), videos.downloadVoiceOptions(null))
        assertEquals(listOf(alternate, lastAlphabetically, other), videos.downloadVoiceOptions(alternate))
        assertEquals(listOf(first, lastAlphabetically, other), videos.downloadVoiceOptions(first))
        assertEquals(emptyList(), emptyList<VideoVariant>().downloadVoiceOptions(alternate))
    }

    @Test
    fun equalRankPrefersSavedEpisodesThenIndexAndIdWithoutCountingDuplicateSources() {
        val saved = first.copy(id = 15, index = 2, episode = "2", localFiles = listOf(
            OfflineVideoFile("file:///second.mp4", bytes = 100L, qualityTitle = "720p"),
        ))
        val sameEpisode = saved.copy(id = 17, player = "Kodik")
        val laterId = saved.copy(id = 16)
        val laterIndex = saved.copy(id = 10, index = 3, episode = "3", localFiles = listOf(
            OfflineVideoFile("file:///third.mp4", bytes = 200L, qualityTitle = "1080p"),
        ))
        val videos = listOf(laterIndex, laterId, first, sameEpisode, saved)

        assertEquals(saved, videos.downloadVoiceOptions(null).single())
        assertEquals(sameEpisode, videos.downloadVoiceOptions(sameEpisode).single())
        assertEquals(3, first.downloadVoiceEpisodeCount(videos))
        assertEquals(2, first.downloadedVoiceEpisodeCount(videos))
        assertEquals(1, first.downloadedQualityEpisodeCount(videos, PreferredQuality.P720))
        assertEquals(1, first.downloadedQualityEpisodeCount(videos, PreferredQuality.P1080))
    }

    @Test
    fun missingVoiceLabelsKeepIndependentSourcesSeparate() {
        val anonymous = first.copy(dubbing = "")
        val other = anonymous.copy(id = 12, player = "Kodik")
        val later = anonymous.copy(id = 13, index = 2, episode = "2")
        val videos = listOf(later, other, anonymous)

        assertEquals(listOf(anonymous, other), videos.downloadVoiceOptions(null))
        assertEquals(listOf(other, anonymous), videos.downloadVoiceOptions(other))
    }
}
