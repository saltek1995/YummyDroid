package me.yummydroid.app.ui

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.runtime.*
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.InputModeManager
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.Modifier
import me.yummydroid.app.PagingUiState
import me.yummydroid.app.data.Anime

internal class BrowseLead(val key: String, val content: @Composable () -> Unit)

// A leading row participates in the grid and must count towards paging and focus indices.
// Successful pages do not need a spacer beneath the last row.
@Composable
internal fun ClientBrowseGrid(
    state: LazyGridState,
    grid: AdaptiveGrid,
    padding: PaddingValues,
    titles: List<Anime>,
    lead: BrowseLead?,
    paging: PagingUiState,
    enabled: Boolean,
    onLoadMore: () -> Unit,
    onRetry: () -> Unit,
    navigation: BrowseGridNavigation,
    modifier: Modifier = Modifier,
    retryInput: Modifier = Modifier,
    empty: (@Composable () -> Unit)? = null,
    schedule: SchedulePosterRows? = null,
    preparing: @Composable (Int) -> Boolean = { false },
    open: (index: Int, title: Anime) -> Unit,
) {
    val pageActive = LocalBrowsePageActive.current && LocalUiControlEffectsEnabled.current && navigation.active()
    BrowsePagingEffect(
        state, titles.size, grid.columns, if (lead == null) 0 else 1, paging, pageActive, onLoadMore,
    )
    val posterWidth = grid.posterWidthPx()
    val nav = rememberUpdatedState(navigation)
    FocusedIndexEffect(state, pageActive, titles.size, nav)
    val gridInput = BrowseGridInput(
        navigation.cells, nav, rememberUpdatedState(pageActive),
        rememberUpdatedState(enabled && LocalUiControlEffectsEnabled.current),
        rememberUpdatedState(paging), rememberUpdatedState(onLoadMore), rememberUpdatedState(open),
        LocalClientInput.current, LocalInputModeManager.current, LocalLayoutDirection.current == LayoutDirection.Rtl,
        remember(state) { FocusRequester() },
    )
    navigation.Restore(enabled, titles, schedule)
    ClientGridLayout(state, grid, padding, modifier) {
        if (lead != null) {
            item(key = lead.key, span = { GridItemSpan(maxLineSpan) }, contentType = lead.key) {
                lead.content()
            }
        }
        clientPosters(titles, posterWidth, schedule, preparing, input = { index, key ->
            with(gridInput) { Modifier.poster(index, key) }
        }) { index, title -> gridInput.open(index, title, schedule) }
        browseFooter(titles, empty, paging, gridInput, retryInput, onLoadMore, onRetry)
    }
}

@Composable
private fun FocusedIndexEffect(
    state: LazyGridState, pageActive: Boolean, count: Int, nav: State<BrowseGridNavigation>,
) {
    LaunchedEffect(state, pageActive, count) {
        if (pageActive && nav.value.active()) {
            val controller = nav.value.controller
            boundedAnimeFocusedIndexUpdate(count, controller.currentFocusedIndex())
                ?.let(controller.updateFocusedIndex)
        }
    }
}

private fun LazyGridScope.browseFooter(
    titles: List<Anime>, empty: (@Composable () -> Unit)?, paging: PagingUiState, gridInput: BrowseGridInput,
    retryInput: Modifier, onLoadMore: () -> Unit, onRetry: () -> Unit,
) {
    // Preserve the lead's composition and keyboard focus across a change
    // of scope, even when the new schedule has no broadcasts.
    if (titles.isEmpty() && empty != null) {
        item(span = { GridItemSpan(maxLineSpan) }, contentType = "status") { empty() }
    } else if (paging.isLoadingMore || paging.error != null) {
        item(span = { GridItemSpan(maxLineSpan) }, contentType = "paging") {
            gridInput.Footer(retryInput, titles.lastIndex, paging, onLoadMore, onRetry)
        }
    }
}

// Composed cells can receive an event before their lazy item recomposes.
// Consult the latest page and actions at the time of input.
private class BrowseGridInput(
    private val cells: GridFocusRequesters,
    navigation: State<BrowseGridNavigation>,
    pageActive: State<Boolean>,
    enabled: State<Boolean>,
    paging: State<PagingUiState>,
    loadMore: State<() -> Unit>,
    openTitle: State<(Int, Anime) -> Unit>,
    private val device: ClientInput,
    private val input: InputModeManager,
    private val rtl: Boolean,
    private val retry: FocusRequester,
) {
    private val nav by navigation
    private val interactive by pageActive
    private val cardsEnabled by enabled
    private val currentPaging by paging
    private val load by loadMore
    private val onOpen by openTitle

    @Composable
    fun Modifier.poster(index: Int, key: Any): Modifier =
        focusProperties { this.canFocus = cardsEnabled }
            .focusRequester(cells.rememberRequester(index, key))
            .navigationKeyPolicy { event ->
                event.type == KeyEventType.KeyDown && cardsEnabled &&
                    nav.move(index, event.key, rtl, currentPaging, retry, load)
            }
            .onFocusChanged {
                if (it.hasFocus && cardsEnabled && nav.active()) nav.record(index, key)
            }

    fun open(index: Int, title: Anime, schedule: SchedulePosterRows?) {
        if (interactive && nav.active()) {
            val key = schedule?.key(index, title) ?: title.id
            nav.record(index, key)
            // Read the current input mode at activation, including the first tap after a D-pad press.
            // Keep the desktop return target for the next key press, even when its ring is hidden.
            nav.selection.opened = key.takeIf { cardsEnabled && (device.mouse || device.showsFocus(input.inputMode)) }
            onOpen(index, title)
        }
    }

    @Composable
    fun Footer(
        modifier: Modifier, lastIndex: Int, paging: PagingUiState, onLoadMore: () -> Unit, onRetry: () -> Unit,
    ) {
        val target = modifier.focusRequester(retry).navigationKeyPolicy { event ->
            if (event.type != KeyEventType.KeyDown || !cardsEnabled || !nav.active()) return@navigationKeyPolicy false
            when (event.key) {
                Key.DirectionUp -> nav.controller.moveFocusTo(lastIndex)
                Key.DirectionDown -> nav.beforeExit(VisualGridDirection.Down) || nav.onDown()
                else -> false
            }
        }
        PagingGridFooter(paging, onLoadMore, target, {
            if (nav.active()) {
                if (cardsEnabled) nav.controller.moveFocusTo(lastIndex)
                onRetry()
            }
        }, loadOnComposition = false)
    }
}
