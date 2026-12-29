package me.yummydroid.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.*
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.awt.ComposeDialog
import androidx.compose.ui.awt.ComposeWindow
import androidx.compose.ui.awt.LocalAwtWindow
import androidx.compose.ui.awt.SwingDialog
import androidx.compose.ui.awt.SwingPanel
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.WindowPlacement
import com.sun.jna.Native
import com.sun.jna.platform.win32.User32
import com.sun.jna.platform.win32.WinDef.HWND
import com.sun.jna.platform.win32.WinDef.RECT
import java.awt.Canvas
import java.awt.Dialog
import java.awt.Rectangle
import java.awt.event.ComponentAdapter
import java.awt.event.ComponentEvent
import java.awt.event.HierarchyListener
import java.awt.event.WindowAdapter
import java.awt.event.WindowEvent
import javax.swing.WindowConstants

// A child HWND paints above its parent's Skia surface. Give the video its own
// clipped peer and put the existing Compose controls in an owned layered window.
@OptIn(ExperimentalComposeUiApi::class)
@Composable
internal fun WindowsWebSurface(engine: WindowsWebEngine, fullscreen: Boolean, content: @Composable () -> Unit) {
    val owner = LocalAwtWindow.current as? ComposeWindow ?: return content()
    val density = LocalDensity.current
    val video = remember(owner) {
        Canvas().apply {
            isFocusable = false
            background = java.awt.Color.BLACK
        }
    }
    var area by remember(owner) { mutableStateOf<Rectangle?>(null) }
    var floating by remember(owner) { mutableStateOf(owner.placement == WindowPlacement.Floating) }
    // Leave the main window's resize handles exposed, independent of the UI zoom.
    val edge = if (floating && !fullscreen) {
        val scale = owner.graphicsConfiguration.defaultTransform.scaleX.toFloat()
        owner.undecoratedResizerThickness * (scale / density.density)
    } else 0.dp
    SwingPanel(factory = { video }, modifier = Modifier.fillMaxSize().padding(edge))

    DisposableEffect(owner, video, engine) {
        var attached: com.sun.jna.Pointer? = null
        var width = 0
        var height = 0
        fun sync() {
            floating = owner.placement == WindowPlacement.Floating
            area = if (video.isShowing && !owner.isMinimized && video.width > 0 && video.height > 0) {
                Rectangle(video.locationOnScreen, video.size)
            } else null
            if (!video.isDisplayable) {
                if (attached != null) engine.detach()
                attached = null
            } else if (area != null) {
                // AWT bounds are logical. WebView2 takes physical client pixels.
                val handle = Native.getComponentPointer(video)
                val client = RECT()
                if (User32.INSTANCE.GetClientRect(HWND(handle), client) && client.right > 0 && client.bottom > 0) {
                    // The owner and canvas both report bounds changes. The WebView
                    // only needs one update per physical canvas size.
                    if (attached == handle && width == client.right && height == client.bottom) return
                    width = client.right
                    height = client.bottom
                    engine.attach(handle, width, height)
                    attached = handle
                }
            }
        }
        val changes = object : ComponentAdapter() {
            override fun componentMoved(event: ComponentEvent) = sync()
            override fun componentResized(event: ComponentEvent) = sync()
        }
        val hierarchy = HierarchyListener { sync() }
        val state = object : WindowAdapter() {
            override fun windowStateChanged(event: WindowEvent) = sync()
        }
        owner.addWindowStateListener(state)
        owner.addComponentListener(changes)
        video.addComponentListener(changes)
        video.addHierarchyListener(hierarchy)
        sync()
        onDispose {
            owner.removeWindowStateListener(state)
            owner.removeComponentListener(changes)
            video.removeComponentListener(changes)
            video.removeHierarchyListener(hierarchy)
            if (attached != null) engine.detach()
        }
    }

    SwingDialog(
        visible = area != null,
        create = {
            ComposeDialog(owner, Dialog.ModalityType.MODELESS, owner.graphicsConfiguration).apply {
                isUndecorated = true
                isResizable = false
                isTransparent = true
                defaultCloseOperation = WindowConstants.DO_NOTHING_ON_CLOSE
                addWindowListener(object : WindowAdapter() {
                    override fun windowClosing(event: WindowEvent) {
                        owner.dispatchEvent(WindowEvent(owner, WindowEvent.WINDOW_CLOSING))
                    }
                })
            }
        },
        dispose = { it.dispose() },
        update = { dialog ->
            if (!dialog.isShowing) dialog.isAutoRequestFocus = owner.isFocused
            area?.let { if (dialog.bounds != it) dialog.bounds = it }
        },
    ) {
        DisposableEffect(owner, window) {
            val focus = object : WindowAdapter() {
                override fun windowGainedFocus(event: WindowEvent) {
                    if (owner.isFocused && window.isShowing) window.requestFocus()
                }
            }
            owner.addWindowFocusListener(focus)
            onDispose { owner.removeWindowFocusListener(focus) }
        }
        CompositionLocalProvider(LocalDensity provides density) {
            // Windows sends clicks through fully transparent pixels to the browser.
            Box(Modifier.fillMaxSize().background(Color(0x01000000))) { content() }
        }
    }
}
