package me.yummydroid.app.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.awt.ComposeWindow
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.IntSize
import com.sun.jna.Library
import com.sun.jna.Native
import com.sun.jna.Pointer
import com.sun.jna.platform.win32.User32
import com.sun.jna.platform.win32.WinDef.*
import com.sun.jna.platform.win32.WinUser.*
import com.sun.jna.ptr.IntByReference
import java.awt.Container
import java.awt.Frame
import java.awt.GraphicsEnvironment
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.swing.Swing
import org.jetbrains.skiko.SkiaLayer
import org.junit.Assume.assumeFalse

private const val DWMWA_CLOAK = 13

private interface TestDwm : Library {
    fun DwmSetWindowAttribute(handle: HWND, attribute: Int, value: IntByReference, size: Int): Int
}

class WindowsViewportTest {
    // At fractional DPI Skiko can pad its child canvas by one logical pixel.
    // A render can use either the native surface size or the scaled layout size.
    private fun viewportMatches(window: ComposeWindow, layer: SkiaLayer, client: RECT, surface: RECT, frame: IntSize): Boolean {
        val scale = layer.contentScale
        val tolerance = maxOf(1f, scale / 2)
        if (layer.size != window.size || layer.canvas.width - layer.width !in 0..1 ||
            layer.canvas.height - layer.height !in 0..1
        ) return false
        val width = layer.width * scale
        val height = layer.height * scale
        if (abs(width - client.right) > tolerance || abs(height - client.bottom) > tolerance) return false
        return frame == IntSize(surface.right, surface.bottom) || frame == IntSize(width.toInt(), height.toInt())
    }

    @Test
    fun composeViewportFollowsTheClientAfterNativeRestore() {
        assumeFalse(GraphicsEnvironment.isHeadless())
        desktopPlatform.initializeProcess()
        runBlocking(Dispatchers.Swing) {
            val window = ComposeWindow()
            val other = Frame()
            var measured = IntSize.Zero
            try {
                window.isUndecorated = true
                window.isAutoRequestFocus = false
                window.focusableWindowState = false
                val left = GraphicsEnvironment.getLocalGraphicsEnvironment().screenDevices.minOf { it.defaultConfiguration.bounds.x }
                window.setBounds(left - 8000, 0, 768, 602)
                window.setContent { Box(Modifier.fillMaxSize().onSizeChanged { measured = it }) }
                window.addNotify()
                val handle = HWND(Native.getWindowPointer(window))
                val dwm = Native.load("dwmapi", TestDwm::class.java)
                // Exercise a real peer and renderer without putting the test above the desktop.
                check(dwm.DwmSetWindowAttribute(handle, DWMWA_CLOAK, IntByReference(1), Int.SIZE_BYTES) == 0)
                window.isVisible = true
                val api = User32.INSTANCE
                other.isAutoRequestFocus = false
                other.focusableWindowState = false
                other.setBounds(left - 8000, 0, 400, 310)
                other.addNotify()
                val otherHandle = HWND(Native.getWindowPointer(other))
                check(dwm.DwmSetWindowAttribute(otherHandle, DWMWA_CLOAK, IntByReference(1), Int.SIZE_BYTES) == 0)
                other.isVisible = true
                val keepBounds = SWP_NOMOVE or SWP_NOSIZE or SWP_NOACTIVATE
                fun normalWindow() {
                    assertEquals(handle, HWND(Native.getWindowPointer(window)))
                    assertEquals(0, api.GetWindowLong(handle, GWL_EXSTYLE) and WS_EX_TOPMOST)
                    assertTrue(window.graphicsConfiguration.device.fullScreenWindow !== window)
                    // Simulate switching to a second ordinary window without stealing user focus.
                    assertTrue(api.SetWindowPos(handle, null, 0, 0, 0, 0, keepBounds))
                    assertTrue(api.SetWindowPos(otherHandle, null, 0, 0, 0, 0, keepBounds))
                    val order = mutableListOf<HWND>()
                    api.EnumWindows({ hwnd, _ ->
                        if (hwnd == handle || hwnd == otherHandle) order.add(hwnd)
                        order.size < 2
                    }, null)
                    assertEquals(listOf(otherHandle, handle), order)
                    assertTrue(api.IsWindowVisible(handle))
                }
                fun pinPeer() {
                    // Simulate a stale native flag. The test peer is cloaked and never activated.
                    assertTrue(api.SetWindowPos(handle, HWND(Pointer.createConstant(-1L)), 0, 0, 0, 0, keepBounds))
                    assertEquals(WS_EX_TOPMOST, api.GetWindowLong(handle, GWL_EXSTYLE) and WS_EX_TOPMOST)
                }
                val client = RECT()
                fun layer(parent: Container): SkiaLayer? = parent.components.firstNotNullOfOrNull {
                    when (it) {
                        is SkiaLayer -> it
                        is Container -> layer(it)
                        else -> null
                    }
                }
                assertNotNull(desktopPlatform.enableWindowSnap(window)).use { snap ->
                    val canvas = assertNotNull(layer(window))
                    val surfaceHandle = HWND(Native.getComponentPointer(canvas.canvas))
                    val surface = RECT()
                    suspend fun verify() {
                        delay(120)
                        repeat(50) {
                            delay(20)
                            assertTrue(api.GetClientRect(handle, client))
                            assertTrue(api.GetClientRect(surfaceHandle, surface))
                            if (viewportMatches(window, canvas, client, surface, measured)) return
                        }
                        error("Native ${client.toRectangle()} AWT ${window.bounds} content ${window.contentPane.bounds} " +
                            "layer ${canvas.bounds} scale ${canvas.contentScale} surface ${surface.toRectangle()} measured $measured")
                    }
                    verify()
                    val original = client.toRectangle()
                    repeat(2) {
                        pinPeer()
                        val exit = assertNotNull(snap.enterFullscreen())
                        verify()
                        normalWindow()
                        exit()
                        verify()
                        normalWindow()
                        assertTrue(api.GetClientRect(handle, client))
                        assertEquals(original, client.toRectangle())
                    }
                    pinPeer()
                    window.extendedState = Frame.MAXIMIZED_BOTH
                    delay(150)
                    verify()
                    normalWindow()
                    val maximized = canvas.size
                    val restore = assertNotNull(snap.enterFullscreen())
                    verify()
                    normalWindow()
                    restore()
                    verify()
                    normalWindow()
                    assertEquals(Frame.MAXIMIZED_BOTH, window.extendedState and Frame.MAXIMIZED_BOTH)
                    assertEquals(maximized, canvas.size)
                    api.SendMessage(handle, 0x0231, WPARAM(0), LPARAM(0)) // WM_ENTERSIZEMOVE
                    window.extendedState = Frame.NORMAL
                    delay(150)
                    // Reproduce a final child layout at the old size while the top-level
                    // HWND has already been restored. No further WM_SIZE follows the drag.
                    canvas.size = maximized
                    api.SendMessage(handle, 0x0232, WPARAM(0), LPARAM(0)) // WM_EXITSIZEMOVE
                    verify()
                    assertEquals(window.size, canvas.size)
                    normalWindow()
                    val before = window.bounds
                    val exitFallback = window.expandToMonitor()
                    verify()
                    normalWindow()
                    exitFallback()
                    verify()
                    assertEquals(before, window.bounds)
                    normalWindow()
                }
                // If native frame hooks failed to install, the AWT fallback must be switchable too.
                val restored = window.bounds
                pinPeer()
                val leave = window.expandToMonitor()
                delay(120)
                normalWindow()
                pinPeer()
                leave()
                delay(120)
                normalWindow()
                assertEquals(restored, window.bounds)
            } finally {
                other.dispose()
                window.dispose()
            }
        }
    }
}
