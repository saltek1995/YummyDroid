package me.yummydroid.app.ui

import android.app.ActivityManager
import android.content.res.Configuration
import android.view.InputDevice
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalWindowInfo
import me.yummydroid.app.isTelevisionDevice
import me.yummydroid.app.ui.components.clearFocusAfterTouch

private fun ActivityManager?.hasLimitedMemory(): Boolean =
    this == null || isLowRamDevice || memoryClass <= 128

private fun InputDevice?.isPhysicalKeyboard(): Boolean =
    this != null && !isVirtual && keyboardType == InputDevice.KEYBOARD_TYPE_ALPHABETIC

@Composable
internal fun rememberClientInput(): ClientInput {
    val context = LocalContext.current
    val mode = LocalConfiguration.current.uiMode
    return remember(context, mode) {
        val memory = context.getSystemService(ActivityManager::class.java)
        ClientInput(
            remote = mode and Configuration.UI_MODE_TYPE_MASK == Configuration.UI_MODE_TYPE_TELEVISION ||
                context.isTelevisionDevice(),
            lowMemory = memory.hasLimitedMemory(),
            keyboardEvent = { event -> event.nativeKeyEvent.device.isPhysicalKeyboard() },
            windowOwnsInput = {
                LocalWindowInfo.current.isWindowFocused &&
                    LocalAppNavigationController.current.ownsFocus(LocalView.current)
            },
            restoreFocus = { key, action ->
                UiControlEffect(key, operation = UiControlOperation.RestoreFocus, block = action)
            },
            relocateFocus = { action ->
                UiControlEffect(operation = UiControlOperation.RelocationLatest, block = action)
            },
            bindTouchFocus = { navigable -> clearFocusAfterTouch(navigable) },
        )
    }
}
