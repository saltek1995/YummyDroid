package me.yummydroid.app.ui

import androidx.compose.runtime.*

@Composable
internal fun EpisodeControlEffect(
    vararg keys: Any?,
    @Suppress("UNUSED_PARAMETER") pageTransition: Boolean = false,
    enabled: Boolean,
    block: suspend () -> Unit,
) {
    val latest by rememberUpdatedState(block)
    if (enabled && LocalUiControlEffectsEnabled.current) LaunchedEffect(*keys) { latest() }
}
