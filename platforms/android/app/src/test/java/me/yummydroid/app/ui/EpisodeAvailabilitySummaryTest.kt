package me.yummydroid.app.ui

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import me.yummydroid.app.LoadState
import me.yummydroid.app.data.VideoVariant

class EpisodeAvailabilitySummaryTest {
    @Test
    fun pageRangesFollowTheActualEpisodesAndKeepGaps() {
        val videos = listOf(5, 6, 9, 10, 12).map { video(it, "Kodik", "A") }
        assertEquals("5-6, 9", videos.episodePageNumbers(0, 3))
        assertEquals("10, 12", videos.episodePageNumbers(3, 5))
    }

    @Test
    fun duplicateProvidersDoNotInflateTheCount() {
        val videos = (1..23).flatMap { episode ->
            listOf(video(episode, "Alloha", "Voice A")) +
                if (episode <= 21) listOf(video(episode, "Kodik", "Voice A")) else emptyList()
        } + (1..21).map { episode -> video(episode, "CVH", "Voice B") }

        assertEquals(23, episodeCatalog(LoadState.Ready(videos), false)?.episodeCount)
        assertEquals(23, episodeCatalog(LoadState.Ready(videos.reversed()), false)?.episodeCount)
    }

    @Test
    fun differentVoicesCanFillGapsInCoverage() {
        val videos = listOf(
            video(2, "CVH", "Voice B"),
            video(1, "Alloha", "Voice A"),
            video(1, "Kodik", "Voice A"),
            video(3, "Alloha", "Voice A"),
        )

        assertEquals(3, episodeCatalog(LoadState.Ready(videos), false)?.episodeCount)
    }

    @Test
    fun all1180EpisodesAreAvailableEvenWhenTheLargestVoiceOnlyHas1160() {
        val videos = (1..1160).map { video(it, "Alloha", "A") } +
            (1150..1180).map { video(it, "Kodik", "B") } +
            video(1, "Kodik", "B").copy(episode = "01") +
            video(1168, "CVH", "B").copy(episode = "1168.5")
        for (variants in listOf(videos, videos.reversed())) {
            val catalog = checkNotNull(episodeCatalog(LoadState.Ready(variants), false))
            assertEquals(1180, catalog.availability(1180).count)
            assertEquals(1181, catalog.episodeCount)
            for (voice in listOf(videos.first().groupKey, videos[1160].groupKey)) {
                val episodes = catalog.presentation(voice).displayVideos
                assertEquals(catalog.episodeCount, episodes.size)
                assertEquals("1168.5", episodes[1168].episode)
                assertEquals("1180", episodes.last().episode)
            }
        }
    }

    @Test
    fun extraDoesNotReplaceMissingEpisodeAndUnnumberedTitlesStillHaveAvailability() {
        val first = video(1, "A", "A")
        val extra = first.copy(id = 2L, episode = "1,5")
        val catalog = EpisodeCatalog(listOf(first, extra, video(3, "B", "B")))
        assertEquals(2, catalog.availability(3).count)
        assertEquals("1, 3", catalog.availability(3).ranges)
        assertEquals("1, 1.5, 3", catalog.availability(0).ranges)
        assertEquals(3, catalog.availability(0).count)
        assertEquals(1, EpisodeCatalog(listOf(first.copy(episode = "Movie"))).availability(1).count)
    }

    @Test
    fun countsEpisodesRatherThanTheLargestEpisodeNumber() {
        val videos = listOf(
            video(1, "Alloha", "Voice A"),
            video(7, "Alloha", "Voice A"),
            video(12, "Alloha", "Voice A"),
        )

        assertEquals(3, episodeCatalog(LoadState.Ready(videos), false)?.episodeCount)
    }

    @Test
    fun loadingAndErrorsHaveNoAvailabilityCount() {
        assertNull(episodeCatalog(LoadState.Loading, false))
        assertNull(episodeCatalog(LoadState.Error("unavailable"), false))
    }

    @Test
    fun readyEmptyVideosHaveZeroAvailability() {
        assertEquals(0, episodeCatalog(LoadState.Ready(emptyList()), false)?.episodeCount)
    }

    @Test
    fun offlineModeCombinesDownloadedEpisodesAndExcludesOnlineOnlyEpisodes() {
        val videos = listOf(
            video(1, "Alloha", "Voice A", offline = true),
            video(2, "Alloha", "Voice A"),
            video(2, "Kodik", "Voice A", offline = true),
            video(3, "Alloha", "Voice A", offline = true),
            video(1, "CVH", "Voice B", offline = true),
            video(4, "CVH", "Voice B", offline = true),
        ) + (5..6).map { video(it, "CVH", "Voice B") }

        assertEquals(4, episodeCatalog(LoadState.Ready(videos), true)?.episodeCount)
        assertEquals(6, episodeCatalog(LoadState.Ready(videos), false)?.episodeCount)
    }

    private fun video(
        episode: Int,
        player: String,
        dubbing: String,
        offline: Boolean = false,
    ): VideoVariant = VideoVariant(
        id = (episode * 1000L) + player.hashCode(),
        animeId = 30_118L,
        player = player,
        dubbing = dubbing,
        episode = episode.toString(),
        url = "https://example.test/$player/$dubbing/$episode",
        index = episode,
        durationSeconds = null,
        views = 0L,
        localPlaybackUrl = if (offline) "file:///episodes/$player-$episode.mp4" else "",
    )
}
