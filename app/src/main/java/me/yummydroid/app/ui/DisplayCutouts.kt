package me.yummydroid.app.ui

import android.content.pm.PackageManager
import android.graphics.Rect
import android.os.Build
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import androidx.annotation.RequiresApi
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.core.graphics.Insets
import androidx.core.view.WindowInsetsCompat

internal data class CutoutSnapshot(
    val window: IntRect = IntRect.Zero,
    val displayId: Int? = null,
    val bounds: List<IntRect> = emptyList(),
    val precise: Boolean = false,
    val safe: Insets = Insets.NONE,
    val toolbarFallback: Int = 0,
)

private fun Rect.pixels() = IntRect(left, top, right, bottom)

// Physical mode dimensions, unlike the app window, don't swap on rotation or change
// in split screen. A fold may replace the panel while keeping the same display ID.
internal class CutoutPanelHistory {
    private var size: IntSize? = null
    private var previous: List<IntRect>? = null

    fun previousBounds(current: IntSize, last: CutoutSnapshot): List<IntRect>? {
        if (size != null && size != current) {
            previous = if (last.precise) last.bounds.map {
                IntRect(it.left + last.window.left, it.top + last.window.top,
                    it.right + last.window.left, it.bottom + last.window.top)
            } else emptyList()
        }
        size = current
        return previous
    }
}

internal fun resolveWindowCutouts(
    window: IntRect,
    displayRects: List<IntRect>,
    windowRects: List<IntRect>,
    safe: Insets,
    statusHeight: Int = 0,
): CutoutSnapshot {
    // The active display can already describe the inner camera while root insets still
    // describe the cover. Display rectangles must be cropped and translated exactly once.
    val frame = IntRect(0, 0, window.width, window.height)
    if (displayRects.isNotEmpty()) {
        val local = displayRects.mapNotNull {
            val r = it.intersect(window)
            if (r.isEmpty) null else IntRect(r.left - window.left, r.top - window.top,
                r.right - window.left, r.bottom - window.top)
        }
        return CutoutSnapshot(window, bounds = local, precise = true, safe = if (local.isEmpty()) Insets.NONE else safe)
    }
    val local = windowRects.mapNotNull { it.intersect(frame).takeUnless(IntRect::isEmpty) }
    if (local.isNotEmpty()) return CutoutSnapshot(window, bounds = local, precise = true, safe = safe)
    val edges = buildList {
        if (safe.top > 0) add(IntRect(0, 0, frame.right, safe.top))
        if (safe.left > 0) add(IntRect(0, 0, safe.left, frame.bottom))
        if (safe.right > 0) add(IntRect(frame.right - safe.right, 0, frame.right, frame.bottom))
        if (safe.bottom > 0) add(IntRect(0, frame.bottom - safe.bottom, frame.right, frame.bottom))
    }
    return CutoutSnapshot(window, bounds = edges, safe = safe,
        toolbarFallback = if (edges.isEmpty() && window.top == 0) statusHeight else 0)
}

internal fun View.readCutouts(window: IntRect, insets: WindowInsets?, previousPanel: List<IntRect>?): CutoutSnapshot {
    val display = display ?: return CutoutSnapshot(window)
    val cutout = if (Build.VERSION.SDK_INT >= 29) display.cutout else null
    // When the previous panel's exact coordinates persist, use another provider
    // or just the safe edge distance until the new location arrives.
    val displayRects = if (Build.VERSION.SDK_INT >= 29) cutout?.boundingRects.orEmpty()
        .map { it.pixels() }.filterNot { previousPanel?.contains(it) == true } else emptyList()
    val metrics = if (Build.VERSION.SDK_INT >= 30 && displayRects.isEmpty()) {
        context.getSystemService(WindowManager::class.java)?.currentWindowMetrics
            ?.takeIf { it.bounds.pixels() == window }?.windowInsets
    } else null
    val root = insets?.takeIf {
        // Insets may be dispatched one layout ahead of a panel change.
        Build.VERSION.SDK_INT < 35 || it.frame.width == 0 ||
            (it.frame.width == window.width && it.frame.height == window.height)
    }
    fun List<Rect>.fresh() = map { it.pixels() }.filterNot {
        previousPanel?.contains(IntRect(it.left + window.left, it.top + window.top,
            it.right + window.left, it.bottom + window.top)) == true
    }
    val local = if (Build.VERSION.SDK_INT >= 28 && displayRects.isEmpty()) {
        metrics?.displayCutout?.boundingRects.orEmpty().fresh()
            .ifEmpty { root?.displayCutout?.boundingRects.orEmpty().fresh() }
            .ifEmpty { if (Build.VERSION.SDK_INT >= 35) preciseInsets(metrics, root, window).fresh() else emptyList() }
    } else emptyList()
    val safe = if (Build.VERSION.SDK_INT >= 29 && cutout != null && displayRects.isNotEmpty()) {
        Insets.of((cutout.safeInsetLeft - window.left).coerceAtLeast(0),
            (cutout.safeInsetTop - window.top).coerceAtLeast(0), cutout.safeInsetRight, cutout.safeInsetBottom)
    } else {
        val type = WindowInsetsCompat.Type.displayCutout()
        Insets.max(metrics.edgeInsets(type), root.edgeInsets(type))
    }
    // Never infer a camera position from a model name. If a hinged device exposes no
    // cutout data, use the system's own hidden status-bar height for the top controls only.
    val fallback = if (displayRects.isEmpty() && local.isEmpty() && safe == Insets.NONE &&
        Build.VERSION.SDK_INT >= 30 && (previousPanel != null ||
            context.packageManager.hasSystemFeature(PackageManager.FEATURE_SENSOR_HINGE_ANGLE))
    ) {
        val bars = WindowInsetsCompat.Type.statusBars()
        maxOf(metrics.edgeInsets(bars).top, root.edgeInsets(bars).top)
    } else 0
    return resolveWindowCutouts(window, displayRects, local, safe, fallback)
        .copy(displayId = display.displayId)
}

private fun WindowInsets?.edgeInsets(type: Int): Insets {
    if (this == null) return Insets.NONE
    val compat = WindowInsetsCompat.toWindowInsetsCompat(this)
    return Insets.max(compat.getInsetsIgnoringVisibility(type), compat.getInsets(type))
}

@RequiresApi(35)
private fun preciseInsets(metrics: WindowInsets?, root: WindowInsets?, window: IntRect): List<Rect> {
    for (source in listOfNotNull(metrics, root)) {
        val rects = source.getBoundingRectsIgnoringVisibility(WindowInsets.Type.displayCutout())
            .filter { !it.isEmpty && it.width() < window.width && it.height() < window.height }
        if (rects.isNotEmpty()) return rects
    }
    return emptyList()
}
