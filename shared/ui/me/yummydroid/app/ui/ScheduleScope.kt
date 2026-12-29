package me.yummydroid.app.ui

import java.time.DateTimeException
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.util.Locale
import me.yummydroid.app.LibrarySection
import me.yummydroid.app.R
import me.yummydroid.app.ScheduledEpisode
import me.yummydroid.app.data.Anime
import me.yummydroid.app.data.ScheduleAnime
import me.yummydroid.app.data.UserAnimeMark
import me.yummydroid.app.hasNextBroadcast
import me.yummydroid.app.includes
import me.yummydroid.app.nextBroadcastNumber

internal enum class ScheduleScope {
    All, Library, MyWeek;

    val label get() = when (this) {
        All -> R.string.ui_all
        Library -> R.string.schedule_from_library
        MyWeek -> R.string.schedule_my_week
    }

    companion object {
        private val withoutLibrary = entries.filterNot { it == Library }

        fun visible(hasLibrary: Boolean): List<ScheduleScope> = if (hasLibrary) entries else withoutLibrary
    }
}

internal data class ScheduleDayGroup(
    val date: LocalDate,
    val epochDay: Long,
    val items: List<ScheduleBroadcast>,
) {
    val titles by lazy { items.map { it.anime } }
}

internal fun scheduleTimeFormatter(locale: Locale): DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm", locale)

internal data class ScheduleBroadcast(
    val anime: Anime,
    val number: Int?,
    val time: ZonedDateTime,
    val alreadyOut: Boolean = false,
) {
    val key get() = "broadcast:${anime.id}:${time.toEpochSecond()}"
    val labelResource get() = when {
        number == null -> R.string.schedule_broadcast
        alreadyOut -> R.string.ui_episode_is_already_out
        else -> R.string.preview_episode
    }
}

internal fun List<ScheduleAnime>.toScheduleDayGroups(zoneId: ZoneId): List<ScheduleDayGroup> =
    asSequence().mapNotNull { item ->
        val next = item.hasNextBroadcast
        val timestamp = if (next) item.nextEpisodeAtSeconds else item.previousEpisodeAtSeconds
        if (timestamp <= 0L) return@mapNotNull null
        val time = try {
            Instant.ofEpochSecond(timestamp).atZone(zoneId)
        } catch (_: DateTimeException) {
            return@mapNotNull null
        }
        val number = if (next) item.nextBroadcastNumber() else item.airedEpisodes?.takeIf { it > 0 }
        ScheduleBroadcast(item.anime, number, time, alreadyOut = !next)
    }.groupBroadcastsByDay(onePerTitle = true)

internal fun List<ScheduleDayGroup>.fromLibrary(marks: Map<Long, UserAnimeMark>): List<ScheduleDayGroup> =
    mapNotNull { group ->
        val matches = group.items.filter { LibrarySection.All.includes(marks[it.anime.id]) }
        if (matches.isEmpty()) null else group.copy(items = matches)
    }

// Unlike the full calendar, the viewer's week can include both broadcasts for one title.
internal fun List<ScheduledEpisode>.weeklyScheduleDays(): List<ScheduleDayGroup> =
    asSequence().map { ScheduleBroadcast(it.anime, it.number, it.time) }.groupBroadcastsByDay()

// Full listings show the earliest broadcast of each title. The week can include two episodes.
private fun Sequence<ScheduleBroadcast>.groupBroadcastsByDay(onePerTitle: Boolean = false): List<ScheduleDayGroup> =
    groupBy { it.time.toLocalDate() }
        .map { (date, items) ->
            val sorted = items.sortedWith(compareBy<ScheduleBroadcast> { it.time }.thenBy { it.anime.title })
            ScheduleDayGroup(
                date = date,
                epochDay = date.toEpochDay(),
                items = if (onePerTitle) sorted.distinctBy { it.anime.id } else sorted,
            )
        }
        .sortedBy { it.epochDay }

// Keep the data and localized calendar when the pager discards the page.
// Selection, focus and scroll state are owned by the UI.
internal class ScheduleDays(
    val items: List<ScheduleAnime>,
    val zone: ZoneId,
    val locale: Locale = Locale.getDefault(),
) {
    val empty = items.isEmpty()
    val groups by lazy { items.toScheduleDayGroups(zone) }
    val calendar by lazy { ScheduleCalendarModel(groups, locale) }
    val keys get() = calendar.dayKeys

    fun forScope(
        scope: ScheduleScope,
        marks: Map<Long, UserAnimeMark>,
        week: () -> List<ScheduledEpisode>,
    ): List<ScheduleDayGroup> = when (scope) {
        ScheduleScope.All -> groups
        ScheduleScope.Library -> groups.fromLibrary(marks)
        ScheduleScope.MyWeek -> week().weeklyScheduleDays()
    }
}

// Includes only date data. Selection, "today" and viewport size belong to the live UI.
internal class ScheduleCalendarModel(
    val dayGroups: List<ScheduleDayGroup>,
    val locale: Locale,
) {
    val dayKeys = dayGroups.map { it.epochDay }
    val entries = scheduleCalendarEntries(dayGroups, locale)
    val dayEntryIndices = scheduleCalendarDayEntryIndices(dayGroups.size, entries)
    private val weekdays = java.time.DayOfWeek.values().map { day ->
        day.getDisplayName(TextStyle.SHORT_STANDALONE, locale)
            .replace(".", "")
            .replaceFirstChar { it.uppercase(locale) }
    }

    fun weekday(index: Int): String = weekdays[dayGroups[index].date.dayOfWeek.ordinal]
}

private fun scheduleCalendarDayEntryIndices(
    dayCount: Int,
    entries: List<ScheduleCalendarEntry>,
): IntArray = IntArray(dayCount) { -1 }.also { indices ->
    entries.forEachIndexed { entryIndex, entry ->
        if (entry.dayIndex in indices.indices) indices[entry.dayIndex] = entryIndex
    }
}

internal enum class ScheduleCalendarEntryType {
    Month,
    Day,
}

internal data class ScheduleCalendarEntry(
    val key: String,
    val type: ScheduleCalendarEntryType,
    val monthKey: String,
    val title: String,
    val dayIndex: Int,
    val startsMonth: Boolean,
    val endsMonth: Boolean,
)

internal fun scheduleCalendarEntries(
    dayGroups: List<ScheduleDayGroup>,
    locale: Locale,
): List<ScheduleCalendarEntry> {
    val entries = ArrayList<ScheduleCalendarEntry>(dayGroups.size * 2)
    var monthKey = ""
    var monthTitle = ""
    dayGroups.forEachIndexed { index, group ->
        val startsMonth = index == 0 || dayGroups.isScheduleMonthBoundary(index)
        val endsMonth = dayGroups.isScheduleMonthBoundary(index + 1)
        if (startsMonth) {
            monthKey = group.scheduleMonthKey()
            monthTitle = group.scheduleMonthTitle(locale)
            entries += ScheduleCalendarEntry(
                key = "schedule-month-$monthKey-${group.epochDay}",
                type = ScheduleCalendarEntryType.Month,
                monthKey = monthKey,
                title = monthTitle,
                dayIndex = index,
                startsMonth = true,
                endsMonth = false,
            )
        }
        entries += ScheduleCalendarEntry(
            key = "schedule-day-${group.epochDay}",
            type = ScheduleCalendarEntryType.Day,
            monthKey = monthKey,
            title = monthTitle,
            dayIndex = index,
            startsMonth = false,
            endsMonth = endsMonth,
        )
    }
    return entries
}

internal fun ScheduleDayGroup.sameScheduleMonth(other: ScheduleDayGroup): Boolean {
    return date.year == other.date.year && date.monthValue == other.date.monthValue
}

internal fun List<ScheduleDayGroup>.isScheduleMonthBoundary(index: Int): Boolean {
    return index > 0 &&
        index in indices &&
        !this[index].sameScheduleMonth(this[index - 1])
}

internal fun ScheduleDayGroup.scheduleMonthTitle(locale: Locale): String {
    return date.month.getDisplayName(TextStyle.FULL_STANDALONE, locale).replaceFirstChar { it.uppercase(locale) }
}

internal fun ScheduleDayGroup.scheduleMonthKey(): String {
    return "${date.year}-${date.monthValue}"
}

/** Never offer a partially loaded library as a complete list, including during account changes. */
internal class ScheduleAccess(
    requested: ScheduleScope, signedIn: Boolean, marksReady: Boolean, marksComplete: Boolean,
) {
    val hasLibrary = signedIn && marksComplete
    val options = ScheduleScope.visible(hasLibrary)
    val selected = requested.takeIf { it in options } ?: ScheduleScope.All
    val notice = when {
        !signedIn || selected != ScheduleScope.MyWeek || marksComplete -> null
        !marksReady -> R.string.schedule_library_loading
        else -> R.string.schedule_library_incomplete
    }

    @androidx.compose.runtime.Composable
    fun filter(groups: List<ScheduleDayGroup>, onSelect: (ScheduleScope) -> Unit): ScheduleFilter =
        ScheduleFilter(selected, hasLibrary, groups, notice?.let { uiText(it) }, onSelect)
}

// Build the filter, calendar and broadcasts from the same source, even if a newer
// response is waiting for the pager to settle. Changing the day reuses the groups.
internal class ScheduleListing(
    val source: ScheduleDays,
    val access: ScheduleAccess,
    marks: Map<Long, UserAnimeMark>,
    private val today: LocalDate = LocalDate.now(source.zone),
    week: (List<ScheduleAnime>, LocalDate, ZoneId) -> List<ScheduledEpisode>,
) {
    val groups = source.forScope(access.selected, marks) { week(source.items, today, source.zone) }
    val calendar by lazy {
        if (groups === source.groups) source.calendar else ScheduleCalendarModel(groups, source.locale)
    }
    val timeFormatter = scheduleTimeFormatter(source.locale)

    fun page(requested: Long?) = SchedulePage(this, source.selectDay(groups, requested, today))
}

internal class SchedulePage(
    val listing: ScheduleListing,
    val selection: ScheduleSelection,
) {
    val dayGroups get() = listing.groups
    val dayGroupKeys get() = listing.calendar.dayKeys
    val filterEmpty get() = dayGroups.isEmpty() && listing.source.groups.isNotEmpty()
    val selectedGroup get() = selection.day
    val retainedEpochDay get() = selection.retainedEpochDay ?: Long.MIN_VALUE
    val visibleItems get() = selectedGroup?.items.orEmpty()
    val scheduleDayKey get() = selectedGroup?.epochDay ?: Long.MIN_VALUE
    val titles get() = selectedGroup?.titles.orEmpty()
    val posters = selectedGroup?.let { SchedulePosterRows(it, listing.timeFormatter) }

    fun select(date: LocalDate): SchedulePage? =
        dayGroups.firstOrNull { it.date == date }?.let { SchedulePage(listing, ScheduleSelection(it, it.epochDay)) }
}

internal data class ScheduleSelection(val day: ScheduleDayGroup?, val retainedEpochDay: Long?)

/** Only a removed day loses its place. A temporary filter may hide it, even with no matches. */
internal fun ScheduleDays.selectDay(
    visible: List<ScheduleDayGroup>, requestedEpochDay: Long?, today: LocalDate,
): ScheduleSelection {
    val current = visible.preferredScheduleEpochDay(requestedEpochDay, today)
    val retain = when {
        requestedEpochDay == null -> false
        current?.epochDay == requestedEpochDay -> true
        else -> groups.any { it.epochDay == requestedEpochDay }
    }
    return ScheduleSelection(current, if (retain) requestedEpochDay else current?.epochDay)
}

internal data class ScheduleFilter(
    val selected: ScheduleScope,
    val hasLibrary: Boolean,
    val groups: List<ScheduleDayGroup>,
    val weekNotice: String?,
    val onSelect: (ScheduleScope) -> Unit,
)

internal fun List<ScheduleDayGroup>.preferredScheduleDay(
    requested: LocalDate?, today: LocalDate,
): ScheduleDayGroup? = preferredScheduleEpochDay(requested?.toEpochDay(), today)

internal fun List<ScheduleDayGroup>.preferredScheduleEpochDay(
    requested: Long?, today: LocalDate,
): ScheduleDayGroup? = firstOrNull { it.epochDay == requested } ?: firstOrNull { it.date >= today } ?: lastOrNull()
