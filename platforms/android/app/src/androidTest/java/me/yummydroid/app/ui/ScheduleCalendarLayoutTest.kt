package me.yummydroid.app.ui

import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertHeightIsEqualTo
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import me.yummydroid.app.ui.theme.YummyDroidTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.time.LocalDate
import java.util.Locale

@RunWith(AndroidJUnit4::class)
class ScheduleCalendarLayoutTest {
    @get:Rule val compose = createComposeRule()

    @Test fun todayLabelDateAndCountFitOneRowAtLargeFontScale() {
        val today = LocalDate.now()
        val days = (0L..5L).map { offset ->
            val date = today.minusDays(offset)
            ScheduleDayGroup(date, date.toEpochDay(), emptyList())
        }.reversed()
        var label = ""
        compose.setContent {
            CompositionLocalProvider(
                LocalAppNavigationController provides remember { AppNavigationController() },
                LocalDensity provides Density(LocalDensity.current.density, fontScale = 1.5f),
            ) {
                YummyDroidTheme {
                    label = uiText(me.yummydroid.app.R.string.ux_today)
                    BoxWithConstraints(Modifier.width(308.dp).testTag("calendar")) {
                        ScheduleCalendarBlock(
                            calendar = remember { ScheduleCalendarModel(days, Locale.forLanguageTag("ru")) },
                            availableWidth = maxWidth,
                            selectedEpochDay = today.toEpochDay(),
                            onExitUp = { false },
                            onExitDown = { false },
                            onSelectDay = {},
                        )
                    }
                }
            }
        }
        val row = compose.onNodeWithTag("calendar").fetchSemanticsNode().boundsInRoot
        val date = "$label ${today.dayOfMonth}"
        val tile = compose.onNodeWithText(date).assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val caption = compose.onNodeWithText(date, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        assertTrue(tile.left >= row.left + with(compose.density) { ScheduleMonthInlineLabelWidth.toPx() } - 2f)
        assertTrue(tile.right <= row.right + 1f)
        assertTrue(caption.width > 0f && caption.right < tile.right - with(compose.density) { 21.dp.toPx() })
        assertEquals(tile.center.y, caption.center.y, 2f)
    }

    @Test fun selectedDateStaysOutsideMonthAndFadeAfterResize() {
        val width = mutableStateOf(380.dp)
        val locale = Locale.forLanguageTag("ru")
        val days = (11..20).map { day ->
            val date = LocalDate.of(2001, 9, day)
            ScheduleDayGroup(date, date.toEpochDay(), emptyList())
        }
        compose.setContent {
            CompositionLocalProvider(LocalAppNavigationController provides remember { AppNavigationController() }) {
                YummyDroidTheme {
                    BoxWithConstraints(Modifier.width(width.value).testTag("calendar")) {
                        ScheduleCalendarBlock(
                            calendar = remember { ScheduleCalendarModel(days, locale) },
                            availableWidth = maxWidth,
                            selectedEpochDay = days[2].epochDay,
                            onExitUp = { false },
                            onExitDown = { false },
                            onSelectDay = {},
                        )
                    }
                }
            }
        }
        for (size in listOf(380.dp, 280.dp, 380.dp)) {
            compose.runOnIdle { width.value = size }
            val row = compose.onNodeWithTag("calendar").assertHeightIsEqualTo(48.dp).fetchSemanticsNode().boundsInRoot
            compose.onNodeWithText(days.first().scheduleMonthTitle(locale)).assertIsDisplayed()
            val tile = compose.onNodeWithText(" 13", substring = true).assertIsSelected().assertIsDisplayed()
                .fetchSemanticsNode().boundsInRoot
            with(compose.density) {
                assertEquals(scheduleDayWidths(row.width.toDp(), this, hasToday = false).day.toPx(), tile.width, 2f)
                assertTrue(tile.left >= row.left + ScheduleMonthInlineLabelWidth.toPx() - 2f)
                assertTrue(tile.right <= row.right - ScheduleCalendarEdgeFadeWidth.toPx() + 2f)
            }
        }
    }
}
