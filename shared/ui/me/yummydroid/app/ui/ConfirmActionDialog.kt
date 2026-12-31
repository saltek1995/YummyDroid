package me.yummydroid.app.ui

import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.unit.dp
import me.yummydroid.app.R

@Composable
internal fun ConfirmActionDialog(
    title: String, message: String, confirmText: String, dismiss: () -> Unit, confirm: () -> Unit,
) {
    val cancel = remember { FocusRequester() }
    ShelfDialog(
        maxPanelWidth = 460.dp,
        scrollBody = true,
        messageReturnFocus = cancel,
        paneTitle = title,
        text = { Text(if (title.endsWith("?")) "$title $message" else message) },
        onDismissRequest = dismiss,
        confirmButton = {
            DialogActionGroup {
                DialogActionButton(uiText(R.string.ui_cancel), dismiss, Modifier.focusRequester(cancel), primary = true)
                DialogActionButton(confirmText, { dismiss(); confirm() })
            }
            LaunchedEffect(Unit) { cancel.requestFocusSafely() }
        },
    )
}
