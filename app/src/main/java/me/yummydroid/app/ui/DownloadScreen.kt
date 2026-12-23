package me.yummydroid.app.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.gestures.BringIntoViewSpec
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import me.yummydroid.app.BrowseSection
import me.yummydroid.app.DownloadTaskState
import me.yummydroid.app.DownloadTaskUi
import me.yummydroid.app.LoadState
import me.yummydroid.app.R
import me.yummydroid.app.YummyDroidUiState
import me.yummydroid.app.data.OfflineAnimeEntry
import me.yummydroid.app.readyListOrEmpty
import me.yummydroid.app.ui.components.dpadClickable
import me.yummydroid.app.ui.components.focusRing
import me.yummydroid.app.ui.theme.YummyRadii
import me.yummydroid.app.ui.theme.YummySpacing
import me.yummydroid.app.ui.theme.YummySurfaceRole
import me.yummydroid.app.ui.theme.yummySurfaceBorder
import me.yummydroid.app.ui.theme.yummySurfaceColor
import me.yummydroid.app.ui.theme.yummySurfaceContentColor

// DownloadCards
@Composable
internal fun DownloadTaskCard(
    task: DownloadTaskUi,
    onOpenAnime: () -> Unit,
    onCancelDownload: () -> Unit,
    onPauseDownload: () -> Unit,
    onResumeDownload: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val shape = YummyRadii.mediumShape
    val actions = task.downloadTaskActions()
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .dpadClickable(shape, onOpenAnime),
        color = yummySurfaceColor(YummySurfaceRole.Row),
        contentColor = yummySurfaceContentColor(YummySurfaceRole.Row),
        shape = shape,
    ) {
        BoxWithConstraints(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp)) {
            val transfer = task.downloadTransferStatus()
            val scale = LocalDensity.current.fontScale.coerceAtLeast(1f)
            val percent = transfer?.let { "${it.percent}%" }
            val size = transfer?.sizeText()
            val speed = transfer?.bytesPerSecond?.let {
                "${localizedByteSize(it)}/\u2060${uiText(UiStringKey.S)}".replace(' ', '\u00a0')
            }
            val summary = listOfNotNull(percent, size, speed).joinToString(" \u2022 ")
            val episode = listOf(task.episodeTitle, task.qualityTitle).joinToString(" \u2022 ")
            val spacing = Arrangement.spacedBy(YummySpacing.xs)
            if (maxWidth >= 128.dp + 380.dp * scale) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(YummySpacing.lg)) {
                    Column(Modifier.weight(1f), verticalArrangement = spacing) {
                        DownloadTaskTitle(task.title)
                        DownloadTaskSecondaryText(episode, maxLines = 2)
                    }
                    Column(Modifier.weight(1f), verticalArrangement = spacing) {
                        DownloadTaskStatus(task.state.localizedTitle(), task.state)
                        DownloadTaskDetails(task)
                        if (summary.isNotEmpty()) DownloadTaskSecondaryText(summary, maxLines = 2)
                    }
                    Box(Modifier.avoidRightCutout().width(96.dp), contentAlignment = Alignment.CenterEnd) {
                        DownloadTaskActionButtons(actions, onCancelDownload, onPauseDownload, onResumeDownload)
                    }
                }
            } else Column(verticalArrangement = spacing) {
                DownloadTaskHeader(task)
                DownloadTaskSecondaryText(episode, maxLines = 2)
                DownloadTaskDetails(task)
                if (actions.hasAny || transfer != null) {
                    val split = actions.hasAny && this@BoxWithConstraints.maxWidth < 104.dp + 144.dp * scale
                    if (split) {
                        val above = listOfNotNull(percent.takeIf { speed != null }, size)
                        if (above.isNotEmpty()) DownloadTaskSecondaryText(above.joinToString(" \u2022 "), maxLines = 3)
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(YummySpacing.sm),
                    ) {
                        val beside = if (split) speed ?: percent.orEmpty() else summary
                        DownloadTaskSecondaryText(beside, maxLines = 2, modifier = Modifier.weight(1f))
                        Box(Modifier.avoidRightCutout()) {
                            DownloadTaskActionButtons(actions, onCancelDownload, onPauseDownload, onResumeDownload)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun DownloadTaskHeader(task: DownloadTaskUi) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val status = task.state.localizedTitle()
        if (maxWidth < 360.dp * LocalDensity.current.fontScale.coerceAtLeast(1f)) {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                DownloadTaskTitle(task.title)
                DownloadTaskStatus(status, task.state)
            }
        } else {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                DownloadTaskTitle(task.title, Modifier.weight(1f))
                DownloadTaskStatus(status, task.state)
            }
        }
    }
}

@Composable
private fun DownloadTaskTitle(title: String, modifier: Modifier = Modifier) {
    Text(title, modifier, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold,
        maxLines = 2, overflow = TextOverflow.Ellipsis)
}

@Composable
private fun DownloadTaskStatus(status: String, state: DownloadTaskState) {
    val colors = MaterialTheme.colorScheme
    Text(status, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold,
        color = if (state == DownloadTaskState.Failed) colors.error else colors.primary)
}

@Composable
private fun DownloadTaskDetails(task: DownloadTaskUi) {
    if (task.isActive || task.state == DownloadTaskState.Completed || task.progress > 0f) {
        LinearProgressIndicator(
            progress = { task.progress.coerceIn(0f, 1f) },
            modifier = Modifier.fillMaxWidth(),
        )
    }
    task.detailMessage(task.state.localizedTitle(), uiText(UiStringKey.DownloadPlanLoading))?.let { message ->
        DownloadTaskSecondaryText(text = message, maxLines = 2)
    }
}

internal fun DownloadTaskUi.detailMessage(stateTitle: String, planRunningTitle: String): String? =
    message.takeUnless {
        it.isBlank() || it == stateTitle || it == episodeTitle ||
            (isBatchSummary && state == DownloadTaskState.Running && it == planRunningTitle)
    }

@Composable
private fun DownloadTaskSecondaryText(text: String, maxLines: Int, modifier: Modifier = Modifier) {
    Text(
        text = text,
        modifier = modifier,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = maxLines,
        overflow = TextOverflow.Ellipsis,
    )
}

@Composable
private fun DownloadTaskActionButtons(
    actions: DownloadTaskActions,
    onCancelDownload: () -> Unit,
    onPauseDownload: () -> Unit,
    onResumeDownload: () -> Unit,
) {
    Row(
        horizontalArrangement = Arrangement.End,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (actions.showPause) {
            IconButton(
                shape = YummyRadii.actionShape,
                onClick = onPauseDownload,
                modifier = Modifier.focusRing(YummyRadii.actionShape),
            ) {
                Icon(Icons.Default.Pause, contentDescription = uiText(UiStringKey.Pause))
            }
        }
        if (actions.showResume) {
            IconButton(
                shape = YummyRadii.actionShape,
                onClick = onResumeDownload,
                modifier = Modifier.focusRing(YummyRadii.actionShape),
            ) {
                Icon(Icons.Default.PlayArrow, contentDescription = uiText(UiStringKey.ResumeDownload))
            }
        }
        if (actions.showCancel) {
            IconButton(
                shape = YummyRadii.actionShape,
                onClick = onCancelDownload,
                modifier = Modifier.focusRing(YummyRadii.actionShape),
            ) {
                Icon(Icons.Default.Close, contentDescription = uiText(UiStringKey.CancelDownload))
            }
        }
    }
}

@Composable
private fun DownloadTransferStatus.sizeText(): String? {
    val downloaded = downloadedBytes?.let { localizedByteSize(it).replace(' ', '\u00a0') } ?: return null
    val total = totalBytes?.let { localizedByteSize(it).replace(' ', '\u00a0') } ?: return downloaded
    return "$downloaded / $total"
}

@Composable
internal fun OfflineAnimeRow(
    entry: OfflineAnimeEntry,
    onOpenAnime: (Long) -> Unit,
    modifier: Modifier = Modifier,
) {
    val shape = YummyRadii.mediumShape
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .dpadClickable(shape) { onOpenAnime(entry.anime.id) },
        color = yummySurfaceColor(YummySurfaceRole.Row),
        contentColor = yummySurfaceContentColor(YummySurfaceRole.Row),
        border = yummySurfaceBorder(YummySurfaceRole.Row),
        shape = shape,
    ) {
        Row(
            modifier = Modifier.padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            PosterImage(
                url = entry.anime.posterUrl,
                contentDescription = entry.anime.title,
                modifier = Modifier
                    .width(58.dp)
                    .aspectRatio(2f / 3f)
                    .clip(RoundedCornerShape(8.dp)),
            )
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    text = entry.anime.title,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                val episodeCount = remember(entry) { entry.downloadedVideos.size }
                val totalBytes = remember(entry) { entry.totalBytes }
                Text(
                    text = "$episodeCount ${localizedEpisodesWord(episodeCount)} \u2022 " +
                        localizedByteSize(totalBytes),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
internal fun DownloadTaskState.localizedTitle(): String = uiText(titleRes)

// DownloadListContent
@Composable
internal fun DownloadsList(
    model: DownloadScreenModel,
    offlineEntries: List<OfflineAnimeEntry>,
    listState: LazyGridState,
    focusBinding: DownloadFocusBinding,
    contentBottomPadding: Dp,
    contentTopPadding: Dp,
    offlineEntriesError: String?,
    onRetry: () -> Unit,
    onClearHistory: () -> Unit,
    onCancelDownload: (Long) -> Unit,
    onPauseDownload: (Long) -> Unit,
    onResumeDownload: (Long) -> Unit,
    onOpenAnime: (Long) -> Unit,
) {
    val clearText = uiText(UiStringKey.Clear)
    val downloadPlansTitle = uiText(UiStringKey.DownloadPlans)
    val downloadQueueTitle = uiText(UiStringKey.DownloadQueue)
    val availableOfflineTitle = uiText(UiStringKey.AvailableOffline)
    LazyVerticalGrid(
        columns = GridCells.Adaptive(360.dp * LocalDensity.current.fontScale.coerceAtLeast(1f)),
        horizontalArrangement = Arrangement.spacedBy(YummySpacing.sm),
        state = listState,
        modifier = Modifier.navigationScrollRegion(listState).fillMaxSize(),
        contentPadding = PaddingValues(
            top = BrowseGridTopContentPadding + contentTopPadding,
            bottom = BrowseFocusedCardBottomGap + contentBottomPadding,
        ),
        verticalArrangement = Arrangement.spacedBy(YummySpacing.sm),
    ) {
        offlineEntriesError?.let { message ->
            item(key = "offline-entries-error", span = { GridItemSpan(maxLineSpan) }) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    InlineErrorMessage(message = message)
                    DialogActionButton(
                        text = uiText(UiStringKey.Retry),
                        primary = true,
                        onClick = onRetry,
                    )
                }
            }
        }
        downloadTaskSection(
            title = downloadPlansTitle,
            tasks = model.planTasks,
            topPadding = 0.dp,
            showClearAction = model.canClearHistory,
            clearText = clearText,
            focusBinding = focusBinding,
            onClearHistory = onClearHistory,
            onCancelDownload = onCancelDownload,
            onPauseDownload = onPauseDownload,
            onResumeDownload = onResumeDownload,
            onOpenAnime = onOpenAnime,
        )
        downloadTaskSection(
            title = downloadQueueTitle,
            tasks = model.queueTasks,
            topPadding = if (model.planTasks.isEmpty()) 0.dp else 12.dp,
            showClearAction = model.planTasks.isEmpty() && model.canClearHistory,
            clearText = clearText,
            focusBinding = focusBinding,
            onClearHistory = onClearHistory,
            onCancelDownload = onCancelDownload,
            onPauseDownload = onPauseDownload,
            onResumeDownload = onResumeDownload,
            onOpenAnime = onOpenAnime,
        )
        offlineAnimeSection(
            title = availableOfflineTitle,
            entries = offlineEntries,
            topPadding = if (model.visibleTasks.isEmpty()) 0.dp else 12.dp,
            focusBinding = focusBinding,
            onOpenAnime = onOpenAnime,
        )
    }
}

private fun LazyGridScope.offlineAnimeSection(
    title: String,
    entries: List<OfflineAnimeEntry>,
    topPadding: Dp,
    focusBinding: DownloadFocusBinding,
    onOpenAnime: (Long) -> Unit,
) {
    if (entries.isEmpty()) return
    item(span = { GridItemSpan(maxLineSpan) }) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.Black,
            modifier = Modifier.padding(top = topPadding),
        )
    }
    itemsIndexed(
        entries,
        key = { index, entry -> "offline-entry:$index:${entry.anime.id}:${entry.anime.title}" },
        span = { index, _ -> GridItemSpan(if (index == entries.lastIndex) maxCurrentLineSpan else 1) },
    ) { _, entry ->
        val focusKey = downloadOfflineFocusKey(entry.anime.id)
        OfflineAnimeRow(
            entry = entry,
            onOpenAnime = onOpenAnime,
            modifier = Modifier.downloadFocusTarget(focusKey, focusBinding),
        )
    }
}

private fun LazyGridScope.downloadTaskSection(
    title: String,
    tasks: List<DownloadTaskUi>,
    topPadding: Dp,
    showClearAction: Boolean,
    clearText: String,
    focusBinding: DownloadFocusBinding,
    onClearHistory: () -> Unit,
    onCancelDownload: (Long) -> Unit,
    onPauseDownload: (Long) -> Unit,
    onResumeDownload: (Long) -> Unit,
    onOpenAnime: (Long) -> Unit,
) {
    if (tasks.isEmpty()) return
    item(span = { GridItemSpan(maxLineSpan) }) {
        DownloadSectionHeader(
            title = title,
            topPadding = topPadding,
            showClearAction = showClearAction,
            clearText = clearText,
            onClearHistory = onClearHistory,
        )
    }
    itemsIndexed(
        tasks,
        key = { _, task -> task.id },
        span = { index, _ -> GridItemSpan(if (index == tasks.lastIndex) maxCurrentLineSpan else 1) },
    ) { _, task ->
        val focusKey = downloadTaskFocusKey(task.id)
        DownloadTaskCard(
            task = task,
            onOpenAnime = { onOpenAnime(task.animeId) },
            onCancelDownload = { onCancelDownload(task.id) },
            onPauseDownload = { onPauseDownload(task.id) },
            onResumeDownload = { onResumeDownload(task.id) },
            modifier = Modifier.downloadFocusTarget(focusKey, focusBinding),
        )
    }
}

@Composable
private fun DownloadSectionHeader(
    title: String,
    topPadding: Dp,
    showClearAction: Boolean,
    clearText: String,
    onClearHistory: () -> Unit,
) {
    BoxWithConstraints(Modifier.fillMaxWidth().padding(top = topPadding)) {
        val heading: @Composable (Modifier) -> Unit = { modifier ->
            Text(title, modifier, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Black)
        }
        when {
            !showClearAction -> heading(Modifier)
            maxWidth < 320.dp * LocalDensity.current.fontScale -> Column(
                verticalArrangement = Arrangement.spacedBy(YummySpacing.sm),
            ) {
                heading(Modifier)
                DialogActionButton(clearText, onClearHistory)
            }
            else -> Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(YummySpacing.md),
            ) {
                heading(Modifier.weight(1f))
                DialogActionButton(clearText, onClearHistory)
            }
        }
    }
}

private fun Modifier.downloadFocusTarget(
    focusKey: String,
    focusBinding: DownloadFocusBinding,
): Modifier {
    return then(
        if (focusKey == focusBinding.firstKey) Modifier.focusRequester(focusBinding.firstRequester) else Modifier
    ).then(
        if (focusKey == focusBinding.activeKey) {
            Modifier.focusRequester(focusBinding.requester)
        } else {
            Modifier
        },
    ).onFocusChanged { focusState ->
        if (focusState.hasFocus) {
            focusBinding.onFocused(focusKey)
        }
    }
}

// DownloadScreenFocus
internal data class DownloadFocusBinding(
    val firstKey: String?,
    val firstRequester: FocusRequester,
    val requester: FocusRequester,
    val activeKey: String?,
    val onFocused: (String) -> Unit,
)

@Composable
internal fun rememberDownloadFocusBinding(
    model: DownloadScreenModel,
    listState: LazyGridState,
    focusCurrentRequestNonce: Long,
): DownloadFocusBinding {
    val focusRequester = remember { FocusRequester() }
    var focusedKey by rememberSaveable { mutableStateOf<String?>(null) }
    val activeKey = model.activeFocusKey(focusedKey)
    var handledRequestNonce by remember { mutableLongStateOf(0L) }

    UiControlEffect(
        focusCurrentRequestNonce,
        model.focusKeys,
        enabled = focusCurrentRequestNonce > 0L &&
            focusCurrentRequestNonce != handledRequestNonce &&
            activeKey != null,
    ) {
        val currentActiveKey = activeKey ?: return@UiControlEffect
        val firstVisibleFocusKey = listState.layoutInfo.visibleItemsInfo
            .asSequence()
            .mapNotNull { item -> model.focusKeysByListIndex[item.index] }
            .firstOrNull()
        val targetFocusKey = firstVisibleFocusKey ?: currentActiveKey
        focusedKey = targetFocusKey
        val targetListIndex = model.listIndexesByFocusKey[targetFocusKey]
        val targetIsVisible = targetListIndex == null ||
            listState.layoutInfo.visibleItemsInfo.any { item -> item.index == targetListIndex }
        if (targetListIndex != null && !targetIsVisible) {
            listState.scrollToItem(targetListIndex, 0)
        }
        listState.focusItemWhenVisible(targetListIndex, focusRequester)
        handledRequestNonce = focusCurrentRequestNonce
    }

    return DownloadFocusBinding(
        firstKey = model.focusKeys.firstOrNull(),
        firstRequester = remember { FocusRequester() },
        requester = focusRequester,
        activeKey = activeKey,
        onFocused = { key -> focusedKey = key },
    )
}

private suspend fun LazyGridState.focusItemWhenVisible(
    listIndex: Int?,
    focusRequester: FocusRequester,
) {
    if (listIndex != null) {
        withTimeoutOrNull(1_000L) {
            snapshotFlow {
                layoutInfo.visibleItemsInfo.any { item -> item.index == listIndex }
            }
                .filter { isVisible -> isVisible }
                .first()
        }
    }
    repeat(6) {
        withFrameNanos { }
        if (focusRequester.requestFocusSafely()) return
    }
}

// DownloadScreenModel
internal data class DownloadScreenModel(
    val planTasks: List<DownloadTaskUi>,
    val queueTasks: List<DownloadTaskUi>,
    val visibleTasks: List<DownloadTaskUi>,
    val offlineAnimeIds: List<Long>,
    val focusKeys: List<String>,
    val listIndexesByFocusKey: Map<String, Int>,
    val focusKeysByListIndex: Map<Int, String>,
    val canClearHistory: Boolean,
) {
    val isEmpty: Boolean
        get() = visibleTasks.isEmpty() && offlineAnimeIds.isEmpty()

    fun activeFocusKey(previousFocusKey: String?): String? {
        return previousFocusKey
            ?.takeIf { it in focusKeys }
            ?: focusKeys.firstOrNull()
    }
}

internal fun buildDownloadScreenModel(
    tasks: List<DownloadTaskUi>,
    offlineAnimeIds: List<Long>,
): DownloadScreenModel {
    val planTasks = tasks.filter { it.isBatchSummary }
    val queueTasks = tasks
        .filterNot { it.isBatchSummary }
        .filter(DownloadTaskUi::isVisibleQueueTask)
    val visibleTasks = planTasks + queueTasks
    val focusKeys = visibleTasks.map { task -> downloadTaskFocusKey(task.id) } +
        offlineAnimeIds.map(::downloadOfflineFocusKey)
    val listIndexesByFocusKey = buildDownloadFocusIndexes(
        planTasks = planTasks,
        queueTasks = queueTasks,
        offlineAnimeIds = offlineAnimeIds,
    )
    return DownloadScreenModel(
        planTasks = planTasks,
        queueTasks = queueTasks,
        visibleTasks = visibleTasks,
        offlineAnimeIds = offlineAnimeIds,
        focusKeys = focusKeys,
        listIndexesByFocusKey = listIndexesByFocusKey,
        focusKeysByListIndex = listIndexesByFocusKey.entries.associate { (key, index) -> index to key },
        canClearHistory = tasks.any { task ->
            !task.isActive && !task.isWaiting
        },
    )
}

internal fun downloadTaskFocusKey(taskId: Long): String = "task:$taskId"

internal fun downloadOfflineFocusKey(animeId: Long): String = "offline:$animeId"

private fun DownloadTaskUi.isVisibleQueueTask(): Boolean {
    return isUnfinished
}

private fun buildDownloadFocusIndexes(
    planTasks: List<DownloadTaskUi>,
    queueTasks: List<DownloadTaskUi>,
    offlineAnimeIds: List<Long>,
): Map<String, Int> {
    val indexes = linkedMapOf<String, Int>()
    var listIndex = 0
    if (planTasks.isNotEmpty()) {
        listIndex += 1
        planTasks.forEach { task ->
            indexes[downloadTaskFocusKey(task.id)] = listIndex
            listIndex += 1
        }
    }
    if (queueTasks.isNotEmpty()) {
        listIndex += 1
        queueTasks.forEach { task ->
            indexes[downloadTaskFocusKey(task.id)] = listIndex
            listIndex += 1
        }
    }
    if (offlineAnimeIds.isNotEmpty()) {
        listIndex += 1
        offlineAnimeIds.forEach { animeId ->
            indexes[downloadOfflineFocusKey(animeId)] = listIndex
            listIndex += 1
        }
    }
    return indexes
}

internal data class DownloadTaskActions(
    val showPause: Boolean,
    val showResume: Boolean,
    val showCancel: Boolean,
) {
    val hasAny: Boolean
        get() = showPause || showResume || showCancel
}

internal fun DownloadTaskUi.downloadTaskActions(): DownloadTaskActions {
    return DownloadTaskActions(
        showPause = state == DownloadTaskState.Running || state == DownloadTaskState.Queued,
        showResume = canResume,
        showCancel = isUnfinished,
    )
}

internal data class DownloadTransferStatus(
    val percent: Int,
    val downloadedBytes: Long?,
    val totalBytes: Long?,
    val bytesPerSecond: Long?,
)

internal fun DownloadTaskUi.downloadTransferStatus(): DownloadTransferStatus? {
    val isVisible = isUnfinished || state == DownloadTaskState.Completed
    if (!isVisible) return null

    val positiveDownloadedBytes = downloadedBytes.takeIf { it > 0L }
    return DownloadTransferStatus(
        percent = (progress.coerceIn(0f, 1f) * 100f).roundToInt(),
        downloadedBytes = positiveDownloadedBytes,
        totalBytes = totalBytes.takeIf { it > 0L && positiveDownloadedBytes != null },
        bytesPerSecond = bytesPerSecond.takeIf { isActive && it > 0L },
    )
}

internal val LocalGoToCatalog = androidx.compose.runtime.staticCompositionLocalOf<() -> Unit> { {} }

// Use minimal scrolling for nested row actions. A fractional TV pivot can oscillate
// between adjacent pixels indefinitely, even when the action is already visible.
@OptIn(ExperimentalFoundationApi::class)
private class DownloadBringIntoViewSpec(val top: Float, val bottom: Float) : BringIntoViewSpec {
    override fun calculateScrollDistance(offset: Float, size: Float, containerSize: Float): Float =
        super.calculateScrollDistance(offset - top, size, (containerSize - top - bottom).coerceAtLeast(0f))
            .roundToInt().toFloat()
}

// DownloadScreensRuntime
@Composable
@OptIn(ExperimentalFoundationApi::class)
internal fun DownloadsSection(
    state: YummyDroidUiState,
    focusCurrentRequestNonce: Long,
    contentFocusEnabled: Boolean = true,
    contentBottomPadding: Dp = 0.dp,
    onClearHistory: () -> Unit,
    onCancelDownload: (Long) -> Unit,
    onPauseDownload: (Long) -> Unit,
    onResumeDownload: (Long) -> Unit,
    onOpenAnime: (Long) -> Unit,
    onRetry: () -> Unit,
    onRequestSectionTabsFocus: () -> Boolean = { false },
    onRegisterBackToTopHandler: ((HomeBackToTopHandler?) -> Unit)? = null,
) {
    val offlineEntries = state.offlineEntries.readyListOrEmpty()
    val tasks = state.downloadQueue.tasks
    val model = remember(tasks, offlineEntries) {
        buildDownloadScreenModel(
            tasks = tasks,
            offlineAnimeIds = offlineEntries.map { entry -> entry.anime.id },
        )
    }
    val toolbar = LocalShelfInsets.current.calculateTopPadding()
    if (model.visibleTasks.isEmpty()) {
        val viewport = Modifier.fillMaxSize().padding(top = toolbar, bottom = contentBottomPadding)
        when (val entries = state.offlineEntries) {
            LoadState.Loading -> {
                LoadingPane(viewport)
                return
            }
            is LoadState.Error -> {
                ErrorPane(
                    message = entries.message,
                    focusRequestNonce = focusCurrentRequestNonce,
                    focusEnabled = contentFocusEnabled,
                    onExitUp = onRequestSectionTabsFocus,
                    onRetry = onRetry,
                    modifier = viewport,
                )
                return
            }
            is LoadState.Ready -> Unit
        }
    }
    if (model.isEmpty) {
        EmptyDownloads(state, contentFocusEnabled, focusCurrentRequestNonce, onRequestSectionTabsFocus, onRetry)
        return
    }

    val listState = rememberLazyGridState()
    val focusBinding = rememberDownloadFocusBinding(
        model = model,
        listState = listState,
        focusCurrentRequestNonce = focusCurrentRequestNonce,
    )
    RegisterDownloadBackToTop(listState, model, focusBinding, onRegisterBackToTopHandler)
    // In offline mode the fixed banner above the list occupies the toolbar inset.
    val bannerTop = if (state.forcedOfflineMode) toolbar else 0.dp
    val listTop = toolbar - bannerTop
    val density = LocalDensity.current
    val scrollSpec = remember(density, listTop, contentBottomPadding) {
        with(density) { DownloadBringIntoViewSpec(listTop.toPx(), contentBottomPadding.toPx()) }
    }
    BoxWithConstraints(Modifier.fillMaxSize().padding(top = bannerTop)) {
        Column(Modifier.fillMaxSize().padding(horizontal = shelfHorizontalPadding(maxWidth))) {
            if (state.forcedOfflineMode) {
                OfflineDownloadsBanner(state, onRetry)
            }
            CompositionLocalProvider(LocalBringIntoViewSpec provides scrollSpec) {
                DownloadsList(
                    model = model,
                    offlineEntries = offlineEntries,
                    listState = listState,
                    focusBinding = focusBinding,
                    contentTopPadding = listTop,
                    contentBottomPadding = contentBottomPadding,
                    offlineEntriesError = (state.offlineEntries as? LoadState.Error)?.message,
                    onRetry = onRetry,
                    onClearHistory = onClearHistory,
                    onCancelDownload = onCancelDownload,
                    onPauseDownload = onPauseDownload,
                    onResumeDownload = onResumeDownload,
                    onOpenAnime = onOpenAnime,
                )
            }
        }
    }
}

@Composable
private fun RegisterDownloadBackToTop(
    listState: LazyGridState,
    model: DownloadScreenModel,
    focusBinding: DownloadFocusBinding,
    register: ((HomeBackToTopHandler?) -> Unit)?,
) {
    val uiControls = LocalAppNavigationController.current
    val scope = rememberCoroutineScope()
    val owner = remember { Any() }
    val enabled = LocalUiControlEffectsEnabled.current
    val latestFocus by rememberUpdatedState(focusBinding)
    DisposableEffect(listState, model.focusKeys, register, enabled) {
        fun canScrollToTop() = listState.canScrollBackward || listState.firstVisibleItemIndex > 0 ||
            listState.firstVisibleItemScrollOffset > 0 || listState.isScrollInProgress
        register?.invoke(if (!enabled) null else HomeBackToTopHandler(
            section = BrowseSection.Downloads,
            canHandle = ::canScrollToTop,
            handle = { withFocus ->
                if (!canScrollToTop()) false else {
                    uiControls.launch(scope, owner, UiControlOperation.NavigationLatest) {
                        if (withFocus) {
                            listState.scrollToItem(0, 0)
                            // The shared requester can still be attached to the old, pinned row.
                            listState.focusItemWhenVisible(
                                model.listIndexesByFocusKey[latestFocus.firstKey],
                                latestFocus.firstRequester,
                            )
                        } else {
                            listState.animateScrollToItem(0, 0)
                        }
                    }
                    true
                }
            },
        ))
        onDispose {
            uiControls.cancel(owner, UiControlOperation.NavigationLatest)
            register?.invoke(null)
        }
    }
}

@Composable
private fun EmptyDownloads(
    state: YummyDroidUiState,
    contentFocusEnabled: Boolean,
    focusCurrentRequestNonce: Long,
    onRequestSectionTabsFocus: () -> Boolean,
    onRetry: () -> Unit,
) {
    val emptyRequester = remember { FocusRequester() }
    UiControlEffect(focusCurrentRequestNonce, enabled = contentFocusEnabled && focusCurrentRequestNonce > 0L) {
        repeat(8) {
            withFrameNanos { }
            if (emptyRequester.requestFocusSafely()) return@UiControlEffect
        }
    }
    val offline = state.forcedOfflineMode
    val goToCatalog = LocalGoToCatalog.current
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState())
            .padding(LocalShelfInsets.current).padding(YummySpacing.lg),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically),
    ) {
        val heading = if (offline) uiText(if (state.networkUnavailable) R.string.ux_offline_title else R.string.ux_site_unavailable)
            else uiText(UiStringKey.NoDownloadedEpisodesYet)
        Text(heading, style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
        if (offline) Text(uiText(R.string.ux_offline_body),
            textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onSurfaceVariant)
        DialogActionButton(
            text = uiText(when {
                !offline -> R.string.ux_open_catalog
                state.checkingConnection -> R.string.ux_checking
                else -> R.string.ux_retry_network
            }),
            onClick = if (!offline) goToCatalog else { { if (!state.checkingConnection) onRetry() } },
            modifier = Modifier.focusRequester(emptyRequester).navigationKeyPolicy { event ->
                event.type == KeyEventType.KeyDown && event.key == Key.DirectionUp && onRequestSectionTabsFocus()
            },
            primary = true,
        )
    }
}

@Composable
private fun OfflineDownloadsBanner(state: YummyDroidUiState, onRetry: () -> Unit) {
    BoxWithConstraints(Modifier.fillMaxWidth().padding(vertical = YummySpacing.xs)) {
        val title = uiText(if (state.networkUnavailable) R.string.ux_offline_title else R.string.ux_site_unavailable)
        val retry: @Composable () -> Unit = {
            DialogActionButton(
                uiText(if (state.checkingConnection) R.string.ux_checking else R.string.ux_retry_network),
                onClick = { if (!state.checkingConnection) onRetry() },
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
