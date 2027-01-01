package me.yummydroid.app.ui

import com.sun.jna.Memory
import com.sun.jna.Native
import com.sun.jna.Pointer
import com.sun.jna.platform.win32.User32
import com.sun.jna.platform.win32.WinDef.*
import com.sun.jna.platform.win32.WinUser.*
import java.awt.Dimension
import java.awt.Frame
import java.awt.Rectangle
import java.awt.GraphicsEnvironment
import java.awt.geom.AffineTransform
import kotlin.math.ceil
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.swing.Swing
import org.junit.Assume.assumeFalse

class WindowsWindowSnapTest {
    @Test
    fun fitsTheDecodedFrameWithinTheAvailableDisplay() {
        val work = Rectangle(-1920, 40, 1920, 1040)
        val min = Dimension(540, 390)
        fun fit(aspect: Double, width: Int) = fitVideoBounds(Rectangle(-1600, 100, width, 640), work, min, aspect)
        assertEquals(Rectangle(-1600, 100, 1280, 720), fit(16.0 / 9, 1280))
        assertEquals(Rectangle(-1600, 100, 1280, 960), fit(4.0 / 3, 1280))
        assertEquals(Rectangle(-1600, 40, 585, 1040), fit(9.0 / 16, 1280))
        assertEquals(Rectangle(-1600, 100, 693, 390), fit(16.0 / 9, 540))
    }

    @Test
    fun keepsWindowBoundsUntilTheVideoAndDisplayHaveUsableDimensions() {
        val current = Rectangle(100, 40, 1280, 800)
        val work = Rectangle(0, 0, 1920, 1080)
        val min = Dimension(540, 390)
        for (aspect in listOf(Double.NaN, Double.POSITIVE_INFINITY, 0.0, -1.0)) {
            assertEquals(current, fitVideoBounds(current, work, min, aspect))
        }
        assertEquals(current, fitVideoBounds(current, Rectangle(), min, 1.0))
        assertEquals(Rectangle(), fitVideoBounds(Rectangle(), work, min, 1.0))
    }

    @Test
    fun minimumTracksTheJavaDisplayScale() {
        val initial = Dimension(976, 672)
        fun minimumAt(scale: Double) = windowsTrackingMinimum(minimumWindowSize(initial), AffineTransform.getScaleInstance(scale, scale))
        assertEquals(Dimension(450, 325), minimumAt(1.25))
        assertEquals(Dimension(540, 390), minimumAt(1.5))
    }

    @Test
    fun hiddenWindowHasSnapStylesWithoutANativeFrameAndRestoresItsProcedure() {
        assumeFalse(GraphicsEnvironment.isHeadless())
        runBlocking(Dispatchers.Swing) {
            val window = Frame()
            try {
                window.isUndecorated = true
                window.setSize(520, 360)
                window.addNotify()
                window.minimumSize = minimumWindowSize(window.size)
                val handle = HWND(Native.getWindowPointer(window))
                val api = User32.INSTANCE
                val style = api.GetWindowLong(handle, GWL_STYLE)
                val procedure = api.GetWindowLongPtr(handle, GWL_WNDPROC).toLong()
                assertNotNull(desktopPlatform.enableWindowSnap(window)).use {
                    val actual = api.GetWindowLong(handle, GWL_STYLE)
                    val required = WS_THICKFRAME or WS_MAXIMIZEBOX or WS_MINIMIZEBOX or WS_SYSMENU
                    assertEquals(required, actual and required)
                    assertEquals(0, actual and WS_CAPTION)
                    assertFalse(api.IsWindowVisible(handle))
                    val client = RECT()
                    val outer = RECT()
                    assertTrue(api.GetClientRect(handle, client))
                    assertTrue(api.GetWindowRect(handle, outer))
                    assertEquals(outer.toRectangle().size, client.toRectangle().size)
                    val monitor = MONITORINFO()
                    assertTrue(api.GetMonitorInfo(api.MonitorFromWindow(handle, MONITOR_DEFAULTTONEAREST), monitor).booleanValue())
                    val work = monitor.rcWork.toRectangle()
                    assertTrue(api.SetWindowPos(handle, null, work.x, work.y, work.width / 2, work.height / 2,
                        SWP_NOZORDER or SWP_NOACTIVATE))
                    assertEquals(required, api.GetWindowLong(handle, GWL_STYLE) and required)
                    assertFalse(api.IsWindowVisible(handle))
                    fun bounds() = RECT().also { assertTrue(api.GetWindowRect(handle, it)) }.toRectangle()
                    val original = bounds()
                    fun hit(x: Int, y: Int): Long {
                        val point = (x and 0xffff) or (y shl 16)
                        return api.SendMessage(handle, 0x0084, WPARAM(0), LPARAM(point.toLong())).toLong()
                    }
                    assertEquals(13L, hit(original.x, original.y)) // HTTOPLEFT
                    assertEquals(17L, hit(original.x + original.width - 1, original.y + original.height - 1))
                    assertEquals(1L, hit(original.centerX.toInt(), original.centerY.toInt()))
                    val restore = assertNotNull(it.enterFullscreen())
                    assertEquals(1L, hit(monitor.rcMonitor.left, monitor.rcMonitor.top))
                    it.fitVideo(4.0 / 3)
                    assertEquals(monitor.rcMonitor.toRectangle(), bounds())
                    restore()
                    assertEquals(original, bounds())
                    val minimum = windowsTrackingMinimum(window.minimumSize, window.graphicsConfiguration.defaultTransform)
                    val fitted = fitVideoBounds(original, work, minimum, 4.0 / 3)
                    it.fitVideo(4.0 / 3)
                    assertEquals(fitted, bounds())
                    it.fitVideo(4.0 / 3)
                    assertEquals(fitted, bounds())
                    assertFalse(api.IsWindowVisible(handle))
                    Memory(40).use { info ->
                        info.clear()
                        api.SendMessage(handle, 0x0024, WPARAM(0), LPARAM(Pointer.nativeValue(info))) // WM_GETMINMAXINFO
                        assertEquals(work.size, Dimension(info.getInt(8), info.getInt(12)))
                        val scale = window.graphicsConfiguration.defaultTransform
                        assertEquals(ceil(360 * scale.scaleX).toInt(), info.getInt(24))
                        assertEquals(ceil(260 * scale.scaleY).toInt(), info.getInt(28))
                    }
                }
                assertEquals(style, api.GetWindowLong(handle, GWL_STYLE))
                assertEquals(procedure, api.GetWindowLongPtr(handle, GWL_WNDPROC).toLong())
            } finally {
                window.dispose()
            }
        }
    }
}
