package me.yummydroid.app.ui

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.NotificationsActive
import androidx.compose.material.icons.filled.NotificationsNone
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import me.yummydroid.app.R
import me.yummydroid.app.data.VideoVariant
import me.yummydroid.app.data.isSameSubscriptionTargetAs
import me.yummydroid.app.data.cleanVideoSourceLabel
import me.yummydroid.app.ui.theme.YummySpacing

@Composable
private fun VideoVariant.subscriptionText(retry: Boolean): PickerText {
    val source = player.cleanVideoSourceLabel().ifBlank {
        if (playerId > 0) uiText(R.string.voice_subscriptions_player, playerId) else player
    }
    return PickerText(
        listOf(subscriptionVoiceTitle, source).filter(String::isNotBlank).joinToString(" · "),
        uiText(when {
            retry && subscribed -> R.string.voice_subscriptions_retry_unsubscribe
            retry -> R.string.voice_subscriptions_retry_subscribe
            subscribed -> R.string.ux_unsubscribe
            else -> R.string.voice_subscriptions_subscribe
        }),
    )
}

@Composable
internal fun VoiceSubscriptionsDialog(
    rows: List<VideoVariant>?,
    onToggle: (VideoVariant) -> Unit,
    onDismiss: () -> Unit,
    pending: VideoVariant? = null,
    failed: VideoVariant? = null,
    onRetryLoad: (() -> Unit)? = null,
) {
    val message = when {
        onRetryLoad != null -> PickerText(uiText(R.string.ui_retry), uiText(R.string.voice_subscriptions_load_failed))
        rows != null && rows.isEmpty() -> PickerText(uiText(R.string.voice_subscriptions_empty))
        else -> null
    }
    val scroll = rememberLazyListState()
    val layout = subscriptionLayout(rows.orEmpty(), scroll, message, pending, failed, onRetryLoad)
    ShelfDialog(
        maxPanelWidth = if (rows == null && message == null) {
            loadingIndicatorDiameter(currentWindowSizeDp()) + YummySpacing.sm * 2
        } else layout.panelWidth,
        onDismissRequest = onDismiss,
        paneTitle = uiText(R.string.title_episode_subscriptions),
        confirmButton = null,
        text = {
            when {
                message != null && onRetryLoad != null -> DialogMenuRow(
                    icon = Icons.Default.Refresh,
                    label = message.label,
                    subtitle = message.subtitle,
                    subtitleMaxLines = Int.MAX_VALUE,
                    preferred = true,
                    onClick = onRetryLoad,
                )
                message != null -> Text(message.label)
                rows == null -> LoadingIndicator()
                else -> ClientList(scroll, indicateOverflow = true, spacing = 0.dp) {
                    itemsIndexed(rows, key = { _, row -> row.subscriptionSourceKey }) { index, row ->
                        SubscriptionRow(row, layout.measured[index], index == 0, pending, failed, onToggle)
                    }
                }
            }
        },
    )
}

@Composable
private fun subscriptionLayout(
    choices: List<VideoVariant>,
    scroll: LazyListState,
    message: PickerText?,
    pending: VideoVariant?,
    failed: VideoVariant?,
    onRetryLoad: (() -> Unit)?,
): PickerLayout {
    val leading = YummySpacing.sm * 2 + 21.dp + YummySpacing.md
    val trailing = if (pending == null) 0.dp else YummySpacing.md + 20.dp
    return pickerLayout(
        maximum = DefaultShelfDialogWidth,
        count = if (message == null) choices.size else 1,
        scroll = scroll,
        rowInsetsAndIcons = if (message != null && onRetryLoad == null) 0.dp else leading + trailing,
    ) { index ->
        message ?: choices[index].let { it.subscriptionText(failed?.isSameSubscriptionTargetAs(it) == true) }
    }
}

@Composable
private fun SubscriptionRow(
    row: VideoVariant,
    measured: PickerText?,
    preferred: Boolean,
    pending: VideoVariant?,
    failed: VideoVariant?,
    onToggle: (VideoVariant) -> Unit,
) {
    val retry = failed?.isSameSubscriptionTargetAs(row) == true
    val saving = pending?.isSameSubscriptionTargetAs(row) == true
    val text = measured ?: row.subscriptionText(retry)
    DialogMenuRow(
        icon = when {
            retry -> Icons.Default.Refresh
            row.subscribed -> Icons.Default.NotificationsActive
            else -> Icons.Default.NotificationsNone
        },
        label = text.label,
        subtitle = text.subtitle,
        subtitleMaxLines = Int.MAX_VALUE,
        preferred = preferred,
        enabled = pending == null || saving,
        loading = saving,
        modifier = Modifier.semantics { selected = row.subscribed },
        onClick = { if (pending == null) onToggle(row) },
    )
}
