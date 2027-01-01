package me.yummydroid.app.ui

import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.focusable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalInputModeManager

internal fun Modifier.navigationEntryFocus(
    preferred: Boolean, key: Any? = Unit, fallbackIfClipped: FocusRequester? = null,
): Modifier = composed {
    val device = LocalClientInput.current
    val mode = LocalInputModeManager.current
    val requester = remember { FocusRequester() }
    var placed by remember { mutableStateOf<LayoutCoordinates?>(null) }
    var entered by remember(preferred, key) { mutableStateOf(false) }
    fun allowEntry() = device.mouse || device.showsFocus(mode.inputMode)
    if (preferred && LocalUiControlEffectsEnabled.current && allowEntry()) {
        device.restoreFocus(key) {
            // A retained title must not take focus back from the row that opened its child.
            if (device.mouse && entered) return@restoreFocus
            entered = true
            restoreBrowseFocusAfterLayout(attempts = 8, active = ::allowEntry) {
                requester.entryTarget(placed, fallbackIfClipped).requestFocusSafely()
            }
        }
    }
    val entry = focusRequester(requester)
    if (fallbackIfClipped == null) entry else entry.onGloballyPositioned { placed = it }
}

// In short windows, leave the title visible instead of scrolling to Play.
private fun FocusRequester.entryTarget(placed: LayoutCoordinates?, fallbackIfClipped: FocusRequester?): FocusRequester {
    if (fallbackIfClipped == null || placed == null || !placed.isAttached) return this
    return if (placed.boundsInWindow().height + 1f < placed.size.height) fallbackIfClipped else this
}

internal fun Modifier.dialogNavigation(onDismiss: () -> Unit): Modifier {
    val input = bindDialogInput(onDismiss).articlePaging()
    return if (DialogNeedsKeyTarget) input.dialogKeyboardFocus() else input
}

// Hosts that deliver keys through Compose need a target even for read-only or loading content.
private fun Modifier.dialogKeyboardFocus(): Modifier = composed {
    val entry = remember { FocusRequester() }
    val fallback = remember { FocusRequester() }
    var hasFocus by remember { mutableStateOf(false) }
    var childFocused by remember { mutableStateOf(false) }
    LaunchedEffect(hasFocus) {
        if (!hasFocus) {
            // Give an explicit entry or a replacement for a removed control the first frame.
            withFrameNanos { }
            if (!hasFocus && !entry.requestFocus()) fallback.requestFocus()
        }
    }
    focusRequester(fallback)
        .onFocusChanged {
            hasFocus = it.hasFocus
            childFocused = it.hasFocus && !it.isFocused
        }
        .focusProperties { canFocus = !childFocused }
        .focusable()
        .focusRequester(entry)
        .focusGroup()
}
