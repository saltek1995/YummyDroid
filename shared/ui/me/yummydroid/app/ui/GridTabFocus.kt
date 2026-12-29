package me.yummydroid.app.ui

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import kotlin.math.abs

// New input on a loading or empty page supersedes its pending handoff.
// Observe the preview pass so the card can start a new handoff on the same event.
internal fun Modifier.cancelGridTabEntryOnInput(tabs: GridTabFocus): Modifier = onPreviewKeyEvent {
    if (it.type == KeyEventType.KeyDown && tabs.hasPending) tabs.cancel()
    false
}.pointerInput(tabs) {
    awaitEachGesture {
        awaitFirstDown(requireUnconsumed = false)
        if (tabs.hasPending) tabs.cancel()
    }
}

// Keep the row's position in the viewport. The two tabs can have different scroll
// anchors, column counts, leading rows and toolbar insets.
internal class GridTabCell(val index: Int, val top: Int, val height: Int) {
    val center get() = top + height / 2
}

internal class GridTabEntry(val page: Int, private val step: Int, private val center: Int?) {
    fun target(cells: List<GridTabCell>): Int? {
        val row = cells.minByOrNull { abs(it.center - (center ?: 0)) }?.top ?: return null
        val indices = cells.asSequence().filter { it.top == row }.map { it.index }
        return if (step > 0) indices.minOrNull() else indices.maxOrNull()
    }
}

internal class GridTabPage(val focus: GridTabFocus, val index: Int) {
    val entry get() = focus.entry(index)

    fun step(grid: LazyGridState, gridIndex: Int, direction: VisualGridDirection, select: (Int) -> Boolean) =
        focus.step(index, if (direction == VisualGridDirection.Left) -1 else 1, grid, gridIndex, select)
}

// One pending move per tab strip. Only the destination can claim it. Retained
// pages and the source of a transition may still be composed at the same time.
internal class GridTabFocus {
    private var pending by mutableStateOf<GridTabEntry?>(null)

    val hasPending get() = pending != null

    fun entry(page: Int) = pending?.takeIf { it.page == page }

    fun cancel() { pending = null }

    fun step(page: Int, delta: Int, center: Int?, select: (Int) -> Boolean): Boolean {
        pending = GridTabEntry(page + delta, delta, center)
        if (select(delta)) return true
        cancel()
        return false
    }

    fun step(page: Int, delta: Int, grid: LazyGridState, gridIndex: Int, select: (Int) -> Boolean): Boolean {
        val layout = grid.layoutInfo
        val source = layout.visibleItemsInfo.firstOrNull { it.index == gridIndex }
        val center = source?.let { it.offset.y + layout.beforeContentPadding + it.size.height / 2 }
        return step(page, delta, center, select)
    }

    fun acknowledge(entry: GridTabEntry, index: Int, request: (Int) -> Boolean): Boolean {
        if (pending !== entry || !request(index)) return false
        if (pending === entry) cancel()
        return true
    }

    suspend fun restore(
        entry: GridTabEntry,
        grid: LazyGridState,
        count: Int,
        leading: Int = 0,
        request: (Int) -> Boolean,
    ): Boolean {
        if (count == 0) return false
        var scrolled = false
        return restoreBrowseFocusAfterLayout(attempts = 8, active = { pending === entry }) {
            val layout = grid.layoutInfo
            val cards = layout.visibleItemsInfo.mapNotNull { item ->
                val index = item.index - leading
                if (index !in 0 until count) return@mapNotNull null
                GridTabCell(index, item.offset.y + layout.beforeContentPadding, item.size.height)
            }
            val index = entry.target(cards)
            if (index != null) {
                acknowledge(entry, index, request)
            } else {
                // In a short viewport a banner or the paging footer can fill the entire grid.
                if (!scrolled && layout.totalItemsCount >= leading + count) {
                    scrolled = true
                    grid.scrollToItem(grid.firstVisibleItemIndex.coerceIn(leading, leading + count - 1))
                }
                false
            }
        }
    }
}

@Composable
internal fun GridTabFocus.Restore(
    page: Int,
    grid: LazyGridState,
    count: Int,
    leading: Int = 0,
    request: (Int) -> Boolean,
) {
    val entry = entry(page) ?: return
    val latest by rememberUpdatedState(request)
    LaunchedEffect(entry, grid, count, leading) {
        restore(entry, grid, count, leading) { latest(it) }
    }
}
