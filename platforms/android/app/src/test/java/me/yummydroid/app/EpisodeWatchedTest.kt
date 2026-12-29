package me.yummydroid.app

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import me.yummydroid.app.data.PlaybackProgress
import me.yummydroid.app.data.WatchedPolicy

class EpisodeWatchedTest {
    private val saved = PlaybackProgress(
        animeId = 1, videoId = 2, groupKey = "Player|Voice", episode = "2",
        positionMs = 95_000, durationMs = 100_000, updatedAtMs = 1,
    )

    @Test
    fun eachSettingRetainsTheStrictBoundaryAndManualMarksAreAlwaysComplete() {
        assertFalse(saved.isEpisodeWatched())
        assertTrue(saved.copy(positionMs = 95_001).isEpisodeWatched())
        for (threshold in 50..99) {
            val boundary = threshold * 1_000L
            assertFalse(saved.copy(positionMs = boundary).isEpisodeWatched(WatchedPolicy.Percent(threshold)))
            assertTrue(saved.copy(positionMs = boundary + 1).isEpisodeWatched(WatchedPolicy.Percent(threshold)))
        }
        assertFalse(saved.copy(positionMs = 99_999).isEpisodeWatched(WatchedPolicy.Percent(100)))
        assertTrue(saved.copy(positionMs = 100_000).isEpisodeWatched(WatchedPolicy.Percent(100)))
        assertTrue(saved.copy(positionMs = 1_000, durationMs = 1_000).isEpisodeWatched(WatchedPolicy.Percent(100)))
    }

    @Test
    fun changingTheThresholdReevaluatesTheSamePositionAndUnknownDurationDoesNotCount() {
        assertTrue(saved.isEpisodeWatched(WatchedPolicy.Percent(90)))
        assertFalse(saved.isEpisodeWatched(WatchedPolicy.Percent(99)))
        assertFalse(saved.copy(durationMs = 0).isEpisodeWatched(WatchedPolicy.Percent(50)))
        assertFalse(saved.copy(positionMs = 0).isEpisodeWatched(WatchedPolicy.Percent(50)))
    }

    @Test
    fun remainingTimeUsesTheActualDurationAndIncludesTheExactMillisecondBoundary() {
        val policy = WatchedPolicy.RemainingTime(shortSeconds = 20, regularSeconds = 65, featureSeconds = 240)
        for ((duration, limit) in listOf(
            599_999L to 20_000L, 600_000L to 65_000L, 3_599_999L to 65_000L, 3_600_000L to 240_000L,
        )) {
            val boundary = duration - limit
            assertFalse(saved.copy(positionMs = boundary - 1, durationMs = duration).isEpisodeWatched(policy))
            assertTrue(saved.copy(positionMs = boundary, durationMs = duration).isEpisodeWatched(policy))
        }
    }

    @Test
    fun veryShortClipsRequireFourFifthsAndZeroRequiresActualCompletion() {
        val policy = WatchedPolicy.RemainingTime(shortSeconds = 120)
        val clip = saved.copy(durationMs = 10_001)
        assertFalse(clip.copy(positionMs = 0).isEpisodeWatched(policy))
        assertFalse(clip.copy(positionMs = 1).isEpisodeWatched(policy))
        assertFalse(clip.copy(positionMs = 8_000).isEpisodeWatched(policy))
        assertTrue(clip.copy(positionMs = 8_001).isEpisodeWatched(policy))
        assertFalse(clip.copy(durationMs = 0).isEpisodeWatched(policy))
        assertFalse(clip.copy(durationMs = -1).isEpisodeWatched(policy))
        val endOnly = policy.copy(shortSeconds = 0)
        assertFalse(clip.copy(positionMs = 10_000).isEpisodeWatched(endOnly))
        assertTrue(clip.copy(positionMs = 10_001).isEpisodeWatched(endOnly))
        assertTrue(clip.copy(positionMs = 10_002).isEpisodeWatched(endOnly))
    }
}
