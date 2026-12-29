package me.yummydroid.app

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import me.yummydroid.app.data.ScheduleAnime
import me.yummydroid.app.data.UserAnimeListMark
import me.yummydroid.app.data.UserAnimeMark
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NewEpisodesTest {
    private val zone = ZoneId.of("Europe/Moscow")
    private val today = LocalDate.of(2026, 12, 30)
    private val dayStart = today.atStartOfDay(zone).toEpochSecond()

    private fun schedule(id: Long, previous: Long = 0, next: Long = dayStart) =
        ScheduleAnime(watchHistoryAnime(id), 3, 12, previous, next)

    private val watching = UserAnimeMark(UserAnimeListMark.Watching)

    @Test
    fun upcomingNumberRespectsPremieresMissingCountsAndCompletedSeasons() {
        val item = schedule(1)
        assertEquals(4, item.nextBroadcastNumber())
        assertEquals(1, item.copy(airedEpisodes = 0).nextBroadcastNumber())
        val unknown = item.copy(airedEpisodes = null)
        assertTrue(unknown.hasNextBroadcast)
        assertNull(unknown.nextBroadcastNumber())
        assertNull(item.copy(airedEpisodes = 0, totalEpisodes = 0).nextBroadcastNumber())
        assertNull(item.copy(airedEpisodes = 0, previousEpisodeAtSeconds = dayStart - 1).nextBroadcastNumber())
        assertNull(item.copy(airedEpisodes = Int.MAX_VALUE, totalEpisodes = 0).nextBroadcastNumber())
        assertNull(item.copy(totalEpisodes = 3).nextBroadcastNumber())
        assertNull(item.copy(nextEpisodeAtSeconds = 0).nextBroadcastNumber())
    }

    @Test
    fun localWeekCanCrossTheYearBoundaryAndTodayOnlyAppearsOnce() {
        val state = YummyDroidUiState(cardAnimeMarks = (1L..4L).associateWith { watching })
        val items = listOf(
            schedule(1, Instant.parse("2026-12-27T21:00:00Z").epochSecond, dayStart),
            schedule(2, dayStart - 1, Instant.parse("2027-01-03T20:59:59Z").epochSecond),
            schedule(3, Instant.parse("2026-12-27T20:59:59Z").epochSecond, Instant.parse("2027-01-03T21:00:00Z").epochSecond),
            schedule(4, -1, Long.MAX_VALUE),
        )
        val result = state.newEpisodes(items + items, today, zone)
        val (todayReleases, otherDays) = result.partition { it.time.toLocalDate() == today }
        assertEquals(listOf(1L), todayReleases.map { it.anime.id })
        assertEquals(listOf(1L, 2L, 2L), otherDays.map { it.anime.id })
        assertEquals(listOf(3, 3, 4), otherDays.map { it.number })
    }

    @Test
    fun marksAndRecentHistoryPersonalizeTheScheduleWithoutResurrectingInactiveTitles() {
        val state = YummyDroidUiState(
            cardAnimeMarks = mapOf(
                1L to watching,
                2L to UserAnimeMark(UserAnimeListMark.Planned),
                3L to UserAnimeMark(isFavorite = true),
                4L to UserAnimeMark(UserAnimeListMark.Dropped, isFavorite = true),
                5L to UserAnimeMark(UserAnimeListMark.Watched),
                6L to UserAnimeMark(UserAnimeListMark.Postponed),
            ),
            historyAnime = LoadState.Ready((4L..7L).map(::watchHistoryAnime)),
            historyProgress = (4L..7L).associateWith { watchHistoryProgress(it, it, updatedAtMs = it) },
        )
        val result = state.newEpisodes((1L..8L).map { schedule(it) }, today, zone)
        assertEquals(listOf(1L, 2L, 3L, 7L), result.map { it.anime.id })
    }

    @Test
    fun startedEpisodeIsExcludedAndOnlyNextEpisodeIsNew() {
        val state = YummyDroidUiState(
            shelfResume = watchHistoryProgress(1, 11, "3.0", updatedAtMs = 30),
            historyAnime = LoadState.Ready(listOf(watchHistoryAnime(1), watchHistoryAnime(2))),
            historyProgress = mapOf(
                1L to watchHistoryProgress(1, 10, "2", updatedAtMs = 10),
                2L to watchHistoryProgress(2, 20, "3", positionMs = 2_000, updatedAtMs = 20),
            ),
        )
        val result = state.newEpisodes(
            listOf(schedule(1, dayStart, dayStart + 3600), schedule(2, dayStart).copy(totalEpisodes = 3)),
            today, zone,
        )
        assertEquals(listOf(4), result.map { it.number })
    }

    @Test
    fun rewatchingTheFirstEpisodeKeepsTheFifthOutOfMyWeekUntilHistoryIsCleared() {
        val fifth = watchHistoryProgress(1, 15, "5.0", updatedAtMs = 10)
        val first = watchHistoryProgress(1, 11, "1", updatedAtMs = 20)
        val entries = listOf(fifth, first, first.copy(episode = "Special"))
        val state = YummyDroidUiState(
            historyAnime = LoadState.Ready(listOf(watchHistoryAnime(1))),
            historyProgress = mapOf(1L to fifth),
            cardAnimeMarks = mapOf(1L to watching),
        ).withLocalPlaybackProgress(first, watchHistoryAnime(1))
        assertEquals(first, state.historyProgress[1L])
        assertEquals(mapOf(1L to 5), entries.startedEpisodeNumbers())
        assertEquals(entries.startedEpisodeNumbers(), state.historyStartedThrough)
        val broadcasts = listOf(schedule(1, dayStart, dayStart + 3600).copy(airedEpisodes = 5))
        assertEquals(listOf(6), state.newEpisodes(broadcasts, today, zone).map { it.number })
        val reset = state.withoutLocalPlaybackProgress(1L)
        assertEquals(listOf(5, 6), reset.newEpisodes(broadcasts, today, zone).map { it.number })
    }

    @Test
    fun emptyScheduleDoesNotDuplicateHistoryAndResetTitlesCannotReappear() {
        val state = YummyDroidUiState(
            historyAnime = LoadState.Ready((1L..7L).map(::watchHistoryAnime)),
            historyProgress = (1L..8L).associateWith { watchHistoryProgress(it, it, updatedAtMs = it) },
        )
        assertTrue(state.newEpisodes(emptyList(), today, zone).isEmpty())
        assertEquals(listOf(7L), state.newEpisodes(listOf(schedule(7), schedule(8)), today, zone).map { it.anime.id })
    }
}
