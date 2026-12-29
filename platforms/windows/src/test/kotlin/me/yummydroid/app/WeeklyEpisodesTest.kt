package me.yummydroid.app

import java.time.LocalDate
import java.time.ZoneId
import me.yummydroid.app.data.PlaybackProgress
import me.yummydroid.app.data.ScheduleAnime
import me.yummydroid.app.data.UserAnimeListMark
import me.yummydroid.app.data.UserAnimeMark
import me.yummydroid.app.data.toAnimeSummary
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WeeklyEpisodesTest {
    private val zone = ZoneId.of("Europe/Berlin")
    private val sunday = LocalDate.of(2026, 10, 25)
    private val start = sunday.minusDays(6).atStartOfDay(zone).toEpochSecond()
    private val end = sunday.plusDays(1).atStartOfDay(zone).toEpochSecond()
    private val progress = PlaybackProgress(
        animeId = 1, videoId = 10, animeTitle = "A", groupKey = "", episode = " 3.0 ",
        positionMs = 100, durationMs = 500, updatedAtMs = 1,
    )

    @Test
    fun localWeekIncludesTheExtraHourWhenClocksGoBackAndOrdersTiesByTitle() {
        val a = ScheduleAnime(progress.toAnimeSummary(), 3, 12, start, end - 1)
        val b = a.copy(anime = a.anime.copy(id = 2, title = "B"), previousEpisodeAtSeconds = start - 1)
        val c = a.copy(anime = a.anime.copy(id = 3, title = "C"), nextEpisodeAtSeconds = end)
        val episodes = weeklyEpisodes(listOf(c, b, a, a), sunday, zone, emptyMap()) { true }

        assertEquals(listOf("A", "C", "A", "B"), episodes.map { it.anime.title })
        assertEquals(listOf(start, start, end - 1, end - 1), episodes.map { it.time.toEpochSecond() })
    }

    @Test
    fun startedEpisodesAreSkippedAndInactiveMarksOverrideFavoritesAndHistory() {
        val a = ScheduleAnime(progress.toAnimeSummary(), 3, 12, start, end - 1)
        val b = a.copy(anime = a.anime.copy(id = 2))
        val history = mapOf(1L to progress, 2L to progress.copy(animeId = 2))
        val marks = mapOf(2L to UserAnimeMark(UserAnimeListMark.Postponed, isFavorite = true))
        val episodes = weeklyEpisodes(listOf(a, b), sunday, zone, history) { id ->
            activeForEpisodes(marks[id], hasProgress = id in history)
        }

        assertEquals(1L, episodes.single().anime.id)
        assertEquals(4, episodes.single().number)
        assertTrue(activeForEpisodes(UserAnimeMark(UserAnimeListMark.Planned), hasProgress = false))
        assertFalse(activeForEpisodes(null, hasProgress = false))
    }
}
