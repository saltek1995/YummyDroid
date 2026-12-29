package me.yummydroid.app.ui

import android.content.res.Configuration
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalConfiguration

internal fun televisionUiMode(uiMode: Int): Boolean =
    uiMode and Configuration.UI_MODE_TYPE_MASK == Configuration.UI_MODE_TYPE_TELEVISION

@Composable
internal fun platformWindowHints(): WindowHints {
    val config = LocalConfiguration.current
    return WindowHints(
        size = currentResponsiveWindowSizeDp(),
        hardwareKeyboard = config.keyboard == Configuration.KEYBOARD_QWERTY,
        touchscreen = config.touchscreen == Configuration.TOUCHSCREEN_FINGER,
        television = televisionUiMode(config.uiMode),
    )
}
