package me.yummydroid.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import me.yummydroid.app.R
import me.yummydroid.app.ui.theme.YummySpacing

internal class ClientDownloadTask(
    val title: String,
    val caption: String,
    val state: DownloadQueueState,
    val status: String,
    val transfer: DownloadTransferStatus?,
    val onPause: () -> Unit,
    val onResume: () -> Unit,
    val onCancel: () -> Unit,
    val onOpen: (() -> Unit)? = null,
    val modifier: Modifier = Modifier,
    val actionModifier: Modifier = Modifier,
    val firstActionModifier: Modifier = Modifier,
    val message: String? = null,
    val messageLines: Int = Int.MAX_VALUE,
    val managesPartialFile: Boolean = false,
    val restartRequired: Boolean = false,
)

@Composable
internal fun DownloadQueueRow(task: ClientDownloadTask) {
    DownloadSurface(task.modifier, task.onOpen) {
        DownloadQueueContent(task)
    }
}

@Composable
private fun DownloadQueueContent(task: ClientDownloadTask) {
    val action = task.state.primaryAction
    BoxWithConstraints(Modifier.fillMaxWidth().padding(YummySpacing.md)) {
        val hasActions = action != null
        val scale = LocalDensity.current.fontScale.coerceAtLeast(1f)
        val wide = maxWidth >= if (hasActions) ToolbarTarget * 2 + 432.dp * scale else 248.dp * scale
        Column(verticalArrangement = Arrangement.spacedBy(YummySpacing.sm)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(if (wide) YummySpacing.lg else YummySpacing.sm),
                verticalAlignment = if (hasActions) Alignment.CenterVertically else Alignment.Top,
            ) {
                DownloadQueueTitle(task, Modifier.weight(1f))
                if (wide) Column(Modifier.weight(1f)) { DownloadQueueTransfer(task) }
                if (action != null) DownloadQueueButtons(task, action)
            }
            if (!wide) DownloadQueueTransfer(task)
        }
    }
}

@Composable
private fun DownloadQueueTitle(task: ClientDownloadTask, modifier: Modifier) {
    val title = task.title.ifBlank { task.caption }
    val subtitle = if (task.title.isBlank()) "" else task.caption
    Column(modifier, verticalArrangement = Arrangement.spacedBy(YummySpacing.xxs)) {
        Text(
            title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold,
            maxLines = 2, overflow = TextOverflow.Ellipsis,
        )
        if (subtitle.isNotBlank()) {
            Text(
                subtitle, style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2, overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun DownloadQueueButtons(
    task: ClientDownloadTask,
    action: DownloadQueueAction,
) {
    val file = task.managesPartialFile
    Row(task.actionModifier) {
        ToolbarButton(
            icon = when (action) {
                DownloadQueueAction.Pause -> Icons.Default.Pause
                DownloadQueueAction.Resume -> Icons.Default.PlayArrow
                DownloadQueueAction.Retry -> Icons.Default.Refresh
            },
            label = uiText(when (action) {
                DownloadQueueAction.Pause -> if (file) R.string.client_downloads_pause else R.string.ui_pause
                DownloadQueueAction.Resume -> if (file) R.string.client_downloads_resume else R.string.ui_resume_download
                DownloadQueueAction.Retry -> if (file) R.string.client_downloads_retry else R.string.ui_retry
            }),
            modifier = task.firstActionModifier.width(ToolbarTarget),
            onClick = if (action == DownloadQueueAction.Pause) task.onPause else task.onResume,
        )
        val cancel = if (file && !task.state.isActive) R.string.client_downloads_remove else R.string.ui_cancel_download
        ToolbarButton(Icons.Default.Close, uiText(cancel), Modifier.width(ToolbarTarget), onClick = task.onCancel)
    }
}

@Composable
private fun ClientDownloadTask.sizeText(): String? {
    if (restartRequired) return uiText(R.string.client_downloads_restart)
    val progress = transfer ?: return null
    val downloaded = progress.downloadedBytes?.let { localizedByteSize(it) } ?: return null
    val total = progress.totalBytes?.let { localizedByteSize(it) }
    return when {
        managesPartialFile && total != null -> uiText(R.string.client_downloads_progress, downloaded, total)
        managesPartialFile && !state.isActive -> uiText(R.string.client_downloads_saved, downloaded)
        managesPartialFile -> downloaded
        total == null -> downloaded.replace(' ', '\u00a0')
        else -> "${downloaded.replace(' ', '\u00a0')} / ${total.replace(' ', '\u00a0')}"
    }
}

@Composable
private fun DownloadQueueTransfer(task: ClientDownloadTask) {
    val state = task.state
    val percent = task.transfer?.percent
    val colors = MaterialTheme.colorScheme
    val color = when (state) {
        DownloadQueueState.Failed -> colors.error
        DownloadQueueState.Running, DownloadQueueState.Completed -> colors.primary
        else -> colors.onSurfaceVariant
    }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(YummySpacing.xs)) {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(YummySpacing.sm),
        ) {
            Text(
                task.status, modifier = Modifier.weight(1f), style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold, color = color,
            )
            if (percent != null) {
                Text(
                    "$percent%", style = MaterialTheme.typography.labelLarge.copy(fontFeatureSettings = "tnum"),
                    fontWeight = FontWeight.Bold, color = color,
                )
            }
        }
        val track = Modifier.fillMaxWidth().height(5.dp)
        val trackColor = colors.onSurface.copy(alpha = 0.15f)
        if (percent != null) {
            // The adjacent label already exposes the percentage to accessibility services.
            LinearProgressIndicator(
                progress = { percent / 100f }, modifier = track.clearAndSetSemantics {},
                color = color, trackColor = trackColor, gapSize = 0.dp, drawStopIndicator = {},
            )
        } else if (state == DownloadQueueState.Running) {
            LinearProgressIndicator(modifier = track, color = color, trackColor = trackColor)
        }
        DownloadQueueMeasurements(task)
        if (task.message != null) {
            Text(
                task.message, style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant,
                maxLines = task.messageLines, overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun DownloadQueueMeasurements(task: ClientDownloadTask) {
    val size = task.sizeText()
    val speed = task.transfer?.bytesPerSecond?.let {
        "${localizedByteSize(it)}/\u2060${uiText(R.string.ui_s)}".replace(' ', '\u00a0')
    }
    val colors = MaterialTheme.colorScheme
    if (size != null || speed != null) {
        FlowRow(
            Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
            verticalArrangement = Arrangement.spacedBy(YummySpacing.xxs),
        ) {
            if (size != null) {
                Text(
                    size, modifier = Modifier.padding(end = if (speed == null) 0.dp else YummySpacing.sm),
                    style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant,
                )
            }
            if (speed != null) Text(speed, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
        }
    }
}
