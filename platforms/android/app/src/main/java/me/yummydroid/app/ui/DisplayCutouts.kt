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
            previous = if (rotation == currentRotation) last.measuredScreenBounds() else emptyList()
            // Only compare panel definitions at the old native resolution when
            // we observed the entire previous panel without cropping or scaling.
            previousNativeSize = size?.takeIf { !previous.isNullOrEmpty() && last.window.isFullPanel(it, rotation) }
        }
        rotation = currentRotation
        size = current
        return previous
    }
}

private fun CutoutSnapshot.measuredScreenBounds(): List<IntRect> {
    if (!precise || fromConfiguration) return emptyList()
    return bounds.map { it.toScreen(window) }
}

private fun IntRect.toScreen(window: IntRect) = IntRect(
    left + window.left, top + window.top, right + window.left, bottom + window.top,
)

private fun IntRect.isFullPanel(size: IntSize, rotation: Int): Boolean {
    if (left != 0 || top != 0) return false
    return if (rotation % 2 == 0) width == size.width && height == size.height
    else width == size.height && height == size.width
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
    val root = insets?.takeIf { it.matchesWindow(window) }
    val manager = context.getSystemService(WindowManager::class.java)
    val reader = WindowCutoutReader(display, window, previousPanel, root, manager)
    val displayRects = reader.displayRects()
    val local = if (displayRects.isEmpty()) reader.localBounds() else emptyList()
    val safe = reader.safeInsets(displayRects)
    val screen = if (displayRects.isEmpty() && local.isEmpty()) reader.screenBounds() else displayRects
    if (screen.isEmpty() && local.isEmpty()) {
        if (retained != null) return retained
        val configured = reader.configuredBounds(this, previousNativeSize)
        if (configured.isNotEmpty()) {
            return resolveWindowCutouts(window, configured, emptyList(), safe)
                .copy(displayId = display.displayId, fromConfiguration = true)
        }
    }
    return resolveWindowCutouts(window, screen, local, safe).copy(displayId = display.displayId)
}

private fun WindowInsets.matchesWindow(window: IntRect): Boolean =
    Build.VERSION.SDK_INT < 35 || frame.width == 0 || (frame.width == window.width && frame.height == window.height)

// Read each set of metrics at most once per refresh. They may change independently on a fold.
private class WindowCutoutReader(
    private val display: Display,
    private val window: IntRect,
    private val previousPanel: List<IntRect>?,
    private val root: WindowInsets?,
    manager: WindowManager?,
) {
    private val type = WindowInsetsCompat.Type.displayCutout()
    private val cutout = if (Build.VERSION.SDK_INT >= 29) display.cutout else null
    private val current by lazy {
        if (Build.VERSION.SDK_INT >= 30) manager?.currentWindowMetrics
            ?.takeIf { it.bounds.pixels() == window }?.windowInsets else null
    }
    private val maximum by lazy {
        if (Build.VERSION.SDK_INT >= 30) manager?.maximumWindowMetrics else null
    }

    // A window can have edge-only insets while the physical display has a precise path.
    // Paths use screen coordinates even when obtained from window insets.
    private fun screenRects(rects: List<Rect>) = rects.map { it.pixels() }
        .filterNot { previousPanel.onPreviousPanel(it) || it.coversEdge(window) }

    private fun localRects(rects: List<Rect>) = rects.map { it.pixels() }.filterNot {
        it.width >= window.width || it.height >= window.height || previousPanel.onPreviousPanel(it.toScreen(window))
    }

    fun displayRects(): List<IntRect> =
        if (Build.VERSION.SDK_INT >= 29) screenRects(cutout?.boundingRects.orEmpty()) else emptyList()

    fun localBounds(): List<IntRect> {
        if (Build.VERSION.SDK_INT < 28) return emptyList()
        return localRects(current?.displayCutout?.boundingRects.orEmpty())
            .ifEmpty { localRects(root?.displayCutout?.boundingRects.orEmpty()) }
            .ifEmpty { insetBounds() }
    }

    private fun insetBounds(): List<IntRect> {
        if (Build.VERSION.SDK_INT < 35) return emptyList()
        val mask = WindowInsets.Type.displayCutout()
        return localRects(current?.getBoundingRectsIgnoringVisibility(mask).orEmpty())
            .ifEmpty { localRects(root?.getBoundingRectsIgnoringVisibility(mask).orEmpty()) }
            .ifEmpty { localRects(current?.getBoundingRects(mask).orEmpty()) }
            .ifEmpty { localRects(root?.getBoundingRects(mask).orEmpty()) }
    }

    fun safeInsets(displayRects: List<IntRect>): Insets {
        if (Build.VERSION.SDK_INT >= 29 && cutout != null && displayRects.isNotEmpty()) {
            return Insets.of((cutout.safeInsetLeft - window.left).coerceAtLeast(0),
                (cutout.safeInsetTop - window.top).coerceAtLeast(0), cutout.safeInsetRight, cutout.safeInsetBottom)
        }
        return Insets.max(current.edgeInsets(type), root.edgeInsets(type))
    }

    fun screenBounds(): List<IntRect> {
        if (Build.VERSION.SDK_INT < 30) return emptyList()
        val full = maximum?.windowInsets?.displayCutout
        val bounds = screenRects(full?.boundingRects.orEmpty())
        if (bounds.isNotEmpty() || Build.VERSION.SDK_INT < 31) return bounds
        return listOfNotNull(cutout, full, current?.displayCutout, root?.displayCutout)
            .firstNotNullOfOrNull { source ->
                val path = source.cutoutPath ?: return@firstNotNullOfOrNull null
                screenRects(path.cameraBounds()).takeIf { it.isNotEmpty() }
            }.orEmpty()
    }

    fun configuredBounds(view: View, previousNativeSize: IntSize?): List<IntRect> {
        if (display.displayId != Display.DEFAULT_DISPLAY) return emptyList()
        val panel = if (Build.VERSION.SDK_INT >= 30) maximum?.bounds ?: return emptyList() else {
            @Suppress("DEPRECATION")
            val size = Point().also(display::getRealSize)
            Rect(0, 0, size.x, size.y)
        }
        val old = previousPanel.orEmpty().map { Rect(it.left, it.top, it.right, it.bottom) }
        return screenRects(view.resources.configuredCutout(display, panel, old, previousNativeSize))
    }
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
