package me.yummydroid.app.ui

import android.annotation.SuppressLint
import android.content.pm.PackageManager
import android.content.res.Resources
import android.graphics.Matrix
import android.graphics.Rect
import android.os.Build
import android.util.DisplayMetrics
import android.view.Display
import android.view.Surface
import androidx.compose.ui.unit.IntSize
import androidx.core.graphics.PathParser
import kotlin.math.abs

// Some devices expose their panel outline only in the system display configuration.
// These optional overlays are not an SDK contract. Never assume a resource exists or
// choose a panel by array index (a logical display ID need not be a physical one).
@SuppressLint("DiscouragedApi")
internal fun Resources.configuredCutout(
    display: Display, panel: Rect, previous: List<Rect>, previousNativeSize: IntSize?,
    packageManager: PackageManager,
): List<Rect> {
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
    val legacy = if (Build.VERSION.SDK_INT < 28 &&
        packageManager.hasSystemFeature("com.oppo.feature.screen.heteromorphism")
    ) legacyOppoBounds else null
    val paths = specs("config_displayCutoutPathArray")
    val approximations = specs("config_displayCutoutApproximationRectArray")
    val main = spec("config_mainBuiltInDisplayCutout") ?: spec("config_mainBuiltInDisplayCutoutRectApproximation")
    if (paths.isEmpty() && approximations.isEmpty() && main == null && udc == null && legacy == null) return emptyList()
    val rotation = display.rotation
    val landscape = rotation == Surface.ROTATION_90 || rotation == Surface.ROTATION_270
    val width = if (landscape) panel.height() else panel.width()
    val height = if (landscape) panel.width() else panel.height()
    if (width <= 0 || height <= 0) return emptyList()
    // Some devices provide the current mode but an empty list of alternatives.
    val mode = (display.supportedModes.asSequence() + display.mode).filter {
        abs(it.physicalWidth.toFloat() / width - it.physicalHeight.toFloat() / height) < 0.01f
    }.maxByOrNull { it.physicalWidth } ?: return emptyList()
    val dpScale = DisplayMetrics.DENSITY_DEVICE_STABLE / 160f
    fun outline(path: String) = parseCutoutSpec(path, width, height, rotation,
        width.toFloat() / mode.physicalWidth, dpScale)
    if (udc != null) {
        val camera = outline(udc).filter {
            it.left > 0 && it.top > 0 && it.right < panel.width() && it.bottom < panel.height()
        }
        if (camera.isNotEmpty()) return camera
    }
    if (legacy != null) {
        parseLegacyBounds(legacy, width, height, rotation)?.let { return listOf(it) }
    }
    // A masked panel has already been cropped by the system.
    val mask = getIdentifier("config_maskMainBuiltInDisplayCutout", "bool", "android")
    if (mask != 0 && runCatching { getBoolean(mask) }.getOrDefault(false)) return emptyList()
    val definitions = List(maxOf(paths.size, approximations.size)) { i ->
        paths.getOrNull(i)?.takeIf { it.isNotBlank() } ?: approximations.getOrNull(i).orEmpty()
    }
    return selectPanelOutline(definitions, main, ::outline, previousNativeSize, previous, rotation, dpScale)
}

// ColorOS on Android 8 predates DisplayCutout. This read-only property is in
// natural screen pixels. Do not query non-SDK interfaces on Android 9 or later.
private val legacyOppoBounds by lazy {
    if (Build.VERSION.SDK_INT >= 28) null else runCatching {
        Class.forName("android.os.SystemProperties").getMethod("get", String::class.java)
            .invoke(null, "ro.oppo.screen.heteromorphism") as? String
    }.getOrNull()
}

private val legacyRect = Regex("""(\d+),(\d+):(\d+),(\d+)""")

internal fun parseLegacyBounds(value: String, width: Int, height: Int, rotation: Int): Rect? {
    val match = legacyRect.matchEntire(value.trim()) ?: return null
    val (left, top, right, bottom) = match.groupValues.drop(1).map { it.toIntOrNull() ?: return null }
    val r = Rect(left, top, right, bottom)
    if (r.isEmpty || right > width || bottom > height || r.width() >= width || r.height() >= height) return null
    return r.rotated(width, height, rotation)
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
        parseCutoutSpec(it, previousSize.width, previousSize.height, rotation, 1f, dpScale) == previous
    }
    // A blank entry can be the current panel without a notch. Dropping it
    // would silently assign another panel's camera to this one.
    return remaining.map(outline).distinct().singleOrNull().orEmpty()
}

internal fun parseCutoutSpec(
    spec: String, width: Int, height: Int, rotation: Int, scale: Float, dpScale: Float,
): List<Rect> {
    val units = if ("@dp" in spec) scale * dpScale else scale
    val panel = Rect(0, 0, width, height)
    return spec.removeSuffix("@dp").split(pieceBoundary).flatMap { part ->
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
        val data = part.replace(markers, "").trim()
        if (data.isEmpty() || '@' in data) return@flatMap emptyList()
        val path = runCatching { PathParser.createPathFromPathData(data) }.getOrNull() ?: return@flatMap emptyList()
        path.transform(Matrix().apply {
            setScale(units, units)
            postTranslate(x, y)
        })
        path.cameraBounds().mapNotNull { r ->
            if (!r.intersect(panel) || r.width() >= width || r.height() >= height) return@mapNotNull null
            r.rotated(width, height, rotation)
        }
    }
}

// Vertical anchors start a new path even without an explicit @cutout separator.
private val pieceBoundary = Regex("""@cutout\b|(?=@(?:bottom|center_vertical)\b)""")
private val markers = Regex("@(?:left|right|bottom|center_vertical|bind_left_cutout|bind_right_cutout|dp)\\b")
