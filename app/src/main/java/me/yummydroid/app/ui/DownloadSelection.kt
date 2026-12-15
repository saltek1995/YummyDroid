package me.yummydroid.app.ui

import me.yummydroid.app.R

import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed as lazyItemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.DownloadDone
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.key
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import me.yummydroid.app.LoadState
import me.yummydroid.app.data.OfflineAnimeEntry
import me.yummydroid.app.data.OfflineVideoFile
import me.yummydroid.app.data.PreferredQuality
import me.yummydroid.app.data.VideoVariant
import me.yummydroid.app.data.cleanVideoSourceLabel
import me.yummydroid.app.data.downloadVoiceOptions
import me.yummydroid.app.data.downloadedQualityEpisodeCount
import me.yummydroid.app.data.downloadedVoiceEpisodeCount
import me.yummydroid.app.data.matchingVoiceKey
import me.yummydroid.app.data.matchingVoiceTitle
import me.yummydroid.app.data.qualityHeight
import me.yummydroid.app.data.uniquePlayableOfflineFiles
import me.yummydroid.app.ui.components.focusRing
import me.yummydroid.app.ui.theme.YummyRadii

// DownloadSelectionDialog
@Composable
internal fun DownloadSelectionDialog(
    title: String,
    videos: List<VideoVariant>,
    selectedVideo: VideoVariant?,
    selected: PreferredQuality,
    allEpisodes: Boolean,
    onResolveQualities: suspend (VideoVariant, List<VideoVariant>, Boolean) -> List<PreferredQuality>,
    confirmText: String,
    onConfirm: (VideoVariant, PreferredQuality) -> Unit,
    onDismiss: () -> Unit,
) {
    val voiceOptions = remember(videos, selectedVideo) {
        videos.downloadVoiceOptions(selectedVideo)
    }
    if (voiceOptions.isEmpty()) {
        onDismiss()
        return
    }

    var selectedVoiceKey by remember(voiceOptions, selectedVideo) {
        mutableStateOf(voiceOptions.initialDownloadVoiceKey(selectedVideo))
    }
    var selectedQuality by remember(selected) { mutableStateOf(selected) }
    var showQualityStep by remember { mutableStateOf(false) }
    val selectedVoice = voiceOptions.firstOrNull { it.groupKey == selectedVoiceKey } ?: voiceOptions.first()
    var qualityOptions by remember(selectedVoiceKey, videos, allEpisodes) {
        mutableStateOf<List<PreferredQuality>?>(null)
    }
    var qualityError by remember(selectedVoiceKey, videos, allEpisodes) { mutableStateOf<String?>(null) }
    DownloadQualityResolutionEffect(
        enabled = showQualityStep,
        selectedVoiceKey = selectedVoiceKey,
        selectedVoice = selectedVoice,
        videos = videos,
        allEpisodes = allEpisodes,
        preferredQuality = selected,
        qualityCheckFailedText = uiText(UiStringKey.QualityCheckFailed),
        onResolveQualities = onResolveQualities,
    ) { result ->
        qualityOptions = result?.options
        qualityError = result?.error
        result?.selectedQuality?.let { selectedQuality = it }
    }

    DownloadSelectionDialogShell(
        presentation = DownloadSelectionPresentation(
            title = title,
            showQualityStep = showQualityStep,
            voiceOptions = voiceOptions,
            videos = videos,
            selectedVoiceKey = selectedVoiceKey,
            selectedVoice = selectedVoice,
            qualityOptions = qualityOptions,
            qualityError = qualityError,
            selectedQuality = selectedQuality,
            confirmText = confirmText,
        ),
        callbacks = DownloadSelectionCallbacks(
            onVoiceSelected = { selectedVoiceKey = it },
            onQualitySelected = { selectedQuality = it },
            onBack = { showQualityStep = false },
            onConfirm = { onConfirm(selectedVoice, selectedQuality) },
            onDismiss = onDismiss,
            onNext = { showQualityStep = true },
        ),
    )
}

private data class DownloadSelectionPresentation(
    val title: String,
    val showQualityStep: Boolean,
    val voiceOptions: List<VideoVariant>,
    val videos: List<VideoVariant>,
    val selectedVoiceKey: String,
    val selectedVoice: VideoVariant,
    val qualityOptions: List<PreferredQuality>?,
    val qualityError: String?,
    val selectedQuality: PreferredQuality,
    val confirmText: String,
)

private data class DownloadSelectionCallbacks(
    val onVoiceSelected: (String) -> Unit,
    val onQualitySelected: (PreferredQuality) -> Unit,
    val onBack: () -> Unit,
    val onConfirm: () -> Unit,
    val onDismiss: () -> Unit,
    val onNext: () -> Unit,
)

@Composable
private fun DownloadSelectionDialogShell(
    presentation: DownloadSelectionPresentation,
    callbacks: DownloadSelectionCallbacks,
) {
    ShelfDialog(
        icon = Icons.Default.Download,
        maxPanelWidth = 620.dp,
        onDismissRequest = callbacks.onDismiss,
        title = {
            Text(if (presentation.showQualityStep) uiText(UiStringKey.Quality) else presentation.title)
        },
        text = {
            if (presentation.showQualityStep) {
                DownloadQualityChoices(
                    selectedVoice = presentation.selectedVoice,
                    videos = presentation.videos,
                    options = presentation.qualityOptions,
                    error = presentation.qualityError,
                    selected = presentation.selectedQuality,
                    onSelected = callbacks.onQualitySelected,
                )
            } else {
                DownloadVoiceChoices(
                    options = presentation.voiceOptions,
                    videos = presentation.videos,
                    selectedVoiceKey = presentation.selectedVoiceKey,
                    onSelected = callbacks.onVoiceSelected,
                )
            }
        },
        confirmButton = {
            DownloadSelectionActions(
                showQualityStep = presentation.showQualityStep,
                confirmText = presentation.confirmText,
                canConfirm = presentation.qualityOptions.orEmpty().isNotEmpty(),
                onBack = callbacks.onBack,
                onConfirm = callbacks.onConfirm,
                onDismiss = callbacks.onDismiss,
                onNext = callbacks.onNext,
            )
        },
    )
}

private fun List<VideoVariant>.initialDownloadVoiceKey(selectedVideo: VideoVariant?): String {
    return selectedVideo?.groupKey?.takeIf { groupKey -> any { it.groupKey == groupKey } }
        ?: selectedVideo?.matchingVoiceKey?.let { voiceKey ->
            firstOrNull { it.matchingVoiceKey == voiceKey }?.groupKey
        }
        ?: first().groupKey
}

private data class DownloadQualityResolution(
    val options: List<PreferredQuality>,
    val selectedQuality: PreferredQuality? = null,
    val error: String? = null,
)

@Composable
private fun DownloadQualityResolutionEffect(
    enabled: Boolean,
    selectedVoiceKey: String,
    selectedVoice: VideoVariant,
    videos: List<VideoVariant>,
    allEpisodes: Boolean,
    preferredQuality: PreferredQuality,
    qualityCheckFailedText: String,
    onResolveQualities: suspend (VideoVariant, List<VideoVariant>, Boolean) -> List<PreferredQuality>,
    onResult: (DownloadQualityResolution?) -> Unit,
) {
    LaunchedEffect(enabled, selectedVoiceKey, videos, allEpisodes) {
        if (!enabled) return@LaunchedEffect
        onResult(null)
        val result = runCatching { onResolveQualities(selectedVoice, videos, allEpisodes) }
        currentCoroutineContext().ensureActive()
        result
            .onSuccess { options ->
                onResult(
                    DownloadQualityResolution(
                        options = options,
                        selectedQuality = options.firstOrNull { it == preferredQuality }
                            ?: options.firstOrNull()
                            ?: PreferredQuality.Auto,
                    ),
                )
            }
            .onFailure { throwable ->
                if (throwable is CancellationException) throw throwable
                onResult(
                    DownloadQualityResolution(
                        options = emptyList(),
                        error = throwable.message?.takeIf { it.isNotBlank() } ?: qualityCheckFailedText,
                    ),
                )
            }
    }
}

@Composable
private fun DownloadVoiceChoices(
    options: List<VideoVariant>,
    videos: List<VideoVariant>,
    selectedVoiceKey: String,
    onSelected: (String) -> Unit,
) {
    val navigationScrollState = androidx.compose.foundation.lazy.rememberLazyListState()
    LazyColumn(
        state = navigationScrollState,
        modifier = Modifier.navigationScrollRegion(navigationScrollState)
            .fillMaxWidth()
            .heightIn(max = 420.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        item("voice-hint") {
            Text(
                text = uiText(UiStringKey.ChooseVoice),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        items(options, key = { "voice:${it.groupKey}" }) { option ->
            DialogRadioRow(
                title = option.matchingVoiceTitle,
                subtitle = option.downloadVoiceSubtitle(videos),
                downloadedCount = option.downloadedVoiceEpisodeCount(videos),
                selected = option.groupKey == selectedVoiceKey,
                onClick = { onSelected(option.groupKey) },
            )
        }
    }
}

@Composable
private fun DownloadQualityChoices(
    selectedVoice: VideoVariant,
    videos: List<VideoVariant>,
    options: List<PreferredQuality>?,
    error: String?,
    selected: PreferredQuality,
    onSelected: (PreferredQuality) -> Unit,
) {
    val navigationScrollState = androidx.compose.foundation.lazy.rememberLazyListState()
    LazyColumn(
        state = navigationScrollState,
        modifier = Modifier.navigationScrollRegion(navigationScrollState)
            .fillMaxWidth()
            .heightIn(max = 420.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        item("quality-hint") {
            Text(
                text = selectedVoice.matchingVoiceTitle,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        when {
            options == null -> item("quality-loading") {
                DownloadQualityLoadingRow()
            }
            options.isEmpty() -> item("quality-empty") {
                InlineErrorMessage(
                    message = error ?: uiText(UiStringKey.NoQualitiesAreAvailableForTheSelectedVoice),
                    modifier = Modifier.padding(vertical = 12.dp),
                )
            }
            else -> items(options, key = { "quality:${it.name}" }) { option ->
                DialogRadioRow(
                    title = option.localizedTitle(),
                    downloadedCount = selectedVoice.downloadedQualityEpisodeCount(videos, option),
                    selected = option == selected,
                    onClick = { onSelected(option) },
                )
            }
        }
    }
}

@Composable
private fun DownloadQualityLoadingRow() {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 18.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        CircularProgressIndicator(modifier = Modifier.size(22.dp), strokeWidth = 2.dp)
        Text(
            text = uiText(UiStringKey.SearchingQualityOptions),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun DownloadSelectionActions(
    showQualityStep: Boolean,
    confirmText: String,
    canConfirm: Boolean,
    onBack: () -> Unit,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
    onNext: () -> Unit,
) {
    DialogActionRow {
        if (showQualityStep) {
            DialogActionButton(
                text = uiText(UiStringKey.Back),
                onClick = onBack,
            )
            DialogActionButton(
                text = confirmText,
                primary = true,
                enabled = canConfirm,
                onClick = onConfirm,
            )
        } else {
            DialogActionButton(
                text = uiText(UiStringKey.Cancel),
                onClick = onDismiss,
            )
            DialogActionButton(
                text = uiText(UiStringKey.Next),
                primary = true,
                onClick = onNext,
            )
        }
    }
}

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
            compareBy<OfflineDeleteFile> { it.displayVoiceTitle().lowercase(Locale.ROOT) }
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

internal fun OfflineDeleteFile.cacheRowKey(): String {
    return listOf(
        variant.offlineEpisodeIdentity(),
        displayVoiceTitle().lowercase(Locale.ROOT),
        file.qualityDisplayTitle().lowercase(Locale.ROOT),
    ).joinToString("|")
}

internal fun VideoVariant.offlineEpisodeIdentity(): String {
    return episode.trim().takeIf { it.isNotBlank() }
        ?: index.takeIf { it > 0 }?.toString()
        ?: id.toString()
}

internal fun VideoVariant.offlineEpisodeSortKey(): Double {
    return offlineEpisodeIdentity().toDoubleOrNull() ?: index.takeIf { it > 0 }?.toDouble() ?: Double.MAX_VALUE
}

internal fun OfflineVideoFile.voiceTitleFromDownloadPath(): String {
    val path = playbackUrl.toUri().path.orEmpty()
    val parts = path.split('/').filter { it.isNotBlank() }
    val rootIndex = parts.indexOfLast { it.equals("YummyDroid", ignoreCase = true) }
    val voicePart = parts.getOrNull(rootIndex + 2).orEmpty()
    return Uri.decode(voicePart)
        .replace('_', ' ')
        .takeIf { it.isNotBlank() && !it.equals("auto", ignoreCase = true) }
        .orEmpty()
}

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
) {
    ShelfDialog(
        icon = Icons.Default.DownloadDone,
        maxPanelWidth = 760.dp,
        onDismissRequest = onDismiss,
        title = { Text(uiText(UiStringKey.DownloadedEpisodes)) },
        text = {
            when (entriesState) {
                LoadState.Loading -> LoadingPane(Modifier.height(160.dp))
                is LoadState.Error -> InlineErrorMessage(message = entriesState.message)
                is LoadState.Ready -> {
                    if (entriesState.data.isEmpty()) {
                        Text(uiText(UiStringKey.NoDownloadedEpisodesYet))
                    } else {
                        val navigationScrollState = androidx.compose.foundation.lazy.rememberLazyListState()
                        LazyColumn(
                            state = navigationScrollState,
                            modifier = Modifier.navigationScrollRegion(navigationScrollState)
                                .fillMaxWidth()
                                .heightIn(max = 460.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            lazyItemsIndexed(
                                entriesState.data,
                                key = { index, entry -> "offline-cache:$index:${entry.anime.id}:${entry.anime.title}" },
                            ) { _, entry ->
                                OfflineAnimeCacheCard(
                                    entry = entry,
                                    onDeleteVideo = onDeleteVideo,
                                    onDeleteAnime = onDeleteAnime,
                                )
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            DialogActionRow {
                if (entriesState is LoadState.Error) {
                    DialogActionButton(
                        text = uiText(UiStringKey.Retry),
                        primary = true,
                        onClick = onRetry,
                    )
                }
                DialogActionButton(
                    text = uiText(UiStringKey.Close),
                    primary = entriesState !is LoadState.Error,
                    onClick = onDismiss,
                )
            }
        },
    )
}

@Composable
internal fun OfflineAnimeCacheCard(
    entry: OfflineAnimeEntry,
    onDeleteVideo: (Long, Long, String?) -> Unit,
    onDeleteAnime: (Long) -> Unit,
) {
    val shape = YummyRadii.smallShape
    Surface(
        modifier = Modifier.fillMaxWidth(),
        color = Color.Transparent,
        contentColor = MaterialTheme.colorScheme.onSurface,
        shape = shape,
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            val fileRows = remember(entry.videos) {
                entry.downloadedVariants
                    .offlineDeleteFiles()
                    .groupBy { it.cacheRowKey() }
                    .values
                    .map { group -> group.maxBy { it.file.bytes.coerceAtLeast(0L) } }
                    .sortedWith(
                        compareBy<OfflineDeleteFile> { it.variant.offlineEpisodeSortKey() }
                            .thenBy { it.displayVoiceTitle().lowercase(Locale.ROOT) }
                            .thenByDescending { it.file.qualityHeight() },
                    )
            }
            val episodeCount = remember(fileRows, entry) {
                fileRows
                    .map { it.variant.offlineEpisodeIdentity() }
                    .distinct()
                    .size
                    .takeIf { it > 0 }
                    ?: entry.downloadedVideos.map { it.offlineEpisodeIdentity() }.distinct().size
            }
            val totalBytes = remember(fileRows, entry) {
                fileRows.sumOf { it.file.bytes.coerceAtLeast(0L) }.takeIf { it > 0L } ?: entry.totalBytes
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = entry.anime.title,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = "$episodeCount ${localizedEpisodesWord(episodeCount)} \u2022 ${localizedByteSize(totalBytes)}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                var removing by remember(entry.anime.id) { mutableStateOf(false) }
                if (removing) ConfirmActionDialog(
                    uiText(R.string.ux_delete_anime),
                    uiText(R.string.ux_delete_anime_body, entry.anime.title,
                        "$episodeCount ${localizedEpisodesWord(episodeCount)}", localizedByteSize(totalBytes)) +
                        fileRows.map { it.displayVoiceTitle() }.filter(String::isNotBlank).distinct()
                            .joinToString(", ").takeIf(String::isNotBlank)?.let { "\n" + uiText(R.string.ux_voice, it) }.orEmpty(),
                    uiText(UiStringKey.Delete), { removing = false }, { onDeleteAnime(entry.anime.id) },
                )
                IconButton(
                    onClick = { removing = true },
                    modifier = Modifier.focusRing(RoundedCornerShape(8.dp)),
                ) {
                    Icon(Icons.Default.Delete, contentDescription = uiText(UiStringKey.DeleteAnime))
                }
            }
            if (fileRows.isEmpty()) {
                entry.downloadedVariants
                    .distinctBy { it.offlineEpisodeIdentity() to it.matchingVoiceKey }
                    .forEach { video ->
                        OfflineDownloadFileRow(
                            title = listOf(video.localizedEpisodeTitle(), video.matchingVoiceTitle)
                                .filter { it.isNotBlank() }
                                .joinToString(" \u2022 "),
                            size = video.localBytes.takeIf { it > 0L }?.let { localizedByteSize(it) }.orEmpty(),
                            onDelete = { onDeleteVideo(entry.anime.id, video.id, null) },
                        )
                    }
            } else {
                fileRows.forEach { item ->
                    OfflineDownloadFileRow(
                        title = listOf(
                            item.variant.localizedEpisodeTitle(),
                            item.displayVoiceTitle(),
                            item.file.qualityDisplayTitle(),
                        ).filter { it.isNotBlank() }.joinToString(" \u2022 "),
                        size = item.file.bytes.takeIf { it > 0L }?.let { localizedByteSize(it) }.orEmpty(),
                        onDelete = { onDeleteVideo(entry.anime.id, item.variant.id, item.file.playbackUrl) },
                    )
                }
            }
        }
    }
}

@Composable
internal fun OfflineDownloadFileRow(
    title: String,
    size: String,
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
        var removing by remember(title, size) { mutableStateOf(false) }
        if (removing) ConfirmActionDialog(
            uiText(R.string.ux_delete_episode),
            uiText(R.string.ux_delete_episode_body, listOf(title, size).filter(String::isNotBlank).joinToString(" · ")),
            uiText(UiStringKey.Delete), { removing = false }, onDelete,
        )
        IconButton(
            onClick = { removing = true },
            modifier = Modifier.focusRing(RoundedCornerShape(8.dp)),
        ) {
            Icon(Icons.Default.Close, contentDescription = uiText(UiStringKey.DeleteEpisode))
        }
    }
}
