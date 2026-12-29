package me.yummydroid.app.ui

import androidx.compose.runtime.Composable

@Composable
internal fun platformWindowHints() = WindowHints(
    size = currentWindowSizeDp(),
    hardwareKeyboard = true,
)
