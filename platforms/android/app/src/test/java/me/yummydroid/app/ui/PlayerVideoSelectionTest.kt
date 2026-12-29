package me.yummydroid.app.ui

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import me.yummydroid.app.data.matchingVoiceKey
import me.yummydroid.app.data.VideoVariant

class PlayerVideoSelectionTest {
    @Test
    fun episodeListStaysOnTheCurrentSourceEvenWhenAnotherHasMoreEpisodes() {
        val current = video(1, "CVH", "AniDUB", "2")
        val first = video(2, "CVH", "AniDUB", "1")
        val otherSource = video(3, "Alloha", "AniDUB", "2")
        val otherSourceEpisode = video(4, "Alloha", "AniDUB", "5")
        val otherVoice = video(5, "CVH", "MiraiDub", "2")
        val otherVoiceEpisode = video(6, "CVH", "MiraiDub", "3")
        val samePlayerDifferentSource = first.copy(id = 7, url = "https://mirror.example.test/embed/1")
        val unavailable = first.copy(id = 8, episode = "4", url = "")
        val videos = listOf(
            current, first, first.copy(id = 9), otherSource, otherSourceEpisode,
            otherVoice, otherVoiceEpisode, samePlayerDifferentSource, unavailable,
        )

        assertEquals(listOf(first, current), playerEpisodeQueue(current, videos).episodes)
        assertEquals(listOf(otherSource, otherSourceEpisode), playerEpisodeQueue(otherSource, videos).episodes)
        assertEquals(listOf(otherVoice, otherVoiceEpisode), playerEpisodeQueue(otherVoice, videos).episodes)
        assertEquals(samePlayerDifferentSource, playerEpisodeQueue(samePlayerDifferentSource, videos).episodes.first())
    }

    @Test
    fun localEpisodeListShowsOnlyDownloadsForTheSelectedVoice() {
        val current = video(1, "CVH", "AniDUB", "2").copy(localPlaybackUrl = "file:///two.mp4")
        val first = video(2, "Alloha", "AniDUB", "1").copy(localPlaybackUrl = "file:///one.mp4")
        val streamingOnly = video(3, "CVH", "AniDUB", "3")
        val otherVoice = current.copy(id = 4, episode = "4", dubbing = "MiraiDub")

        val episodes = playerEpisodeQueue(current, listOf(current, first, streamingOnly, otherVoice), offlineOnly = true).episodes

        assertEquals(listOf(first, current), episodes)
    }

    @Test
    fun selectionStaysInsidePreferredVoiceAndFallsBackToAnotherSource() {
        val videos = listOf(
            video(id = 1, player = "CVH", dubbing = "MiraiDub", episode = "13"),
            video(id = 2, player = "Alloha", dubbing = "MiraiDUB", episode = "14"),
            video(id = 3, player = "CVH", dubbing = "AniDUB", episode = "14"),
        )
        val selectedGroup = videos.first().groupKey
        val selectedVoice = videos.matchingVoiceKeyForGroup(selectedGroup)

        val selectedEpisodes = videos.sortedForPlayer(selectedGroup, selectedVoice)

        assertEquals(listOf("13", "14"), selectedEpisodes.map(VideoVariant::episode))
        assertEquals("Alloha", selectedEpisodes.first { it.episode == "14" }.player)
        assertTrue(selectedEpisodes.all { it.matchingVoiceKey == selectedVoice })
    }

    @Test
    fun baseSortingUsesEpisodeOrderBeforeSourceAvailability() {
        val videos = listOf(
            video(id = 3, player = "CVH", dubbing = "AniDUB", episode = "12"),
            video(id = 1, player = "Alloha", dubbing = "AniDUB", episode = "2"),
            video(id = 2, player = "CVH", dubbing = "AniDUB", episode = "10"),
        )

        assertEquals(listOf("2", "10", "12"), videos.sortedForPlayer().map(VideoVariant::episode))
    }

    private fun video(
        id: Long,
        player: String,
        dubbing: String,
        episode: String,
    ): VideoVariant {
        return VideoVariant(
            id = id,
            animeId = 10,
            player = player,
            dubbing = dubbing,
            episode = episode,
            url = "https://example.test/embed/$id",
            index = episode.toInt(),
            durationSeconds = 1_440,
            views = 0,
        )
    }
}
