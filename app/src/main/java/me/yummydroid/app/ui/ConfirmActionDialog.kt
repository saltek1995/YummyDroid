package me.yummydroid.app.ui

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.unit.dp

@Composable
internal fun ConfirmActionDialog(
    title: String, message: String, confirmText: String, dismiss: () -> Unit, confirm: () -> Unit,
) {
    val cancel = remember { FocusRequester() }
    ShelfDialog(
        icon = Icons.Default.Warning,
        maxPanelWidth = 460.dp,
        scrollBody = true,
        title = { Text(title) },
        text = { Text(message) },
        onDismissRequest = dismiss,
        confirmButton = {
            DialogActionRow {
                DialogActionButton(uiText(UiStringKey.Cancel), dismiss, Modifier.focusRequester(cancel), primary = true)
                DialogActionButton(confirmText, { dismiss(); confirm() })
            }
            LaunchedEffect(Unit) { cancel.requestFocusSafely() }
        },
    )
}
