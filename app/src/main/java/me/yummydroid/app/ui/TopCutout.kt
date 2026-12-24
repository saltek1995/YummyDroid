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
import me.yummydroid.app.ui.theme.YummySizes

/** Bounds in the app window, independent of status bar visibility. */
internal data class TopCutout(val left: Dp, val right: Dp, val bottom: Dp)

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

    fun refresh() {
        val root = view.rootView
        if (!view.isAttachedToWindow || root.width == 0 || root.height == 0) return
        root.getLocationOnScreen(location)
        val insets = view.rootWindowInsets
        val display = view.display ?: return
        val last = lastPanel
        if (!dirty && previousInsets == insets && last != null && display.displayId == last.id &&
            last.window.left == location[0] && last.window.top == location[1] &&
            last.window.width == root.width && last.window.height == root.height) return
        val window = IntRect(location[0], location[1], location[0] + root.width, location[1] + root.height)
        val mode = display.mode
        val panel = IntSize(mode.physicalWidth, mode.physicalHeight)
        val key = CutoutPanel(display.displayId, panel, display.rotation, window)
        dirty = false
        previousInsets = insets
        lastPanel = key
        if (last != key && (hinged || last != null)) recheckPanel()
        val previousPanel = panels.previousBounds(panel, snapshot, key.rotation)
        val retained = if (hinged || previousPanel != null) panels.lastKnown(key) else null
        val updated = view.readCutouts(window, insets, previousPanel, retained, panels.previousNativeSize)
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

internal fun List<DpRect>.forRow(rowTop: Dp, rowBottom: Dp): TopCutout? {
    val hits = filter { it.top < rowBottom && it.bottom > rowTop }
    if (hits.isEmpty()) return null
    return TopCutout(hits.minOf { it.left }, hits.maxOf { it.right }, hits.maxOf { it.bottom })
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

internal data class SectionGap(val before: Int, val width: Dp)

internal data class ToolbarSplit(
    val beforeCamera: Int? = null,
    val logoWidth: Dp? = null,
    val start: Dp = 0.dp,
    val end: Dp = 0.dp,
    val toolGap: Dp = 0.dp,
    val sectionGap: SectionGap? = null,
    val compactPitch: Dp? = null,
)

internal fun TopCutout.splitToolbar(
    width: Dp, gutter: Dp, offline: Boolean, sections: Int = 0,
    topTabs: Boolean = sections > 0, pitch: Dp = toolbarPitch(width - gutter * 2),
): ToolbarSplit? {
    val gap = 4.dp
    val slot = YummySizes.actionSize + gap
    val leading = (left - gutter - gap).coerceAtLeast(0.dp)
    val trailing = (width - right - gutter - gap).coerceAtLeast(0.dp)
    val count = if (offline) 1 else 4
    if (topTabs) {
        // Keep both groups at their normal edges. Give up logo space first.
        val buttonInset = (pitch - YummySizes.actionSize) / 2
        val after = ((trailing + buttonInset) / pitch).toInt().coerceIn(0, count)
        if (leading >= pitch * sections && after == count) {
            val room = leading - pitch * sections
            val logo = toolbarLogoWidth(width - gutter * 2).coerceAtMost(room)
            return ToolbarSplit(logoWidth = if (logo >= 76.dp) logo else 0.dp)
        }
        // An off-centre inner camera may sit inside the tools. Keep the tabs and
        // rightmost tools anchored, moving only the buttons that need to cross it.
        val before = count - after
        val room = leading - pitch * (sections + before) - 8.dp
        if (after in 1 until count && room >= 0.dp) {
            val logo = toolbarLogoWidth(width - gutter * 2).coerceAtMost(room)
            return ToolbarSplit(
                beforeCamera = before,
                logoWidth = if (logo >= 76.dp) logo else 0.dp,
                toolGap = width - gutter - pitch * after - left + gap,
            )
        }
        // The camera can also be inside the navigation group. Keep all four touch
        // targets and insert a gap between the two neighbours of the cutout.
        if (after == count && sections > 1) {
            val afterTabs = ((trailing - pitch * count - 8.dp) / pitch).toInt().coerceAtLeast(0)
            val minBefore = (sections - afterTabs).coerceAtLeast(1)
            val maxBefore = (leading / pitch).toInt().coerceAtMost(sections - 1)
            if (maxBefore >= minBefore) {
                val preferred = toolbarLogoWidth(width - gutter * 2)
                val beforeTabs = ((leading - preferred) / pitch).toInt().coerceIn(minBefore, maxBefore)
                val logo = minOf(preferred, leading - pitch * beforeTabs).takeIf { it >= 76.dp } ?: 0.dp
                val space = right + gap - gutter - logo - pitch * beforeTabs
                return ToolbarSplit(logoWidth = logo, sectionGap = SectionGap(beforeTabs, space))
            }
        }
        val needed = minOf(slot, pitch) * (sections + count)
        return when {
            trailing >= needed -> ToolbarSplit(start = (right + gap - gutter).coerceAtLeast(0.dp))
            leading >= needed -> ToolbarSplit(end = (width - left + gap - gutter).coerceAtLeast(0.dp))
            pitch > YummySizes.actionSize -> {
                val smaller = if (pitch > slot) slot else YummySizes.actionSize
                splitToolbar(width, gutter, offline, sections, topTabs, smaller)?.let {
                    it.copy(compactPitch = it.compactPitch ?: smaller)
                }
            }
            else -> null
        }
    }
    if (leading < 76.dp && trailing >= slot * count) {
        return ToolbarSplit(start = (right + gap - gutter).coerceAtLeast(0.dp))
    }
    if (trailing < YummySizes.actionSize && leading >= slot * count) {
        return ToolbarSplit(end = (width - left + gap - gutter).coerceAtLeast(0.dp))
    }
    val after = ((trailing + gap) / slot).toInt().coerceIn(0, count)
    val before = count - after
    if (slot * before - gap > leading) return null
    val logoWidth = (leading - slot * before).coerceIn(0.dp, 180.dp)
    return ToolbarSplit(before, if (logoWidth >= 76.dp) logoWidth else 0.dp)
}

internal fun toolbarPitch(width: Dp) = if (width >= 740.dp) 62.dp else 52.dp
internal fun toolbarLogoWidth(width: Dp) = if (width >= 528.dp) (width * 0.165f).coerceAtMost(190.dp) else 0.dp
