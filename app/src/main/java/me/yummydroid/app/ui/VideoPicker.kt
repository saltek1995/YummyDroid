package me.yummydroid.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ChevronLeft
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.lerp
import androidx.compose.ui.unit.sp
import kotlin.math.abs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import me.yummydroid.app.R
import me.yummydroid.app.data.PlaybackProgress
import me.yummydroid.app.data.VideoVariant
import me.yummydroid.app.data.downloadPlanVoiceKey
import me.yummydroid.app.data.matchingEpisodeKey
import me.yummydroid.app.data.siteDefaultVoiceKey
import me.yummydroid.app.ui.theme.YummyRadii
import me.yummydroid.app.ui.theme.YummySizes

// VideoPickerGridFocus
internal class EpisodeGridNavigator(
    private val layout: EpisodeGridLayout,
    private val totalItemCount: Int,
    private val visibleItemCount: Int,
    private val focusGridState: VisualFocusGridState?,
    private val focusIndexOffset: Int,
    private val requestFocusAt: (Int) -> Boolean,
    private val onChangePage: (page: Int, targetLocalIndex: Int?) -> Boolean,
) {
    fun requestFocus(focusSlot: Int): Boolean {
        return requestFocusAt(focusSlot)
    }

    fun handlePagerControlDirection(focusSlot: Int, key: Key): Boolean {
        return handleManagedDpadNavigationKey(key) { direction ->
            when (direction) {
                VisualGridDirection.Left -> focusPagerNeighbor(focusSlot - 1)
                VisualGridDirection.Right -> focusPagerNeighbor(focusSlot + 1)
                VisualGridDirection.Up -> episodeCardFocusSlotAbovePagerControl(
                    focusSlot = focusSlot,
                    visibleItemCount = visibleItemCount,
                    columns = layout.activeColumns,
                )?.let(::requestFocus)
                VisualGridDirection.Down -> focusGridState?.requestFocusTarget(
                    index = focusIndexOffset + focusSlot,
                    direction = direction,
                    exit = null,
                )
            }
        }
    }

    private fun focusPagerNeighbor(slot: Int) {
        if (slot !in EpisodePreviousPageFocusSlot..EpisodeNextPageFocusSlot) return
        if (episodeFocusSlotAvailable(slot, layout.normalizedPage, layout.pageCount, visibleItemCount)) {
            requestFocus(slot)
        }
    }

    fun handleDirection(localIndex: Int, key: Key): Boolean {
        return handleManagedDpadNavigationKey(key) { direction ->
            val target = visualGridMoveTarget(
                index = localIndex,
                total = visibleItemCount,
                columns = layout.activeColumns,
                direction = direction,
            )
            when {
                target != null -> requestFocus(target)
                direction == VisualGridDirection.Left || direction == VisualGridDirection.Right -> {
                    changePageFromEdge(localIndex, direction)
                }
                direction == VisualGridDirection.Down && layout.pageCount > 1 -> {
                    episodePagerControlFocusSlotForCard(
                        localIndex = localIndex,
                        columns = layout.activeColumns,
                        page = layout.normalizedPage,
                        pageCount = layout.pageCount,
                    )?.let(::requestFocus)
                }
                else -> focusGridState?.requestFocusTarget(
                    index = focusIndexOffset + localIndex,
                    direction = direction,
                    exit = null,
                )
            }
        }
    }

    private fun changePageFromEdge(
        localIndex: Int,
        direction: VisualGridDirection,
    ): Boolean {
        val targetPage = layout.normalizedPage + if (direction == VisualGridDirection.Right) 1 else -1
        if (targetPage !in 0 until layout.pageCount) return false
        val targetCount = layout.itemCount(targetPage, totalItemCount)
        val targetLocalIndex = VisualGridPage(visibleItemCount, layout.activeColumns).horizontalTarget(
            sourceIndex = localIndex,
            targetCount = targetCount,
            direction = direction,
            targetColumns = balancedEpisodeColumns(targetCount, layout.columns),
        )
        return onChangePage(targetPage, targetLocalIndex)
    }
}

internal fun episodePagerControlFocusSlotForCard(
    localIndex: Int,
    columns: Int,
    page: Int,
    pageCount: Int,
): Int? {
    if (localIndex < 0 || columns <= 0 || pageCount <= 1 || page !in 0 until pageCount) return null
    val previousVisible = page > 0
    val nextVisible = page < pageCount - 1
    return when {
        !previousVisible -> EpisodeNextPageFocusSlot.takeIf { nextVisible }
        !nextVisible -> EpisodePreviousPageFocusSlot
        localIndex.mod(columns) * 2 < columns - 1 -> EpisodePreviousPageFocusSlot
        else -> EpisodeNextPageFocusSlot
    }
}

internal fun episodeCardFocusSlotAbovePagerControl(
    focusSlot: Int,
    visibleItemCount: Int,
    columns: Int,
): Int? {
    if (visibleItemCount <= 0 || columns <= 0) return null
    val lastRowStart = ((visibleItemCount - 1) / columns) * columns
    return when (focusSlot) {
        EpisodePreviousPageFocusSlot -> lastRowStart
        EpisodeJumpFocusSlot, EpisodeNextPageFocusSlot -> visibleItemCount - 1
        else -> null
    }
}

internal class EpisodePageRequest(val page: Int)

@Composable
internal fun EpisodeGridEffects(
    requestedPage: Int,
    pageRequest: EpisodePageRequest?,
    layout: EpisodeGridLayout,
    pagerState: PagerState,
    pendingFocusSlot: Int?,
    visibleItemCount: Int,
    navigator: EpisodeGridNavigator,
    onRequestedPageChange: (Int) -> Unit,
    onPageRequestHandled: (EpisodePageRequest) -> Unit,
    onPagerSettled: (Int) -> Unit,
    onPendingFocusHandled: () -> Unit,
    pointerDown: Boolean = false,
) {
    EpisodeGridPageAlignmentEffect(
        requestedPage = requestedPage,
        pageRequest = pageRequest,
        layout = layout,
        pagerState = pagerState,
        onRequestedPageChange = onRequestedPageChange,
        onPageRequestHandled = onPageRequestHandled,
    )
    EpisodeGridIdleAlignmentEffect(pagerState, pageRequest, pointerDown)
    EpisodeGridFocusRestoreEffect(
        layout = layout,
        pagerState = pagerState,
        pendingFocusSlot = pendingFocusSlot,
        visibleItemCount = visibleItemCount,
        navigator = navigator,
        onPendingFocusHandled = onPendingFocusHandled,
    )
    EpisodeGridSettledEffect(
        requestedPage = requestedPage,
        pageRequest = pageRequest,
        pageCount = layout.pageCount,
        pagerState = pagerState,
        onPagerSettled = onPagerSettled,
    )
}

@Composable
private fun EpisodeGridIdleAlignmentEffect(
    pagerState: PagerState,
    pageRequest: EpisodePageRequest?,
    pointerDown: Boolean,
) {
    val layerEnabled = LocalUiControlEffectsEnabled.current
    LaunchedEffect(pagerState, pageRequest, pointerDown, layerEnabled) {
        if (pageRequest != null || pointerDown || !layerEnabled) return@LaunchedEffect
        snapshotFlow {
            !pagerState.isScrollInProgress && abs(pagerState.currentPageOffsetFraction) > .001f
        }.collect { needsAlignment ->
            if (!needsAlignment) return@collect
            pagerState.alignIdlePage()
        }
    }
}

private suspend fun PagerState.alignIdlePage() {
    // A new gesture or request cancels this effect. Retry after an interrupted animation.
    do {
        withFrameNanos { }
        snapshotFlow { !isScrollInProgress }.first { it }
        if (abs(currentPageOffsetFraction) <= .001f) return
        try {
            animateScrollToPage(currentPage)
        } catch (_: CancellationException) {
            currentCoroutineContext().ensureActive()
        }
    } while (abs(currentPageOffsetFraction) > .001f)
}

internal fun Modifier.episodePagerPointerInput(onPointerDown: (Boolean) -> Unit): Modifier =
    pointerInput(onPointerDown) {
        awaitEachGesture {
            awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            onPointerDown(true)
            try {
                do {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                } while (event.changes.any { it.pressed })
            } finally {
                onPointerDown(false)
            }
        }
    }

@Composable
private fun EpisodeGridPageAlignmentEffect(
    requestedPage: Int,
    pageRequest: EpisodePageRequest?,
    layout: EpisodeGridLayout,
    pagerState: PagerState,
    onRequestedPageChange: (Int) -> Unit,
    onPageRequestHandled: (EpisodePageRequest) -> Unit,
) {
    LaunchedEffect(layout.normalizedPage, requestedPage) {
        if (requestedPage != layout.normalizedPage) {
            onRequestedPageChange(layout.normalizedPage)
        }
    }
    UiControlEffect(
        pageRequest,
        operation = UiControlOperation.PageTransitionLatest,
        enabled = pageRequest != null,
    ) {
        // Only explicit navigation requests align the pager. Observing a completed
        // swipe must not start an animation over the user's next gesture.
        val request = pageRequest ?: return@UiControlEffect
        val target = request.page.coerceIn(0, layout.pageCount - 1)
        try {
            if (pagerState.currentPage != target || pagerState.currentPageOffsetFraction != 0f) {
                if (abs(pagerState.currentPage - target) > 1) pagerState.scrollToPage(target)
                else pagerState.animateScrollToPage(target)
            }
        } finally {
            onPageRequestHandled(request)
        }
    }
}

@Composable
private fun EpisodeGridFocusRestoreEffect(
    layout: EpisodeGridLayout,
    pagerState: PagerState,
    pendingFocusSlot: Int?,
    visibleItemCount: Int,
    navigator: EpisodeGridNavigator,
    onPendingFocusHandled: () -> Unit,
) {
    val pageAligned by remember(pagerState) {
        derivedStateOf { abs(pagerState.currentPageOffsetFraction) <= .001f }
    }
    val canRestoreFocus = shouldRestoreEpisodeGridFocus(
        pendingFocusSlot = pendingFocusSlot,
        targetPage = layout.normalizedPage,
        settledPage = pagerState.settledPage,
        scrollInProgress = pagerState.isScrollInProgress,
    ) && pageAligned
    UiControlEffect(
        layout.normalizedPage,
        pendingFocusSlot,
        visibleItemCount,
        pagerState.settledPage,
        pagerState.isScrollInProgress,
        enabled = canRestoreFocus,
    ) {
        val targetFocusSlot = pendingFocusSlot ?: return@UiControlEffect
        repeat(6) {
            withFrameNanos { }
            if (navigator.requestFocus(targetFocusSlot)) {
                onPendingFocusHandled()
                return@UiControlEffect
            }
        }
        onPendingFocusHandled()
    }
}

@Composable
private fun EpisodeGridSettledEffect(
    requestedPage: Int,
    pageRequest: EpisodePageRequest?,
    pageCount: Int,
    pagerState: PagerState,
    onPagerSettled: (Int) -> Unit,
) {
    val latestRequestedPage by rememberUpdatedState(requestedPage)
    val latestPageRequest by rememberUpdatedState(pageRequest)
    val latestOnPagerSettled by rememberUpdatedState(onPagerSettled)
    LaunchedEffect(pagerState, pageCount) {
        snapshotFlow {
            pagerState.settledPage.coerceIn(0, pageCount - 1)
                .takeUnless { pagerState.isScrollInProgress || latestPageRequest != null || abs(pagerState.currentPageOffsetFraction) > .001f }
        }
            .filterNotNull()
            .collect { page ->
                if (page != latestRequestedPage) {
                    latestOnPagerSettled(page)
                }
            }
    }
}

internal fun shouldRestoreEpisodeGridFocus(
    pendingFocusSlot: Int?,
    targetPage: Int,
    settledPage: Int,
    scrollInProgress: Boolean,
): Boolean {
    return pendingFocusSlot != null && settledPage == targetPage && !scrollInProgress
}

// VideoPickerPresentation
private const val EpisodeProgressMinVisibleFraction = 0.08f

internal data class VideoPickerPresentation(
    val selectedSourceKey: String?,
    val selectedVoiceKey: String,
    val displayVideos: List<VideoVariant>,
    val episodeViewsByKey: Map<String, Long>,
)

internal fun List<VideoVariant>.pickerVoiceKey(selectedGroup: String?): String? {
    if (selectedGroup != null) {
        firstOrNull { it.groupKey == selectedGroup }?.let { return it.downloadPlanVoiceKey }
        if (any { it.downloadPlanVoiceKey == selectedGroup }) return selectedGroup
    }
    return siteDefaultVoiceKey() ?: firstOrNull()?.downloadPlanVoiceKey
}

/** The API returns all sources together. Index once, even when switching voices. */
internal class EpisodeCatalog(val videos: List<VideoVariant>) {
    private val episodes = linkedMapOf<String, MutableList<VideoVariant>>()
    private val views = mutableMapOf<String, Long>()
    val episodeCount: Int get() = episodes.size
    private val numberedCount: Int

    init {
        val counted = hashSetOf<Long>()
        var numbered = 0
        for (video in videos) {
            val key = video.matchingEpisodeKey
            episodes.getOrPut(key) {
                if ((key.toIntOrNull() ?: 0) > 0) numbered++
                mutableListOf()
            }.add(video)
            if (counted.add(video.id)) views[key] = (views[key] ?: 0L) + video.views
        }
        numberedCount = numbered
    }

    // Fractional extras (e.g. 1168.5) remain playable but cannot fill a gap in the aired series.
    fun availabilityCount(episodeAired: Int): Int =
        if (episodeAired > 0 && numberedCount > 0) numberedCount else episodeCount

    fun presentation(selectedGroup: String?): VideoPickerPresentation {
        val source = selectedGroup?.takeIf { key -> videos.any { it.groupKey == key } }
        val voice = checkNotNull(videos.pickerVoiceKey(selectedGroup))
        return VideoPickerPresentation(source, voice, EpisodeList(episodes.values, source, voice), views)
    }
}

/** Resolve sources only for pages being read. Ambiguous episode numbers and ties
 * need the selected variant earlier to preserve the player's exact ordering. */
internal class EpisodeChoice(private val variants: List<VideoVariant>, source: String?, voice: String?) {
    val selected by lazy { checkNotNull(variants.preferredEpisodeVariant(source, voice)) }
    private val order = variants.first().playerOrder.let { first ->
        if (variants.all { it.playerOrder.compareTo(first) == 0 }) first else selected.playerOrder
    }

    fun numberLabel(): String {
        val first = variants.first()
        return if (first.episode.isNotBlank() && variants.all { it.episode == first.episode }) {
            first.shortEpisodeNumberLabel()
        } else selected.shortEpisodeNumberLabel()
    }

    companion object {
        val ordering = compareBy<EpisodeChoice> { it.order }.thenComparator { a, b ->
            playerEpisodeOrder.compare(a.selected, b.selected)
        }
    }
}

private class EpisodeList(
    groups: Collection<List<VideoVariant>>,
    source: String?,
    voice: String,
) : AbstractList<VideoVariant>(), RandomAccess {
    private val ordered = groups.map { EpisodeChoice(it, source, voice) }.sortedWith(EpisodeChoice.ordering)

    override val size get() = ordered.size
    override fun get(index: Int) = ordered[index].selected
    fun numberAt(index: Int) = ordered[index].numberLabel()
}

internal fun List<VideoVariant>.episodeNumberAt(index: Int): String =
    if (this is EpisodeList) numberAt(index) else get(index).shortEpisodeNumberLabel()

internal fun PlaybackProgress.watchProgressFraction(): Float {
    if (positionMs <= 0L) return 0f
    val duration = durationMs.takeIf { it > 0L } ?: return EpisodeProgressMinVisibleFraction
    return (positionMs.toFloat() / duration.toFloat())
        .coerceIn(EpisodeProgressMinVisibleFraction, 1f)
}

internal fun PlaybackProgress.safeResumePositionMs(): Long? {
    val knownDurationMs = durationMs.takeIf { it > 0L }
    val safePositionMs = if (knownDurationMs != null) {
        positionMs.coerceIn(0L, (knownDurationMs - 5_000L).coerceAtLeast(0L))
    } else {
        positionMs.coerceAtLeast(0L)
    }
    return safePositionMs.takeIf { it > 0L }
}

// VideoPickerRuntime
@Composable
internal fun VideoPickerModern(
    catalog: EpisodeCatalog,
    selectedGroup: String?,
    modifier: Modifier = Modifier,
    playbackHistory: List<PlaybackProgress> = emptyList(),
    onSelectGroup: (String) -> Unit,
    onPlayVideo: (VideoVariant) -> Unit,
    onPlayVideoWithResumeChoice: (VideoVariant, Long) -> Unit,
    forcedOfflineMode: Boolean,
    focusGridState: VisualFocusGridState? = null,
    focusIndexOffset: Int = 0,
    focusBlockKey: Any? = null,
) {
    if (catalog.videos.isEmpty()) {
        EmptyPane(
            message = uiText(UiStringKey.NoVideosForThisAnimeYet),
            modifier = modifier,
        )
        return
    }

    val presentation = remember(catalog, selectedGroup) { catalog.presentation(selectedGroup) }
    Column(
        modifier = modifier.padding(bottom = 12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        EpisodeGrid(
            allVideos = catalog.videos,
            displayVideos = presentation.displayVideos,
            episodeViewsByKey = presentation.episodeViewsByKey,
            playbackHistory = playbackHistory,
            stateResetKey = presentation.selectedVoiceKey,
            onSelectGroup = onSelectGroup,
            forcedOfflineMode = forcedOfflineMode,
            onPlayVideo = onPlayVideo,
            onPlayVideoWithResumeChoice = onPlayVideoWithResumeChoice,
            focusGridState = focusGridState,
            focusIndexOffset = focusIndexOffset,
            focusBlockKey = focusBlockKey,
        )
    }
}

// VideoPickerGrid
private class EpisodePagingState(
    initialLayout: EpisodeGridLayout,
    private val itemCount: Int,
    private val moveAnchor: (Int) -> Unit,
) {
    private val layout = initialLayout
    private var targetPage = initialLayout.normalizedPage
    var request by mutableStateOf<EpisodePageRequest?>(EpisodePageRequest(targetPage))
    var pendingSlot by mutableStateOf<Int?>(null)

    fun changePage(page: Int, requestedSlot: Int?): Boolean {
        if (page !in 0 until layout.pageCount || page == targetPage) return false
        val count = layout.itemCount(page, itemCount)
        pendingSlot = requestedSlot?.takeIf { episodeFocusSlotAvailable(it, page, layout.pageCount, count) }
        moveAnchor(page * layout.pageSize + (pendingSlot?.takeIf { it in 0 until count } ?: 0))
        targetPage = page
        request = EpisodePageRequest(page)
        return true
    }

    fun jumpTo(index: Int) {
        val slot = index % layout.pageSize
        if (!changePage(index / layout.pageSize, slot)) {
            moveAnchor(index)
            pendingSlot = slot
        }
    }

    fun settle(page: Int) {
        targetPage = page
        pendingSlot = null
        moveAnchor(page * layout.pageSize)
    }
}

@Composable
internal fun EpisodeGrid(
    allVideos: List<VideoVariant>,
    displayVideos: List<VideoVariant>,
    episodeViewsByKey: Map<String, Long>,
    playbackHistory: List<PlaybackProgress>,
    stateResetKey: String,
    forcedOfflineMode: Boolean,
    onPlayVideo: (VideoVariant) -> Unit,
    onPlayVideoWithResumeChoice: (VideoVariant, Long) -> Unit,
    focusGridState: VisualFocusGridState?,
    focusIndexOffset: Int,
    focusBlockKey: Any?,
    onSelectGroup: ((String) -> Unit)? = null,
) {
    // A page number has a different meaning when the device unfolds. Keep an
    // episode index across column changes and only reset it for a different list.
    var anchor by remember(stateResetKey, displayVideos.size) { mutableIntStateOf(0) }
    var pointerDown by remember { mutableStateOf(false) }
    val onPointerDown = remember { { down: Boolean -> pointerDown = down } }
    val jumpFocus = remember { FocusRequester() }
    val voiceFocus = remember { FocusRequester() }
    var jumpOpen by remember { mutableStateOf(false) }
    var highlighted by remember(stateResetKey, displayVideos) { mutableStateOf<Int?>(null) }
    val previousPageFocusRequester = remember { FocusRequester() }
    val nextPageFocusRequester = remember { FocusRequester() }

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = EpisodeGridHorizontalPadding),
    ) {
        val layout = episodeLayoutAtAnchor(maxWidth, displayVideos.size, anchor, episodeTextScale())
        val paging = remember(stateResetKey, displayVideos.size, layout.pageSize) {
            EpisodePagingState(layout, displayVideos.size) { anchor = it }
        }
        val visibleItemCount = layout.pageEnd - layout.pageStart
        val localFocusRequesters = remember(layout.normalizedPage, visibleItemCount) {
            List(visibleItemCount) { FocusRequester() }
        }
        val pagerState = rememberPagerState(
            initialPage = layout.normalizedPage,
            pageCount = { layout.pageCount },
        )

        fun focusRequesterAt(slot: Int) = episodeSlotRequester(
            slot, focusGridState, focusIndexOffset, localFocusRequesters,
            previousPageFocusRequester, jumpFocus, nextPageFocusRequester,
        )

        val navigator = EpisodeGridNavigator(
            layout = layout,
            totalItemCount = displayVideos.size,
            visibleItemCount = visibleItemCount,
            focusGridState = focusGridState,
            focusIndexOffset = focusIndexOffset,
            requestFocusAt = { focusSlot -> focusRequesterAt(focusSlot)?.requestFocusSafely() == true },
            onChangePage = paging::changePage,
        )
        EpisodeGridEffects(
            requestedPage = layout.normalizedPage,
            pageRequest = paging.request,
            layout = layout,
            pagerState = pagerState,
            pendingFocusSlot = paging.pendingSlot,
            visibleItemCount = visibleItemCount,
            navigator = navigator,
            onRequestedPageChange = paging::settle,
            onPageRequestHandled = { if (paging.request === it) paging.request = null },
            onPagerSettled = paging::settle,
            onPendingFocusHandled = { paging.pendingSlot = null },
            pointerDown = pointerDown,
        )
        val canChoose = onSelectGroup != null && remember(allVideos) {
            val first = allVideos.firstOrNull()?.downloadPlanVoiceKey
            allVideos.any { it.downloadPlanVoiceKey != first }
        }
        if (jumpOpen) EpisodeJumpDialog(
            videos = displayVideos, layout = layout, onClose = { jumpOpen = false },
            onSelect = { index ->
                jumpOpen = false
                highlighted = index
                paging.jumpTo(index)
            },
        )
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (onSelectGroup != null) {
                EpisodeVoiceSelector(
                    allVideos, stateResetKey,
                    Modifier.fillMaxWidth().focusRequester(voiceFocus)
                        .focusProperties { down = focusRequesterAt(0) ?: FocusRequester.Default },
                    onSelectGroup,
                )
            }
            EpisodeGridPager(
                allVideos = allVideos,
                displayVideos = displayVideos,
                playbackHistory = playbackHistory,
                episodeViewsByKey = episodeViewsByKey,
                pagerState = pagerState,
                layout = layout,
                focusBinding = EpisodeGridFocusBinding(
                    focusGridState = focusGridState,
                    focusIndexOffset = focusIndexOffset,
                    focusBlockKey = focusBlockKey,
                    requesterAt = ::focusRequesterAt,
                    onDirection = { slot, key ->
                        navigator.routeEpisodeDirection(slot, key, if (canChoose) voiceFocus else null, layout.activeColumns)
                    },
                    onPagerControlDirection = navigator::handlePagerControlDirection,
                    onJump = { jumpOpen = true },
                    highlight = highlighted?.takeIf { it in layout.pageStart until layout.pageEnd }?.minus(layout.pageStart),
                ),
                playbackBinding = EpisodePlaybackBinding(
                    selectedVoice = stateResetKey,
                    forcedOfflineMode = forcedOfflineMode,
                    onPlayVideo = onPlayVideo,
                    onPlayVideoWithResumeChoice = onPlayVideoWithResumeChoice,
                ),
                onPageSelected = { page, focusSlot -> paging.changePage(page, focusSlot) },
                onPointerDown = onPointerDown,
            )
        }
    }
}

private fun episodeSlotRequester(
    slot: Int,
    focusGridState: VisualFocusGridState?,
    offset: Int,
    items: List<FocusRequester>,
    previous: FocusRequester,
    jump: FocusRequester,
    next: FocusRequester,
): FocusRequester? {
    if (slot !in 0 until EpisodeGridFocusCapacity) return null
    focusGridState?.requester(offset + slot)?.let { return it }
    return when (slot) {
        EpisodePreviousPageFocusSlot -> previous
        EpisodeJumpFocusSlot -> jump
        EpisodeNextPageFocusSlot -> next
        else -> items.getOrNull(slot)
    }
}

private fun EpisodeGridNavigator.routeEpisodeDirection(slot: Int, key: Key, voice: FocusRequester?, columns: Int): Boolean =
    if (voice != null && slot < columns && key == Key.DirectionUp) voice.requestFocusSafely()
    else handleDirection(slot, key)

// VideoPickerGridContent
internal data class EpisodeGridFocusBinding(
    val focusGridState: VisualFocusGridState?,
    val focusIndexOffset: Int,
    val focusBlockKey: Any?,
    val requesterAt: (Int) -> FocusRequester?,
    val onDirection: (localIndex: Int, key: Key) -> Boolean,
    val onPagerControlDirection: (focusSlot: Int, key: Key) -> Boolean,
    val onJump: () -> Unit = {},
    val highlight: Int? = null,
)

internal data class EpisodePlaybackBinding(
    val forcedOfflineMode: Boolean,
    val onPlayVideo: (VideoVariant) -> Unit,
    val onPlayVideoWithResumeChoice: (VideoVariant, Long) -> Unit,
    val selectedVoice: String,
) {
    fun play(video: VideoVariant, watchProgress: PlaybackProgress?, enabled: Boolean) {
        if (!enabled) return
        val resumePositionMs = watchProgress?.safeResumePositionMs()
        if (resumePositionMs != null) {
            onPlayVideoWithResumeChoice(video, resumePositionMs)
        } else {
            onPlayVideo(video)
        }
    }
}
@Composable
internal fun EpisodeGridPager(
    allVideos: List<VideoVariant>,
    displayVideos: List<VideoVariant>,
    playbackHistory: List<PlaybackProgress>,
    episodeViewsByKey: Map<String, Long>,
    pagerState: PagerState,
    layout: EpisodeGridLayout,
    focusBinding: EpisodeGridFocusBinding,
    playbackBinding: EpisodePlaybackBinding,
    onPageSelected: (page: Int, focusSlot: Int?) -> Unit,
    onPointerDown: (Boolean) -> Unit = {},
) {
    val downloadedVariantsByEpisode = remember(allVideos, playbackBinding.selectedVoice) {
        indexDownloadedEpisodeVariants(allVideos, playbackBinding.selectedVoice)
    }
    val progressIndex = remember(playbackHistory) { EpisodeProgressIndex(playbackHistory) }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .focusGroup(),
        verticalArrangement = Arrangement.spacedBy(EpisodeGridGap),
    ) {
        HorizontalPager(
            state = pagerState,
            beyondViewportPageCount = 0,
            pageSpacing = EpisodeGridGap,
            verticalAlignment = Alignment.Top,
            modifier = Modifier
                .fillMaxWidth()
                .episodePagerHeight(layout, displayVideos.size, pagerState)
                .episodePagerPointerInput(onPointerDown),
        ) { page ->
            EpisodeGridPage(
                page = page,
                downloadedVariantsByEpisode = downloadedVariantsByEpisode,
                displayVideos = displayVideos,
                progressIndex = progressIndex,
                episodeViewsByKey = episodeViewsByKey,
                layout = layout,
                focusBinding = focusBinding,
                playbackBinding = playbackBinding,
            )
        }
        if (layout.pageCount > 1) {
            EpisodePagerControls(
                page = layout.normalizedPage,
                pageCount = layout.pageCount,
                start = layout.pageStart + 1,
                end = layout.pageEnd,
                total = displayVideos.size,
                focusBinding = focusBinding,
                onPageSelected = onPageSelected,
            )
        }
    }
}

// Keep page contents at their natural size while the viewport follows the swipe into the last page.
private fun Modifier.episodePagerHeight(grid: EpisodeGridLayout, total: Int, pager: PagerState): Modifier {
    if (grid.pageCount == 1) return height(grid.pageContentHeight)
    val full = grid.heightFor(grid.pageSize)
    val last = grid.heightFor(grid.itemCount(grid.pageCount - 1, total))
    if (last == full) return height(full)
    return clipToBounds().layout { measurable, constraints ->
        val content = measurable.measure(constraints)
        val distance = (grid.pageCount - 1 - pager.currentPage - pager.currentPageOffsetFraction).coerceIn(0f, 1f)
        val height = lerp(last, full, distance).roundToPx().coerceIn(constraints.minHeight, content.height)
        layout(content.width, height) { content.placeRelative(0, 0) }
    }.height(full)
}

@Composable
private fun EpisodeGridPage(
    page: Int,
    downloadedVariantsByEpisode: Map<String, List<VideoVariant>>,
    displayVideos: List<VideoVariant>,
    progressIndex: EpisodeProgressIndex,
    episodeViewsByKey: Map<String, Long>,
    layout: EpisodeGridLayout,
    focusBinding: EpisodeGridFocusBinding,
    playbackBinding: EpisodePlaybackBinding,
) {
    val pageStart = visualGridPageStart(page, layout.pageSize, displayVideos.size)
    val pageEnd = (pageStart + layout.pageSize).coerceAtMost(displayVideos.size)
    val pageVideos = displayVideos.subList(pageStart, pageEnd)
    val columns = balancedEpisodeColumns(pageVideos.size, layout.columns)
    val pageRows = remember(pageVideos, columns) { pageVideos.chunked(columns) }
    val activePage = page == layout.normalizedPage
    val activeItemCount = layout.pageEnd - layout.pageStart

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .focusProperties { canFocus = activePage }
            .focusGroup(),
        verticalArrangement = Arrangement.spacedBy(EpisodeGridGap),
    ) {
        pageRows.forEachIndexed { rowIndex, rowVideos ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(EpisodeGridGap),
            ) {
                rowVideos.forEachIndexed { columnIndex, video ->
                    val localIndex = rowIndex * columns + columnIndex
                    key("episode-grid:$page:$rowIndex:$columnIndex:${video.id}:${video.groupKey}:${video.episode}") {
                        EpisodeGridCard(
                            video = video,
                            localIndex = localIndex,
                            activePage = activePage,
                            activeItemCount = activeItemCount,
                            downloadedVariants = downloadedVariantsByEpisode[video.matchingEpisodeKey].orEmpty(),
                            progressIndex = progressIndex,
                            episodeViews = episodeViewsByKey[video.matchingEpisodeKey] ?: video.views,
                            compact = layout.compactCards,
                            focusBinding = focusBinding,
                            playbackBinding = playbackBinding,
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
                repeat(columns - rowVideos.size) {
                    Spacer(modifier = Modifier.weight(1f))
                }
            }
        }
    }
}

@Composable
private fun EpisodeGridCard(
    video: VideoVariant,
    localIndex: Int,
    activePage: Boolean,
    activeItemCount: Int,
    downloadedVariants: List<VideoVariant>,
    progressIndex: EpisodeProgressIndex,
    episodeViews: Long,
    compact: Boolean,
    focusBinding: EpisodeGridFocusBinding,
    playbackBinding: EpisodePlaybackBinding,
    modifier: Modifier = Modifier,
) {
    val canUseActivePageFocus = visualGridActivePageLocalIndex(
        activePage = activePage,
        localIndex = localIndex,
        activeTotal = activeItemCount,
    )
    val enabled = !playbackBinding.forcedOfflineMode || video.isOfflineAvailable
    val watchProgress = remember(progressIndex, video) {
        progressIndex.progressFor(video)
    }
    val focusModifier = Modifier.episodeCardFocusModifier(
        video = video,
        localIndex = localIndex,
        canUseActivePageFocus = canUseActivePageFocus,
        focusBinding = focusBinding,
    )
    EpisodeCard(
        video = video,
        episodeViews = episodeViews,
        watchProgress = watchProgress,
        downloadedVariants = downloadedVariants,
        enabled = enabled,
        onClick = { playbackBinding.play(video, watchProgress, enabled) },
        compact = compact,
        fallbackVoice = playbackBinding.selectedVoice != video.downloadPlanVoiceKey,
        modifier = modifier.then(focusModifier).then(
            if (activePage && localIndex == focusBinding.highlight) Modifier.border(2.dp, MaterialTheme.colorScheme.primary, YummyRadii.smallShape)
            else Modifier
        ),
    )
}

internal fun indexDownloadedEpisodeVariants(
    videos: List<VideoVariant>,
    selectedVoice: String,
): Map<String, List<VideoVariant>> = videos
    .filter { it.isOfflineAvailable && it.downloadPlanVoiceKey == selectedVoice }
    .groupBy(VideoVariant::matchingEpisodeKey)

@Composable
private fun Modifier.episodeCardFocusModifier(
    video: VideoVariant,
    localIndex: Int,
    canUseActivePageFocus: Boolean,
    focusBinding: EpisodeGridFocusBinding,
): Modifier {
    val focusRequester = focusBinding.requesterAt(localIndex)
        ?.takeIf { canUseActivePageFocus }
        ?: return this
    var episodeCardFocused by remember(video.id, video.groupKey, video.episode) {
        mutableStateOf(false)
    }
    val focusModifier = if (focusBinding.focusGridState != null) {
        this.visualFocusGridItem(
            state = focusBinding.focusGridState,
            index = focusBinding.focusIndexOffset + localIndex,
            horizontal = false,
            vertical = false,
            blockKey = focusBinding.focusBlockKey,
            blockEntryIndex = focusBinding.focusIndexOffset + localIndex,
        )
    } else {
        this.focusRequester(focusRequester)
    }
    return focusModifier
        .navigationKeyPolicy { event ->
            episodeCardFocused &&
                event.type == KeyEventType.KeyDown &&
                focusBinding.onDirection(localIndex, event.key)
        }
        .onFocusChanged { focusState ->
            episodeCardFocused = focusState.isFocused
        }
}

@Composable
private fun ColumnScope.EpisodePagerControls(
    page: Int,
    pageCount: Int,
    start: Int,
    end: Int,
    total: Int,
    focusBinding: EpisodeGridFocusBinding,
    onPageSelected: (page: Int, focusSlot: Int?) -> Unit,
) {
    Row(
        modifier = Modifier.align(Alignment.CenterHorizontally)
            .background(MaterialTheme.colorScheme.secondaryContainer, YummyRadii.actionShape),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        EpisodePagerControlButton(
            enabled = page > 0,
            text = uiText(UiStringKey.Previous),
            focusSlot = EpisodePreviousPageFocusSlot,
            targetPage = page - 1,
            pageCount = pageCount,
            focusBinding = focusBinding,
            onPageSelected = onPageSelected,
        )
        val divider = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.18f)
        VerticalDivider(Modifier.height(20.dp), color = divider)
        val jumpLabel = uiText(R.string.ux_jump_episode)
        ShelfActionSurface(
            modifier = Modifier.weight(1f, fill = false)
                .widthIn(min = 152.dp * LocalDensity.current.fontScale.coerceAtLeast(1f))
                .heightIn(min = YummySizes.actionSize)
                .episodePagerControlFocus(focusBinding, EpisodeJumpFocusSlot)
                .semantics {
                    role = Role.Button
                    contentDescription = jumpLabel
                },
            primary = false,
            enabled = true,
            loading = false,
            onClick = focusBinding.onJump,
        ) { _, focused ->
            Row(
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    "$start–$end ${uiText(UiStringKey.Of)} $total",
                    modifier = Modifier.weight(1f, fill = false),
                    style = MaterialTheme.typography.labelLarge,
                    textAlign = TextAlign.Center,
                    autoSize = TextAutoSize.StepBased(10.sp, MaterialTheme.typography.labelLarge.fontSize),
                    maxLines = 2,
                )
                Icon(
                    Icons.Default.ExpandMore, contentDescription = null, modifier = Modifier.size(20.dp),
                    tint = if (focused) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.primary,
                )
            }
        }
        VerticalDivider(Modifier.height(20.dp), color = divider)
        EpisodePagerControlButton(
            enabled = page < pageCount - 1,
            text = uiText(UiStringKey.Next6ff11d),
            focusSlot = EpisodeNextPageFocusSlot,
            targetPage = page + 1,
            pageCount = pageCount,
            focusBinding = focusBinding,
            onPageSelected = onPageSelected,
        )
    }
}

@Composable
private fun EpisodePagerControlButton(
    enabled: Boolean,
    text: String,
    focusSlot: Int,
    targetPage: Int,
    pageCount: Int,
    focusBinding: EpisodeGridFocusBinding,
    onPageSelected: (page: Int, focusSlot: Int?) -> Unit,
) {
    DialogActionIconButton(
        enabled = enabled,
        icon = if (focusSlot == EpisodePreviousPageFocusSlot) Icons.Default.ChevronLeft else Icons.Default.ChevronRight,
        label = text,
        onClick = {
            onPageSelected(
                targetPage,
                episodePageControlFocusSlot(
                    preferredSlot = focusSlot,
                    targetPage = targetPage,
                    pageCount = pageCount,
                ),
            )
        },
        modifier = if (enabled) Modifier.episodePagerControlFocus(focusBinding, focusSlot) else Modifier,
    )
}

private fun Modifier.episodePagerControlFocus(
    focusBinding: EpisodeGridFocusBinding,
    focusSlot: Int,
): Modifier {
    val focusRequester = focusBinding.requesterAt(focusSlot) ?: return this
    val focusModifier = if (focusBinding.focusGridState != null) {
        Modifier.visualFocusGridItem(
            state = focusBinding.focusGridState,
            index = focusBinding.focusIndexOffset + focusSlot,
            horizontal = false,
            vertical = false,
            blockKey = focusBinding.focusBlockKey,
            blockEntryIndex = focusBinding.focusIndexOffset + focusSlot,
        )
    } else {
        Modifier.focusRequester(focusRequester)
    }
    return then(focusModifier)
        .navigationKeyPolicy { event ->
            event.type == KeyEventType.KeyDown &&
                focusBinding.onPagerControlDirection(focusSlot, event.key)
        }
}

internal fun episodePageControlFocusSlot(
    preferredSlot: Int,
    targetPage: Int,
    pageCount: Int,
): Int? {
    if (targetPage !in 0 until pageCount) return null
    if (preferredSlot == EpisodePreviousPageFocusSlot && targetPage > 0) return preferredSlot
    if (preferredSlot == EpisodeNextPageFocusSlot && targetPage < pageCount - 1) return preferredSlot
    return when {
        targetPage > 0 -> EpisodePreviousPageFocusSlot
        targetPage < pageCount - 1 -> EpisodeNextPageFocusSlot
        else -> null
    }
}

internal fun episodeFocusSlotAvailable(
    focusSlot: Int,
    targetPage: Int,
    pageCount: Int,
    targetItemCount: Int,
): Boolean {
    return focusSlot in 0 until targetItemCount ||
        focusSlot == EpisodeJumpFocusSlot && pageCount > 1 ||
        focusSlot == EpisodePreviousPageFocusSlot && targetPage > 0 ||
        focusSlot == EpisodeNextPageFocusSlot && targetPage < pageCount - 1
}

// VideoPickerGridLayout
internal val EpisodeGridHorizontalPadding = 16.dp
internal val EpisodeGridGap = 8.dp
internal val EpisodeCardDefaultHeight = 58.dp
internal val EpisodeCardCompactHeight = 56.dp

private val EpisodeCardMinWidth = 148.dp
private const val EpisodeGridCollapsedRows = 4
private const val EpisodeGridMaxColumns = 5
// Keep these slots adjacent and in visual order for horizontal D-pad navigation.
internal const val EpisodePreviousPageFocusSlot = EpisodeGridMaxColumns * EpisodeGridCollapsedRows
internal const val EpisodeJumpFocusSlot = EpisodePreviousPageFocusSlot + 1
internal const val EpisodeNextPageFocusSlot = EpisodeJumpFocusSlot + 1
internal const val EpisodeGridFocusCapacity = EpisodeNextPageFocusSlot + 1

internal data class EpisodeGridLayout(
    val columns: Int,
    val compactCards: Boolean,
    val cardHeight: Dp,
    val pageSize: Int,
    val pageCount: Int,
    val normalizedPage: Int,
    val pageStart: Int,
    val pageEnd: Int,
) {
    val activeColumns: Int get() = balancedEpisodeColumns(pageEnd - pageStart, columns)
    val pageContentHeight: Dp get() = heightFor(pageEnd - pageStart)

    fun heightFor(count: Int): Dp {
        val rows = ((count + columns - 1) / columns).coerceAtLeast(1)
        return cardHeight * rows + EpisodeGridGap * (rows - 1)
    }

    fun itemCount(page: Int, total: Int): Int {
        val start = visualGridPageStart(page, pageSize, total)
        return (total - start).coerceIn(0, pageSize)
    }
}
@Composable
internal fun episodeTextScale(): Float =
    androidx.compose.ui.platform.LocalDensity.current.fontScale.coerceAtLeast(1f)

internal fun episodeCardHeight(compact: Boolean, fontScale: Float): Dp =
    (if (compact) EpisodeCardCompactHeight else EpisodeCardDefaultHeight) + 38.dp * (fontScale - 1f)

internal fun episodeLayoutAtAnchor(width: Dp, itemCount: Int, anchor: Int, fontScale: Float): EpisodeGridLayout {
    val columns = episodeGridColumns(width, EpisodeCardMinWidth * fontScale)
    val pageSize = visualGridPageSize(columns, EpisodeGridCollapsedRows)
    return episodeGridLayout(width, itemCount, anchor / pageSize, fontScale)
}

internal fun episodeGridLayout(
    width: Dp,
    itemCount: Int,
    requestedPage: Int,
    fontScale: Float = 1f,
): EpisodeGridLayout {
    val capacity = episodeGridColumns(width, EpisodeCardMinWidth * fontScale)
    // Keep page boundaries stable. Only the arrangement within a short page changes.
    val columns = if (itemCount <= capacity * EpisodeGridCollapsedRows) {
        balancedEpisodeColumns(itemCount, capacity)
    } else capacity
    val estimatedCardWidth = (width - EpisodeGridGap * (columns - 1).coerceAtLeast(0).toFloat()) /
        columns.toFloat()
    val compactCards = estimatedCardWidth < 190.dp
    val cardHeight = episodeCardHeight(compactCards, fontScale)
    val pageSize = visualGridPageSize(columns, EpisodeGridCollapsedRows)
    val pageCount = visualGridPageCount(itemCount, pageSize)
    val normalizedPage = requestedPage.coerceIn(0, pageCount - 1)
    val pageStart = visualGridPageStart(normalizedPage, pageSize, itemCount)
    val pageEnd = (pageStart + pageSize).coerceAtMost(itemCount)

    return EpisodeGridLayout(
        columns = columns,
        compactCards = compactCards,
        cardHeight = cardHeight,
        pageSize = pageSize,
        pageCount = pageCount,
        normalizedPage = normalizedPage,
        pageStart = pageStart,
        pageEnd = pageEnd,
    )
}

private fun balancedEpisodeColumns(count: Int, capacity: Int): Int {
    if (count == 0) return capacity
    val rows = (count + capacity - 1) / capacity
    return (count + rows - 1) / rows
}

internal fun episodeGridColumns(width: Dp, minWidth: Dp = EpisodeCardMinWidth): Int {
    val columns = ((width.value + EpisodeGridGap.value) / (minWidth.value + EpisodeGridGap.value))
        .toInt()
    return columns.coerceIn(1, EpisodeGridMaxColumns)
}
