package me.yummydroid.app.ui

import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.input.pointer.*
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.key.*

internal class ClientInput(
    val mouse: Boolean = false,
    val remote: Boolean = false,
    val lowMemory: Boolean = false,
    val keyboardEvent: (KeyEvent) -> Boolean = { false },
    val scrollbar: (@Composable BoxScope.(LazyListState) -> Unit)? = null,
    val windowOwnsInput: @Composable () -> Boolean = { true },
    val restoreFocus: @Composable (Any?, suspend () -> Unit) -> Unit = { key, action ->
        LaunchedEffect(key) { action() }
    },
    val relocateFocus: @Composable (suspend () -> Unit) -> Unit = { action ->
        LaunchedEffect(Unit) { action() }
    },
    val bindTouchFocus: Modifier.(Boolean) -> Modifier = { this },
) {
    // A window can keep a keyboard target while the user is pointing at something else.
    // Compose can also request keyboard mode programmatically when restoring a route.
    private var navigationKeys by mutableStateOf<Boolean?>(if (mouse) false else null)
    fun showsFocus(mode: InputMode) = navigationKeys ?: (mode == InputMode.Keyboard)
    fun pointerUsed() { navigationKeys = false }
    fun navigationKeyUsed() { navigationKeys = true }
    val touchHold get() = !remote && !mouse
    val keepAdjacentPages get() = remote && !lowMemory
}

private val unboundInput = ClientInput()
internal val LocalClientInput = staticCompositionLocalOf { unboundInput }

@Composable
internal fun showsKeyboardFocus() = LocalClientInput.current.showsFocus(LocalInputModeManager.current.inputMode)

// Observe before children consume events, without taking input from the focused control.
internal fun Modifier.observeNavigationInput(): Modifier = composed {
    val input = LocalClientInput.current
    onPreviewKeyEvent { event ->
        if (event.type == KeyEventType.KeyDown) when (event.key) {
            Key.Tab, Key.DirectionLeft, Key.DirectionRight, Key.DirectionUp, Key.DirectionDown,
            Key.DirectionCenter, Key.Enter, Key.NumPadEnter, Key.MoveHome, Key.MoveEnd,
            Key.PageUp, Key.PageDown -> input.navigationKeyUsed()
        }
        false
    }.pointerInput(input) {
        awaitPointerEventScope {
            var previous: Offset? = null
            while (true) {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                val position = event.changes.firstOrNull()?.position ?: continue
                when (event.type) {
                    PointerEventType.Press, PointerEventType.Scroll -> input.pointerUsed()
                    // Hover events can start a fresh pointer sequence with previousPosition == position.
                    PointerEventType.Move -> if (position != previous) input.pointerUsed()
                    PointerEventType.Enter -> if (previous != null && position != previous) input.pointerUsed()
                }
                previous = position
            }
        }
    }
}

// Either theme can host a standalone screen. Nested themes inherit the existing adapter.
@Composable
internal fun ClientInputProvider(content: @Composable () -> Unit) {
    if (LocalClientInput.current === unboundInput) {
        CompositionLocalProvider(LocalClientInput provides rememberClientInput(), content = content)
    } else content()
}

internal fun FocusRequester.requestFocusSafely(): Boolean =
    try { requestFocus() } catch (_: IllegalStateException) { false }

internal fun Key.isHorizontalNavigationKey(): Boolean = this == Key.DirectionLeft || this == Key.DirectionRight

internal fun KeyEvent.unmodified() = !isAltPressed && !isCtrlPressed && !isMetaPressed && !isShiftPressed

private fun KeyEvent.isSubmitShortcut(device: ClientInput, control: Boolean): Boolean =
    (key == Key.Enter || key == Key.NumPadEnter) && device.keyboardEvent(this) &&
        !isAltPressed && !isShiftPressed && !isMetaPressed && isCtrlPressed == control

// Leave IME and D-pad events to the field. Consume the pair, submit only once.
internal fun Modifier.submitOnEnter(control: Boolean = false, submit: () -> Unit): Modifier = composed {
    val device = LocalClientInput.current
    onPreviewKeyEvent {
        if (!it.isSubmitShortcut(device, control)) return@onPreviewKeyEvent false
        if (it.type == (if (control) KeyEventType.KeyUp else KeyEventType.KeyDown)) submit()
        true
    }
}
