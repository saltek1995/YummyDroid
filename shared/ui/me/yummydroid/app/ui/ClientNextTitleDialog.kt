package me.yummydroid.app.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.unit.dp
import me.yummydroid.app.NextTitleSuggestion
import me.yummydroid.app.R

@Composable
internal fun PlayerNextTitleDialog(suggestion: NextTitleSuggestion, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    val watchFocus = remember { FocusRequester() }
    ShelfDialog(
        maxPanelWidth = 440.dp,
        scrollBody = true,
        messageReturnFocus = watchFocus,
        onDismissRequest = onDismiss,
        paneTitle = uiText(R.string.ui_next_title_prompt),
        text = { Text(suggestion.title, style = MaterialTheme.typography.titleMedium) },
        confirmButton = {
            DialogActionButton(
                uiText(R.string.ui_next_title_watch),
                primary = true,
                modifier = Modifier.focusRequester(watchFocus)
                    .navigationEntryFocus(preferred = true, key = suggestion.requestId),
                onClick = onConfirm,
            )
        },
        dismissButton = { DialogActionButton(uiText(R.string.ui_next_title_later), onClick = onDismiss) },
    )
}
