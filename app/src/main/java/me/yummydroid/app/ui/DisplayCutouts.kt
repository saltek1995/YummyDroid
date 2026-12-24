package me.yummydroid.app.ui

import android.graphics.Path
import android.graphics.PathMeasure
import android.graphics.Point
import android.graphics.Rect
import android.graphics.RectF
import android.os.Build
import android.view.Display
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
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
    val fromConfiguration: Boolean = false,
)

private fun Rect.pixels() = IntRect(left, top, right, bottom)

// The display may report the path bounds while the window uses a padded
// rectangle for the same hole. Compare their centres in screen coordinates.
private fun List<IntRect>?.onPreviousPanel(rect: IntRect): Boolean =
    this?.any { it.contains(rect.center) && rect.contains(it.center) } == true

internal data class CutoutPanel(val id: Int, val size: IntSize, val rotation: Int, val window: IntRect)

// Physical mode dimensions, unlike the app window, don't swap on rotation or change
// in split screen. A fold may replace the panel while keeping the same display ID.
internal class CutoutPanelHistory {
    private var size: IntSize? = null
    private var rotation = 0
    private var previous: List<IntRect>? = null
    var previousNativeSize: IntSize? = null
        private set
    // Keep only this window's most recent measurements, never a global camera position.
    private val measurements = android.util.LruCache<CutoutPanel, CutoutSnapshot>(8)

    fun lastKnown(panel: CutoutPanel): CutoutSnapshot? = measurements.get(panel)

    fun record(panel: CutoutPanel, snapshot: CutoutSnapshot) {
        if (snapshot.precise && !snapshot.fromConfiguration && snapshot.bounds.isNotEmpty()) {
            measurements.put(panel, snapshot)
        }
    }

    fun previousBounds(current: IntSize, last: CutoutSnapshot, currentRotation: Int = 0): List<IntRect>? {
        if (rotation != currentRotation) {
            previous = null
            previousNativeSize = null
        }
        if (size != null && size != current) {
            previous = if (last.precise && !last.fromConfiguration && rotation == currentRotation) last.bounds.map {
                IntRect(it.left + last.window.left, it.top + last.window.top,
                    it.right + last.window.left, it.bottom + last.window.top)
            } else emptyList()
            // Only compare panel definitions at the old native resolution when
            // we observed the entire previous panel without cropping or scaling.
            previousNativeSize = size?.takeIf {
                !previous.isNullOrEmpty() && last.window.left == 0 && last.window.top == 0 &&
                    last.window.width == (if (rotation % 2 == 0) it.width else it.height) &&
                    last.window.height == (if (rotation % 2 == 0) it.height else it.width)
            }
        }
        rotation = currentRotation
        size = current
        return previous
    }
}

internal fun resolveWindowCutouts(
    window: IntRect,
    displayRects: List<IntRect>,
    windowRects: List<IntRect>,
    safe: Insets,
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
        // A safe distance has no horizontal coordinates. It isn't a full-width notch.
        if (safe.left > 0) add(IntRect(0, 0, safe.left, frame.bottom))
        if (safe.right > 0) add(IntRect(frame.right - safe.right, 0, frame.right, frame.bottom))
        if (safe.bottom > 0) add(IntRect(0, frame.bottom - safe.bottom, frame.right, frame.bottom))
    }
    return CutoutSnapshot(window, bounds = edges, safe = safe)
}

internal fun View.readCutouts(
    window: IntRect, insets: WindowInsets?, previousPanel: List<IntRect>?,
    retained: CutoutSnapshot? = null,
    previousNativeSize: IntSize? = null,
): CutoutSnapshot {
    val display = display ?: return CutoutSnapshot(window)
    val root = insets?.takeIf {
        Build.VERSION.SDK_INT < 35 || it.frame.width == 0 ||
            (it.frame.width == window.width && it.frame.height == window.height)
    }
    val manager = context.getSystemService(WindowManager::class.java)
    val type = WindowInsetsCompat.Type.displayCutout()
    val cutout = if (Build.VERSION.SDK_INT >= 29) display.cutout else null
    val current by lazy {
        if (Build.VERSION.SDK_INT >= 30) manager?.currentWindowMetrics
            ?.takeIf { it.bounds.pixels() == window }?.windowInsets else null
    }
    val maximum by lazy {
        if (Build.VERSION.SDK_INT >= 30) manager?.maximumWindowMetrics else null
    }
    // A window can have edge-only insets while the physical display has a precise path.
    // Paths use screen coordinates even when obtained from window insets.
    fun screenRects(rects: List<Rect>) = rects.map { it.pixels() }
        .filterNot { previousPanel.onPreviousPanel(it) || it.coversEdge(window) }
    fun localRects(rects: List<Rect>) = rects.map { it.pixels() }.filterNot {
        it.width >= window.width || it.height >= window.height ||
            previousPanel.onPreviousPanel(IntRect(it.left + window.left, it.top + window.top,
                it.right + window.left, it.bottom + window.top))
    }
    val displayRects = if (Build.VERSION.SDK_INT >= 29) screenRects(cutout?.boundingRects.orEmpty()) else emptyList()
    val local = if (Build.VERSION.SDK_INT >= 28 && displayRects.isEmpty()) {
        localRects(current?.displayCutout?.boundingRects.orEmpty())
            .ifEmpty { localRects(root?.displayCutout?.boundingRects.orEmpty()) }
            .ifEmpty {
                if (Build.VERSION.SDK_INT >= 35) {
                    val mask = WindowInsets.Type.displayCutout()
                    localRects(current?.getBoundingRectsIgnoringVisibility(mask).orEmpty())
                        .ifEmpty { localRects(root?.getBoundingRectsIgnoringVisibility(mask).orEmpty()) }
                        .ifEmpty { localRects(current?.getBoundingRects(mask).orEmpty()) }
                        .ifEmpty { localRects(root?.getBoundingRects(mask).orEmpty()) }
                } else emptyList()
            }
    } else emptyList()
    val safe = if (Build.VERSION.SDK_INT >= 29 && cutout != null && displayRects.isNotEmpty()) {
        Insets.of((cutout.safeInsetLeft - window.left).coerceAtLeast(0),
            (cutout.safeInsetTop - window.top).coerceAtLeast(0), cutout.safeInsetRight, cutout.safeInsetBottom)
    } else Insets.max(current.edgeInsets(type), root.edgeInsets(type))
    val screen = displayRects.ifEmpty {
        if (local.isNotEmpty() || Build.VERSION.SDK_INT < 30) return@ifEmpty emptyList()
        val full = maximum?.windowInsets?.displayCutout
        screenRects(full?.boundingRects.orEmpty()).ifEmpty {
            if (Build.VERSION.SDK_INT < 31) return@ifEmpty emptyList()
            listOfNotNull(cutout, full, current?.displayCutout, root?.displayCutout)
                .firstNotNullOfOrNull { source ->
                    val path = source.cutoutPath ?: return@firstNotNullOfOrNull null
                    screenRects(path.cameraBounds()).takeIf { it.isNotEmpty() }
                }.orEmpty()
        }
    }
    if (screen.isEmpty() && local.isEmpty()) {
        if (retained != null) return retained
        if (display.displayId == Display.DEFAULT_DISPLAY) {
            val panel = if (Build.VERSION.SDK_INT >= 30) maximum?.bounds else {
                @Suppress("DEPRECATION")
                val size = Point().also(display::getRealSize)
                Rect(0, 0, size.x, size.y)
            }
            if (panel != null) {
                val old = previousPanel.orEmpty().map { Rect(it.left, it.top, it.right, it.bottom) }
                val configured = screenRects(resources.configuredCutout(
                    display, panel, old, previousNativeSize, context.packageManager,
                ))
                if (configured.isNotEmpty()) {
                    return resolveWindowCutouts(window, configured, emptyList(), safe)
                        .copy(displayId = display.displayId, fromConfiguration = true)
                }
            }
        }
    }
    return resolveWindowCutouts(window, screen, local, safe).copy(displayId = display.displayId)
}

private fun IntRect.coversEdge(window: IntRect) =
    (left == window.left && right == window.right) || (top == window.top && bottom == window.bottom)

@Suppress("DEPRECATION")
internal fun Path.cameraBounds(): List<Rect> = buildList {
    val measure = PathMeasure(this@cameraBounds, false)
    val contour = Path()
    val box = RectF()
    do {
        contour.rewind()
        if (!measure.getSegment(0f, measure.length, contour, true)) continue
        contour.computeBounds(box, true)
        if (!box.isEmpty) add(Rect().also { box.roundOut(it) })
    } while (measure.nextContour())
}

private fun WindowInsets?.edgeInsets(type: Int): Insets {
    if (this == null) return Insets.NONE
    val compat = WindowInsetsCompat.toWindowInsetsCompat(this)
    return Insets.max(compat.getInsetsIgnoringVisibility(type), compat.getInsets(type))
}
