package me.yummydroid.app.ui

import androidx.compose.ui.Alignment
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.WindowPlacement
import androidx.compose.ui.window.WindowPosition
import androidx.compose.ui.window.WindowState
import java.awt.Rectangle
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.rules.TemporaryFolder

class DesktopWindowPlacementTest {
    @get:Rule val folder = TemporaryFolder()
    private val primary = Rectangle(40, 20, 1600, 1000)
    private val secondary = Rectangle(-1280, -180, 1280, 900)
    private fun store(vararg areas: Rectangle) = DesktopWindowPlacementStore(folder.root, areas.toList())

    @Test
    fun firstLaunchAndDamagedSettingsUseTheCenterOfThePrimaryWorkArea() {
        val expected = DesktopWindowPlacement(200, 120, 1280, 800)
        assertEquals(expected, store(primary, secondary).initial)
        File(folder.root, "window.json").writeText("{")
        assertEquals(expected, store(primary, secondary).initial)
    }

    @Test
    fun maximizedAndTemporaryStatesKeepTheLastNormalBoundsAcrossRestarts() = runBlocking {
        val session = store(primary, secondary)
        val state = WindowState(position = WindowPosition((-1200).dp, (-90).dp), width = 950.dp, height = 600.dp)
        session.current = session.current.updated(state)
        val normal = DesktopWindowPlacement(-1200, -90, 950, 600)
        assertEquals(normal, session.current)
        state.placement = WindowPlacement.Maximized
        state.position = WindowPosition((-1280).dp, (-180).dp)
        state.size = androidx.compose.ui.unit.DpSize(1280.dp, 900.dp)
        session.current = session.current.updated(state)
        state.placement = WindowPlacement.Fullscreen
        session.current = session.current.updated(state)
        state.isMinimized = true
        state.placement = WindowPlacement.Floating
        state.position = WindowPosition((-32000).dp, (-32000).dp)
        session.current = session.current.updated(state)
        session.save()
        val restored = store(primary, secondary)
        assertEquals(normal.copy(maximized = true), restored.initial)
        state.isMinimized = false
        state.position = WindowPosition(Alignment.Center)
        assertEquals(restored.initial, restored.initial.updated(state))
        state.position = WindowPosition(60.dp, 50.dp)
        restored.current = restored.initial.updated(state)
        restored.save()
        assertEquals(DesktopWindowPlacement(60, 50, 1280, 900), store(primary).initial)
    }

    @Test
    fun disconnectedMonitorRecentersOnPrimaryAndSmallerWorkAreaKeepsCaptionVisible() = runBlocking {
        val session = store(primary, secondary)
        session.current = DesktopWindowPlacement(-1240, -120, 1100, 760, maximized = true)
        session.save()
        assertEquals(DesktopWindowPlacement(290, 140, 1100, 760, maximized = true), store(primary).initial)
        val scaled = Rectangle(-960, -100, 960, 680)
        assertEquals(DesktopWindowPlacement(-960, -100, 960, 680, maximized = true), store(primary, scaled).initial)
    }

    @Test
    fun largestIntersectionWinsAndMinimumStillFitsATinyDisplay() = runBlocking {
        val session = store(primary, secondary)
        session.current = DesktopWindowPlacement(-600, 150, 1000, 600)
        session.save()
        assertEquals(DesktopWindowPlacement(-1000, 120, 1000, 600), store(primary, secondary).initial)
        session.current = DesktopWindowPlacement(70, 40, 200, 180)
        session.save()
        assertEquals(DesktopWindowPlacement(70, 40, 360, 260), store(primary).initial)
        assertEquals(DesktopWindowPlacement(0, 0, 320, 220), store(Rectangle(0, 0, 320, 220)).initial)
    }
}
