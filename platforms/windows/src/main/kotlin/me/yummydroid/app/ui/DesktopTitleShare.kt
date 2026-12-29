package me.yummydroid.app.ui

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import java.awt.Toolkit
import java.awt.datatransfer.StringSelection
import me.yummydroid.app.R
import me.yummydroid.app.animePageLink
import me.yummydroid.app.ui.theme.YummySpacing

@Composable
internal fun DesktopTitleShare(
    animeId: Long,
    title: String,
    onDismiss: () -> Unit,
    copy: (String) -> Unit = { link ->
        Toolkit.getDefaultToolkit().systemClipboard.setContents(StringSelection(link), null)
    },
) {
    val link = remember(animeId) { animePageLink(animeId) }
    val matrix = remember(link) { pairingQr(link) }
    var copied by remember(link) { mutableStateOf<Boolean?>(null) }
    DesktopDialog(uiText(R.string.ui_share_anime_link), onDismiss, maxPanelWidth = 480.dp) {
        Row(
            Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(YummySpacing.md),
        ) {
            PairingCode(matrix, Modifier.fillMaxWidth(0.34f).aspectRatio(1f),
                description = uiText(R.string.desktop_share_qr_description))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(YummySpacing.sm)) {
                Text(title, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(link, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                DialogMenuRow(
                    if (copied == true) Icons.Default.Check else Icons.Default.ContentCopy,
                    if (copied == true) uiText(R.string.desktop_share_link_copied) else uiText(R.string.desktop_share_copy_link),
                    preferred = true,
                    subtitle = if (copied == false) uiText(R.string.desktop_share_clipboard_unavailable) else null,
                ) {
                    copied = runCatching { copy(link) }.isSuccess
                }
            }
        }
    }
}
