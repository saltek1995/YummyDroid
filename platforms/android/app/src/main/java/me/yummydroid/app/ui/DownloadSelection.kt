package me.yummydroid.app.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import me.yummydroid.app.LoadState
import me.yummydroid.app.data.OfflineAnimeEntry
import me.yummydroid.app.data.canExportOfflineVideo
import me.yummydroid.app.exportDocumentName

// OfflineDownloadsDialogs
@Composable
internal fun LoadState<List<OfflineAnimeEntry>>.offlineSummary(): String {
    return when (this) {
        LoadState.Loading -> uiText(UiStringKey.Loading)
        is LoadState.Error -> uiText(UiStringKey.Error)
        is LoadState.Ready -> {
            val videos = data.sumOf { it.downloadedVideos.size }
            val bytes = data.sumOf { it.totalBytes }
            if (videos == 0) uiText(UiStringKey.Empty) else "$videos ${localizedEpisodesWord(videos)} \u2022 ${localizedByteSize(bytes)}"
        }
    }
}

@Composable
internal fun OfflineDownloadsDialog(
    entriesState: LoadState<List<OfflineAnimeEntry>>,
    onDeleteVideo: (Long, Long, String?) -> Unit,
    onDeleteAnime: (Long) -> Unit,
    onRetry: () -> Unit,
    onDismiss: () -> Unit,
) = OfflineExportHost { onExport ->
    val titles = remember(entriesState) {
        when (entriesState) {
            is LoadState.Ready -> LoadState.Ready(entriesState.data.map { it.savedTitle })
            is LoadState.Error -> entriesState
            LoadState.Loading -> LoadState.Loading
        }
    }
    ClientDownloadStorage(
        titles, onRetry, onDismiss,
        onDelete = { entry, item ->
            if (item == null) onDeleteAnime(entry.anime.id)
            else onDeleteVideo(entry.anime.id, item.variant.id, item.file.playbackUrl)
        },
        export = { entry, item, title ->
            if (item.file.canExportOfflineVideo()) ({
                onExport(OfflineExportChoice(
                    entry.anime.id, item.file.playbackUrl, item.file.bytes, exportDocumentName(entry.anime.title, title),
                ))
            }) else null
        },
    )
}
