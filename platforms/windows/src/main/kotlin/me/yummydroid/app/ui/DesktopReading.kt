package me.yummydroid.app.ui

import androidx.compose.foundation.ScrollState
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.*
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

internal class DesktopReading(private val scroll: ScrollState, private val toolbarPx: Int) {
    // The hero is the first child of the scrolling column. Measure in its
    // coordinates so clipping and pending scroll placement never hide lines.
    var content: LayoutCoordinates? = null

    // The overview can apply this modifier to both the synopsis and facts.
    // Each focus target must keep its own coordinates.
    fun modifier(enabled: Boolean = true): Modifier = Modifier.composed {
        val scope = rememberCoroutineScope()
        var text by remember { mutableStateOf<LayoutCoordinates?>(null) }
        onGloballyPositioned { text = it }.onPreviewKeyEvent { event ->
            if (!enabled || event.type != KeyEventType.KeyDown || !event.unmodified()) return@onPreviewKeyEvent false
            val down = when (event.key) {
                Key.DirectionDown -> true
                Key.DirectionUp -> false
                else -> return@onPreviewKeyEvent false
            }
            val hero = content?.takeIf { it.isAttached } ?: return@onPreviewKeyEvent false
            val body = text?.takeIf { it.isAttached } ?: return@onPreviewKeyEvent false
            val target = desktopReadingTarget(
                scroll.value, scroll.viewportSize - toolbarPx,
                hero.localPositionOf(body, Offset.Zero).y.roundToInt(), body.size.height, down,
            ) ?: return@onPreviewKeyEvent false
            scope.launch { scroll.scrollTo(target) }
            true
        }
    }
}

internal fun desktopReadingTarget(offset: Int, viewport: Int, top: Int, height: Int, down: Boolean): Int? {
    if (viewport <= 0 || height <= 0) return null
    // Keep an overlap for lines cut by the viewport, and release the arrow
    // to normal focus traversal once the requested edge is visible.
    val step = (viewport * 4 / 5).coerceAtLeast(1)
    return if (down) {
        minOf(offset + step, top + height - viewport).takeIf { it > offset }
    } else {
        maxOf(offset - step, top).takeIf { it < offset }
    }
}
