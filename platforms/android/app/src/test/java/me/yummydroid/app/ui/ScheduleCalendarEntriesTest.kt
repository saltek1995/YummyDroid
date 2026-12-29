package me.yummydroid.app.ui

import java.time.LocalDate
import java.util.Locale
import kotlin.test.Test
import kotlin.test.assertEquals

class ScheduleCalendarEntriesTest {
    @Test
    fun preparedDaysKeepWeekdaysAndSlotIndicesAcrossYearsAndFilters() {
        val days = scheduleDayGroups(
            LocalDate.of(2026, 12, 31),
            LocalDate.of(2027, 1, 1),
            LocalDate.of(2027, 1, 8),
        )
        val all = ScheduleCalendarModel(days, Locale.ENGLISH)
        assertEquals(listOf(1, 3, 4), all.dayEntryIndices.toList())
        assertEquals(listOf("Thu", "Fri", "Fri"), days.indices.map(all::weekday))
        assertEquals(listOf("December", "January", "January"), all.dayEntryIndices.map { all.entries[it].title })
        val filtered = ScheduleCalendarModel(days.drop(1), Locale.forLanguageTag("ru"))
        assertEquals(listOf(1, 2), filtered.dayEntryIndices.toList())
        assertEquals("Январь", filtered.entries.first().title)
        assertEquals("Пт", filtered.weekday(0))
        assertEquals(all.dayKeys.drop(1), filtered.dayKeys)
        assertEquals("Fri", all.weekday(1))
    }

    @Test
    fun emptyCalendarHasNoDayOrMonthSlots() {
        val calendar = ScheduleCalendarModel(emptyList(), Locale.ENGLISH)
        assertEquals(emptyList(), calendar.dayKeys)
        assertEquals(emptyList(), calendar.entries)
        assertEquals(0, calendar.dayEntryIndices.size)
    }

    @Test
    fun calendarEntriesCreateSeparateMonthAndDaySlots() {
        val entries = scheduleCalendarEntries(
            dayGroups = scheduleDayGroups(
                LocalDate.of(2026, 7, 31),
                LocalDate.of(2026, 8, 1),
                LocalDate.of(2026, 8, 2),
            ),
            locale = Locale.ENGLISH,
        )

        assertEquals(5, entries.size)
        assertEquals(
            listOf(
                ScheduleCalendarEntryType.Month,
                ScheduleCalendarEntryType.Day,
                ScheduleCalendarEntryType.Month,
                ScheduleCalendarEntryType.Day,
                ScheduleCalendarEntryType.Day,
            ),
            entries.map { entry -> entry.type },
        )
        assertEquals(listOf(0, 0, 1, 1, 2), entries.map { entry -> entry.dayIndex })
        assertEquals("July", entries[0].title)
        assertEquals("August", entries[2].title)
    }

    @Test
    fun calendarEntriesKeepMonthMarkersInIndependentMonthLayerSlots() {
        val entries = scheduleCalendarEntries(
            dayGroups = scheduleDayGroups(
                LocalDate.of(2026, 8, 19),
                LocalDate.of(2026, 8, 21),
                LocalDate.of(2026, 8, 23),
                LocalDate.of(2026, 8, 28),
                LocalDate.of(2026, 9, 4),
            ),
            locale = Locale.ENGLISH,
        )

        val septemberMonthIndex = entries.indexOfFirst { entry ->
            entry.type == ScheduleCalendarEntryType.Month &&
                entry.title == "September"
        }
        assertEquals(5, septemberMonthIndex)
        assertEquals(4, entries[septemberMonthIndex].dayIndex)
        assertEquals(ScheduleCalendarEntryType.Day, entries[septemberMonthIndex + 1].type)
        assertEquals(4, entries[septemberMonthIndex + 1].dayIndex)
    }
}
