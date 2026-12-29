package me.yummydroid.app.ui

import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.withFrameNanos
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

// Only the latest directional move may claim a cell that was outside the viewport.
internal class FocusRequestJobRef(
    private val awaitFrame: suspend () -> Unit = { withFrameNanos { } },
) {
    private var job: Job? = null

    fun cancel() {
        job?.cancel()
        job = null
    }

    fun requestFocusWhenReady(index: Int, focusScope: CoroutineScope, requestItemFocus: (Int) -> Boolean) {
        cancel()
        job = focusScope.launch {
            repeat(8) {
                awaitFrame()
                if (requestItemFocus(index)) return@launch
            }
        }
    }
}

// BrowseGridFocusController
internal class BrowseGridFocusController(
    val gridState: LazyGridState,
    val itemCount: Int,
    val columns: Int,
    val leadingGridItemCount: Int,
    val currentFocusedIndex: () -> Int,
    val updateFocusedIndex: (Int) -> Unit,
    val requestItemFocus: (Int) -> Boolean,
    private val protectedTopPx: Float,
    private val protectedBottomPx: Float,
    private val focusedItemHeightPx: Float? = null,
    private val focusScope: CoroutineScope,
    private val focusRequestJob: FocusRequestJobRef,
) {
    fun rowStartIndex(index: Int): Int {
        return if (columns > 0) (index / columns) * columns else index
    }

    fun gridIndex(index: Int): Int = index + leadingGridItemCount

    fun cancelPendingRequest() {
        focusRequestJob.cancel()
    }

    suspend fun returnToFirstItem() {
        if (itemCount == 0) return
        // Back can cross many rows. Commit the new viewport before requesting focus.
        gridState.scrollToItem(0)
        val firstCard = gridIndex(0)
        if (firstCard > 0 && gridState.layoutInfo.visibleItemsInfo.none { it.index == firstCard }) {
            gridState.scrollToItem(firstCard)
        }
        updateFocusedIndex(0)
        if (!requestItemFocus(0)) focusItemAfterLayout(0)
    }

    private suspend fun focusItemAfterLayout(index: Int): Boolean {
        repeat(8) {
            withFrameNanos { }
            if (requestItemFocus(index)) return true
        }
        return false
    }

    suspend fun focusItemWhenVisible(index: Int): Boolean {
        if (index !in 0 until itemCount) return false
        val focusedImmediately = requestItemFocus(index)
        // A return to a visible card must preserve the exact scroll offset.
        if (!gridState.isReadable(index)) gridState.requestGridItemIntoFocusPosition(index)
        return focusedImmediately || focusItemAfterLayout(index)
    }

    fun moveFocusTo(index: Int): Boolean {
        if (index !in 0 until itemCount) return false
        cancelPendingRequest()
        val sourceIndex = currentFocusedIndex().takeIf { it in 0 until itemCount }
        val verticalMove = sourceIndex == null || rowStartIndex(index) != rowStartIndex(sourceIndex)
        updateFocusedIndex(index)
        val focusedImmediately = requestItemFocus(index)

        if (!verticalMove && focusedImmediately) {
            return true
        }

        if (verticalMove) {
            gridState.requestGridItemIntoFocusPosition(index)
        } else {
            gridState.scrollToItemIfNeeded(scrollIndexForRowStart(rowStartIndex(index)), 0)
        }
        if (!focusedImmediately) {
            focusRequestJob.requestFocusWhenReady(
                index = index,
                focusScope = focusScope,
                requestItemFocus = requestItemFocus,
            )
        }
        return true
    }

    private fun scrollIndexForRowStart(rowStart: Int): Int {
        return if (rowStart <= 0) 0 else gridIndex(rowStart)
    }

    private fun LazyGridState.isReadable(index: Int): Boolean {
        val layout = layoutInfo
        val card = layout.visibleItemsInfo.firstOrNull { it.index == gridIndex(index) } ?: return false
        val top = card.offset.y + layout.beforeContentPadding
        val bottom = layout.viewportSize.height - protectedBottomPx
        return top >= protectedTopPx && top + card.size.height <= bottom
    }

    private fun LazyGridState.requestGridItemIntoFocusPosition(index: Int) {
        val targetRowStart = rowStartIndex(index)
        if (targetRowStart == 0) {
            scrollToItemIfNeeded(0, 0)
            return
        }

        val scrollOffset = focusedGridScrollOffsetPx(
            itemHeight = focusedItemHeightPx ?: 0f,
            containerHeight = layoutInfo.viewportSize.height.toFloat(),
            protectedTopPx = protectedTopPx,
            protectedBottomPx = protectedBottomPx,
        )
        scrollToItemIfNeeded(scrollIndexForRowStart(targetRowStart), scrollOffset)
    }
}

@Composable
internal fun browseGridFocusController(
    gridState: LazyGridState,
    itemFocusRequesters: GridFocusRequesters,
    itemCount: Int,
    columns: Int,
    leadingGridItemCount: Int,
    currentFocusedIndex: () -> Int,
    updateFocusedIndex: (Int) -> Unit,
    protectedTopPx: Float,
    protectedBottomPx: Float,
    focusedItemHeightPx: Float,
    focusScope: CoroutineScope,
    focusRequestJob: FocusRequestJobRef = remember(gridState, columns) { FocusRequestJobRef() },
): BrowseGridFocusController {
    DisposableEffect(focusRequestJob) { onDispose(focusRequestJob::cancel) }
    // A day or column change can replace the registry while a move waits for layout.
    val currentRequesters by rememberUpdatedState(itemFocusRequesters)
    return BrowseGridFocusController(
        gridState = gridState,
        itemCount = itemCount,
        columns = columns,
        leadingGridItemCount = leadingGridItemCount,
        currentFocusedIndex = currentFocusedIndex,
        updateFocusedIndex = updateFocusedIndex,
        requestItemFocus = { currentRequesters.requestFocus(it) },
        protectedTopPx = protectedTopPx,
        protectedBottomPx = protectedBottomPx,
        focusedItemHeightPx = focusedItemHeightPx,
        focusScope = focusScope,
        focusRequestJob = focusRequestJob,
    )
}

private fun LazyGridState.scrollToItemIfNeeded(index: Int, scrollOffset: Int) {
    if (firstVisibleItemIndex == index && firstVisibleItemScrollOffset == scrollOffset) return
    requestScrollToItem(index, scrollOffset)
}

private fun focusedGridScrollOffsetPx(
    itemHeight: Float,
    containerHeight: Float,
    protectedTopPx: Float,
    protectedBottomPx: Float,
): Int {
    if (containerHeight <= 0f || itemHeight <= 0f) return 0
    val safeTop = protectedTopPx.coerceIn(0f, containerHeight)
    val safeBottom = (containerHeight - protectedBottomPx.coerceAtLeast(0f)).coerceIn(safeTop, containerHeight)
    val safeHeight = safeBottom - safeTop
    if (safeHeight <= 0f) return 0

    val targetItemTop = safeTop + (safeHeight - itemHeight) / 2f
    return (-targetItemTop).roundToInt()
}
