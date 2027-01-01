package me.yummydroid.app.ui

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import me.yummydroid.app.data.matchingVoiceKey
import me.yummydroid.app.data.VideoVariant

class PlayerVideoSelectionTest {
    @Test
    fun episodeListStaysOnTheCurrentSourceEvenWhenAnotherHasMoreEpisodes() {
        val current = video(id = 1, episode = 2)
        val first = video(id = 2, episode = 1)
        val otherSource = video(id = 3, episode = 2, player = "Alloha")
        val otherSourceEpisode = video(id = 4, episode = 5, player = "Alloha")
        val otherVoice = video(id = 5, episode = 2, dubbing = "MiraiDub")
        val otherVoiceEpisode = video(id = 6, episode = 3, dubbing = "MiraiDub")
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
    fun localEpisodeListShowsOnlyDownloadsForTheSelectedVoiceAndProvider() {
        val current = video(id = 1, episode = 2).copy(localPlaybackUrl = "file:///two.mp4")
        val first = video(id = 2, episode = 1).copy(localPlaybackUrl = "file:///one.mp4")
        val otherProvider = first.copy(id = 5, player = "Alloha", episode = "5")
        val streamingOnly = video(id = 3, episode = 3)
        val otherVoice = current.copy(id = 4, episode = "4", dubbing = "MiraiDub")

        val episodes = playerEpisodeQueue(current, listOf(current, first, streamingOnly, otherVoice, otherProvider), offlineOnly = true).episodes

        assertEquals(listOf(first, current), episodes)
    }

    @Test
    fun selectionRequiresBothPreferredVoiceAndSource() {
        val videos = listOf(
            video(id = 1, episode = 13, dubbing = "MiraiDub"),
            video(id = 2, episode = 14, player = "Alloha", dubbing = "MiraiDUB"),
            video(id = 3, episode = 14),
        )
        val selectedGroup = videos.first().groupKey
        val selectedVoice = videos.matchingVoiceKeyForGroup(selectedGroup)

        val selectedEpisodes = videos.sortedForPlayer(selectedGroup, selectedVoice)

        assertEquals(listOf("13"), selectedEpisodes.map(VideoVariant::episode))
        assertTrue(selectedEpisodes.all { it.matchingVoiceKey == selectedVoice })
    }

    @Test
    fun baseSortingUsesEpisodeOrderBeforeSourceAvailability() {
        val videos = listOf(
            video(id = 3, episode = 12),
            video(id = 1, episode = 2, player = "Alloha"),
            video(id = 2, episode = 10),
        )

        assertEquals(listOf("2", "10", "12"), videos.sortedForPlayer().map(VideoVariant::episode))
    }

    private fun video(id: Long, episode: Int, player: String = "CVH", dubbing: String = "AniDUB") =
        VideoVariant(
            id = id, animeId = 10,
            episode = episode.toString(), index = episode,
            player = player, dubbing = dubbing,
            url = "https://example.test/embed/$id",
            durationSeconds = 1_440, views = 0,
        )
}
