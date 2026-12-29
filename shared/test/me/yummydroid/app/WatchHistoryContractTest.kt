package me.yummydroid.app

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import me.yummydroid.app.data.PlaybackProgress
import me.yummydroid.app.data.distinctLatestByEpisode

class WatchHistoryContractTest {
    private val watch = PlaybackProgress(1, 10, groupKey = "Studio", episode = "5", positionMs = 20_000,
        durationMs = 60_000, updatedAtMs = 10_000)

    @Test
    fun newestWatchResumesEvenWhenTheHighestStartedEpisodeIsOlder() {
        val rewatch = watch.copy(videoId = 0, episode = "1", updatedAtMs = 20_000)
        val other = watch.copy(animeId = 2, episode = "Special", updatedAtMs = 30_000)
        val combined = mergeWatchHistory(
            local = listOf(watch, watch.copy(animeId = 0)),
            remote = listOf(rewatch, other, watch.copy(animeId = -1)),
        )
        assertEquals(listOf(other, rewatch), combined.latest)
        assertEquals(mapOf(1L to rewatch, 2L to other), combined.progress)
        assertEquals(mapOf(1L to 5), combined.startedThrough)
        assertEquals(combined, mergeWatchHistory(listOf(other, rewatch), listOf(watch)))
    }

    @Test
    fun equalTimestampsPreserveInputOrderAndLocalPosition() {
        val other = watch.copy(animeId = 2)
        val remote = watch.copy(videoId = 12, episode = "7")
        val combined = mergeWatchHistory(listOf(other, watch), listOf(remote))
        assertEquals(listOf(other, watch), combined.latest)
        assertEquals(mapOf(1L to 7, 2L to 5), combined.startedThrough)
    }

    @Test
    fun wholeSecondResetHonorsTargetedDeletesAndLaterRewatches() {
        val justBeforeReset = watch.copy(updatedAtMs = 10_999)
        assertTrue(justBeforeReset.clearedByHistoryReset(10))
        assertTrue(justBeforeReset.clearedByHistoryReset(10, setOf(10L)))
        assertFalse(justBeforeReset.clearedByHistoryReset(10, setOf(11L)))
        assertFalse(watch.copy(updatedAtMs = 11_000).clearedByHistoryReset(10))
    }

    @Test
    fun missingVideoIdRequiresAnEpisodeMatchWithinTheSameTitle() {
        val missing = watch.copy(videoId = 0, episode = "5,0")
        assertTrue(missing.matchesHistoryEpisode(watch))
        assertFalse(missing.matchesHistoryEpisode(watch.copy(animeId = 2)))
        assertFalse(missing.matchesHistoryEpisode(watch.copy(episode = "6")))
        assertFalse(missing.copy(episode = "").matchesHistoryEpisode(watch.copy(episode = "")))
    }

    @Test
    fun pagesAndJournalAgreeOnNewestEpisodePerVoiceAndIgnoreInvalidTitles() = runBlocking {
        val newer = watch.copy(videoId = 11, groupKey = "Mirror|Studio", updatedAtMs = 20_000)
        val otherVoice = watch.copy(videoId = 12, groupKey = "Other")
        val rows = listOf(watch.copy(animeId = 0), watch, newer, otherVoice, newer.copy(positionMs = 35_000))
        val pages = collectWatchHistoryPages { _, offset -> if (offset == 0) rows else emptyList() }
        assertEquals(listOf(newer, otherVoice), pages)
        assertEquals(pages, rows.distinctLatestByEpisode())
    }

    @Test
    fun siteHistoryCanIdentifyEveryEpisodeWithoutVideoIds() = runBlocking {
        val row = PlaybackProgress(1, 0, groupKey = "", episode = "1", positionMs = 20_000,
            durationMs = 60_000, updatedAtMs = 200)
        val visited = mutableListOf<Int>()
        val entries = collectWatchHistoryPages { size, offset ->
            assertEquals(100, size)
            visited += offset
            when (offset) {
                0 -> listOf(row, row.copy(episode = "2", updatedAtMs = 300))
                100 -> listOf(row.copy(episode = "3", updatedAtMs = 400))
                200 -> listOf(row.copy(episode = "4", updatedAtMs = 500))
                300 -> listOf(row.copy(animeId = 2, episode = ""), row.copy(updatedAtMs = 600))
                else -> emptyList()
            }
        }
        assertEquals(listOf(0, 100, 200, 300, 400), visited)
        assertEquals(5, entries.size)
        val titles = entries.latestHistoryByAnime()
        assertEquals(listOf(1L, 2L), titles.map { it.animeId })
        assertEquals(row.copy(updatedAtMs = 600), titles.first())
    }
}
