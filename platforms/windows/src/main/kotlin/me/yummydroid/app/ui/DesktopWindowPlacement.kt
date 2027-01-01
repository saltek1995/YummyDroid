package me.yummydroid.app.ui

import androidx.compose.ui.window.WindowPlacement
import androidx.compose.ui.window.WindowState
import java.awt.GraphicsEnvironment
import java.awt.Rectangle
import java.awt.Toolkit
import java.io.File
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import me.yummydroid.app.data.readJsonOrNull
import me.yummydroid.app.data.writeJson

// AWT work areas and Compose WindowState both use logical desktop coordinates.
// The scale selected inside the app must never affect the native frame.
private fun desktopWorkAreas(): List<Rectangle> {
    val environment = GraphicsEnvironment.getLocalGraphicsEnvironment()
    val primary = environment.defaultScreenDevice
    return (listOf(primary) + environment.screenDevices.filterNot { it == primary }).map { device ->
        val config = device.defaultConfiguration
        val insets = Toolkit.getDefaultToolkit().getScreenInsets(config)
        val bounds = config.bounds
        Rectangle(
            bounds.x + insets.left, bounds.y + insets.top,
            bounds.width - insets.left - insets.right, bounds.height - insets.top - insets.bottom,
        ).takeUnless { it.isEmpty } ?: bounds
    }
}

internal fun java.awt.Window.expandToMonitor(): () -> Unit {
    val previous = bounds
    fun resize(target: Rectangle) {
        bounds = target
        desktopPlatform.clearTopmost(this)
    }
    resize(graphicsConfiguration.bounds)
    return { resize(previous) }
}

@Serializable
internal data class DesktopWindowPlacement(
    val x: Int,
    val y: Int,
    val width: Int,
    val height: Int,
    val maximized: Boolean = false,
) {
    fun updated(state: WindowState): DesktopWindowPlacement {
        if (state.isMinimized || state.placement == WindowPlacement.Fullscreen) return this
        if (state.placement == WindowPlacement.Maximized) return copy(maximized = true)
        val position = state.position
        if (!position.isSpecified) return this
        val w = state.size.width.value.toInt()
        val h = state.size.height.value.toInt()
        if (w <= 0 || h <= 0) return this
        return DesktopWindowPlacement(position.x.value.toInt(), position.y.value.toInt(), w, h)
    }
}

private fun restorePlacement(saved: DesktopWindowPlacement?, areas: List<Rectangle>): DesktopWindowPlacement {
    val primary = areas.first()
    val valid = saved?.takeIf { it.width > 0 && it.height > 0 }
    val target = valid?.let {
        val bounds = Rectangle(it.x, it.y, it.width, it.height)
        areas.filter { area -> area.intersects(bounds) }.maxByOrNull { area ->
            val overlap = area.intersection(bounds)
            overlap.width.toLong() * overlap.height
        }
    }
    val area = target ?: primary
    val minimum = minimumWindowSize(area.size)
    val default = initialWindowSize(area.size)
    val width = (valid?.width ?: default.width).coerceIn(minimum.width, area.width)
    val height = (valid?.height ?: default.height).coerceIn(minimum.height, area.height)
    if (valid == null || target == null) {
        return DesktopWindowPlacement(
            area.x + (area.width - width) / 2, area.y + (area.height - height) / 2,
            width, height, maximized = valid?.maximized == true,
        )
    }
    return valid.copy(
        x = valid.x.coerceIn(area.x, area.x + area.width - width),
        y = valid.y.coerceIn(area.y, area.y + area.height - height),
        width = width, height = height,
    )
}

internal class DesktopWindowPlacementStore(root: File, areas: List<Rectangle> = desktopWorkAreas()) {
    private val file = File(root, "window.json")
    private var saved = file.readJsonOrNull<DesktopWindowPlacement>()
    val initial = restorePlacement(saved, areas)
    @Volatile var current = initial

    // Closing can race the last background save after a drag. Always write the
    // latest snapshot under the same lock, and let an unwritable shelf fail softly.
    suspend fun save() = withContext(Dispatchers.IO) {
        synchronized(file) {
            val latest = current
            if (latest != saved) {
                try {
                    file.writeJson(latest)
                    saved = latest
                } catch (_: IOException) {
                    // Retry at the next change or on close.
                }
            }
        }
    }
}
