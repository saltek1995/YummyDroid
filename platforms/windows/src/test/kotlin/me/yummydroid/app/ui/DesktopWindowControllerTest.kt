package me.yummydroid.app.ui

import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.WindowPlacement
import androidx.compose.ui.window.WindowPosition
import androidx.compose.ui.window.WindowState
import java.awt.Rectangle
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.rules.TemporaryFolder

class DesktopWindowControllerTest {
    @get:Rule val folder = TemporaryFolder()
    private val workAreas = listOf(Rectangle(-1920, 0, 1920, 1040))
    private val normal = DesktopWindowPlacement(-1460, 140, 960, 540)
    private val window = WindowState(
        position = WindowPosition(normal.x.dp, normal.y.dp), width = normal.width.dp, height = normal.height.dp,
    )
    private val snap = RecordingSnap(window)
    private fun store() = DesktopWindowPlacementStore(folder.root, workAreas)

    @Test
    fun closingThePlayerBeforeThePeerExistsCancelsPendingFullscreen() {
        val controller = DesktopWindowController(store(), window)
        controller.setFullscreen(true, false, snap::enterFullscreen)
        assertTrue(controller.pendingFullscreen)
        assertFalse(controller.fullscreen)
        controller.setFullscreen(false, false, snap::enterFullscreen)
        assertFalse(controller.pendingFullscreen)
        assertFalse(controller.fullscreen)
        assertTrue(snap.transitions.isEmpty())
        assertEquals(controller.placement.initial, controller.placement.current)
    }

    @Test
    fun deferredFullscreenRestoresExactlyOnceAndNeverSavesTheMonitorBounds() = runBlocking {
        val placement = store()
        val controller = DesktopWindowController(placement, window)
        val previousPosition = window.position
        val previousSize = window.size
        controller.setFullscreen(true, false, snap::enterFullscreen)
        assertTrue(controller.pendingFullscreen)
        controller.setFullscreen(true, true, snap::enterFullscreen)
        controller.setFullscreen(true, true, snap::enterFullscreen)
        assertFalse(controller.pendingFullscreen)
        assertTrue(controller.fullscreen)
        assertEquals(listOf("enter"), snap.transitions)
        assertEquals(DpSize(1920.dp, 1080.dp), window.size)
        assertEquals(WindowPlacement.Floating, window.placement)

        controller.fitVideo(4.0 / 3, snap)
        assertTrue(snap.fits.isEmpty())
        controller.capturePlacement()
        placement.save()
        assertEquals(normal, store().initial)

        controller.setFullscreen(false, true, snap::enterFullscreen)
        controller.setFullscreen(false, true, snap::enterFullscreen)
        assertFalse(controller.fullscreen)
        assertEquals(listOf("enter", "restore"), snap.transitions)
        assertEquals(previousPosition, window.position)
        assertEquals(previousSize, window.size)
        controller.fitVideo(4.0 / 3, snap)
        assertEquals(listOf(4.0 / 3), snap.fits)
    }

    @Test
    fun maximizeAndMinimizeKeepFloatingBoundsAndBlockVideoResizing() {
        val placement = store()
        val controller = DesktopWindowController(placement, window)
        controller.toggleMaximized()
        assertEquals(WindowPlacement.Maximized, window.placement)
        assertEquals(normal, placement.current)
        controller.fitVideo(1.0, snap)
        controller.toggleMaximized()
        assertEquals(WindowPlacement.Floating, window.placement)
        assertEquals(normal.copy(maximized = true), placement.current)

        window.position = WindowPosition((-1200).dp, 80.dp)
        controller.minimize()
        assertTrue(window.isMinimized)
        window.position = WindowPosition((-32000).dp, (-32000).dp)
        controller.capturePlacement()
        controller.fitVideo(2.0, snap)
        assertEquals(normal.copy(x = -1200, y = 80), placement.current)
        assertTrue(snap.fits.isEmpty())
    }

    private class RecordingSnap(private val window: WindowState) : DesktopWindowSnap {
        val transitions = mutableListOf<String>()
        val fits = mutableListOf<Double>()

        override fun enterFullscreen(): () -> Unit {
            val position = window.position
            val size = window.size
            transitions += "enter"
            // A borderless native expansion changes bounds without changing Compose placement.
            window.position = WindowPosition((-1920).dp, 0.dp)
            window.size = DpSize(1920.dp, 1080.dp)
            return {
                transitions += "restore"
                window.position = position
                window.size = size
            }
        }

        override fun fitVideo(aspect: Double) { fits += aspect }
        override fun beginDrag() { error("Unexpected drag") }
        override fun close() = Unit
    }
}
