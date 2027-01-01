package me.yummydroid.app.ui

import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableIntState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import me.yummydroid.app.LibraryGridPosition
import me.yummydroid.app.LibraryPage
import me.yummydroid.app.data.Anime
import me.yummydroid.app.readyListOrEmpty

internal class LibraryGridViewport(
    initial: LibraryGridPosition,
    val grid: LazyGridState = LazyGridState(initial.first, initial.offset),
    focus: MutableIntState = mutableIntStateOf(initial.focused),
) {
    val selection = BrowseGridSelection()
    var focusedIndex by focus
    private var position = initial
    private var pending = true
    val restoreThrough get() = position.restoreThrough(grid.firstVisibleItemIndex, focusedIndex)

    fun keepMountedPage(currentCount: Int, replacement: LibraryPage): Boolean =
        (replacement.incomplete || replacement.paging.error != null) &&
            currentCount > restoreThrough && replacement.items.readyListOrEmpty().size <= restoreThrough

    @Composable
    fun Track(
        items: List<Anime>,
        active: Boolean,
        loading: Boolean,
        failed: Boolean,
        partial: Boolean,
        enteringFromEdge: Boolean,
        save: (LibraryGridPosition) -> Unit,
    ) {
        LaunchedEffect(this, active, items, loading, failed, partial) {
            if (!active) return@LaunchedEffect
            if (!position.canRestore(items.size, partial || failed)) {
                pending = true
                return@LaunchedEffect
            }
            if (loading || failed) return@LaunchedEffect
            if (pending) restorePosition(items, enteringFromEdge)
            // Let the new items replace the old layout before observing its visible range.
            withFrameNanos { }
            snapshotFlow { visiblePosition(items) }.collect { next ->
                if (next != null) {
                    position = next
                    save(next)
                }
            }
        }
    }

    private fun restorePosition(items: List<Anime>, enteringFromEdge: Boolean) {
        // Loading and retry footers can be the only measured row until the data arrives.
        if (!enteringFromEdge) {
            focusedIndex = position.focusIndex(items)
            if (position.first != grid.firstVisibleItemIndex || position.offset != grid.firstVisibleItemScrollOffset) {
                grid.requestScrollToItem(position.first.coerceAtMost(items.lastIndex), position.offset)
            }
        }
        pending = false
    }

    private fun visiblePosition(items: List<Anime>): LibraryGridPosition? {
        val visible = grid.layoutInfo.visibleItemsInfo
        if (grid.isScrollInProgress || visible.isEmpty()) return null
        return position.capture(
            items, grid.firstVisibleItemIndex, grid.firstVisibleItemScrollOffset,
            visible.last().index, focusedIndex,
        )
    }
}
