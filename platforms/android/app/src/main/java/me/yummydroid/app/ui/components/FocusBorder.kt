package me.yummydroid.app.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.changedToDownIgnoreConsumed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalInputModeManager
import kotlinx.coroutines.delay
import me.yummydroid.app.ui.LocalAppNavigationController
import me.yummydroid.app.ui.UiControlOperation
import me.yummydroid.app.ui.navigationFocusTarget

// TouchFocus
private const val TOUCH_FOCUS_CLEAR_DELAY_MS = 80L

@Composable
private fun rememberTouchFocusClearer(): () -> Unit {
    val focusManager = LocalFocusManager.current
    val inputModeManager = LocalInputModeManager.current
    val scope = rememberCoroutineScope()
    val uiControls = LocalAppNavigationController.current
    val controlOwner = remember { Any() }
    return remember(focusManager, inputModeManager, scope, uiControls, controlOwner) {
        {
            uiControls.recordPointerInput()
            inputModeManager.requestInputMode(InputMode.Touch)
            // TV windows can remain in keyboard mode after a pointer press. Clearing
            // focus there gives it to the first visible control and scrolls the list.
            if (inputModeManager.inputMode == InputMode.Touch) {
                focusManager.clearFocus(force = true)
            }
            uiControls.launch(scope, controlOwner, UiControlOperation.InputModeLatest) {
                delay(TOUCH_FOCUS_CLEAR_DELAY_MS)
                if (inputModeManager.inputMode == InputMode.Touch) {
                    focusManager.clearFocus(force = true)
                }
            }
        }
    }
}

fun Modifier.clearFocusAfterTouch(navigable: Boolean = true): Modifier = composed {
    val clearFocusAfterTouch = rememberTouchFocusClearer()
    navigationFocusTarget(enabled = navigable).pointerInput(Unit) {
        awaitPointerEventScope {
            while (true) {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                if (event.changes.any { change -> change.changedToDownIgnoreConsumed() }) {
                    clearFocusAfterTouch()
                }
            }
        }
    }
}
