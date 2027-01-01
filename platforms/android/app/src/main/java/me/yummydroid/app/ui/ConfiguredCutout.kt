package me.yummydroid.app.ui

import android.annotation.SuppressLint
import android.content.res.Resources
import android.graphics.Matrix
import android.graphics.Rect
import android.util.DisplayMetrics
import android.view.Display
import android.view.Surface
import androidx.compose.ui.unit.IntSize
import androidx.core.graphics.PathParser
import kotlin.math.abs

// Some devices expose their panel outline only in the system display configuration.
// These optional overlays are not an SDK contract. Never assume a resource exists or
// choose a panel by array index (a logical display ID need not be a physical one).
internal fun Resources.configuredCutout(
    display: Display, panel: Rect, previous: List<Rect>, previousNativeSize: IntSize?,
): List<Rect> {
    val definitions = cutoutDefinitions()
    if (definitions.isEmpty()) return emptyList()
    val transform = display.cutoutTransform(panel) ?: return emptyList()
    val camera = definitions.udc?.let { spec ->
        parseCutoutSpec(spec, transform).filter {
            it.left > 0 && it.top > 0 && it.right < panel.width() && it.bottom < panel.height()
        }
    }
    if (!camera.isNullOrEmpty()) return camera
    // A masked panel has already been cropped by the system.
    if (definitions.isMasked()) return emptyList()
    return selectPanelOutline(
        definitions.paths, definitions.main, { parseCutoutSpec(it, transform) },
        previousNativeSize, previous, transform.rotation, transform.dpScale,
    )
}

private class CutoutDefinitions(
    val udc: String?,
    val paths: List<String>,
    val main: String?,
    val isMasked: () -> Boolean,
) {
    // On pre-DisplayCutout devices a notch feature flag alone gives no usable coordinates.
    fun isEmpty() = paths.isEmpty() && main == null && udc == null
}

@SuppressLint("DiscouragedApi")
private fun Resources.cutoutDefinitions(): CutoutDefinitions {
    fun spec(name: String): String? {
        val id = getIdentifier(name, "string", "android")
        return if (id == 0) null else runCatching { getString(id) }.getOrNull()?.takeIf { it.isNotBlank() }
    }
    fun specs(name: String): List<String> {
        val id = getIdentifier(name, "array", "android")
        if (id == 0) return emptyList()
        return runCatching { getStringArray(id).map { it.orEmpty().trim() } }.getOrDefault(emptyList())
    }
    // Some panels expose their camera separately from the standard display
    // cutout. The framework reports empty bounds and zero safe insets for it.
    val udc = spec("config_mainBuiltInDisplayCutoutForUDC")
    val paths = specs("config_displayCutoutPathArray")
    val approximations = specs("config_displayCutoutApproximationRectArray")
    val main = spec("config_mainBuiltInDisplayCutout") ?: spec("config_mainBuiltInDisplayCutoutRectApproximation")
    val definitions = List(maxOf(paths.size, approximations.size)) { i ->
        paths.getOrNull(i)?.takeIf { it.isNotBlank() } ?: approximations.getOrNull(i).orEmpty()
    }
    return CutoutDefinitions(udc, definitions, main) {
        val mask = getIdentifier("config_maskMainBuiltInDisplayCutout", "bool", "android")
        mask != 0 && runCatching { getBoolean(mask) }.getOrDefault(false)
    }
}

internal data class CutoutTransform(val size: IntSize, val rotation: Int, val scale: Float, val dpScale: Float)

private fun Display.cutoutTransform(panel: Rect): CutoutTransform? {
    val rotation = this.rotation
    val landscape = rotation == Surface.ROTATION_90 || rotation == Surface.ROTATION_270
    val width = if (landscape) panel.height() else panel.width()
    val height = if (landscape) panel.width() else panel.height()
    if (width <= 0 || height <= 0) return null
    // Some devices provide the current mode but an empty list of alternatives.
    val largest = (supportedModes.asSequence() + mode).filter {
        abs(it.physicalWidth.toFloat() / width - it.physicalHeight.toFloat() / height) < 0.01f
    }.maxByOrNull { it.physicalWidth } ?: return null
    return CutoutTransform(
        IntSize(width, height), rotation, width.toFloat() / largest.physicalWidth, DisplayMetrics.DENSITY_DEVICE_STABLE / 160f,
    )
}

private fun Rect.rotated(width: Int, height: Int, rotation: Int) = when (rotation) {
    Surface.ROTATION_90 -> Rect(top, width - right, bottom, width - left)
    Surface.ROTATION_180 -> Rect(width - right, height - bottom, width - left, height - top)
    Surface.ROTATION_270 -> Rect(height - bottom, left, height - top, right)
    else -> this
}

// A cover path relative to the centre is re-centred when parsed at the inner
// panel's width. "Main" is not a tie breaker between different panel outlines.
internal fun selectPanelOutline(
    paths: List<String>, main: String?, outline: (String) -> List<Rect>,
    previousSize: IntSize? = null, previous: List<Rect> = emptyList(),
    rotation: Int = Surface.ROTATION_0, dpScale: Float = 1f,
): List<Rect> {
    // Compare each spec with the actual measurement at the OLD size first.
    // A centred path otherwise moves with the new width and looks like a new hole.
    val candidates = paths.ifEmpty { listOfNotNull(main) }.distinct()
    val remaining = if (previousSize == null || previous.isEmpty()) candidates else candidates.filterNot {
        parseCutoutSpec(it, CutoutTransform(previousSize, rotation, 1f, dpScale)) == previous
    }
    // A blank entry can be the current panel without a notch. Dropping it
    // would silently assign another panel's camera to this one.
    return remaining.map(outline).distinct().singleOrNull().orEmpty()
}

internal fun parseCutoutSpec(spec: String, transform: CutoutTransform): List<Rect> {
    val (size, rotation, scale, dpScale) = transform
    val units = if ("@dp" in spec) scale * dpScale else scale
    val panel = Rect(0, 0, size.width, size.height)
    return spec.removeSuffix("@dp").split(pieceBoundary).flatMap { part ->
        val data = part.replace(markers, "").trim()
        if (data.isEmpty() || '@' in data) return@flatMap emptyList()
        val path = runCatching { PathParser.createPathFromPathData(data) }.getOrNull() ?: return@flatMap emptyList()
        path.transform(size.cutoutMatrix(part, units))
        path.cameraBounds().mapNotNull { r ->
            if (!r.intersect(panel) || r.width() >= size.width || r.height() >= size.height) return@mapNotNull null
            r.rotated(size.width, size.height, rotation)
        }
    }
}

private fun IntSize.cutoutMatrix(part: String, units: Float): Matrix {
    val x = when {
        "@left" in part -> 0f
        "@right" in part -> width.toFloat()
        else -> width / 2f
    }
    val y = when {
        "@bottom" in part -> height.toFloat()
        "@center_vertical" in part -> height / 2f
        else -> 0f
    }
    return Matrix().apply {
        setScale(units, units)
        postTranslate(x, y)
    }
}

// Vertical anchors start a new path even without an explicit @cutout separator.
private val pieceBoundary = Regex("""@cutout\b|(?=@(?:bottom|center_vertical)\b)""")
private val markers = Regex("@(?:left|right|bottom|center_vertical|bind_left_cutout|bind_right_cutout|dp)\\b")
