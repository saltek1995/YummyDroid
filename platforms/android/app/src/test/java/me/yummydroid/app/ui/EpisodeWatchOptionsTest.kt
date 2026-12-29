package me.yummydroid.app.ui

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame
import kotlin.test.assertTrue
import me.yummydroid.app.data.VideoVariant
import me.yummydroid.app.data.WatchedPolicy
import me.yummydroid.app.playbackSourceVideo
import me.yummydroid.app.watchHistoryProgress

class EpisodeWatchOptionsTest {
    private val first = playbackSourceVideo(5, "CVH", 5, "")
    private val videos = (5..8).map { first.copy(id = it.toLong(), episode = it.toString(), index = it) }
    private val complete = watchHistoryProgress(
        first.animeId, first.id, "5", positionMs = 1_000, durationMs = 1_000, updatedAtMs = 1,
    ).copy(groupKey = first.groupKey)

    @Test
    fun thresholdAndManualCompletionMatchCardBadgesWithoutChangingPlayerOrder() {
        val history = listOf(
            complete, complete.copy(videoId = 106, episode = "06.0", positionMs = 950),
            complete.copy(videoId = 7, episode = "7", durationMs = 0),
        )
        val defaults = EpisodeWatchOptions(videos, history, WatchedPolicy.Percent(95))
        assertSame(videos, defaults[EpisodeWatchFilter.All])
        assertEquals(videos.take(1), defaults[EpisodeWatchFilter.Watched])
        assertEquals(videos.drop(1), defaults[EpisodeWatchFilter.Unwatched])
        val adjusted = EpisodeWatchOptions(videos, history, WatchedPolicy.Percent(90))
        assertEquals(videos.take(2), adjusted[EpisodeWatchFilter.Watched])
        assertEquals(videos.drop(2), adjusted[EpisodeWatchFilter.Unwatched])
        assertEquals(videos.take(1), EpisodeWatchOptions(videos, history, WatchedPolicy.Percent(100))[EpisodeWatchFilter.Watched])
        assertEquals(listOf(5L, 6L, 7L, 8L), videos.map { it.id })
    }

    @Test
    fun remainingTimeFiltersUseEachEpisodesOwnDurationAndKeepUnknownDurationsUnwatched() {
        val history = listOf(
            complete.copy(positionMs = 210_000, durationMs = 240_000),
            complete.copy(videoId = 6, episode = "6", positionMs = 1_349_999, durationMs = 1_440_000),
            complete.copy(videoId = 7, episode = "7", positionMs = 3_300_000, durationMs = 3_600_000),
            complete.copy(videoId = 8, episode = "8", durationMs = 0),
        )
        val options = EpisodeWatchOptions(videos, history, WatchedPolicy.RemainingTime())
        assertEquals(listOf(videos[0], videos[2]), options[EpisodeWatchFilter.Watched])
        assertEquals(listOf(videos[1], videos[3]), options[EpisodeWatchFilter.Unwatched])
    }

    @Test
    fun switchingVoiceRechecksMatchingProgressAndResetsRemoveWatchedRows() {
        val other = listOf(first.copy(id = 200, dubbing = "Other"))
        val options = EpisodeWatchOptions(other, listOf(complete), WatchedPolicy.Percent(95))
        assertTrue(options[EpisodeWatchFilter.Watched].isEmpty())
        assertEquals(other, options[EpisodeWatchFilter.Unwatched])
        assertTrue(EpisodeWatchOptions(videos, emptyList(), WatchedPolicy.Percent(95))[EpisodeWatchFilter.Watched].isEmpty())
    }

    @Test
    fun openingATitleDoesNotResolveAllEpisodeSourcesToShowTheDefaultCount() {
        val untouched = object : AbstractList<VideoVariant>() {
            override val size = 1_200
            override fun get(index: Int): VideoVariant = error("Unexpected resolution of episode $index")
        }
        val options = EpisodeWatchOptions(untouched, listOf(complete), WatchedPolicy.Percent(95))
        assertEquals(1_200, options[EpisodeWatchFilter.All].size)
        assertSame(untouched, EpisodeWatchOptions(untouched, emptyList(), WatchedPolicy.Percent(95))[EpisodeWatchFilter.Unwatched])
    }
}
