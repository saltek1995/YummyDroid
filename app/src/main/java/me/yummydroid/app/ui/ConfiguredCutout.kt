package me.yummydroid.app.ui

import android.annotation.SuppressLint
import android.content.res.Resources
import android.graphics.Matrix
import android.graphics.Rect
import android.util.DisplayMetrics
import android.view.Display
import android.view.Surface
import androidx.core.graphics.PathParser
import kotlin.math.abs

// Some devices expose their panel outline only in the system display configuration.
// These optional overlays are not an SDK contract. Never assume a resource exists or
// choose a panel by array index (a logical display ID need not be a physical one).
@SuppressLint("DiscouragedApi")
internal fun Resources.configuredCutout(display: Display, panel: Rect, previous: List<Rect>): List<Rect> {
    fun spec(name: String): String? {
        val id = getIdentifier(name, "string", "android")
        return if (id == 0) null else runCatching { getString(id) }.getOrNull()?.takeIf { it.isNotBlank() }
    }
    fun specs(name: String): List<String> {
        val id = getIdentifier(name, "array", "android")
        if (id == 0) return emptyList()
        return runCatching { getStringArray(id).filter { it.isNotBlank() } }.getOrDefault(emptyList())
    }
    val paths = specs("config_displayCutoutPathArray").ifEmpty { specs("config_displayCutoutApproximationRectArray") }
    val main = spec("config_mainBuiltInDisplayCutout") ?: spec("config_mainBuiltInDisplayCutoutRectApproximation")
    if (paths.isEmpty() && main == null) return emptyList()
    val rotation = display.rotation
    val landscape = rotation == Surface.ROTATION_90 || rotation == Surface.ROTATION_270
    val width = if (landscape) panel.height() else panel.width()
    val height = if (landscape) panel.width() else panel.height()
    if (width <= 0 || height <= 0) return emptyList()
    val mode = display.supportedModes.filter {
        abs(it.physicalWidth.toFloat() / width - it.physicalHeight.toFloat() / height) < 0.01f
    }.maxByOrNull { it.physicalWidth } ?: return emptyList()
    val dpScale = DisplayMetrics.DENSITY_DEVICE_STABLE / 160f
    fun outline(path: String) = parseCutoutSpec(path, width, height, rotation,
        width.toFloat() / mode.physicalWidth, dpScale).filterNot { rect ->
        previous.any { it.contains(rect.centerX(), rect.centerY()) }
    }
    // Select a per-display overlay only when the other panel's shape can be ruled out.
    val candidates = paths.distinct().map(::outline).filter { it.isNotEmpty() }.distinct()
    return candidates.singleOrNull() ?: main?.let(::outline).orEmpty()
}

internal fun parseCutoutSpec(
    spec: String, width: Int, height: Int, rotation: Int, scale: Float, dpScale: Float,
): List<Rect> {
    val units = if ("@dp" in spec) scale * dpScale else scale
    val panel = Rect(0, 0, width, height)
    return spec.removeSuffix("@dp").split("@cutout").flatMap { part ->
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
            when (rotation) {
                Surface.ROTATION_90 -> Rect(r.top, width - r.right, r.bottom, width - r.left)
                Surface.ROTATION_180 -> Rect(width - r.right, height - r.bottom, width - r.left, height - r.top)
                Surface.ROTATION_270 -> Rect(height - r.bottom, r.left, height - r.top, r.right)
                else -> r
            }
        }
    }
}

private val markers = Regex("@(?:left|right|bottom|center_vertical|bind_left_cutout|bind_right_cutout|dp)\\b")
