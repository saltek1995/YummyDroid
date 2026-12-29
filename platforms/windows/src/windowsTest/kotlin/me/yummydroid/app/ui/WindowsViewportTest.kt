package me.yummydroid.app.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.awt.ComposeWindow
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.IntSize
import com.sun.jna.Library
import com.sun.jna.Native
import com.sun.jna.platform.win32.User32
import com.sun.jna.platform.win32.WinDef.*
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
    @Test
    fun composeViewportFollowsTheClientAfterNativeRestore() {
        assumeFalse(GraphicsEnvironment.isHeadless())
        desktopPlatform.initializeProcess()
        runBlocking(Dispatchers.Swing) {
            val window = ComposeWindow()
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
                    suspend fun verify() {
                        assertTrue(api.GetClientRect(handle, client))
                        val bounds = client.toRectangle()
                        delay(120)
                        repeat(50) {
                            delay(20)
                            if (abs(bounds.width - measured.width) <= 1 && abs(bounds.height - measured.height) <= 1) return
                        }
                        error("Native " + bounds + " AWT " + window.bounds + " content " + window.contentPane.bounds +
                            " layer " + canvas.bounds + " measured " + measured)
                    }
                    verify()
                    val original = client.toRectangle()
                    repeat(2) {
                        val exit = assertNotNull(snap.enterFullscreen())
                        verify()
                        exit()
                        verify()
                        assertTrue(api.GetClientRect(handle, client))
                        assertEquals(original, client.toRectangle())
                    }
                    window.extendedState = Frame.MAXIMIZED_BOTH
                    delay(150)
                    verify()
                    val maximized = canvas.size
                    api.SendMessage(handle, 0x0231, WPARAM(0), LPARAM(0)) // WM_ENTERSIZEMOVE
                    window.extendedState = Frame.NORMAL
                    delay(150)
                    // Reproduce a final child layout at the old size while the top-level
                    // HWND has already been restored. No further WM_SIZE follows the drag.
                    canvas.size = maximized
                    api.SendMessage(handle, 0x0232, WPARAM(0), LPARAM(0)) // WM_EXITSIZEMOVE
                    verify()
                    assertEquals(window.size, canvas.size)
                }
            } finally {
                window.dispose()
            }
        }
    }
}
