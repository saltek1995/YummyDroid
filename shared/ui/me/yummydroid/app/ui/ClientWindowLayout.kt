package me.yummydroid.app.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import me.yummydroid.app.data.InterfaceMode

internal val LocalInterfaceMode = staticCompositionLocalOf { InterfaceMode.Automatic }

internal data class WindowHints(
    val size: DpSize,
    val hardwareKeyboard: Boolean,
    val touchscreen: Boolean = false,
    val television: Boolean = false,
)

internal class ClientWindowLayout(hints: WindowHints, mode: InterfaceMode, input: InputMode) {
    val hardwareKeyboard = hints.hardwareKeyboard
    val television = mode == InterfaceMode.Television || mode == InterfaceMode.Automatic && hints.television

    // Rotation and keyboard focus must preserve the saved arrangement on touch devices.
    // In a resizable pointer window, a short height alone needn't force a narrow layout.
    val phone = when (mode) {
        InterfaceMode.Phone -> true
        InterfaceMode.Television -> false
        InterfaceMode.Automatic -> !television &&
            (hints.size.width < 600.dp || hints.touchscreen && hints.size.height < 600.dp)
    }

    val touchTargets = phone || !television && hints.touchscreen && input == InputMode.Touch
}

@Composable
internal fun currentWindowLayout(mode: InterfaceMode = LocalInterfaceMode.current) =
    ClientWindowLayout(platformWindowHints(), mode, LocalInputModeManager.current.inputMode)

@Composable
internal fun usePhoneLayout(mode: InterfaceMode = LocalInterfaceMode.current): Boolean =
    currentWindowLayout(mode).phone

@Composable
internal fun isTelevisionWindow(): Boolean = currentWindowLayout().television

internal fun useShelfTopTabs(width: Dp, height: Dp, mode: InterfaceMode = InterfaceMode.Automatic) =
    mode != InterfaceMode.Phone && preferShelfTopTabs(width, height, wide = mode == InterfaceMode.Television)
