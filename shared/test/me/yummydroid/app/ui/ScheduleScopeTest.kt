package me.yummydroid.app.ui

import me.yummydroid.app.viewerWeeklyEpisodes
import java.time.LocalDate
import java.time.ZoneOffset
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import me.yummydroid.app.R
import me.yummydroid.app.data.PlaybackProgress
import me.yummydroid.app.data.ScheduleAnime
import me.yummydroid.app.data.UserAnimeListMark
import me.yummydroid.app.data.UserAnimeMark
import me.yummydroid.app.data.toAnimeSummary

class ScheduleScopeTest {
    private val zone = ZoneOffset.ofHours(3)
    private val monday = LocalDate.of(2026, 12, 28)
    private val start = monday.atStartOfDay(zone).toEpochSecond()
    private val progress = PlaybackProgress(
        animeId = 1, videoId = 1, animeTitle = "Title", groupKey = "", episode = "1",
        positionMs = 100, durationMs = 500, updatedAtMs = 1,
    )

    @Test
    fun aPartialOrPreviousViewersLibraryNeverBecomesAnAvailableFilter() {
        val missing = ScheduleAccess(ScheduleScope.Library, signedIn = true, marksReady = true, marksComplete = false)
        assertEquals(ScheduleScope.All, missing.selected)
        assertTrue(ScheduleScope.Library !in missing.options)
        assertEquals(ScheduleScope.All, ScheduleAccess(ScheduleScope.Library, false, true, true).selected)
        assertEquals(ScheduleScope.Library, ScheduleAccess(ScheduleScope.Library, true, true, true).selected)
        assertEquals(R.string.schedule_library_loading, ScheduleAccess(ScheduleScope.MyWeek, true, false, false).notice)
        assertEquals(R.string.schedule_library_incomplete, ScheduleAccess(ScheduleScope.MyWeek, true, true, false).notice)
        assertEquals(null, ScheduleAccess(ScheduleScope.MyWeek, false, true, false).notice)
    }

    @Test
    fun calendarPostersAndWeekUseThePresentedResponseUntilThePagerShowsTheNextOne() {
        val today = monday.toEpochDay()
        val initial = ScheduleDays(listOf(row(1)), zone)
        val next = ScheduleDays(listOf(row(2).copy(nextEpisodeAtSeconds = start + 86400)), zone)
        val access = ScheduleAccess(ScheduleScope.MyWeek, true, true, true)
        val marks = mapOf(1L to UserAnimeMark(isFavorite = true), 2L to UserAnimeMark(isFavorite = true))
        fun week(source: ScheduleDays) = ScheduleListing(source, access, marks, monday) { rows, day, timeZone ->
            viewerWeeklyEpisodes(rows, day, timeZone, emptyMap(), emptyMap(), marks)
        }
        val outgoing = week(initial).page(today)
        val incoming = week(next).page(today + 1)
        assertEquals(listOf(today), outgoing.dayGroupKeys)
        assertEquals(listOf(1L, 1L), outgoing.titles.map { it.id })
        assertEquals(listOf(3, 4), outgoing.visibleItems.map { it.number })
        assertEquals(null, outgoing.select(monday.plusDays(1)))
        assertEquals(listOf(today, today + 1), incoming.dayGroupKeys)
        assertEquals(2L, incoming.titles.single().id)
        assertEquals(4, incoming.posters?.broadcast(0, incoming.titles.single())?.number)
        assertEquals(3, incoming.select(monday)?.visibleItems?.single()?.number)
        assertEquals(today + 1, incoming.scheduleDayKey)
    }

    @Test
    fun filtersKeepTheOriginalDateUntilItLeavesTheCalendar() {
        val later = row(2).copy(nextEpisodeAtSeconds = start + 86400)
        val calendar = ScheduleDays(listOf(row(1), later), zone)
        val requested = monday.toEpochDay()
        val visible = calendar.groups.takeLast(1)
        val filtered = calendar.selectDay(visible, requested, monday)
        assertEquals(monday.plusDays(1), filtered.day?.date)
        assertEquals(requested, filtered.retainedEpochDay)
        assertEquals(requested, calendar.selectDay(emptyList(), requested, monday).retainedEpochDay)
        val changed = ScheduleDays(listOf(later), zone)
        assertEquals(requested + 1, changed.selectDay(visible, requested, monday).retainedEpochDay)
        assertEquals(null, changed.selectDay(emptyList(), requested, monday).retainedEpochDay)
    }

    @Test
    fun savedNamesAndLabelsKeepTheirOrderWhenTheLibraryIsAvailable() {
        val scopes = ScheduleScope.visible(hasLibrary = true)
        assertEquals(listOf("All", "Library", "MyWeek"), scopes.map { it.name })
        assertEquals(
            listOf(R.string.ui_all, R.string.schedule_from_library, R.string.schedule_my_week),
            scopes.map { it.label },
        )
        assertEquals(listOf(ScheduleScope.All, ScheduleScope.MyWeek), ScheduleScope.visible(hasLibrary = false))
    }

    @Test
    fun libraryIncludesInactiveListsAndFavoritesButWeekRespectsInactiveStatuses() {
        val rows = (1L..5L).map { row(it) }
        val marks = mapOf(
            1L to UserAnimeMark(UserAnimeListMark.Watched),
            2L to UserAnimeMark(UserAnimeListMark.Postponed),
            3L to UserAnimeMark(UserAnimeListMark.Dropped, isFavorite = true),
            4L to UserAnimeMark(isFavorite = true),
            5L to UserAnimeMark(),
        )
        val days = rows.toScheduleDayGroups(zone)
        assertEquals(listOf(1L, 2L, 3L, 4L), days.fromLibrary(marks).single().items.map { it.anime.id })
        assertTrue(days.fromLibrary(emptyMap()).isEmpty())
        val week = viewerWeeklyEpisodes(
            rows, monday, zone, emptyMap(), emptyMap(), marks, historyIds = setOf(1L, 2L, 3L),
        ).weeklyScheduleDays()
        assertEquals(listOf(4L, 4L), week.single().items.map { it.anime.id })
    }

    @Test
    fun historyWithOrWithoutProgressQualifiesAndRewatchKeepsTheFurthestEpisode() {
        val rows = listOf(row(1), row(2), row(2), row(3))
        val week = viewerWeeklyEpisodes(
            rows, monday, zone, progress = mapOf(1L to progress), startedThrough = mapOf(1L to 3),
            marks = emptyMap(), historyIds = setOf(1L, 2L),
        ).weeklyScheduleDays()
        assertEquals(monday, week.single().date)
        val items = week.single().items
        assertEquals(listOf(2L, 1L, 2L), items.map { it.anime.id })
        assertEquals(listOf(3, 4, 4), items.map { it.number })
    }

    @Test
    fun clearedProgressCannotSuppressAFavoriteOrReintroduceARemovedTitle() {
        val week = viewerWeeklyEpisodes(
            listOf(row(1), row(2)), monday, zone,
            progress = mapOf(1L to progress, 2L to progress.copy(animeId = 2)),
            startedThrough = mapOf(1L to 4, 2L to 4),
            marks = mapOf(1L to UserAnimeMark(isFavorite = true)),
            historyIds = emptySet(),
        )
        assertEquals(listOf(1L, 1L), week.map { it.anime.id })
        assertEquals(listOf(3, 4), week.map { it.number })
    }

    private fun row(id: Long) = ScheduleAnime(
        progress.copy(animeId = id, animeTitle = "Title $id").toAnimeSummary(),
        airedEpisodes = 3, totalEpisodes = 12, previousEpisodeAtSeconds = start, nextEpisodeAtSeconds = start + 60,
    )
}
