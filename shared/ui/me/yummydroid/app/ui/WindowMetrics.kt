package me.yummydroid.app.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp

@Composable
internal fun currentWindowSizeDp(): DpSize {
    val containerSize = LocalWindowInfo.current.containerSize
    return with(LocalDensity.current) {
        DpSize(containerSize.width.toDp(), containerSize.height.toDp())
    }
}

// Use the short edge so rotation preserves the diameter. Leave room inside a 48 dp action.
internal fun loadingIndicatorDiameter(window: DpSize): Dp =
    (minOf(window.width, window.height) * 0.07f).coerceIn(22.dp, 40.dp)
