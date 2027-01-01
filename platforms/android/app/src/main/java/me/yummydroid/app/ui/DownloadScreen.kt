package me.yummydroid.app.ui

import me.yummydroid.app.data.OfflineTitle
import me.yummydroid.app.data.OfflineAnimeEntry
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.gestures.BringIntoViewSpec
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import me.yummydroid.app.BrowseSection
import me.yummydroid.app.DownloadTaskState
import me.yummydroid.app.DownloadTaskUi
import me.yummydroid.app.titleRes
import me.yummydroid.app.LoadState
import me.yummydroid.app.R
import me.yummydroid.app.YummyDroidUiState
import me.yummydroid.app.readyListOrEmpty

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
    DownloadQueueRow(task.clientTask(onOpenAnime, onCancelDownload, onPauseDownload, onResumeDownload, modifier))
}

@Composable
private fun DownloadTaskUi.clientTask(
    onOpen: () -> Unit,
    onCancel: () -> Unit,
    onPause: () -> Unit,
    onResume: () -> Unit,
    modifier: Modifier,
): ClientDownloadTask {
    val status = uiText(state.titleRes)
    return ClientDownloadTask(
        title = title,
        caption = listOf(episodeTitle, qualityTitle).filter(String::isNotBlank).joinToString(" • "),
        state = state.queueState,
        status = status,
        transfer = downloadTransferStatus(),
        message = detailMessage(status, uiText(R.string.ui_download_plan_loading)),
        messageLines = if (usePhoneLayout()) Int.MAX_VALUE else 2,
        onPause = onPause,
        onResume = onResume,
        onCancel = onCancel,
        onOpen = onOpen,
        modifier = modifier,
        actionModifier = Modifier.avoidRightCutout(),
    )
}

internal fun DownloadTaskUi.detailMessage(stateTitle: String, planRunningTitle: String): String? =
    message.takeUnless {
        it.isBlank() || it == stateTitle || it == episodeTitle ||
            (isBatchSummary && state == DownloadTaskState.Running && it == planRunningTitle)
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
    hasOfflineError: Boolean = false,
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
        hasOfflineError = hasOfflineError,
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
    hasOfflineError: Boolean,
): Map<String, Int> {
    val indexes = linkedMapOf<String, Int>()
    var listIndex = if (hasOfflineError) 1 else 0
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

internal fun DownloadTaskUi.downloadTransferStatus(): DownloadTransferStatus? =
    state.queueState.transferStatus(
        downloadedBytes, totalBytes, bytesPerSecond,
        fraction = progress.takeIf { it > 0f || isBatchSummary && state == DownloadTaskState.Running },
    )

internal val LocalGoToCatalog = androidx.compose.runtime.staticCompositionLocalOf<() -> Unit> { {} }

internal data class DownloadFileActions(
    val deleteVideo: (Long, Long, String?) -> Unit,
    val deleteAnime: (Long) -> Unit,
    val refresh: () -> Unit,
    val openSaved: ((OfflineTitle) -> Unit)? = null,
)

internal val LocalDownloadFileActions = compositionLocalOf<DownloadFileActions?> { null }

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
    val files = LocalDownloadFileActions.current
    var showFiles by rememberSaveable(state.auth.profile?.id) { mutableStateOf(false) }
    if (files != null && showFiles) {
        OfflineDownloadsDialog(
            entriesState = state.offlineEntries,
            onDeleteVideo = files.deleteVideo,
            onDeleteAnime = files.deleteAnime,
            onRetry = files.refresh,
            onDismiss = { showFiles = false },
        )
    }
    val offlineError = (state.offlineEntries as? LoadState.Error)?.message
    val model = rememberDownloadsModel(state.downloadQueue.tasks, offlineEntries, offlineError)
    val toolbar = LocalShelfInsets.current.calculateTopPadding()
    if (model.visibleTasks.isEmpty() && state.offlineEntries !is LoadState.Ready) {
        DownloadsStatus(
            offlineError, focusCurrentRequestNonce, contentFocusEnabled, onRequestSectionTabsFocus,
            files?.refresh ?: onRetry, Modifier.fillMaxSize().padding(top = toolbar, bottom = contentBottomPadding),
        )
        return
    }
    if (model.isEmpty) {
        EmptyDownloads(state, contentFocusEnabled, focusCurrentRequestNonce, onRequestSectionTabsFocus, onRetry)
        return
    }
    DownloadsGrid(
        state, model, focusCurrentRequestNonce, toolbar, contentBottomPadding, onRetry, onRegisterBackToTopHandler,
    ) { listState, focusBinding, padding ->
        ClientDownloads(
            grid = listState,
            modifier = Modifier.navigationScrollRegion(listState),
            contentPadding = padding,
            plans = model.planTasks,
            queue = model.queueTasks,
            saved = remember(offlineEntries) { offlineEntries.map { it.savedTitle } },
            taskKey = { it.id },
            task = { task ->
                task.clientTask(
                    onOpen = { onOpenAnime(task.animeId) },
                    onCancel = { onCancelDownload(task.id) },
                    onPause = { onPauseDownload(task.id) },
                    onResume = { onResumeDownload(task.id) },
                    modifier = Modifier.downloadFocusTarget(downloadTaskFocusKey(task.id), focusBinding),
                )
            },
            onOpenSaved = files?.openSaved ?: { onOpenAnime(it.anime.id) },
            savedModifier = { entry ->
                Modifier.downloadFocusTarget(downloadOfflineFocusKey(entry.anime.id), focusBinding)
            },
            onRetry = files?.refresh ?: onRetry,
            error = offlineError,
            errorMessage = { InlineErrorMessage(it) },
            onClearHistory = onClearHistory.takeIf { model.canClearHistory },
            onOpenStorage = if (files != null) ({ showFiles = true }) else null,
        )
    }
}

@Composable
private fun rememberDownloadsModel(
    tasks: List<DownloadTaskUi>,
    offlineEntries: List<OfflineAnimeEntry>,
    offlineError: String?,
): DownloadScreenModel {
    return remember(tasks, offlineEntries, offlineError) {
        buildDownloadScreenModel(
            tasks = tasks,
            offlineAnimeIds = offlineEntries.map { entry -> entry.anime.id },
            hasOfflineError = offlineError != null,
        )
    }
}

@Composable
private fun DownloadsStatus(
    error: String?,
    nonce: Long,
    focusEnabled: Boolean,
    onExitUp: () -> Boolean,
    onRetry: () -> Unit,
    modifier: Modifier,
) {
    if (error == null) {
        LoadingPane(modifier)
    } else {
        ErrorPane(
            message = error,
            focusRequestNonce = nonce,
            focusEnabled = focusEnabled,
            onExitUp = onExitUp,
            onRetry = onRetry,
            modifier = modifier,
        )
    }
}

@Composable
@OptIn(ExperimentalFoundationApi::class)
private fun DownloadsGrid(
    state: YummyDroidUiState,
    model: DownloadScreenModel,
    focusCurrentRequestNonce: Long,
    toolbar: Dp,
    contentBottomPadding: Dp,
    onRetry: () -> Unit,
    onRegisterBackToTopHandler: ((HomeBackToTopHandler?) -> Unit)?,
    content: @Composable (LazyGridState, DownloadFocusBinding, PaddingValues) -> Unit,
) {
    val listState = key(state.offlineDownload.startNonce) { rememberLazyGridState() }
    val focusBinding = key(state.offlineDownload.startNonce) {
        rememberDownloadFocusBinding(model, listState, focusCurrentRequestNonce)
    }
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
                ClientDownloadsBanner(state.networkUnavailable, state.checkingConnection, onRetry)
            }
            CompositionLocalProvider(LocalBringIntoViewSpec provides scrollSpec) {
                content(listState, focusBinding, PaddingValues(
                    top = BrowseGridTopContentPadding + listTop,
                    bottom = BrowseFocusedCardBottomGap + contentBottomPadding,
                ))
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
    DisposableEffect(listState, model.listIndexesByFocusKey, register, enabled) {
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
    val actionModifier = Modifier.emptyDownloadFocus(contentFocusEnabled, focusCurrentRequestNonce, onRequestSectionTabsFocus)
    val offline = state.forcedOfflineMode
    val goToCatalog = LocalGoToCatalog.current
    ClientDownloadsEmpty(
        modifier = Modifier.fillMaxSize().padding(LocalShelfInsets.current),
        failure = if (!offline) null else uiText(
            if (state.networkUnavailable) R.string.ux_offline_title else R.string.ux_site_unavailable,
        ),
        hint = uiText(if (offline) R.string.ux_offline_body else R.string.browse_downloads_hint),
        actionLabel = uiText(when {
            !offline -> R.string.ux_open_catalog
            state.checkingConnection -> R.string.ux_checking
            else -> R.string.ux_retry_network
        }),
        action = ClientDownloadAction(
            run = if (!offline) goToCatalog else { { if (!state.checkingConnection) onRetry() } },
            modifier = actionModifier,
        ),
    )
}

@Composable
private fun Modifier.emptyDownloadFocus(
    enabled: Boolean,
    nonce: Long,
    onRequestSectionTabsFocus: () -> Boolean,
): Modifier {
    val requester = remember { FocusRequester() }
    UiControlEffect(nonce, enabled = enabled && nonce > 0L) {
        repeat(8) {
            withFrameNanos { }
            if (requester.requestFocusSafely()) return@UiControlEffect
        }
    }
    return focusRequester(requester).navigationKeyPolicy { event ->
        event.type == KeyEventType.KeyDown && event.key == Key.DirectionUp && onRequestSectionTabsFocus()
    }
}
