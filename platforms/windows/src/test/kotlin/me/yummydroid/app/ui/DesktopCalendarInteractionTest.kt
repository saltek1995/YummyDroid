package me.yummydroid.app.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.Locale
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import me.yummydroid.app.R
import me.yummydroid.app.data.Anime
import me.yummydroid.app.data.ScheduleAnime
import me.yummydroid.app.data.UserAnimeMark

class DesktopCalendarInteractionTest {
    private val first = LocalDate.of(2024, 1, 29)
    private val days = ScheduleDays((0L..7L).map { offset ->
        ScheduleAnime(
            Anime(offset + 1, "Title $offset", "", "", "", null, null, views = 0, status = "", type = "",
                genres = emptyList(), blockedIn = emptyList()),
            airedEpisodes = 3, totalEpisodes = 12, previousEpisodeAtSeconds = 0,
            nextEpisodeAtSeconds = first.plusDays(offset).atTime(12, 0).toEpochSecond(ZoneOffset.UTC),
        )
    }, ZoneOffset.UTC, Locale.ENGLISH)

    @Test
    fun dayClicksAndArrowKeysCrossTheMonthWithoutSelectingHeadersOrWrapping() {
        val strip = Strip()
        withSettingsWindow({ strip.Calendar() }) {
            assertTrue(strip.runtime.focusRequester.requestFocusSafely())
            settle()
            press(Key.DirectionLeft)
            assertTrue(strip.changes.isEmpty())
            clickDay("Tue 30")
            clickDay("Tue 30")
            assertEquals(listOf(days.keys[1]), strip.changes)
            press(Key.DirectionRight)
            press(Key.DirectionRight)
            assertSelectedDay("Thu 1")
            repeat(4) { press(Key.DirectionRight) }
            press(Key.DirectionRight)
            assertSelectedDay("Mon 5")
            assertTrue(shows("February"))
            assertEquals(days.keys.drop(1), strip.changes)
            press(Key.DirectionLeft)
            assertSelectedDay("Sun 4")
            press(Key.DirectionUp)
            press(Key.DirectionDown)
            assertEquals(listOf("up", "down"), strip.exits)
        }
    }

    @Test
    fun aLateSelectionDoesNotMoveFocusAwayFromTheMostRecentArrowPress() {
        val strip = Strip(acknowledge = false)
        withSettingsWindow({ strip.Calendar() }) {
            assertTrue(strip.runtime.focusRequester.requestFocusSafely())
            settle()
            press(Key.DirectionRight)
            press(Key.DirectionRight)
            assertEquals(days.keys.slice(1..2), strip.changes)
            strip.selected = days.keys[1]
            settle()
            assertSelectedDay("Wed 31")
            strip.selected = days.keys[2]
            settle()
            strip.selected = days.keys.last()
            settle()
            assertSelectedDay("Mon 5")
            assertEquals(2, strip.changes.size)
        }
    }

    @Test
    fun emptyCalendarShowsItsPlaceholderUntilDatesArrive() {
        var calendar by mutableStateOf(ScheduleCalendarModel(emptyList(), Locale.ENGLISH))
        withSettingsWindow({
            ScheduleCalendarBlock(
                calendar = calendar, availableWidth = 800.dp, selectedEpochDay = days.keys.first(),
                onExitUp = { false }, onExitDown = { false }, onSelectDay = { error("Unexpected selection") },
            )
        }) {
            assertTrue(shows(R.string.ui_no_upcoming_releases_yet))
            calendar = days.calendar
            settle()
            assertFalse(shows(R.string.ui_no_upcoming_releases_yet))
            assertSelectedDay("Mon 29")
        }
    }

    @Test
    fun returningFromLibraryAndAnEmptyWeekRestoresThePreviouslyChosenDay() {
        var selected by mutableLongStateOf(days.keys.first())
        var scope by mutableStateOf(ScheduleScope.All)
        withSettingsWindow({
            val listing = remember(scope) {
                ScheduleListing(
                    days, ScheduleAccess(scope, signedIn = true, marksReady = true, marksComplete = true),
                    mapOf(4L to UserAnimeMark(isFavorite = true)), first,
                ) { _, _, _ -> emptyList() }
            }
            ClientScheduleControls(
                page = listing.page(selected),
                onSelectScope = { scope = it },
                entry = remember { FocusRequester() },
                onSelectDay = { selected = it },
                layout = ScheduleLayout.Strip(
                    width = 800.dp, focusEnabled = true, dayInput = Modifier, focusEffect = {},
                    onSide = { false }, onUp = { false }, requestCalendar = { false }, requestContent = { false },
                ),
            )
        }) {
            clickDay("Tue 30")
            activate(R.string.schedule_from_library)
            assertSelectedDay("Thu 1")
            assertFalse(shows("Tue 30"))
            activate(R.string.schedule_my_week)
            assertTrue(shows(R.string.schedule_my_week_empty))
            activate(R.string.browse_show_all)
            assertEquals(ScheduleScope.All, scope)
            assertSelectedDay("Tue 30")
            assertEquals(days.keys[1], selected)
        }
    }

    @Test
    fun calendarEdgesAbsorbHorizontalDragAndFlingWithoutBlockingVerticalScroll() = runBlocking {
        val boundary = ScheduleCalendarPagerBoundary
        val source = NestedScrollSource.UserInput
        assertEquals(Offset(12f, 0f), boundary.onPostScroll(Offset.Zero, Offset(12f, 8f), source))
        assertEquals(Offset.Zero, boundary.onPostScroll(Offset.Zero, Offset(0f, 8f), source))
        assertEquals(Velocity(-300f, 0f), boundary.onPostFling(Velocity.Zero, Velocity(-300f, 100f)))
        assertEquals(Velocity.Zero, boundary.onPostFling(Velocity.Zero, Velocity(0f, 100f)))
    }

    private fun SettingsTestWindow.day(label: String) = nodes().single {
        it.hasTestLabel(label) && SemanticsProperties.Selected in it.config
    }

    private suspend fun SettingsTestWindow.clickDay(label: String) {
        assertTrue(checkNotNull(day(label).config[SemanticsActions.OnClick].action).invoke())
        settle()
        assertSelectedDay(label)
    }

    private fun SettingsTestWindow.assertSelectedDay(label: String) {
        assertTrue(day(label).config[SemanticsProperties.Selected], label)
    }

    private inner class Strip(private val acknowledge: Boolean = true) {
        lateinit var runtime: ScheduleCalendarRuntime
        var selected by mutableLongStateOf(days.keys.first())
        val changes = mutableListOf<Long>()
        val exits = mutableListOf<String>()

        @Composable
        fun Calendar() {
            Box(Modifier.width(380.dp)) {
                ScheduleCalendarBlock(
                    calendar = days.calendar, availableWidth = 380.dp, selectedEpochDay = selected,
                    focusEffect = { current -> SideEffect { runtime = current } },
                    onExitUp = { exits.add("up") }, onExitDown = { exits.add("down") },
                    onSelectDay = {
                        changes += it
                        if (acknowledge) selected = it
                    },
                )
            }
        }
    }
}
