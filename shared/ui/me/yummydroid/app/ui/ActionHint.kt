package me.yummydroid.app.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.pointer.*
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import kotlinx.coroutines.delay
import me.yummydroid.app.ui.theme.YummyRadii

@Composable
internal fun ActionHint(
    label: String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    content: @Composable () -> Unit,
) {
    var hovered by remember { mutableStateOf(false) }
    var focused by remember { mutableStateOf(false) }
    Box(
        modifier.onFocusChanged { focused = it.hasFocus }.observeHintHover { hovered = it },
        propagateMinConstraints = true,
    ) {
        content()
        if (enabled && label.isNotBlank() && (if (showsKeyboardFocus()) focused else hovered) &&
            LocalUiControlEffectsEnabled.current && LocalClientInput.current.windowOwnsInput()
        ) {
            key(label) {
                var ready by remember { mutableStateOf(false) }
                LaunchedEffect(Unit) { delay(400); ready = true }
                if (ready) ActionHintPopup(label)
            }
        }
    }
}

private fun Modifier.observeHintHover(onHover: (Boolean) -> Unit): Modifier = pointerInput(Unit) {
    awaitPointerEventScope {
        while (true) {
            val event = awaitPointerEvent(PointerEventPass.Initial)
            when (event.type) {
                PointerEventType.Exit, PointerEventType.Press -> onHover(false)
                PointerEventType.Enter, PointerEventType.Move ->
                    onHover(event.changes.any { it.type == PointerType.Mouse && !it.pressed })
            }
        }
    }
}

@Composable
private fun ActionHintPopup(label: String) {
    val gap = with(LocalDensity.current) { 6.dp.roundToPx() }
    Popup(
        popupPositionProvider = remember(gap) { ActionHintPosition(gap) },
        properties = PopupProperties(focusable = false, dismissOnBackPress = false, dismissOnClickOutside = false),
    ) {
        // The button already supplies the accessible name. Keep the visual copy out of navigation.
        Surface(
            modifier = Modifier.widthIn(max = 300.dp).clearAndSetSemantics { },
            shape = YummyRadii.smallShape, color = MaterialTheme.colorScheme.inverseSurface,
            contentColor = MaterialTheme.colorScheme.inverseOnSurface, shadowElevation = 4.dp,
        ) {
            Text(label, Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                style = MaterialTheme.typography.labelMedium, maxLines = 3, overflow = TextOverflow.Ellipsis)
        }
    }
}

internal class ActionHintPosition(private val gap: Int) : PopupPositionProvider {
    override fun calculatePosition(
        anchorBounds: IntRect, windowSize: IntSize, layoutDirection: LayoutDirection, popupContentSize: IntSize,
    ): IntOffset {
        val x = anchorBounds.center.x - popupContentSize.width / 2
        val above = anchorBounds.top - gap - popupContentSize.height
        val y = if (above >= 0) above else anchorBounds.bottom + gap
        return IntOffset(
            x.coerceIn(0, (windowSize.width - popupContentSize.width).coerceAtLeast(0)),
            y.coerceIn(0, (windowSize.height - popupContentSize.height).coerceAtLeast(0)),
        )
    }
}
