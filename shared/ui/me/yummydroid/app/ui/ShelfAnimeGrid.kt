package me.yummydroid.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import java.time.format.DateTimeFormatter
import kotlin.math.roundToInt
import me.yummydroid.app.data.Anime

@Composable
internal fun ShelfGrid(
    state: LazyGridState,
    modifier: Modifier,
    fitContent: Boolean = false,
    content: LazyGridScope.(grid: AdaptiveGrid, posterWidthPx: Int) -> Unit,
) {
    BoxWithConstraints(modifier, propagateMinConstraints = true) {
        val grid = if (fitContent) {
            calculateAdaptiveGrid(maxWidth, LocalPosterCardSize.current, LocalDensity.current.fontScale, padding = 0.dp)
        } else adaptiveGrid(maxWidth)
        val posterWidth = grid.posterWidthPx()
        if (fitContent) {
            ClientGridLayout(state, grid, PaddingValues(0.dp), fitContent = true) { content(grid, posterWidth) }
        } else {
            ShelfGridLayout(state, grid) { content(grid, posterWidth) }
        }
    }
}

@Composable
internal fun ShelfGridLayout(state: LazyGridState, grid: AdaptiveGrid, content: LazyGridScope.() -> Unit) {
    ShelfScrollViewport(Modifier.fillMaxSize()) { insets ->
        // The scroll surface extends under the bars. Directional search needs the visible
        // part of the focus group, otherwise Down sees the grid starting above the header.
        val bounds = remember { mutableStateOf(IntSize.Zero) }
        val density = LocalDensity.current
        ClientGridLayout(
            state, grid, insets.shelfGridPadding(grid.padding, bottom = BrowseFocusedCardBottomGap),
            modifier = Modifier.onSizeChanged { bounds.value = it }.focusProperties {
                val size = bounds.value
                val top = with(density) { insets.calculateTopPadding().toPx() }
                val bottom = size.height - with(density) { insets.calculateBottomPadding().toPx() }
                if (bottom > top) focusRect = Rect(0f, top, size.width.toFloat(), bottom)
            },
            content = content,
        )
    }
}

@Composable
internal fun ClientGridLayout(
    state: LazyGridState,
    grid: AdaptiveGrid,
    padding: PaddingValues,
    modifier: Modifier = Modifier,
    rowGap: Dp = BrowseGridVerticalGap,
    fitContent: Boolean = false,
    content: LazyGridScope.() -> Unit,
) {
    val anchor = remember(state) { GridResizeAnchor() }
    val pitch = with(LocalDensity.current) { (grid.itemHeight + BrowseGridVerticalGap).roundToPx() }
    SideEffect { anchor.resize(state, grid.columns, pitch) }
    LazyVerticalGrid(
        columns = GridCells.Fixed(grid.columns),
        state = state,
        modifier = (if (fitContent) Modifier.fillMaxWidth() else Modifier.fillMaxSize())
            .navigationScrollRegion(state).then(modifier),
        contentPadding = padding,
        horizontalArrangement = Arrangement.spacedBy(CatalogGridGap),
        verticalArrangement = Arrangement.spacedBy(rowGap),
        content = content,
    )
}

// LazyGridState rounds its anchor down to the first cell of each newly formed row.
// Retain the original cell while it is still in that row, so 6 → 7 → 6 columns
// does not turn item 30 into 28 and then 24.
private class GridResizeAnchor {
    private var columns = 0
    private var pitch = 0
    private var key: Any? = null
    private var fraction = 0f
    private var lastOffset = 0

    fun resize(state: LazyGridState, newColumns: Int, newPitch: Int) {
        if (columns == newColumns && pitch == newPitch) return
        val oldPitch = pitch
        pitch = newPitch
        columns = newColumns
        if (oldPitch <= 0 || newPitch <= 0) return
        val visible = state.layoutInfo.visibleItemsInfo
        val first = visible.firstOrNull { it.index == state.firstVisibleItemIndex } ?: return
        val offset = state.firstVisibleItemScrollOffset
        val retained = visible.firstOrNull { it.key == key && it.row == first.row }
        if (retained == null || lastOffset != offset) {
            key = first.key
            fraction = offset.toFloat() / oldPitch
        }
        // Full-width headers have their own height, unrelated to the poster pitch.
        if (first.span > 1) return
        lastOffset = (fraction * newPitch).roundToInt().coerceIn(0, newPitch - 1)
        val index = if (key == first.key) first.index else retained?.index ?: first.index
        if (index != first.index || offset != lastOffset) state.requestScrollToItem(index, lastOffset)
    }
}

// Focus requesters and key-event translation are supplied by the input adapter.
// Broadcasts can contain several episodes of a single title on the same day.
internal class SchedulePosterRows(val day: ScheduleDayGroup, val formatter: DateTimeFormatter) {
    fun broadcast(index: Int, title: Anime): ScheduleBroadcast? =
        day.items.getOrNull(index)?.takeIf { it.anime.id == title.id }

    fun key(index: Int, title: Anime): Any = broadcast(index, title)?.key ?: title.id
}

internal fun LazyGridScope.clientPosters(
    titles: List<Anime>,
    posterWidth: Int,
    schedule: SchedulePosterRows? = null,
    preparing: @Composable (Int) -> Boolean = { false },
    input: @Composable (index: Int, key: Any) -> Modifier,
    open: (index: Int, title: Anime) -> Unit,
) {
    itemsIndexed(
        titles,
        key = { index, anime -> schedule?.key(index, anime) ?: anime.id },
        contentType = { _, _ -> "anime-card" },
    ) { index, anime ->
        val broadcast = schedule?.broadcast(index, anime)
        val key = schedule?.key(index, anime) ?: anime.id
        AnimeCard(
            anime = anime,
            posterWidthPx = posterWidth,
            modifier = input(index, key),
            metaText = broadcast?.scheduleLabel(),
            preparing = preparing(index),
            topEndContent = broadcast?.scheduleBadge(schedule.formatter),
            onClick = { open(index, anime) },
        )
    }
}

// Each host attaches focus to composed cells and restores it when a row comes into view.
internal class ShelfGridFocus(
    val requester: @Composable (Int) -> FocusRequester,
    val move: (Int) -> Unit,
    val clearPending: () -> Unit = {},
    val exitDown: () -> Boolean = { true },
)

@Composable
internal fun ShelfAnimeGrid(
    animes: List<Anime>,
    grid: LazyGridState,
    modifier: Modifier,
    onOpenAnime: (Long) -> Unit,
    focusId: Long?,
    onFocused: (Long) -> Unit,
    onExitUp: () -> Unit,
    onStep: ((Int) -> Boolean)? = null,
    gridTab: GridTabPage? = null,
) {
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val focus = rememberShelfGridFocus(grid, animes, focusId, gridTab)
    ShelfGrid(grid, modifier) { layout, posterWidth ->
        clientPosters(animes, posterWidth, input = { index, _ ->
            Modifier.focusRequester(focus.requester(index))
                .onFocusChanged {
                    if (it.isFocused) {
                        focus.clearPending()
                        onFocused(animes[index].id)
                    }
                }
                .navigationKeyPolicy { event ->
                    if (event.type != KeyEventType.KeyDown) return@navigationKeyPolicy false
                    val direction = when (event.key) {
                        Key.DirectionLeft -> if (rtl) VisualGridDirection.Right else VisualGridDirection.Left
                        Key.DirectionRight -> if (rtl) VisualGridDirection.Left else VisualGridDirection.Right
                        else -> event.key.toVisualGridDirectionOrNull() ?: return@navigationKeyPolicy false
                    }
                    focus.clearPending()
                    val next = visualGridMoveTarget(index, animes.size, layout.columns, direction)
                    when {
                        next != null -> focus.move(next)
                        direction == VisualGridDirection.Up -> onExitUp()
                        direction == VisualGridDirection.Down -> return@navigationKeyPolicy focus.exitDown()
                        else -> if (onStep != null && gridTab != null) gridTab.step(grid, index, direction, onStep)
                    }
                    true
                }
        }) { _, anime -> onOpenAnime(anime.id) }
    }
}
