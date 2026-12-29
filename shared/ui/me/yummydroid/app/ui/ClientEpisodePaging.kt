package me.yummydroid.app.ui

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.pager.PagerState
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import kotlin.math.abs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first

// VideoPickerGridFocus
internal class EpisodeGridNavigator(
    private val layout: EpisodeGridLayout,
    private val totalItemCount: Int,
    private val visibleItemCount: Int,
    private val requestFocusAt: (Int) -> Boolean,
    private val onChangePage: (page: Int, targetLocalIndex: Int?) -> Boolean,
    private val centerPagerEntry: Boolean = false,
) {
    fun requestFocus(focusSlot: Int): Boolean {
        return requestFocusAt(focusSlot)
    }

    fun handlePagerControlDirection(focusSlot: Int, key: Key): Boolean {
        return handleManagedDpadNavigationKey(key) { direction ->
            when (direction) {
                VisualGridDirection.Left -> focusPagerNeighbor(focusSlot - 1)
                VisualGridDirection.Right -> focusPagerNeighbor(focusSlot + 1)
                VisualGridDirection.Up -> if (centerPagerEntry && visibleItemCount > 0) {
                    val columns = layout.activeColumns
                    val lastRow = (visibleItemCount - 1) / columns * columns
                    requestFocus(minOf(lastRow + columns / 2, visibleItemCount - 1))
                } else episodeCardFocusSlotAbovePagerControl(
                    focusSlot = focusSlot,
                    visibleItemCount = visibleItemCount,
                    columns = layout.activeColumns,
                )?.let(::requestFocus)
                VisualGridDirection.Down -> Unit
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
                    if (centerPagerEntry) requestFocus(EpisodeJumpFocusSlot)
                    else episodePagerControlFocusSlotForCard(
                        localIndex = localIndex,
                        columns = layout.activeColumns,
                        page = layout.normalizedPage,
                        pageCount = layout.pageCount,
                    )?.let(::requestFocus)
                }
                else -> Unit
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
    // Mouse clicks hide the ring but still need an immediate keyboard target when a button disappears.
    val keepFocus = LocalClientInput.current.mouse || showsKeyboardFocus()
    EpisodeControlEffect(
        pageRequest,
        pageTransition = true,
        enabled = pageRequest != null,
    ) {
        // Only explicit navigation requests align the pager. Observing a completed
        // swipe must not start an animation over the user's next gesture.
        val request = pageRequest ?: return@EpisodeControlEffect
        val target = request.page.coerceIn(0, layout.pageCount - 1)
        try {
            if (pagerState.currentPage != target || pagerState.currentPageOffsetFraction != 0f) {
                if (keepFocus || abs(pagerState.currentPage - target) > 1) pagerState.scrollToPage(target)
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
    EpisodeControlEffect(
        layout.normalizedPage,
        pendingFocusSlot,
        visibleItemCount,
        pagerState.settledPage,
        pagerState.isScrollInProgress,
        enabled = canRestoreFocus,
    ) {
        val targetFocusSlot = pendingFocusSlot ?: return@EpisodeControlEffect
        repeat(6) {
            withFrameNanos { }
            if (navigator.requestFocus(targetFocusSlot)) {
                onPendingFocusHandled()
                return@EpisodeControlEffect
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

internal class EpisodePagingState(
    initialLayout: EpisodeGridLayout,
    private val itemCount: Int,
    private val moveAnchor: (Int) -> Unit,
) {
    private val layout = initialLayout
    private var targetPage = initialLayout.normalizedPage
    var request by mutableStateOf<EpisodePageRequest?>(null)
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
