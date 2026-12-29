package me.yummydroid.app.ui

import java.time.LocalDate
import java.time.ZoneOffset
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import me.yummydroid.app.androidCardMarks
import me.yummydroid.app.AuthUiState
import me.yummydroid.app.LoadState
import me.yummydroid.app.YummyDroidUiState
import me.yummydroid.app.data.ScheduleAnime
import me.yummydroid.app.data.UserAnimeListMark
import me.yummydroid.app.data.UserAnimeMark
import me.yummydroid.app.data.UserProfile
import me.yummydroid.app.watchHistoryAnime
import me.yummydroid.app.watchHistoryProgress
import me.yummydroid.app.withContentContextTransition

class ScheduleLibraryFilterTest {
    @Test
    fun myWeekGroupsBothBroadcastsByLocalDayAndSkipsStartedAndInactiveTitles() {
        val zone = ZoneOffset.ofHours(3)
        val monday = LocalDate.of(2026, 12, 28)
        val start = monday.atStartOfDay(zone).toEpochSecond()
        val today = monday.plusDays(2)
        val midnight = today.atStartOfDay(zone).toEpochSecond()
        val end = monday.plusWeeks(1).atStartOfDay(zone).toEpochSecond()
        val schedule = listOf(
            ScheduleAnime(watchHistoryAnime(1), 3, 12, start, midnight),
            ScheduleAnime(watchHistoryAnime(2), 5, 12, midnight - 1, end - 1),
            ScheduleAnime(watchHistoryAnime(3), 2, 12, start - 1, end),
            ScheduleAnime(watchHistoryAnime(4), 2, 12, start, midnight),
            ScheduleAnime(watchHistoryAnime(5), null, 12, 0, midnight + 60),
        )
        val state = signedIn().copy(
            schedule = LoadState.Ready(schedule + schedule),
            cardAnimeMarks = mapOf(
                1L to UserAnimeMark(UserAnimeListMark.Watching),
                3L to UserAnimeMark(isFavorite = true),
                4L to UserAnimeMark(UserAnimeListMark.Dropped, isFavorite = true),
                5L to UserAnimeMark(UserAnimeListMark.Planned),
            ),
            historyAnime = LoadState.Ready(listOf(watchHistoryAnime(2), watchHistoryAnime(4))),
            historyProgress = mapOf(2L to watchHistoryProgress(2, 51, "5.0", updatedAtMs = 10)),
        )
        val days = state.myWeekSchedule(today, zone)
        assertEquals(listOf(monday, today, monday.plusDays(6)), days.map { it.date })
        val broadcasts = days.flatMap { it.items }
        assertEquals(listOf(1L, 1L, 5L, 2L), broadcasts.map { it.anime.id })
        assertEquals(listOf(3, 4, null, 6), broadcasts.map { it.number })
        assertEquals(listOf(start, midnight, midnight + 60, end - 1), broadcasts.map { it.time.toEpochSecond() })
    }

    @Test
    fun finalEpisodeUsesItsActualBroadcastDayEvenWithAnExtraNextDate() {
        val completed = item(1, 180_000).copy(previousEpisodeAtSeconds = 90_000, airedEpisodes = 2)
        assertEquals(listOf(1L), ScheduleDays(listOf(completed), ZoneOffset.UTC).keys)
    }

    @Test
    fun keepsListedAndFavoriteAnimeInScheduleOrderAndRemovesEmptyDays() {
        val schedule = ScheduleDays(
            listOf(item(1, 200), item(2, 100), item(3, 300), item(4, 90_000), item(5, 180_000)),
            ZoneOffset.UTC,
        )
        val groups = schedule.groups.fromLibrary(
            mapOf(
                1L to UserAnimeMark(UserAnimeListMark.Planned),
                2L to UserAnimeMark(isFavorite = true),
                3L to UserAnimeMark(),
                5L to UserAnimeMark(UserAnimeListMark.Watching, isFavorite = true),
            ),
        )
        assertEquals(listOf(0L, 2L), groups.map { it.epochDay })
        assertEquals(listOf(listOf(2L, 1L), listOf(5L)), groups.map { group -> group.items.map { it.anime.id } })
        assertEquals(listOf(3, 1, 1), schedule.groups.map { it.items.size })
        assertTrue(schedule.groups.fromLibrary(emptyMap()).isEmpty())
    }

    @Test
    fun individualMarksAfterFailedLoadCannotEnableFiltering() = runBlocking {
        var state = signedIn()
        var fail = true
        val coordinator = androidCardMarks(
            currentState = { state },
            updateState = { state = it(state) },
            fetchMarks = { if (fail) error("unavailable") else emptyMap() },
        )
        coordinator.synchronize()
        coordinator.recordMark(1, 2, LoadState.Ready(UserAnimeMark(isFavorite = true)))
        assertTrue(state.cardAnimeMarksReady)
        assertFalse(state.cardAnimeMarksComplete)
        fail = false
        coordinator.synchronize()
        assertTrue(state.cardAnimeMarksComplete)
        assertTrue(state.cardAnimeMarks.getValue(2).isFavorite)
        assertFalse(state.copy(contentSessionRevision = 1).withContentContextTransition(state).cardAnimeMarksComplete)
        assertFalse(state.copy(auth = AuthUiState()).withContentContextTransition(state).cardAnimeMarksComplete)
    }

    @Test
    fun cachedEmptyLibraryStillEnablesFilteringWhenRefreshFails() = runBlocking {
        var state = signedIn()
        androidCardMarks(
            currentState = { state },
            updateState = { state = it(state) },
            fetchMarks = { error("unavailable") },
            readCachedMarks = { emptyMap() },
        ).synchronize()
        assertTrue(state.cardAnimeMarksComplete)
        assertTrue(state.cardAnimeMarks.isEmpty())
    }

    private fun signedIn() = YummyDroidUiState(auth = AuthUiState(profile = UserProfile(1, "User", "")))

    private fun item(id: Long, time: Long) = ScheduleAnime(watchHistoryAnime(id), 1, 2, 0, time)
}
