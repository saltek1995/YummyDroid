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

@Composable
internal fun rememberClientInput(): ClientInput {
    val context = LocalContext.current
    val mode = LocalConfiguration.current.uiMode
    return remember(context, mode) {
        val memory = context.getSystemService(ActivityManager::class.java)
        ClientInput(
            remote = mode and Configuration.UI_MODE_TYPE_MASK == Configuration.UI_MODE_TYPE_TELEVISION ||
                context.isTelevisionDevice(),
            lowMemory = memory == null || memory.isLowRamDevice || memory.memoryClass <= 128,
            keyboardEvent = { event ->
                val source = event.nativeKeyEvent.device
                source != null && !source.isVirtual && source.keyboardType == InputDevice.KEYBOARD_TYPE_ALPHABETIC
            },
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
