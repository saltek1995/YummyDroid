package me.yummydroid.app.ui

import me.yummydroid.app.data.ContentLanguage
import me.yummydroid.app.data.OfflineTitle
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import me.yummydroid.app.LoadState
import me.yummydroid.app.DownloadTaskState
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import me.yummydroid.app.R
import me.yummydroid.app.ui.theme.YummySpacing

@Composable
internal fun DesktopDownloadList(
    downloads: DesktopDownloads,
    onOpen: (DesktopDownloads.Recording) -> Unit,
    onOpenSaved: (OfflineTitle) -> Unit,
    navigation: DesktopNavigation,
    onDeleteFailure: () -> Unit,
    tab: FocusRequester,
    positions: Map<String, DesktopLocalPosition>,
    onStep: (Int) -> Boolean,
    refreshFocus: FocusRequester,
    grid: LazyGridState,
    refreshList: () -> Unit = downloads::refresh,
) {
    LaunchedEffect(downloads) { downloads.refresh() }
    val files = downloads.recordings
    val tasks = downloads.tasks
    val guest = downloads.guest
    val refresh = ClientDownloadAction(
        run = refreshList,
        modifier = Modifier.focusRequester(refreshFocus).focusProperties { up = tab }.tabEdge(onStep = onStep),
    )
    val folderError = if (files == null) uiText(R.string.client_downloads_folder_error) else null
    var storage by remember(navigation) { mutableStateOf(false) }
    val titles = downloads.savedTitles
    if (storage) DesktopDownloadStorage(downloads, titles, folderError, onDeleteFailure) { storage = false }
    if (tasks.isEmpty() && files.isNullOrEmpty()) {
        DesktopDownloadsEmpty(guest, refresh, folderError)
        return
    }
    // The last card can span several cells. Resolve its actual column only when an arrow is pressed.
    fun firstAction(key: Any) = Modifier.tabEdge(right = false) { step ->
        grid.layoutInfo.visibleItemsInfo.firstOrNull { it.key == key }?.column == 0 && onStep(step)
    }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val gutter = shelfHorizontalPadding(maxWidth)
        ShelfScrollViewport(Modifier.fillMaxSize()) { insets ->
            val legacy = files.orEmpty().filter { it.ticket == null }
            ClientDownloads(
                grid = grid,
                contentPadding = PaddingValues(
                    start = gutter,
                    top = YummySpacing.md + insets.calculateTopPadding(),
                    end = gutter,
                    bottom = YummySpacing.md + insets.calculateBottomPadding(),
                ),
                refresh = refresh,
                queue = tasks,
                saved = titles,
                onOpenStorage = if (titles.isEmpty()) null else ({ storage = true }),
                taskKey = { it.rowKey },
                task = { task ->
                    task.clientTask(downloads, firstAction(task.rowKey))
                },
                onOpenSaved = { saved ->
                    navigation.returningDownload = saved.anime.id
                    onOpenSaved(saved)
                },
                savedModifier = { saved ->
                    val id = saved.anime.id
                    val modifier = firstAction(savedTitleKey(id))
                    if (navigation.returningDownload == id) modifier.focusRequester(navigation.savedDownload) else modifier
                },
                legacy = legacy.map { saved ->
                    LegacyDownload(
                        key = saved.file.name,
                        title = saved.displayTitle,
                        bytes = saved.bytes,
                        positionMs = positions[saved.resumeKey]?.positionMs,
                        onOpen = { onOpen(saved) },
                        modifier = firstAction(saved.file.name),
                    )
                },
                showLegacyNotice = guest && legacy.isNotEmpty(),
                error = folderError,
            )
        }
    }
}

@Composable
private fun DesktopDownloadStorage(
    downloads: DesktopDownloads,
    titles: List<OfflineTitle>,
    folderError: String?,
    onDeleteFailure: () -> Unit,
    onDismiss: () -> Unit,
) {
    ClientDownloadStorage(
        entriesState = if (folderError != null) LoadState.Error(folderError) else LoadState.Ready(titles),
        onRetry = downloads::refresh,
        onDismiss = onDismiss,
        onDelete = { title, row ->
            downloads.deleteSaved(title, row?.variant?.id, row?.file?.playbackUrl, onDeleteFailure)
        },
    )
}

@Composable
private fun DesktopDownloadsEmpty(guest: Boolean, refresh: ClientDownloadAction, folderError: String?) {
    ClientDownloadsEmpty(
        modifier = Modifier.fillMaxSize(),
        action = refresh,
        failure = folderError,
        hint = when {
            folderError != null -> null
            guest -> uiText(R.string.client_downloads_guest_hint)
            else -> uiText(R.string.client_downloads_account_hint)
        },
    )
}

// An updated provider URL can change the filename of the same episode while it has focus.
internal val DesktopDownloads.Task.rowKey: Any get() = batch?.member ?: "task-$name"

internal fun DesktopDownloads.Task.executionMessage(language: ContentLanguage): String? =
    executionStatus?.executionMessage { id, args -> desktopText(language, id, *args) }

private fun DesktopDownloads.Task.statusLabel(state: DownloadQueueState): Int {
    if (!state.isActive) return when {
        unsupportedMedia -> R.string.client_downloads_unsupported
        failed -> R.string.client_downloads_failed
        switched -> R.string.client_downloads_switched
        else -> R.string.client_downloads_paused
    }
    return when {
        state == DownloadQueueState.Queued -> R.string.ui_queued
        preparing -> R.string.client_downloads_preparing
        else -> R.string.ui_loading
    }
}

@Composable
private fun DesktopDownloads.Task.clientTask(
    downloads: DesktopDownloads,
    firstAction: Modifier,
): ClientDownloadTask {
    val state = queueState
    val current = progress
    val total = current?.second ?: -1L
    // A stopped transfer may retain fewer bytes than its last progress callback reported.
    val bytes = if (state.isActive) current?.first else savedBytes
    val status = uiText(statusLabel(state)) + httpStatus?.let { " (HTTP $it)" }.orEmpty()
    val plan = batch?.status?.collectAsState()?.value
    val summary = when {
        plan == null || plan.total < 2 -> null
        plan.state == DownloadTaskState.Failed -> uiText(
            R.string.ui_download_plan_completed_with_errors, plan.completed, plan.total, plan.failed,
        )
        else -> uiText(R.string.ui_download_notification_progress, plan.completed, plan.total)
    }
    return ClientDownloadTask(
        title = title,
        caption = listOfNotNull(video.downloadCaption(), summary).joinToString(" • "),
        state = state,
        status = status,
        message = executionMessage(LocalUiLanguage.current)?.takeUnless { it == status },
        transfer = bytes?.let { state.transferStatus(it, total, showZeroBytes = state.isActive) },
        managesPartialFile = true,
        restartRequired = !state.isActive && bytes == 0L && (current?.first ?: 0L) > 0L,
        firstActionModifier = firstAction,
        onPause = { downloads.pause(this) },
        onCancel = { downloads.cancel(this) },
        onResume = { downloads.retry(this) },
    )
}
