package me.yummydroid.app.ui

import java.time.LocalDate
import java.time.ZoneOffset
import java.time.ZonedDateTime
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import me.yummydroid.app.data.Anime

class SchedulePosterRowsTest {
    private val day = LocalDate.of(2026, 12, 28)
    private val title = title(1)
    private val otherTitle = title(2)

    @Test
    fun repeatedTitleBroadcastsKeepTheirOwnKeys() {
        val first = broadcast(title, 10)
        val second = broadcast(title, 20)
        val rows = rows(first, second)

        assertEquals(first.key, rows.key(0, title))
        assertEquals(second.key, rows.key(1, title))
    }

    @Test
    fun invalidIndexOrStaleDayCannotUseAnotherTitlesBroadcast() {
        val other = broadcast(otherTitle, 10)
        val rows = rows(other)

        assertEquals(title.id, rows.key(0, title))
        assertNull(rows.broadcast(0, title))
        assertEquals(title.id, rows.key(1, title))
        assertNull(rows.broadcast(1, title))
    }

    @Test
    fun openingAPosterProtectsItsIdentityAcrossFocusEventsAndReordering() {
        val focus = BrowseGridSelection()
        focus.focused(title.id, 0)
        focus.opened = title.id
        focus.focused(otherTitle.id, 1)
        assertEquals(2, focus.openedIndex(listOf(otherTitle, title(3), title), null))
        assertEquals(-1, focus.openedIndex(listOf(otherTitle), null))
        focus.opened = null
        assertEquals(-1, focus.openedIndex(listOf(title), null))
    }

    @Test
    fun repeatedBroadcastReturnsToItsOwnOccurrenceAfterTheDayChanges() {
        val first = broadcast(title, 10)
        val second = broadcast(title, 20)
        val focus = BrowseGridSelection()
        focus.opened = second.key
        assertEquals(0, focus.openedIndex(listOf(title, title), rows(second, first)))
        assertEquals(-1, focus.openedIndex(listOf(title), rows(first)))
    }

    private fun rows(vararg broadcasts: ScheduleBroadcast) = SchedulePosterRows(
        ScheduleDayGroup(day, day.toEpochDay(), broadcasts.toList()),
        scheduleTimeFormatter(java.util.Locale.US),
    )

    private fun broadcast(anime: Anime, hour: Long) = ScheduleBroadcast(
        anime,
        number = 1,
        time = ZonedDateTime.of(day.atStartOfDay(), ZoneOffset.UTC).plusHours(hour),
    )

    private fun title(id: Long) = Anime(
        id = id, title = "Anime $id", description = "", posterUrl = "", animeUrl = "", year = null,
        rating = null, views = 0, status = "", type = "", genres = emptyList(), blockedIn = emptyList(),
    )
}
