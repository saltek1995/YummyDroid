package me.yummydroid.app.ui

import me.yummydroid.app.R

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed as lazyItemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.FileUpload
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.runtime.key
import java.net.URI
import java.util.Locale
import me.yummydroid.app.LoadState
import me.yummydroid.app.data.OfflineTitle
import me.yummydroid.app.data.storageEpisodeSortKey
import me.yummydroid.app.data.OfflineVideoFile
import me.yummydroid.app.data.VideoVariant
import me.yummydroid.app.data.cleanVideoSourceLabel
import me.yummydroid.app.data.matchingVoiceTitle
import me.yummydroid.app.data.qualityHeight
import me.yummydroid.app.data.uniquePlayableOfflineFiles

// OfflineDeleteSelection
internal data class OfflineDeleteFile(
    val variant: VideoVariant,
    val file: OfflineVideoFile,
)

internal fun List<VideoVariant>.offlineDeleteFiles(): List<OfflineDeleteFile> {
    return flatMap { variant ->
        variant.offlineFiles
            .uniquePlayableOfflineFiles()
            .map { OfflineDeleteFile(variant, it) }
    }
        .distinctBy { it.file.playbackUrl }
        .sortedWith(
            compareBy<OfflineDeleteFile> { it.variant.storageEpisodeSortKey() }
                .thenBy { it.displayVoiceTitle().lowercase(Locale.ROOT) }
                .thenByDescending { it.file.qualityHeight() }
                .thenBy { it.file.bytes },
        )
}

internal fun OfflineDeleteFile.displayVoiceTitle(): String {
    return file.voiceTitle
        .ifBlank { file.voiceTitleFromDownloadPath() }
        .ifBlank { variant.matchingVoiceTitle }
        .ifBlank { file.player.cleanVideoSourceLabel() }
        .ifBlank { variant.player.cleanVideoSourceLabel() }
        .orEmpty()
}

internal fun OfflineVideoFile.qualityDisplayTitle(): String {
    return qualityTitle
        .replace('_', ' ')
        .takeIf { it.isNotBlank() }
        ?: "Local"
}

internal fun OfflineVideoFile.voiceTitleFromDownloadPath(): String {
    val path = runCatching { URI(playbackUrl).path }.getOrNull() ?: return ""
    val parts = path.split('/').filter { it.isNotBlank() }
    val rootIndex = parts.indexOfLast { it.equals("YummyDroid", ignoreCase = true) }
    if (rootIndex < 0 || rootIndex + 2 >= parts.lastIndex) return ""
    return parts[rootIndex + 2]
        .replace('_', ' ')
        .takeIf { it.isNotBlank() && !it.equals("auto", ignoreCase = true) }
        .orEmpty()
}

@Composable
internal fun ClientDownloadStorage(
    entriesState: LoadState<List<OfflineTitle>>,
    onRetry: () -> Unit,
    onDismiss: () -> Unit,
    onDelete: (OfflineTitle, OfflineDeleteFile?) -> Unit,
    export: ((OfflineTitle, OfflineDeleteFile, String) -> (() -> Unit)?)? = null,
) {
    ShelfDialog(
        maxPanelWidth = 760.dp,
        onDismissRequest = onDismiss,
        paneTitle = uiText(R.string.ui_downloaded_episodes),
        text = {
            when (entriesState) {
                LoadState.Loading -> Text(uiText(R.string.ui_loading))
                is LoadState.Error -> Text(entriesState.message, color = MaterialTheme.colorScheme.error)
                is LoadState.Ready -> {
                    val entries = entriesState.data
                    if (entries.isEmpty()) {
                        Text(uiText(R.string.ui_no_downloaded_episodes_yet))
                    } else {
                        val scroll = androidx.compose.foundation.lazy.rememberLazyListState()
                        val sections = remember(entries) {
                            entries.map { it to it.downloadedVariants.offlineDeleteFiles() }
                        }
                        LazyColumn(
                            state = scroll,
                            modifier = Modifier.navigationScrollRegion(scroll).fillMaxWidth().heightIn(max = 460.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            sections.forEach { (entry, files) ->
                                item(key = savedTitleKey(entry.anime.id)) {
                                    StorageTitle(entry, files) { onDelete(entry, null) }
                                }
                                lazyItemsIndexed(files, key = { _, row -> "${entry.anime.id}:${row.file.playbackUrl}" }) { _, row ->
                                    val title = listOf(
                                        row.variant.localizedEpisodeTitle(), row.displayVoiceTitle(),
                                        row.file.qualityTitle.replace('_', ' '),
                                    ).filter(String::isNotBlank).joinToString(" • ")
                                    key(row.file) {
                                        OfflineDownloadFileRow(
                                            title = title, size = localizedByteSize(row.file.bytes),
                                            onExport = export?.invoke(entry, row, title),
                                            onDelete = { onDelete(entry, row) },
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = if (entriesState is LoadState.Error) ({
            DialogActionGroup { DialogActionButton(uiText(R.string.ui_retry), onRetry, primary = true) }
        }) else null,
    )
}

@Composable
private fun StorageTitle(entry: OfflineTitle, files: List<OfflineDeleteFile>, onDelete: () -> Unit) {
    val summary = entry.downloadedVideos.episodeAvailabilityText()
    val size = localizedByteSize(entry.totalBytes)
    Row(
        modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                text = entry.anime.title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold,
                maxLines = 2, overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = "$summary • $size",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        var removing by remember(entry) { mutableStateOf(false) }
        if (removing) ConfirmActionDialog(
            uiText(R.string.ux_delete_anime),
            uiText(R.string.ux_delete_anime_body, entry.anime.title, summary, size) +
                files.map { it.displayVoiceTitle() }.filter(String::isNotBlank).distinct()
                    .joinToString(", ").takeIf(String::isNotBlank)?.let { "\n" + uiText(R.string.ux_voice, it) }.orEmpty(),
            uiText(R.string.ui_delete), { removing = false }, onDelete,
        )
        DialogHeaderAction(Icons.Default.Delete, uiText(R.string.ui_delete_anime), { removing = true })
    }
}

@Composable
private fun OfflineDownloadFileRow(
    title: String,
    size: String,
    onExport: (() -> Unit)? = null,
    onDelete: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.Top,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            if (size.isNotBlank()) {
                Text(
                    text = size,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        if (onExport != null) {
            DialogHeaderAction(Icons.Default.FileUpload, uiText(R.string.export_video_row, title), onExport)
        }
        var removing by remember(title, size) { mutableStateOf(false) }
        if (removing) ConfirmActionDialog(
            uiText(R.string.ux_delete_episode),
            uiText(R.string.ux_delete_episode_body, listOf(title, size).filter(String::isNotBlank).joinToString(" · ")),
            uiText(R.string.ui_delete), { removing = false }, onDelete,
        )
        DialogHeaderAction(Icons.Default.Close, uiText(R.string.ui_delete_episode), { removing = true })
    }
}
