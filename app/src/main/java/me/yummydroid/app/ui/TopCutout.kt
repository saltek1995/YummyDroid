package me.yummydroid.app.ui

import android.os.Build
import android.view.View
import android.view.ViewTreeObserver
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
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import me.yummydroid.app.ui.theme.YummySizes

/** Bounds in the app window, independent of status bar visibility. */
internal data class TopCutout(val left: Dp, val right: Dp, val bottom: Dp)

// A fold can move the camera without changing any of the four safe insets. Share one
// observer per window, leaving Compose's own inset dispatch and consumption intact.
internal val LocalWindowCutouts = staticCompositionLocalOf<WindowCutouts?> { null }

internal class WindowCutouts(val view: View) : View.OnAttachStateChangeListener, ViewTreeObserver.OnPreDrawListener {
    var bounds by mutableStateOf(emptyList<IntRect>())
        private set
    private var lastCutout: Any? = null

    fun refresh() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return
        val cutout = view.rootWindowInsets?.displayCutout
        if (cutout == lastCutout) return
        lastCutout = cutout
        bounds = cutout?.boundingRects.orEmpty().filterNot { it.isEmpty }.map {
            IntRect(it.left, it.top, it.right, it.bottom)
        }
    }

    override fun onPreDraw(): Boolean {
        refresh()
        return true
    }

    override fun onViewAttachedToWindow(v: View) {
        v.viewTreeObserver.addOnPreDrawListener(this)
        v.requestApplyInsets()
        refresh()
    }

    override fun onViewDetachedFromWindow(v: View) {
        v.viewTreeObserver.removeOnPreDrawListener(this)
    }
}

@Composable
internal fun rememberWindowCutouts(view: View = LocalView.current): WindowCutouts {
    val cutouts = remember(view) { WindowCutouts(view).apply { refresh() } }
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) DisposableEffect(cutouts) {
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
private fun windowCutouts(): List<DpRect> {
    val view = LocalView.current
    // Dialogs have their own window and may be offset from the underlying activity.
    val source = LocalWindowCutouts.current?.takeIf { it.view === view } ?: rememberWindowCutouts(view)
    val density = LocalDensity.current
    return source.bounds.map {
        with(density) { DpRect(it.left.toDp(), it.top.toDp(), it.right.toDp(), it.bottom.toDp()) }
    }
}

@Composable
internal fun currentTopCutout(rowTop: Dp = 0.dp, rowBottom: Dp = 56.dp): TopCutout? =
    windowCutouts().firstOrNull { it.top < rowBottom && it.bottom > rowTop }
        ?.let { TopCutout(it.left, it.right, it.bottom) }

@Composable
internal fun currentRightCutout(): DpRect? {
    val width = currentWindowSizeDp().width
    return windowCutouts().firstOrNull { it.right >= width && it.top > 0.dp }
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

internal data class ToolbarSplit(
    val beforeCamera: Int? = null,
    val logoWidth: Dp? = null,
    val start: Dp = 0.dp,
    val end: Dp = 0.dp,
    val toolGap: Dp = 0.dp,
)

internal fun TopCutout.splitToolbar(
    width: Dp, gutter: Dp, offline: Boolean, sections: Int = 0,
): ToolbarSplit? {
    val gap = 4.dp
    val slot = YummySizes.actionSize + gap
    val leading = (left - gutter - gap).coerceAtLeast(0.dp)
    val trailing = (width - right - gutter - gap).coerceAtLeast(0.dp)
    val count = if (offline) 1 else 4
    if (sections > 0) {
        // Keep both groups at their normal edges. Give up logo space first.
        val pitch = toolbarPitch(width - gutter * 2)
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
        val needed = slot * (sections + count)
        return when {
            trailing >= needed -> ToolbarSplit(start = right + gap - gutter)
            leading >= needed -> ToolbarSplit(end = width - left + gap - gutter)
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
