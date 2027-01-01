package me.yummydroid.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CalendarMonth
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import me.yummydroid.app.ui.theme.YummySpacing

@Composable
internal fun EpisodeListLoading() {
    Box(Modifier.fillMaxWidth().heightIn(min = 80.dp), contentAlignment = Alignment.Center) {
        LoadingIndicator(Modifier.size(32.dp))
    }
}

@Composable
internal fun EpisodeScheduleStatus(
    message: String?,
    hasSchedule: Boolean,
    hasHistory: Boolean,
    refreshLabel: String,
    onRefresh: (() -> Unit)?,
) {
    if (message == null) {
        EpisodeListLoading()
        return
    }
    if (!hasSchedule && !hasHistory) {
        EpisodeListMessage(Icons.Default.CalendarMonth, message) {
            if (onRefresh != null) DialogActionButton(refreshLabel, onRefresh, primary = true)
        }
        return
    }
    EpisodeScheduleSummary(message, hasSchedule, refreshLabel, onRefresh)
}

@Composable
private fun EpisodeScheduleSummary(
    message: String,
    hasSchedule: Boolean,
    refreshLabel: String,
    onRefresh: (() -> Unit)?,
) {
    val colors = MaterialTheme.colorScheme
    Row(
        Modifier.fillMaxWidth().padding(start = YummySpacing.xs),
        horizontalArrangement = Arrangement.spacedBy(YummySpacing.sm),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            if (hasSchedule) Icons.Default.Schedule else Icons.Default.CalendarMonth,
            null, Modifier.size(19.dp), tint = colors.primary,
        )
        Text(
            message, Modifier.weight(1f).padding(vertical = YummySpacing.xs),
            style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant,
        )
        if (onRefresh != null) DialogHeaderAction(Icons.Default.Refresh, refreshLabel, onRefresh)
    }
}

@Composable
internal fun EpisodeListMessage(
    icon: ImageVector,
    message: String,
    detail: String? = null,
    action: @Composable () -> Unit = {},
) {
    val colors = MaterialTheme.colorScheme
    Column(
        Modifier.fillMaxWidth().padding(horizontal = YummySpacing.sm, vertical = YummySpacing.md),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(YummySpacing.sm),
    ) {
        Icon(
            icon, null, Modifier.size(44.dp).background(colors.primary.copy(alpha = 0.1f), CircleShape)
                .padding(10.dp),
            tint = colors.primary,
        )
        Text(
            message, Modifier.widthIn(max = 360.dp), color = colors.onSurface,
            style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center,
        )
        if (detail != null) Text(
            detail, Modifier.widthIn(max = 360.dp), color = colors.onSurfaceVariant,
            style = MaterialTheme.typography.bodySmall, textAlign = TextAlign.Center,
        )
        action()
    }
}
