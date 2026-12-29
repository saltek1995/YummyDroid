package me.yummydroid.app.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.platform.LocalInputModeManager
import me.yummydroid.app.R
import me.yummydroid.app.data.InterfaceMode

@Composable
internal fun InterfaceMode.localizedTitle() = uiText(
    when (this) {
        InterfaceMode.Automatic -> R.string.interface_mode_auto
        InterfaceMode.Phone -> R.string.interface_mode_phone
        InterfaceMode.Television -> R.string.interface_mode_tv
    },
)

internal val InterfaceMode.initialInputMode: InputMode?
    get() = when (this) {
        InterfaceMode.Automatic -> null
        InterfaceMode.Phone -> InputMode.Touch
        InterfaceMode.Television -> InputMode.Keyboard
    }

// Set the initial focus policy once. Touch and remote events can still take over at any time.
@Composable
internal fun InitialInterfaceInputMode(mode: InterfaceMode) {
    val initial = mode.initialInputMode ?: return
    val manager = LocalInputModeManager.current
    LaunchedEffect(manager, initial) { manager.requestInputMode(initial) }
}
