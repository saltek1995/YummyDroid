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
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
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
    val copyFocus = remember { FocusRequester() }
    DesktopDialog(uiText(R.string.ui_share_anime_link), onDismiss, maxPanelWidth = 480.dp) {
        Row(
            Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(YummySpacing.md),
        ) {
            PairingCode(matrix, Modifier.fillMaxWidth(0.34f).aspectRatio(1f),
                description = uiText(R.string.desktop_share_qr_description))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(YummySpacing.sm)) {
                // A clipboard error must appear even if the viewer just scrolled to the end of a long title.
                key(link, copied == false) {
                    Column(
                        Modifier.weight(1f, fill = false).fillMaxWidth().dialogBodyScroll(copyFocus),
                        verticalArrangement = Arrangement.spacedBy(YummySpacing.sm),
                    ) {
                        if (copied == false) Text(
                            uiText(R.string.desktop_share_clipboard_unavailable),
                            Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error,
                        )
                        Text(title, style = MaterialTheme.typography.titleMedium)
                        Text(link, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                DialogMenuRow(
                    if (copied == true) Icons.Default.Check else Icons.Default.ContentCopy,
                    if (copied == true) uiText(R.string.desktop_share_link_copied) else uiText(R.string.desktop_share_copy_link),
                    modifier = Modifier.focusRequester(copyFocus),
                    preferred = true,
                ) {
                    copied = runCatching { copy(link) }.isSuccess
                }
            }
        }
    }
}
