package me.yummydroid.app.ui

import androidx.compose.runtime.Composable

@Composable
internal fun EpisodeControlEffect(
    vararg keys: Any?,
    pageTransition: Boolean = false,
    enabled: Boolean,
    block: suspend () -> Unit,
) = UiControlEffect(
    *keys,
    operation = if (pageTransition) UiControlOperation.PageTransitionLatest else UiControlOperation.RestoreFocus,
    enabled = enabled,
    block = block,
)
