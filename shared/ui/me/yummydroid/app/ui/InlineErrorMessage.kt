package me.yummydroid.app.ui

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import me.yummydroid.app.R
import me.yummydroid.app.ui.theme.YummyRadii
import me.yummydroid.app.ui.theme.YummySpacing

@Composable
internal fun InlineErrorMessage(message: String, modifier: Modifier = Modifier) {
    if (message.isBlank()) return
    Surface(
        modifier = modifier.fillMaxWidth(),
        color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.34f),
        contentColor = MaterialTheme.colorScheme.onErrorContainer,
        shape = YummyRadii.smallShape,
    ) {
        Text(
            text = readableLoadError(message),
            modifier = Modifier.padding(YummySpacing.sm),
            style = MaterialTheme.typography.bodySmall,
        )
    }
}

@Composable
internal fun readableLoadError(message: String): String =
    if (isConnectionLoadError(message)) uiText(R.string.ux_connection_error) else message
