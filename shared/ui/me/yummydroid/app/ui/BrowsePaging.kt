package me.yummydroid.app.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.flow.first
import me.yummydroid.app.PagingUiState
import me.yummydroid.app.canRequestAnimePage
import me.yummydroid.app.R

// The last two poster rows trigger paging for focus, wheel and touch input.
internal fun shouldLoadMoreNearBrowseIndex(
    index: Int,
    itemCount: Int,
    columnsCount: Int,
    canLoadMore: Boolean,
    isLoadingMore: Boolean,
    hasError: Boolean,
    lastRequestItemCount: Int,
): Boolean {
    if (index < 0 || columnsCount <= 0 || itemCount <= 0) return false
    if (!canLoadMore) return false
    if (isLoadingMore) return false
    if (hasError) return false
    if (lastRequestItemCount == itemCount) return false
    val focusedRow = index / columnsCount
    val lastLoadedRow = (itemCount - 1) / columnsCount
    return lastLoadedRow - focusedRow < 2
}

// Each page waits for its own rows to be measured. A retained grid may still
// describe the previous query, including a different number of header rows.
@Composable
internal fun BrowsePagingEffect(
    grid: LazyGridState,
    count: Int,
    columns: Int,
    leadingItems: Int,
    paging: PagingUiState,
    enabled: Boolean,
    load: () -> Unit,
) {
    if (!enabled || count == 0 || !paging.canRequestAnimePage(reset = false) || paging.error != null) return
    val currentLoad by rememberUpdatedState(load)
    LaunchedEffect(grid, count, columns, leadingItems, paging.nextOffset) {
        val expected = leadingItems + count
        snapshotFlow {
            val info = grid.layoutInfo
            val last = info.visibleItemsInfo.lastOrNull()?.index ?: -1
            info.totalItemsCount == expected && shouldLoadMoreNearBrowseIndex(
                index = last - leadingItems, itemCount = count, columnsCount = columns,
                canLoadMore = paging.canLoadMore, isLoadingMore = paging.isLoadingMore,
                hasError = paging.error != null, lastRequestItemCount = -1,
            )
        }.first { it }
        currentLoad()
    }
}

// PagingGridFooter
@Composable
internal fun PagingGridFooter(
    paging: PagingUiState,
    onLoadMore: () -> Unit,
    modifier: Modifier = Modifier,
    onRetry: () -> Unit = onLoadMore,
    loadOnComposition: Boolean = true,
) {
    if (loadOnComposition) LaunchedEffect(paging) {
        if (paging.canRequestAnimePage(reset = false) && paging.error == null) {
            onLoadMore()
        }
    }

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(74.dp),
        contentAlignment = Alignment.Center,
    ) {
        when {
            paging.isLoadingMore -> LoadingIndicator()
            paging.error != null -> DialogActionButton(
                uiText(R.string.ui_retry), onRetry, modifier, primary = true,
            )
        }
    }
}
