package me.yummydroid.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.unit.dp
import me.yummydroid.app.AccountEditState
import me.yummydroid.app.R

internal val LocalAccountEdits = compositionLocalOf { AccountEditState() }
internal val LocalRetryAccountEdits = compositionLocalOf<() -> Unit> { {} }

@Composable
internal fun AccountEditNotice(animeId: Long? = null, offline: Boolean = false) {
    val edits = LocalAccountEdits.current
    if (edits.pending.isEmpty() && !edits.failed) return
    if (animeId != null && edits.pending.none { it.animeId == animeId }) return
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        val message = when {
            edits.failed -> uiText(R.string.account_sync_failed)
            edits.syncing -> uiText(R.string.account_sync_active)
            else -> uiText(R.string.account_sync_saved, edits.pending.size)
        }
        Text(message, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (edits.canRetry && !offline) {
            DialogActionButton(uiText(R.string.account_sync_retry), LocalRetryAccountEdits.current, compact = true)
        }
    }
}
