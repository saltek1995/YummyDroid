package me.yummydroid.app.ui

import android.content.pm.PackageManager
import android.hardware.display.DisplayManager
import android.os.Build
import android.view.View
import android.view.ViewTreeObserver
import android.view.WindowInsets
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpRect
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp


// A fold can move the camera without changing any of the four safe insets. Share one
// observer per window, leaving Compose's own inset dispatch and consumption intact.
internal val LocalWindowCutouts = staticCompositionLocalOf<WindowCutouts?> { null }

internal class WindowCutouts(
    val view: View,
    private val onChange: ((CutoutSnapshot) -> Unit)? = null,
) : View.OnAttachStateChangeListener, ViewTreeObserver.OnPreDrawListener, DisplayManager.DisplayListener {
    var snapshot by mutableStateOf(CutoutSnapshot())
        private set
    private val displays = view.context.getSystemService(DisplayManager::class.java)
    private val location = IntArray(2)
    private val panels = CutoutPanelHistory()
    private val hinged = Build.VERSION.SDK_INT >= 30 &&
        view.context.packageManager.hasSystemFeature(PackageManager.FEATURE_SENSOR_HINGE_ANGLE)
    private var lastPanel: CutoutPanel? = null
    private var previousInsets: WindowInsets? = null
    private var dirty = true
    private val recheck = Runnable {
        dirty = true
        refresh()
    }

    // Display events may precede the final metrics and cutout. The framework
    // need not dispatch another inset when only the horizontal position changes.
    private fun recheckPanel() {
        view.removeCallbacks(recheck)
        for (delay in longArrayOf(80, 320, 1000, 2500)) view.postDelayed(recheck, delay)
    }

    private fun canReuseSnapshot(root: View, displayId: Int, insets: WindowInsets?): Boolean {
        val last = lastPanel ?: return false
        return !dirty && previousInsets == insets && last.id == displayId &&
            last.window.left == location[0] && last.window.top == location[1] &&
            last.window.width == root.width && last.window.height == root.height
    }

    fun refresh() {
        val root = view.rootView
        if (!view.isAttachedToWindow || root.width == 0 || root.height == 0) return
        root.getLocationOnScreen(location)
        val insets = view.rootWindowInsets
        val display = view.display ?: return
        val last = lastPanel
        if (canReuseSnapshot(root, display.displayId, insets)) return
        val window = IntRect(location[0], location[1], location[0] + root.width, location[1] + root.height)
        val mode = display.mode
        val panel = IntSize(mode.physicalWidth, mode.physicalHeight)
        val key = CutoutPanel(display.displayId, panel, display.rotation, window)
        dirty = false
        previousInsets = insets
        lastPanel = key
        if (last != key && (hinged || last != null)) recheckPanel()
        updateSnapshot(key, insets)
    }

    private fun updateSnapshot(key: CutoutPanel, insets: WindowInsets?) {
        val previousPanel = panels.previousBounds(key.size, snapshot, key.rotation)
        val retained = if (hinged || previousPanel != null) panels.lastKnown(key) else null
        val updated = view.readCutouts(key.window, insets, previousPanel, retained, panels.previousNativeSize)
        panels.record(key, updated)
        if (updated == snapshot) return
        snapshot = updated
        onChange?.invoke(updated)
    }

    override fun onDisplayChanged(displayId: Int) {
        if (displayId != view.display?.displayId && displayId != snapshot.displayId) return
        dirty = true
        if (hinged) recheckPanel()
        view.requestApplyInsets()
        view.postInvalidateOnAnimation()
    }

    override fun onDisplayAdded(displayId: Int) = onDisplayChanged(displayId)
    override fun onDisplayRemoved(displayId: Int) = onDisplayChanged(displayId)

    override fun onPreDraw(): Boolean {
        refresh()
        return true
    }

    override fun onViewAttachedToWindow(v: View) {
        dirty = true
        displays?.registerDisplayListener(this, v.handler)
        v.viewTreeObserver.addOnPreDrawListener(this)
        v.requestApplyInsets()
        refresh()
    }

    override fun onViewDetachedFromWindow(v: View) {
        v.removeCallbacks(recheck)
        displays?.unregisterDisplayListener(this)
        v.viewTreeObserver.removeOnPreDrawListener(this)
    }
}

@Composable
internal fun rememberWindowCutouts(view: View = LocalView.current): WindowCutouts {
    val cutouts = remember(view) { WindowCutouts(view).apply { refresh() } }
    DisposableEffect(cutouts) {
        view.addOnAttachStateChangeListener(cutouts)
        if (view.isAttachedToWindow) cutouts.onViewAttachedToWindow(view)
        onDispose {
            view.removeOnAttachStateChangeListener(cutouts)
            if (view.isAttachedToWindow) cutouts.onViewDetachedFromWindow(view)
        }
    }
    return cutouts
}

@Composable
internal fun windowCutouts(): List<DpRect> {
    val view = LocalView.current
    // Dialogs have their own window and may be offset from the underlying activity.
    val source = LocalWindowCutouts.current?.takeIf { it.view === view } ?: rememberWindowCutouts(view)
    val density = LocalDensity.current
    return source.snapshot.bounds.map {
        with(density) { DpRect(it.left.toDp(), it.top.toDp(), it.right.toDp(), it.bottom.toDp()) }
    }
}

@Composable
internal fun currentTopCutout(rowTop: Dp = 0.dp, rowBottom: Dp = 56.dp): TopCutout? {
    val height = currentWindowSizeDp().height
    return windowCutouts().filterNot { it.top <= 0.dp && it.bottom >= height }.forRow(rowTop, rowBottom)
}

@Composable
internal fun currentRightCutout(): DpRect? {
    val width = currentWindowSizeDp().width
    return windowCutouts().firstOrNull { it.right >= width - 16.dp && it.left > width / 2 && it.top > 0.dp }
}

/** The outer edge stays anchored while a scrolling action row makes room inside its card. */
@Composable
internal fun Modifier.avoidRightCutout(): Modifier {
    val cutout = currentRightCutout() ?: return this
    val density = LocalDensity.current
    var inset by remember(cutout, density) { mutableStateOf(0.dp) }
    return onGloballyPositioned { row ->
        val origin = row.positionInWindow()
        with(density) {
            val right = (origin.x + row.size.width).toDp()
            val meetsCutout = origin.y.toDp() < cutout.bottom && (origin.y + row.size.height).toDp() > cutout.top
            inset = if (meetsCutout && right > cutout.left) right - cutout.left + 4.dp else 0.dp
        }
    }.padding(end = inset)
}

/** A corner overlay can move along the edge without changing the content underneath it. */
@Composable
internal fun Modifier.avoidCornerCutout(atStart: Boolean): Modifier {
    val cutout = currentTopCutout(rowBottom = 72.dp) ?: return this
    return layout { measurable, constraints ->
        val child = measurable.measure(constraints)
        val left = if (atStart == (layoutDirection == LayoutDirection.Ltr)) 0 else constraints.maxWidth - child.width
        val overlaps = cutout.left.roundToPx() < left + child.width && cutout.right.roundToPx() > left
        val extra = if (overlaps) cutout.bottom.roundToPx() else 0
        val height = (child.height + extra).coerceAtMost(constraints.maxHeight)
        layout(child.width, height) { child.place(0, height - child.height) }
    }
}
