package me.yummydroid.app.ui

import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import java.time.LocalDate
import java.util.Locale
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import me.yummydroid.app.ui.theme.YummyDroidTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = ComposeTestApplication::class, qualifiers = "w960dp-h540dp-land-mdpi")
class ScheduleInitialPositionTest {
    @get:Rule val compose = createComposeRule()

    private val today = LocalDate.of(2027, 1, 2)
    private val groups = (-40L..12L).map {
        val date = today.plusDays(it)
        ScheduleDayGroup(date, date.toEpochDay(), emptyList())
    }
    private val calendar = ScheduleCalendarModel(groups, Locale.ENGLISH)

    @Test
    fun firstDayAndDatesThatFitDoNotScroll() {
        val density = Density(2f)
        val width = 928.dp
        val widths = scheduleDayWidths(width, density, true)
        for (day in listOf(Long.MIN_VALUE, groups.first().epochDay, groups[2].epochDay)) {
            assertEquals(CalendarPosition(0, 0), initialCalendarPosition(calendar, day, today, widths, width, density))
        }
    }

    @Test
    fun distantSelectionIncludesMonthSlotsAndTheWiderTodayTileAtFractionalDensities() {
        for (density in listOf(Density(1f), Density(1.375f, 1.4f), Density(2f))) {
            for (width in listOf(320.dp, 528.dp, 928.dp)) {
                assertSelectedDaysAlignWithEdge(width, density)
            }
        }
    }

    private fun assertSelectedDaysAlignWithEdge(width: Dp, density: Density) = with(density) {
        val widths = scheduleDayWidths(width, density, true)
        for (day in listOf(39, 40, 41)) {
            val seed = initialCalendarPosition(calendar, groups[day].epochDay, today, widths, width, density)
            val target = calendar.dayEntryIndices[day]
            assertTrue(seed.index in 1 until target)
            val end = (seed.index..target).sumOf { index ->
                val entry = calendar.entries[index]
                when {
                    entry.type == ScheduleCalendarEntryType.Month -> ScheduleMonthInlineLabelWidth
                    groups[entry.dayIndex].date == today -> widths.today
                    else -> widths.day
                }.roundToPx()
            } + (target - seed.index) * 6.dp.roundToPx() - seed.offset
            assertEquals(width.roundToPx() - ScheduleCalendarEdgeFadeWidth.roundToPx(), end)
        }
    }

    @Test
    fun firstMeasureAlreadyContainsTheSelectedDayWithoutAPostLayoutScroll() {
        lateinit var runtime: ScheduleCalendarRuntime
        val selected = groups[40].epochDay
        compose.setContent {
            CompositionLocalProvider(LocalAppNavigationController provides remember { AppNavigationController() }) {
                YummyDroidTheme {
                    BoxWithConstraints(Modifier.width(620.dp)) {
                        runtime = rememberScheduleCalendarRuntime(
                            maxWidth, calendar, selected, remember { mutableLongStateOf(0) }, {},
                        )
                        // Intentionally omit ScheduleCalendarEffects so no later scroll can fix the first measure.
                        ScheduleCalendarContent(runtime, Modifier, true, {}, { false }, { false })
                    }
                }
            }
        }
        compose.runOnIdle {
            val state = runtime.listState
            val tile = state.layoutInfo.visibleItemsInfo.single { it.index == calendar.dayEntryIndices[40] }
            assertEquals(620 - 6, tile.offset + tile.size)
            val index = state.firstVisibleItemIndex
            val offset = state.firstVisibleItemScrollOffset
            runtime.synchronizeSelectedDay()
            assertEquals(index, state.firstVisibleItemIndex)
            assertEquals(offset, state.firstVisibleItemScrollOffset)
        }
    }
}
