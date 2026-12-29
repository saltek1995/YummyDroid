package me.yummydroid.app.ui

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import me.yummydroid.app.HomeContinueStorage
import me.yummydroid.app.data.PlaybackProgress

@Composable
internal fun HomeShelfHeader(
    progress: PlaybackProgress,
    compact: Boolean,
    entryFocus: FocusRequester,
    onExitUp: () -> Boolean,
    onExitDown: () -> Boolean,
    onOpen: () -> Unit,
) {
    val storage = rememberResumeVisibility()
    FeaturedTitle(
        progress = progress,
        compact = compact,
        modifier = Modifier.fillMaxWidth().focusRequester(entryFocus).shelfKeys(onExitUp, onExitDown),
        visibility = storage, beforeHide = { onExitDown() },
        onOpen = onOpen,
    )
}

private fun Modifier.shelfKeys(up: () -> Boolean, down: () -> Boolean): Modifier =
    browseTopBarExitDown(down).navigationKeyPolicy { event ->
        event.type == KeyEventType.KeyDown && event.key == Key.DirectionUp && up()
    }

@Composable
internal fun rememberResumeVisibility(): HomeContinueStorage {
    val context = LocalContext.current.applicationContext
    return remember(context) { HomeContinueStorage(context) }
}
