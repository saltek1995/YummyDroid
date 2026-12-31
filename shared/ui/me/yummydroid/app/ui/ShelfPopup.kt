package me.yummydroid.app.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.heightIn
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.*
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties

// The picker and the toolbar can live in different branches of the same window.
// Track the visible button in window pixels, including after a resize or DPI change.
internal class ShelfPopupAnchor {
    var bounds by mutableStateOf<IntRect?>(null)
        private set

    fun update(coordinates: LayoutCoordinates) {
        bounds = coordinates.boundsInWindow().roundToIntRect()
    }
}

internal fun Modifier.popupAnchor(anchor: ShelfPopupAnchor?) =
    if (anchor == null) this else onGloballyPositioned(anchor::update)

internal val LocalShelfPopupAnchor = compositionLocalOf<ShelfPopupAnchor?> { null }

internal class AboveButtonPosition(private val button: IntRect, private val gap: Int) : PopupPositionProvider {
    override fun calculatePosition(
        anchorBounds: IntRect, windowSize: IntSize, layoutDirection: LayoutDirection, popupContentSize: IntSize,
    ): IntOffset {
        val space = (windowSize.width - popupContentSize.width).coerceAtLeast(0)
        val margin = minOf(gap, space / 2)
        val x = (button.center.x - popupContentSize.width / 2).coerceIn(margin, space - margin)
        val y = (button.top - gap - popupContentSize.height)
            .coerceIn(0, (windowSize.height - popupContentSize.height).coerceAtLeast(0))
        return IntOffset(x, y)
    }
}

@Composable
internal fun ShelfPopup(anchor: ShelfPopupAnchor, dismiss: () -> Unit, content: @Composable () -> Unit) {
    val button = anchor.bounds ?: return
    val density = LocalDensity.current
    val gap = with(density) { 6.dp.roundToPx() }
    val height = with(density) { (button.top - 2 * gap).coerceAtLeast(1).toDp() }
    Popup(
        popupPositionProvider = remember(button, gap) { AboveButtonPosition(button, gap) },
        onDismissRequest = dismiss,
        properties = PopupProperties(focusable = true),
    ) {
        CompositionLocalProvider(LocalShelfPopupAnchor provides null) {
            Box(Modifier.heightIn(max = height)) { content() }
        }
    }
}
