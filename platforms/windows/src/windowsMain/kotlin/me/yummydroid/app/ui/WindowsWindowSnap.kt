package me.yummydroid.app.ui

import com.sun.jna.CallbackReference
import com.sun.jna.Native
import com.sun.jna.Pointer
import com.sun.jna.platform.win32.User32
import com.sun.jna.platform.win32.WinDef.HWND
import com.sun.jna.platform.win32.WinDef.LPARAM
import com.sun.jna.platform.win32.WinDef.LRESULT
import com.sun.jna.platform.win32.WinDef.POINT
import com.sun.jna.platform.win32.WinDef.RECT
import com.sun.jna.platform.win32.WinDef.WPARAM
import com.sun.jna.platform.win32.WinUser.*
import com.sun.jna.win32.W32APIOptions
import java.awt.Canvas
import java.awt.Color
import java.awt.Container
import java.awt.Dimension
import java.awt.EventQueue
import java.awt.Rectangle
import java.awt.Window
import java.awt.geom.AffineTransform
import kotlin.math.ceil
import kotlin.math.roundToInt
import org.jetbrains.skiko.SkiaLayer

private const val WM_EXITSIZEMOVE = 0x0232
private const val SIZE_MINIMIZED = 1
private const val SIZE_MAXIMIZED = 2
private const val WM_ACTIVATE = 0x0006
internal const val WS_EX_TOPMOST = 0x00000008
private const val WM_GETMINMAXINFO = 0x0024
private const val WM_NCCALCSIZE = 0x0083
private const val WM_NCHITTEST = 0x0084
private const val WM_NCLBUTTONDOWN = 0x00A1
private const val HTTRANSPARENT = -1L
private const val HTCLIENT = 1L
private const val HTCAPTION = 2L
private const val HTLEFT = 10L
private const val HTRIGHT = 11L
private const val HTTOP = 12L
private const val HTTOPLEFT = 13L
private const val HTTOPRIGHT = 14L
private const val HTBOTTOM = 15L
private const val HTBOTTOMLEFT = 16L
private const val HTBOTTOMRIGHT = 17L
private const val VK_LBUTTON = 1

private enum class HitRow(val left: Long, val middle: Long, val right: Long) {
    Top(HTTOPLEFT, HTTOP, HTTOPRIGHT),
    Middle(HTLEFT, HTCLIENT, HTRIGHT),
    Bottom(HTBOTTOMLEFT, HTBOTTOM, HTBOTTOMRIGHT),
}

private interface WindowApi : User32 {
    fun IsWindowArranged(handle: HWND): Boolean
    fun IsZoomed(handle: HWND): Boolean
    fun IsIconic(handle: HWND): Boolean
    fun GetKeyState(key: Int): Short
    fun GetCapture(): HWND?
    fun ReleaseCapture(): Boolean
}

private val api by lazy { Native.load("user32", WindowApi::class.java, W32APIOptions.DEFAULT_OPTIONS) }
private val notTopmost = HWND(Pointer.createConstant(-2L))

internal fun clearWindowsTopmost(window: Window) {
    if (window.isDisplayable) clearTopmost(HWND(Native.getWindowPointer(window)))
}

// A peer can be pinned independently of AWT's isAlwaysOnTop property. Leave the
// normal z-order alone and never reactivate a window the user just switched away from.
private fun clearTopmost(hwnd: HWND) {
    if (api.GetWindowLong(hwnd, GWL_EXSTYLE) and WS_EX_TOPMOST != 0) {
        api.SetWindowPos(hwnd, notTopmost, 0, 0, 0, 0, SWP_NOMOVE or SWP_NOSIZE or SWP_NOACTIVATE)
    }
}

// An undecorated AWT frame has the system menu and minimize/maximize styles, but
// lacks the sizing frame required by Snap. Keep its non-client area empty so
// Compose owns the caption and its buttons while Windows handles live sizing.
internal class WindowsWindowSnap private constructor(
    private val window: Window,
    private val handle: HWND,
    private val originalProc: Pointer,
    private val addedStyles: Int,
) : DesktopWindowSnap {
    private val minimum = window.minimumSize
    @Volatile private var fullscreen = false
    private var restoredSnap: Rectangle? = null
    // Hit tests during native sizing always refer to the edge that started it.
    private var sizingEdge: Long? = null
    // Keep the callback strongly reachable until the window procedure is restored.
    private val procedure = WindowProc { hwnd, message, wParam, lParam ->
        when (message) {
            WM_NCCALCSIZE -> return@WindowProc LRESULT(0)
            WM_NCHITTEST -> return@WindowProc LRESULT(hitTest(lParam.toInt()))
            WM_NCLBUTTONDOWN -> return@WindowProc nonClientPress(hwnd, wParam, lParam)
        }
        val result = api.CallWindowProc(originalProc, hwnd, message, wParam, lParam)
        afterWindowMessage(hwnd, message, wParam, lParam)
        result
    }
    private val address = CallbackReference.getFunctionPointer(procedure)

    private fun nonClientPress(hwnd: HWND, wParam: WPARAM, lParam: LPARAM): LRESULT {
        val hit = wParam.toLong()
        if (hit in HTLEFT..HTBOTTOMRIGHT) {
            sizingEdge = hit
            try {
                return api.CallWindowProc(originalProc, hwnd, WM_NCLBUTTONDOWN, wParam, lParam)
            } finally {
                sizingEdge = null
            }
        }
        if (hit == HTCAPTION && !prepareCaptionDrag(hwnd)) return LRESULT(0)
        return api.CallWindowProc(originalProc, hwnd, WM_NCLBUTTONDOWN, wParam, lParam)
    }

    // This executes on the window's AWT toolkit thread, which owns
    // mouse capture. A quick release may have beaten the posted drag.
    private fun prepareCaptionDrag(hwnd: HWND): Boolean {
        if (api.GetKeyState(VK_LBUTTON) >= 0) return false
        val captured = api.GetCapture() ?: return true
        if (api.GetAncestor(captured, GA_ROOT) != hwnd && api.GetAncestor(captured, GA_ROOTOWNER) != hwnd) return false
        api.ReleaseCapture()
        return true
    }

    private fun afterWindowMessage(hwnd: HWND, message: Int, wParam: WPARAM, lParam: LPARAM) {
        when (message) {
            WM_SIZE -> {
                if (wParam.toInt() == SIZE_MAXIMIZED) clearTopmost(hwnd)
                if (sizingEdge == null && wParam.toInt() != SIZE_MINIMIZED) requestViewportLayout()
            }
            WM_ACTIVATE -> if (wParam.toInt() and 0xffff == 0) clearTopmost(hwnd)
            WM_EXITSIZEMOVE -> requestViewportLayout()
            WM_GETMINMAXINFO -> {
                // Read the current display transform without acquiring AWT's tree lock.
                // Java's UI scale can differ from the monitor's configured DPI.
                val pixels = windowsTrackingMinimum(minimum, window.graphicsConfiguration.defaultTransform)
                updateTrackingBounds(hwnd, Pointer(lParam.toLong()), pixels, fullscreen)
            }
        }
    }

    // A restore can finish in a caption drag, without a second AWT resize.
    // Reconcile the existing component tree on the EDT after the native event.
    // Never set the top-level bounds here: they belong to Windows (including Snap).
    @Volatile private var layoutPending = false
    @Volatile private var closed = false

    private fun requestViewportLayout() {
        if (layoutPending || closed) return
        layoutPending = true
        EventQueue.invokeLater {
            layoutPending = false
            if (closed || !window.isShowing || api.IsIconic(handle)) return@invokeLater
            val layer = window.skiaLayer() ?: return@invokeLater
            if (layer.size != window.size || !window.isValid) {
                window.invalidate()
                window.validate()
            }
            layer.needRender()
        }
    }

    // Give the native sizing loop the first press. Resizing through AWT mouse
    // events queues another set of bounds after each Compose layout and draw.
    private fun hitTest(point: Int): Long {
        if (fullscreen) return HTCLIENT
        sizingEdge?.let { return it }
        val rect = bounds() ?: return HTCLIENT
        val x = point.toShort().toInt() - rect.x
        val y = (point shr 16) - rect.y
        val edge = (6 * window.graphicsConfiguration.defaultTransform.scaleX).roundToInt()
        val row = when {
            y < edge -> HitRow.Top
            y >= rect.height - edge -> HitRow.Bottom
            else -> HitRow.Middle
        }
        val hit = when {
            x < edge -> row.left
            x >= rect.width - edge -> row.right
            else -> row.middle
        }
        return if (hit != HTCLIENT && api.IsZoomed(handle)) HTCLIENT else hit
    }

    private fun bounds(): Rectangle? {
        val rect = RECT()
        return if (api.GetWindowRect(handle, rect)) rect.toRectangle() else null
    }

    private fun arranged(rect: Rectangle): Boolean = rect == restoredSnap || try {
        api.IsWindowArranged(handle)
    } catch (_: UnsatisfiedLinkError) {
        false
    }

    private fun move(rect: Rectangle) = api.SetWindowPos(handle, null,
        rect.x, rect.y, rect.width, rect.height, SWP_NOZORDER or SWP_NOACTIVATE)

    override fun fitVideo(aspect: Double) {
        if (fullscreen || api.IsZoomed(handle) || api.IsIconic(handle)) return
        val current = bounds() ?: return
        if (arranged(current)) return
        val work = monitorInfo(handle)?.rcWork?.toRectangle() ?: return
        val min = windowsTrackingMinimum(minimum, window.graphicsConfiguration.defaultTransform)
        val fitted = fitVideoBounds(current, work, min, aspect)
        if (fitted != current) move(fitted)
    }

    override fun enterFullscreen(): (() -> Unit)? {
        val monitor = monitorInfo(handle)?.rcMonitor?.toRectangle() ?: return null
        val previous = bounds() ?: return null
        restoredSnap = previous.takeIf(::arranged)
        // The HWND is already borderless. Keep the peer, its maximized state and the
        // live video surface. Both rectangles are in the same native coordinate space.
        fullscreen = true
        if (previous != monitor && !move(monitor)) {
            fullscreen = false
            return null
        }
        clearTopmost(handle)
        return {
            fullscreen = false
            if (previous != bounds()) move(previous)
            clearTopmost(handle)
        }
    }

    override fun beginDrag() {
        val cursor = POINT()
        if (!api.GetCursorPos(cursor)) return
        val coordinates = (cursor.x and 0xffff) or (cursor.y shl 16)
        // Avoid blocking the Compose event thread for the entire system move loop.
        api.PostMessage(handle, WM_NCLBUTTONDOWN, WPARAM(HTCAPTION), LPARAM(coordinates.toLong()))
    }

    // The Skia canvas is a child HWND covering the entire client area. Pass
    // just the sizing border through to the top-level window's hit test.
    private var detachCanvas: (() -> Unit)? = null

    private fun attachCanvas() {
        val layer = window.skiaLayer() ?: return
        layer.background = Color.BLACK
        val canvas = layer.components.filterIsInstance<Canvas>().firstOrNull() ?: return
        if (!canvas.isDisplayable) return
        val child = HWND(Native.getComponentPointer(canvas))
        val previous = api.GetWindowLongPtr(child, GWL_WNDPROC).toPointer() ?: return
        val callback = WindowProc { hwnd, msg, w, l ->
            if (msg == WM_NCHITTEST && hitTest(l.toInt()) != HTCLIENT) LRESULT(HTTRANSPARENT)
            else api.CallWindowProc(previous, hwnd, msg, w, l)
        }
        val pointer = CallbackReference.getFunctionPointer(callback)
        if (api.SetWindowLongPtr(child, GWL_WNDPROC, pointer) == null) return
        detachCanvas = {
            if (api.GetWindowLongPtr(child, GWL_WNDPROC).toPointer() == pointer) {
                api.SetWindowLongPtr(child, GWL_WNDPROC, previous)
            }
            java.lang.ref.Reference.reachabilityFence(callback)
        }
    }

    private fun refreshFrame() = api.SetWindowPos(handle, null, 0, 0, 0, 0,
        SWP_NOMOVE or SWP_NOSIZE or SWP_NOZORDER or SWP_NOACTIVATE or SWP_FRAMECHANGED)

    override fun close() {
        closed = true
        detachCanvas?.invoke()
        if (api.GetWindowLongPtr(handle, GWL_WNDPROC).toPointer() != address) return
        val style = api.GetWindowLong(handle, GWL_STYLE)
        api.SetWindowLong(handle, GWL_STYLE, style and addedStyles.inv())
        api.SetWindowLongPtr(handle, GWL_WNDPROC, originalProc)
        refreshFrame()
    }

    companion object {
        fun attach(window: Window): WindowsWindowSnap? {
            if (!window.isDisplayable) return null
            val handle = HWND(Native.getWindowPointer(window))
            val style = api.GetWindowLong(handle, GWL_STYLE)
            val previous = api.GetWindowLongPtr(handle, GWL_WNDPROC)
            if (style == 0 || previous.toLong() == 0L) return null
            val required = WS_THICKFRAME or WS_MAXIMIZEBOX or WS_MINIMIZEBOX or WS_SYSMENU
            val snap = WindowsWindowSnap(window, handle, previous.toPointer(), required and style.inv())
            if (api.SetWindowLongPtr(handle, GWL_WNDPROC, snap.address) == null) return null
            if (api.SetWindowLong(handle, GWL_STYLE, style or required) == 0 || !snap.refreshFrame()) {
                snap.close()
                return null
            }
            snap.attachCanvas()
            clearTopmost(handle)
            return snap
        }
    }
}

internal fun windowsTrackingMinimum(minimum: Dimension, transform: AffineTransform): Dimension = Dimension(
    ceil(minimum.width * transform.scaleX).toInt(),
    ceil(minimum.height * transform.scaleY).toInt(),
)

// Without a visible sizing frame, the usual maximized overhang would clip the
// toolbar. MINMAXINFO uses physical pixels, including its minimum tracking size.
private fun updateTrackingBounds(hwnd: HWND, info: Pointer, minimum: Dimension, fullscreen: Boolean) {
    val bounds = monitorInfo(hwnd) ?: return
    val work = if (fullscreen) bounds.rcMonitor else bounds.rcWork
    // POINTs in order: ptReserved, ptMaxSize, ptMaxPosition, ptMinTrackSize.
    info.setInt(8, work.right - work.left)
    info.setInt(12, work.bottom - work.top)
    info.setInt(16, work.left - bounds.rcMonitor.left)
    info.setInt(20, work.top - bounds.rcMonitor.top)
    info.setInt(24, maxOf(info.getInt(24), minimum.width))
    info.setInt(28, maxOf(info.getInt(28), minimum.height))
}

private fun monitorInfo(hwnd: HWND): MONITORINFO? {
    val monitor = api.MonitorFromWindow(hwnd, MONITOR_DEFAULTTONEAREST) ?: return null
    return MONITORINFO().takeIf { api.GetMonitorInfo(monitor, it).booleanValue() }
}

private fun Container.skiaLayer(): SkiaLayer? {
    for (child in components) {
        if (child is SkiaLayer) return child
        if (child is Container) child.skiaLayer()?.let { return it }
    }
    return null
}

// Preserve the user's width and upper-left corner whenever there is room on this display.
internal fun fitVideoBounds(current: Rectangle, work: Rectangle, minimum: Dimension, aspect: Double): Rectangle {
    if (!aspect.isFinite() || aspect <= 0.0) return current
    if (current.isEmpty || work.isEmpty) return current
    // Rounded aspect widths can match even when the work area is one pixel too short.
    if (work.width < minimum.width || work.height < minimum.height) return current
    val minWidth = maxOf(minimum.width, (minimum.height * aspect).roundToInt())
    val maxWidth = minOf(work.width, (work.height * aspect).roundToInt())
    if (maxWidth < minWidth) return current
    val width = current.width.coerceIn(minWidth, maxWidth)
    val height = (width / aspect).roundToInt().coerceIn(minimum.height, work.height)
    return Rectangle(
        current.x.coerceIn(work.x, work.x + work.width - width),
        current.y.coerceIn(work.y, work.y + work.height - height),
        width, height,
    )
}
