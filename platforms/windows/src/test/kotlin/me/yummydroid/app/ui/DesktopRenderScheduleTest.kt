package me.yummydroid.app.ui

import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.swing.Swing
import kotlinx.coroutines.withTimeout
import me.yummydroid.app.BrowseSection
import me.yummydroid.app.data.BrowseFilters
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalComposeUiApi::class)
internal class DesktopRenderScheduleTest : DesktopRenderFixture() {
    @Test fun wideScheduleScopesKeepKeyboardAndDragsInsideTheStripUntilTheEdge() = runBlocking(Dispatchers.Swing) {
        // Hold the initial account request so the input checks really exercise a cold list.
        val release = java.util.concurrent.CountDownLatch(1)
        fixtures.beforeLists = { check(release.await(10, java.util.concurrent.TimeUnit.SECONDS)) }
        val state = startOffline(signedIn = true)
        state.select(BrowseSection.Schedule)
        state.awaitLoaded()
        withScene(state, 960, 540) {
            settle()
            try {
                scene.assertAbsent("Выбрать раздел графика", "Из библиотеки")
                scene.action("Моя неделя")
            } finally {
                release.countDown()
            }
            awaitLabel("Из библиотеки", clickable = true)
            val tabs = ScheduleScope.entries.map { scene.action(russianText(it.label)) }
            assertTrue(tabs.all { it.config.getOrNull(SemanticsProperties.Role) == Role.Tab })
            assertTrue(tabs.zipWithNext().all { (a, b) -> a.boundsInRoot.right < b.boundsInRoot.left })
            assertTrue(tabs.first().boundsInRoot.left > scene.action("Следующий день").boundsInRoot.right)
            assertTrue(tabs.last().boundsInRoot.right < scene.action("Обновить расписание").boundsInRoot.left)
            capture("schedule-scopes")

            assertTrue(checkNotNull(tabs.first().config[SemanticsActions.RequestFocus].action)())
            press(Key.Tab)
            scene.focused("Из библиотеки")
            assertEquals(ScheduleScope.All, state.scheduleScope)
            press(Key.DirectionRight)
            scene.focused("Моя неделя")
            state.awaitLoaded()
            settle()
            scene.focused("Моя неделя")
            assertTrue(scene.action("Моя неделя").config[SemanticsProperties.Selected])
            press(Key.DirectionLeft)
            scene.focused("Из библиотеки")
            assertEquals(ScheduleScope.Library, state.scheduleScope)
            press(Key.DirectionDown)
            scene.focused(titles[1])
            press(Key.DirectionUp)
            scene.focused("Выбрать день")

            scene.click(scene.action("Все"))
            settle()
            assertEquals(ScheduleScope.All, state.scheduleScope)
            drag(scene.action("Из библиотеки").boundsInWindow.center, Offset(-120f, 0f))
            assertEquals(ScheduleScope.Library, state.scheduleScope)
            assertEquals(BrowseSection.Schedule, state.section)
            assertTrue(checkNotNull(scene.action("Моя неделя").config[SemanticsActions.RequestFocus].action)())
            press(Key.DirectionRight)
            scene.focused("Обновить расписание")
            press(Key.DirectionRight)
            assertEquals(BrowseSection.Downloads, state.section)
        }
    }

    @Test fun wideGuestScheduleSkipsTheLibraryAndReentersTheEmptyWeek() = runBlocking(Dispatchers.Swing) {
        val state = startOffline(signedIn = false)
        state.select(BrowseSection.Schedule)
        state.awaitLoaded()
        withScene(state, 960, 540) {
            settle()
            scene.assertAbsent("Выбрать раздел графика", "Из библиотеки")
            scene.click(scene.action("Моя неделя"))
            settle()
            assertEquals(ScheduleScope.MyWeek, state.scheduleScope)
            assertNull(state.scheduleDay)
            scene.click(scene.action("Показать все"))
            settle()
            assertEquals(ScheduleScope.All, state.scheduleScope)
            scene.assertAbsent("Показать все")
            scene.click(scene.action("Моя неделя"))
            settle()
            assertTrue(checkNotNull(scene.action("Моя неделя").config[SemanticsActions.RequestFocus].action)())
            press(Key.DirectionUp)
            scene.focused("График")
            press(Key.DirectionDown)
            scene.focused("Моя неделя")
            press(Key.DirectionLeft)
            scene.focused("Все")
            assertEquals(ScheduleScope.All, state.scheduleScope)
            assertEquals(BrowseSection.Schedule, state.section)
        }
    }

    @Test fun scheduleKeyboardAndDaySelectionKeepTheRightTitles() = runBlocking(Dispatchers.Swing) {
        val state = startOffline(signedIn = true)
        state.select(BrowseSection.Schedule)
        state.awaitLoaded()
        withScene(state, 760, 540) {
            settle()
            withTimeout(5_000) { while (state.scheduleMarks == null) { settle(); delay(5) } }
            assertEquals(setOf(2L), state.viewerMarks.keys)
            scene.focused("График")
            scene.action("Все", "Выбрать раздел графика")
            scene.assertAbsent("Новые серии")
            scene.action("Обновить расписание")
            assertEquals(listOf(1L, 2L, 3L), state.items.map { it.id })
            scene.action(titles.first(), "13:30")
            capture("schedule")
            press(Key.DirectionDown)
            press(Key.DirectionDown)
            scene.focused(titles.first())
            press(Key.Enter)
            state.awaitLoaded()
            settle()
            assertEquals(1L, state.selected)
            // The individual title now reports a mark not in the original bulk result.
            withTimeout(5_000) { while (1L !in state.viewerMarks) { settle(); delay(5) } }
            press(Key.Escape)
            scene.focused(titles.first())
            scene.click(scene.action("Следующий день"))
            settle()
            assertEquals(listOf(4L, 5L, 6L, 7L), state.items.map { it.id })
            scene.action(titles[3], "16:30")
            scene.assertAbsent(titles.first())
            scene.click(scene.action("Предыдущий день"))
            settle()
            scene.action(titles.first(), "13:30")
            scene.click(scene.action("Выбрать раздел графика"))
            settle()
            scene.click(scene.action("Из библиотеки"))
            settle()
            state.awaitLoaded()
            settle()
            assertEquals(ScheduleScope.Library, state.scheduleScope)
            assertEquals(listOf(1L, 2L), state.items.map { it.id })
            // A deliberate refresh sees the newer site index, including removals.
            scene.click(scene.action("Обновить расписание"))
            state.awaitLoaded()
            settle()
            assertEquals(listOf(2L), state.items.map { it.id })
            scene.action(titles[1], "14:30")
            scene.click(scene.action("Выбрать раздел графика"))
            settle()
            scene.click(scene.action("Моя неделя"))
            settle()
            assertEquals(ScheduleScope.MyWeek, state.scheduleScope)
            assertEquals(listOf(2L), state.items.map { it.id })
            scene.click(scene.action("Выбрать раздел графика"))
            settle()
            scene.click(scene.action("Все"))
            settle()
            assertEquals(listOf(1L, 2L, 3L), state.items.map { it.id })
        }
    }

    @Test fun guestWeekKeepsBothBroadcastsAndFocusOnTheChosenEpisode() = runBlocking(Dispatchers.Swing) {
        fixtures.sameDayBroadcasts = true
        val catalog = fixtures.offlineCatalog()
        val shelf = DesktopShelf(temporary.newFolder())
        val anime = catalog.search("", BrowseFilters(), 0, null).value[1]
        shelf.save(0, DesktopProgress(anime, 101, "1", "Студия|Ветер", 510_000, 1_400_000, 1))
        val state = DesktopState(
            this, catalog, shelf, DesktopPlayback(), DesktopDownloads(this, temporary.newFolder()),
        )
        state.start()
        state.select(BrowseSection.Schedule)
        state.awaitLoaded()
        withScene(state, 760, 540) {
            settle()
            scene.click(scene.action("Выбрать раздел графика"))
            settle()
            scene.assertAbsent("Из библиотеки")
            scene.click(scene.action("Моя неделя"))
            capture("schedule-week")
            scene.action(anime.title, "09:15")
            val second = scene.action(anime.title, "14:30")
            assertEquals(listOf(2, 3), state.scheduleDay?.items?.map { it.number })
            scene.click(second)
            state.awaitLoaded()
            settle()
            assertEquals(anime.id, state.selected)
            press(Key.Escape)
            assertEquals(ScheduleScope.MyWeek, state.scheduleScope)
            scene.focused("14:30")
            press(Key.DirectionLeft)
            scene.focused("09:15")
        }
    }
}
