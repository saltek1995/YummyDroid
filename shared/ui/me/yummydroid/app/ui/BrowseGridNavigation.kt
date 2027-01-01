package me.yummydroid.app.ui

import androidx.compose.runtime.*
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.input.key.Key
import me.yummydroid.app.BrowseSection
import me.yummydroid.app.PagingUiState
import me.yummydroid.app.data.Anime

// Pointer paging belongs to the active page even when keyboard focus is on a toolbar.
internal val LocalBrowsePageActive = compositionLocalOf { true }
internal val LocalBrowseSelection = staticCompositionLocalOf<BrowseGridSelection?> { null }
internal val LocalGridTabPage = staticCompositionLocalOf<GridTabPage?> { null }

internal class BrowseFocusStore {
    private val sections = BrowseSection.entries.filterNot { it == BrowseSection.Downloads }
        .associateWith { BrowseGridSelection().apply { if (it == BrowseSection.Schedule) index = 0 } }

    operator fun get(section: BrowseSection) = sections[section]
    fun focusedIndex(section: BrowseSection): Int = get(section)?.index ?: -1
    fun setFocusedIndex(section: BrowseSection, index: Int) { get(section)?.index = index }
}

internal data class FocusFirstRequest(
    val persistentNonce: Long = 0L,
    val transientNonce: Long = 0L,
)

internal enum class BrowsePagingEdgeAction { FocusRetry, RequestMore, Consume, Exit }

internal fun browsePagingEdgeAction(
    direction: VisualGridDirection,
    paging: PagingUiState,
): BrowsePagingEdgeAction {
    if (direction != VisualGridDirection.Down) {
        return BrowsePagingEdgeAction.Exit
    }
    return when {
        paging.error != null -> BrowsePagingEdgeAction.FocusRetry
        !paging.canLoadMore -> BrowsePagingEdgeAction.Exit
        paging.isLoadingMore -> BrowsePagingEdgeAction.Consume
        else -> BrowsePagingEdgeAction.RequestMore
    }
}

internal fun shouldRequestBrowseCurrentFocus(
    contentFocusEnabled: Boolean,
    requestNonce: Long,
    handledNonce: Long,
    itemCount: Int,
): Boolean {
    if (!contentFocusEnabled || itemCount <= 0) return false
    return requestNonce > 0L && requestNonce != handledNonce
}

// A saved occurrence survives list reordering and a change of column count.
// No observer is notified on click. Only a new activation can restore the card.
internal class BrowseGridSelection {
    var opened: Any? = null
    var last: Any? = null
    var index = -1

    fun focused(key: Any, position: Int) {
        last = key
        index = position
    }

    fun openedIndex(titles: List<Anime>, schedule: SchedulePosterRows?): Int {
        val key = opened ?: return -1
        return titles.indices.firstOrNull { i -> (schedule?.key(i, titles[i]) ?: titles[i].id) == key } ?: -1
    }
}

internal class BrowseGridNavigation(
    val controller: BrowseGridFocusController,
    val cells: GridFocusRequesters,
    val selection: BrowseGridSelection,
    val tab: GridTabPage?,
    val first: FocusFirstRequest = FocusFirstRequest(),
    val current: Long = 0L,
    val active: () -> Boolean = { true },
    val onFocus: (Int) -> Unit = controller.updateFocusedIndex,
    val onSide: (VisualGridDirection) -> Boolean,
    val onUp: () -> Boolean,
    val onDown: () -> Boolean,
    val beforeExit: (VisualGridDirection) -> Boolean = { false },
    val emptyTarget: FocusRequester? = null,
) {
    fun record(index: Int, key: Any) {
        selection.focused(key, index)
        onFocus(index)
    }

    fun move(
        index: Int, key: Key, rtl: Boolean, paging: PagingUiState, retry: FocusRequester, load: () -> Unit,
    ): Boolean {
        val direction = key.toVisualGridDirectionOrNull() ?: return false
        if (!active()) return true
        val logical = direction.logical(rtl)
        val next = visualGridMoveTarget(index, controller.itemCount, controller.columns, logical)
        if (next != null) return controller.moveFocusTo(next)
        controller.cancelPendingRequest()
        if (beforeExit(direction)) return true
        when (browsePagingEdgeAction(logical, paging)) {
            BrowsePagingEdgeAction.FocusRetry -> retry.requestFocusSafely()
            BrowsePagingEdgeAction.RequestMore -> load()
            BrowsePagingEdgeAction.Consume -> Unit
            BrowsePagingEdgeAction.Exit -> exit(index, logical)
        }
        // Never allow native spatial search to escape to an unrelated control at an edge.
        return true
    }

    private fun exit(index: Int, direction: VisualGridDirection) {
        when (direction) {
            VisualGridDirection.Left, VisualGridDirection.Right -> {
                if (tab == null) onSide(direction)
                else tab.step(controller.gridState, controller.gridIndex(index), direction) { onSide(direction) }
            }
            VisualGridDirection.Up -> onUp()
            VisualGridDirection.Down -> onDown()
        }
    }
}

private class BrowseFocusReceipts {
    var persistent = 0L
    var transient = 0L
    var current = 0L

    fun reset(request: FocusFirstRequest) =
        request.persistentNonce > 0L && request.persistentNonce != persistent ||
            request.transientNonce > 0L && request.transientNonce != transient

    fun consume(request: FocusFirstRequest, nonce: Long) {
        if (request.persistentNonce > 0L) persistent = request.persistentNonce
        if (request.transientNonce > 0L) transient = request.transientNonce
        if (nonce > 0L) current = nonce
    }
}

private suspend fun BrowseGridNavigation.restoreEmpty(
    entry: GridTabEntry?, stillActive: () -> Boolean,
): Boolean {
    val restored = restoreBrowseFocusAfterLayout(4, stillActive) { emptyTarget?.requestFocusSafely() == true }
    if (restored && entry != null && tab?.entry === entry) tab.focus.cancel()
    return restored
}

private suspend fun BrowseGridNavigation.restoreTarget(
    titles: List<Anime>,
    schedule: SchedulePosterRows?,
    entry: GridTabEntry?,
    reset: Boolean,
    stillActive: () -> Boolean,
): Boolean {
    val grid = controller.gridState
    if (titles.isEmpty()) return restoreEmpty(entry, stillActive)
    if (entry != null) {
        return checkNotNull(tab).focus.restore(entry, grid, titles.size, controller.leadingGridItemCount) {
            stillActive() && cells.requestFocus(it)
        }
    }
    if (reset && selection.opened == null) return controller.focusItemWhenVisible(0)
    val preferred = preferredBrowseGridRestoreIndex(
        selection.openedIndex(titles, schedule),
        if (selection.opened == null) controller.currentFocusedIndex() else -1,
        titles.size,
    )
    return grid.restoreBrowseCard(preferred, controller.leadingGridItemCount, titles.indices) {
        stillActive() && controller.focusItemWhenVisible(it)
    }
}

private fun BrowseGridNavigation.needsRestore(
    entry: GridTabEntry?, titles: List<Anime>, reset: Boolean, available: Boolean, handled: BrowseFocusReceipts,
): Boolean {
    val targetCount = if (emptyTarget != null && titles.isEmpty()) 1 else titles.size
    if (targetCount == 0) return false
    val currentRequest = shouldRequestBrowseCurrentFocus(available, current, handled.current, targetCount)
    return entry != null || reset || currentRequest || selection.opened != null
}

@Composable
internal fun BrowseGridNavigation.Restore(
    enabled: Boolean,
    titles: List<Anime>,
    schedule: SchedulePosterRows?,
) {
    val grid = controller.gridState
    val live by rememberUpdatedState(this)
    val handled = remember(grid) { BrowseFocusReceipts() }
    val entry = tab?.entry
    val available = enabled && LocalUiControlEffectsEnabled.current && active() && LocalClientInput.current.windowOwnsInput()
    DisposableEffect(grid, available, cells, entry) {
        val owner = controller
        onDispose { owner.cancelPendingRequest() }
    }
    LaunchedEffect(grid, available, entry, first, current, titles, schedule?.day, cells) {
        if (!available || !live.active()) return@LaunchedEffect
        val reset = handled.reset(first)
        if (!needsRestore(entry, titles, reset, available, handled)) return@LaunchedEffect

        controller.cancelPendingRequest()
        if (restoreTarget(titles, schedule, entry, reset) { live.active() }) {
            handled.consume(first, current)
            selection.opened = null
        }
    }
}

internal fun boundedAnimeFocusedIndexUpdate(itemCount: Int, currentIndex: Int): Int? {
    return when {
        itemCount <= 0 -> -1
        currentIndex >= itemCount -> itemCount - 1
        else -> null
    }
}
