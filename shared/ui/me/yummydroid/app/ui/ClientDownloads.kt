package me.yummydroid.app.ui

import me.yummydroid.app.data.OfflineTitle
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import me.yummydroid.app.R
import me.yummydroid.app.data.VideoVariant
import me.yummydroid.app.formatPlaybackTime
import me.yummydroid.app.ui.components.dpadClickable
import me.yummydroid.app.ui.theme.YummyRadii
import me.yummydroid.app.ui.theme.YummySizes
import me.yummydroid.app.ui.theme.YummySpacing
import me.yummydroid.app.ui.theme.YummySurfaceRole
import me.yummydroid.app.ui.theme.yummySurfaceBorder
import me.yummydroid.app.ui.theme.yummySurfaceColor
import me.yummydroid.app.ui.theme.yummySurfaceContentColor

internal class ClientDownloadAction(val run: () -> Unit, val modifier: Modifier)

internal class LegacyDownload(
    val key: String,
    val title: String,
    val bytes: Long,
    val positionMs: Long?,
    val modifier: Modifier,
    val onOpen: () -> Unit,
)

internal fun savedTitleKey(id: Long) = "offline-entry:$id"

// Keep the service objects in their original lists. Only visible rows need localized
// captions, live transfer counters, and platform-specific focus or playback bindings.
@Composable
internal fun <Task> ClientDownloads(
    grid: LazyGridState,
    contentPadding: PaddingValues,
    queue: List<Task>,
    saved: List<OfflineTitle>,
    taskKey: (Task) -> Any,
    task: @Composable (Task) -> ClientDownloadTask,
    onOpenSaved: (OfflineTitle) -> Unit,
    savedModifier: @Composable (OfflineTitle) -> Modifier,
    modifier: Modifier = Modifier,
    legacy: List<LegacyDownload> = emptyList(),
    plans: List<Task> = emptyList(),
    onClearHistory: (() -> Unit)? = null,
    onOpenStorage: (() -> Unit)? = null,
    refresh: ClientDownloadAction? = null,
    onRetry: (() -> Unit)? = null,
    error: String? = null,
    errorMessage: @Composable (String) -> Unit = { Text(it, color = MaterialTheme.colorScheme.error) },
    showLegacyNotice: Boolean = false,
) {
    val planTitle = uiText(R.string.ui_download_plans)
    val queueTitle = uiText(R.string.ui_download_queue)
    val savedTitle = uiText(R.string.ui_available_offline)
    val hasTasks = plans.isNotEmpty() || queue.isNotEmpty()
    LazyVerticalGrid(
        columns = GridCells.Adaptive(360.dp * LocalDensity.current.fontScale.coerceAtLeast(1f)),
        state = grid,
        modifier = modifier.fillMaxSize(),
        contentPadding = contentPadding,
        horizontalArrangement = Arrangement.spacedBy(YummySpacing.sm),
        verticalArrangement = Arrangement.spacedBy(YummySpacing.sm),
    ) {
        if (error != null && onRetry != null) {
            item(key = "offline-entries-error", span = { GridItemSpan(maxLineSpan) }) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    errorMessage(error)
                    DialogActionButton(uiText(R.string.ui_retry), onRetry, primary = true)
                }
            }
        }
        fun LazyGridScope.tasks(items: List<Task>, title: String, first: Boolean) {
            if (items.isEmpty()) return
            item(key = if (first) "download-header" else "download-queue", span = { GridItemSpan(maxLineSpan) }) {
                DownloadSectionHeader(
                    title, if (first) 0.dp else 12.dp,
                    refresh = refresh.takeIf { first },
                    actionLabel = uiText(R.string.ui_clear),
                    onAction = onClearHistory.takeIf { first },
                )
            }
            downloadItems(items, { _, value -> taskKey(value) }) { DownloadQueueRow(task(it)) }
        }
        tasks(plans, planTitle, first = true)
        tasks(queue, queueTitle, first = plans.isEmpty())
        if (error != null && onRetry == null) {
            item(key = "offline-entries-error", span = { GridItemSpan(maxLineSpan) }) { errorMessage(error) }
        }
        savedDownloads(
            saved, legacy, savedTitle, hasTasks, refresh, onOpenStorage,
            savedModifier, onOpenSaved, showLegacyNotice,
        )
    }
}

private fun LazyGridScope.savedDownloads(
    saved: List<OfflineTitle>,
    legacy: List<LegacyDownload>,
    savedTitle: String,
    hasTasks: Boolean,
    refresh: ClientDownloadAction?,
    onOpenStorage: (() -> Unit)?,
    savedModifier: @Composable (OfflineTitle) -> Modifier,
    onOpenSaved: (OfflineTitle) -> Unit,
    showLegacyNotice: Boolean,
) {
    if (saved.isEmpty() && legacy.isEmpty()) return
    item(key = if (hasTasks) "download-offline" else "download-header", span = { GridItemSpan(maxLineSpan) }) {
        DownloadSectionHeader(
            savedTitle, if (hasTasks) YummySpacing.md else 0.dp,
            refresh = refresh.takeUnless { hasTasks },
            actionLabel = uiText(R.string.ui_storage),
            onAction = onOpenStorage,
        )
    }
    downloadItems(saved, { _, entry -> savedTitleKey(entry.anime.id) }) { entry ->
        SavedDownloadRow(entry, savedModifier(entry)) { onOpenSaved(entry) }
    }
    if (showLegacyNotice) {
        item(span = { GridItemSpan(maxLineSpan) }) {
            Text(uiText(R.string.client_downloads_legacy), color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
    downloadItems(legacy, { _, file -> file.key }) { LegacyDownloadRow(it) }
}

private fun <T> LazyGridScope.downloadItems(
    entries: List<T>,
    key: (Int, T) -> Any,
    content: @Composable (T) -> Unit,
) {
    itemsIndexed(
        entries, key = key,
        span = { index, _ -> GridItemSpan(if (index == entries.lastIndex) maxCurrentLineSpan else 1) },
    ) { _, entry -> content(entry) }
}

@Composable
private fun DownloadSectionHeader(
    title: String,
    topPadding: Dp,
    refresh: ClientDownloadAction?,
    actionLabel: String,
    onAction: (() -> Unit)?,
) {
    FlowRow(
        modifier = Modifier.fillMaxWidth().padding(top = topPadding).heightIn(min = YummySizes.actionSize),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalArrangement = Arrangement.spacedBy(YummySpacing.sm, Alignment.CenterVertically),
        itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            title,
            modifier = if (onAction != null || refresh != null) Modifier.padding(end = YummySpacing.sm) else Modifier,
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.Black,
        )
        if (onAction != null) DialogActionButton(actionLabel, onAction)
        if (refresh != null) {
            DialogActionIconButton(
                Icons.Default.Refresh, uiText(R.string.client_downloads_refresh), refresh.run, refresh.modifier,
            )
        }
    }
}

@Composable
internal fun ClientDownloadsEmpty(
    modifier: Modifier,
    action: ClientDownloadAction,
    actionLabel: String = uiText(R.string.client_downloads_refresh),
    failure: String? = null,
    hint: String? = uiText(R.string.browse_downloads_hint),
) {
    BrowsePlaceholderContent(
        kind = if (failure != null) BrowsePlaceholderKind.Failure else BrowsePlaceholderKind.Downloads,
        title = failure ?: uiText(R.string.ui_no_downloaded_episodes_yet),
        modifier = modifier,
        hint = hint,
    ) {
        DialogActionButton(actionLabel, action.run, action.modifier, primary = true)
    }
}

@Composable
internal fun DownloadSurface(
    modifier: Modifier,
    onOpen: (() -> Unit)?,
    content: @Composable () -> Unit,
) {
    val shape = YummyRadii.mediumShape
    Surface(
        modifier = if (onOpen == null) modifier else modifier.fillMaxWidth().dpadClickable(shape, onOpen),
        shape = shape,
        color = yummySurfaceColor(YummySurfaceRole.Row),
        contentColor = yummySurfaceContentColor(YummySurfaceRole.Row),
        border = yummySurfaceBorder(YummySurfaceRole.Row),
        content = content,
    )
}

@Composable
internal fun VideoVariant.downloadCaption() =
    listOf(episodeTitle(uiText(R.string.ui_episode)), groupTitle).filter(String::isNotBlank).joinToString(" • ")

@Composable
private fun LegacyDownloadRow(saved: LegacyDownload) {
    DownloadSurface(Modifier, onOpen = null) {
        DialogMenuRow(
            icon = Icons.Default.PlayArrow,
            label = saved.title,
            modifier = saved.modifier,
            subtitle = listOfNotNull(
                saved.positionMs?.let { uiText(R.string.client_episode_resume, formatPlaybackTime(it)) },
                localizedByteSize(saved.bytes),
            ).joinToString(" • "),
            onClick = saved.onOpen,
        )
    }
}

@Composable
private fun SavedDownloadRow(saved: OfflineTitle, modifier: Modifier, onOpen: () -> Unit) {
    val summary = saved.downloadedVideos.episodeAvailabilityText()
    val size = localizedByteSize(saved.totalBytes)
    DownloadSurface(modifier, onOpen) {
        Row(
            modifier = Modifier.padding(YummySpacing.md),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(YummySpacing.md),
        ) {
            if (saved.anime.posterUrl.isNotBlank()) {
                PosterImage(
                    url = saved.anime.posterUrl,
                    contentDescription = null,
                    modifier = Modifier.width(58.dp).aspectRatio(2f / 3f).clip(YummyRadii.smallShape),
                )
            } else {
                Icon(Icons.Default.PlayArrow, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(YummySpacing.xs)) {
                Text(
                    text = saved.anime.title,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = "$summary • $size",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
internal fun ClientDownloadsBanner(networkUnavailable: Boolean, checkingConnection: Boolean, onRetry: () -> Unit) {
    BoxWithConstraints(Modifier.fillMaxWidth().padding(vertical = YummySpacing.xs)) {
        val title = uiText(if (networkUnavailable) R.string.ux_offline_title else R.string.ux_site_unavailable)
        val retry: @Composable () -> Unit = {
            DialogActionButton(
                uiText(if (checkingConnection) R.string.ux_checking else R.string.ux_retry_network),
                onClick = { if (!checkingConnection) onRetry() },
                compact = true,
            )
        }
        if (maxWidth < 360.dp * LocalDensity.current.fontScale.coerceAtLeast(1f)) {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(title, style = MaterialTheme.typography.bodyMedium)
                retry()
            }
        } else {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(title, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                retry()
            }
        }
    }
}
