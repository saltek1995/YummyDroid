package me.yummydroid.app.ui

import androidx.compose.foundation.gestures.ScrollableState
import androidx.compose.ui.Modifier

// Desktop's focus manager scrolls lazy lists as it moves between options.
@Suppress("UNUSED_PARAMETER")
internal fun Modifier.navigationScrollRegion(state: ScrollableState): Modifier = this
