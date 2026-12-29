package me.yummydroid.app.ui

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.runtime.*
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.InputMode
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
    val cells = navigation.cells
    val device = LocalClientInput.current
    val input = LocalInputModeManager.current
    val nav by rememberUpdatedState(navigation)
    val interactive by rememberUpdatedState(pageActive)
    LaunchedEffect(state, pageActive, titles.size) {
        if (pageActive && nav.active()) {
            val controller = nav.controller
            boundedAnimeFocusedIndexUpdate(titles.size, controller.currentFocusedIndex())
                ?.let(controller.updateFocusedIndex)
        }
    }
    val cardsEnabled by rememberUpdatedState(enabled && LocalUiControlEffectsEnabled.current)
    val currentPaging by rememberUpdatedState(paging)
    val load by rememberUpdatedState(onLoadMore)
    val onOpen by rememberUpdatedState(open)
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val retry = remember(state) { FocusRequester() }
    navigation.Restore(enabled, titles, schedule)
    ClientGridLayout(state, grid, padding, modifier) {
        if (lead != null) {
            item(key = lead.key, span = { GridItemSpan(maxLineSpan) }, contentType = lead.key) {
                lead.content()
            }
        }
        clientPosters(titles, posterWidth, schedule, preparing, input = { index, key ->
            Modifier.focusProperties { this.canFocus = cardsEnabled }
                .focusRequester(cells.rememberRequester(index, key))
                .navigationKeyPolicy { event ->
                    event.type == KeyEventType.KeyDown && cardsEnabled &&
                        nav.move(index, event.key, rtl, currentPaging, retry, load)
                }
                .onFocusChanged {
                    if (it.hasFocus && cardsEnabled && nav.active()) nav.record(index, key)
                }
        }) { index, title ->
            if (interactive && nav.active()) {
                val key = schedule?.key(index, title) ?: title.id
                nav.record(index, key)
                // Read the current input mode at activation, including the first tap after a D-pad press.
                // Keep the desktop return target for the next key press, even when its ring is hidden.
                nav.selection.opened = key.takeIf { cardsEnabled && (device.mouse || device.showsFocus(input.inputMode)) }
                onOpen(index, title)
            }
        }
        // Preserve the lead's composition and keyboard focus across a change
        // of scope, even when the new schedule has no broadcasts.
        if (titles.isEmpty() && empty != null) {
            item(span = { GridItemSpan(maxLineSpan) }, contentType = "status") { empty() }
        } else if (paging.isLoadingMore || paging.error != null) {
            item(span = { GridItemSpan(maxLineSpan) }, contentType = "paging") {
                val target = retryInput.focusRequester(retry).navigationKeyPolicy { event ->
                    if (event.type != KeyEventType.KeyDown || !cardsEnabled || !nav.active()) return@navigationKeyPolicy false
                    when (event.key) {
                        Key.DirectionUp -> nav.controller.moveFocusTo(titles.lastIndex)
                        Key.DirectionDown -> nav.beforeExit(VisualGridDirection.Down) || nav.onDown()
                        else -> false
                    }
                }
                PagingGridFooter(paging, onLoadMore, target, {
                    if (nav.active()) {
                        if (cardsEnabled) nav.controller.moveFocusTo(titles.lastIndex)
                        onRetry()
                    }
                }, loadOnComposition = false)
            }
        }
    }
}
