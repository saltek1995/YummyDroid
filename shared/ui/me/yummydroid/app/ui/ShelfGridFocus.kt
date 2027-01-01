package me.yummydroid.app.ui

import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalFocusManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import me.yummydroid.app.data.Anime

// Single-line filters otherwise consume Down as a cursor move, even with no second line.
@Composable
internal fun Modifier.downToGridResults(hasResults: Boolean): Modifier {
    val focus = LocalFocusManager.current
    return navigationKeyPolicy { event ->
        hasResults && event.type == KeyEventType.KeyDown && event.key == Key.DirectionDown &&
            focus.moveFocus(FocusDirection.Down)
    }
}

// Register only composed cells. A move to a new row already retries after layout.
internal class GridFocusRequesters {
    private val cells = mutableMapOf<Int, FocusRequester>()

    private val byKey = mutableMapOf<Any, FocusRequester>()
    operator fun get(key: Any) = byKey[key]

    @Composable
    fun rememberRequester(index: Int, key: Any? = null): FocusRequester {
        val requester = remember { FocusRequester() }
        DisposableEffect(this, index, key, requester) {
            cells[index] = requester
            if (key != null) byKey[key] = requester
            onDispose {
                if (cells[index] === requester) cells.remove(index)
                if (key != null && byKey[key] === requester) byKey.remove(key)
            }
        }
        return requester
    }

    fun requestFocus(index: Int): Boolean = cells[index]?.requestFocusSafely() ?: false
}

private class ShelfMove(private val grid: LazyGridState, private val scope: CoroutineScope) {
    val cells = GridFocusRequesters()
    private var job: Job? = null
    fun cancel() {
        job?.cancel()
        job = null
    }

    fun request(index: Int, count: Int, leading: Int) {
        cancel()
        if (index !in 0 until count || cells.requestFocus(index)) return
        val target = index + leading
        if (grid.layoutInfo.visibleItemsInfo.none { it.index == target }) grid.requestScrollToItem(target)
        job = scope.launch { restoreBrowseFocusAfterLayout(attempts = 8) { cells.requestFocus(index) } }
    }
}

@Composable
internal fun rememberShelfGridFocus(
    grid: LazyGridState, animes: List<Anime>, focusId: Long?,
    tab: GridTabPage? = null, leading: Int = 0,
) = rememberClientGridFocus(grid, animes, focusId, tab, leading = leading, id = Anime::id)

/** A single owner for keyboard/remote navigation through all poster and collection grids. */
@Composable
internal fun <T> rememberClientGridFocus(
    grid: LazyGridState,
    items: List<T>,
    returnId: Long?,
    tab: GridTabPage?,
    leading: Int = 0,
    footer: Boolean = false,
    focusOnEntry: Boolean = returnId != null,
    fallbackToVisible: Boolean = false,
    id: (T) -> Long,
): ShelfGridFocus {
    val scope = rememberCoroutineScope()
    val move = remember(grid) { ShelfMove(grid, scope) }
    val cells = move.cells
    val exitDown = LocalCatalogExitDown.current
    val active = LocalUiControlEffectsEnabled.current && LocalClientInput.current.windowOwnsInput()
    val count = items.size + if (footer) 1 else 0
    DisposableEffect(move, active, tab) { onDispose(move::cancel) }

    fun request(index: Int) = move.request(index, count, leading)

    // Consume a tab handoff only once. Clearing it must not revive the previous selection.
    val ordinaryEntry = remember(grid, returnId, tab) { tab?.entry == null }
    RestoreShelfSelection(grid, returnId, items, leading, fallbackToVisible,
        enabled = active && ordinaryEntry && focusOnEntry, id = id, request = ::request)
    val focus = ShelfGridFocus(
        requester = { cells.rememberRequester(it) },
        move = ::request,
        clearPending = move::cancel,
        exitDown = exitDown ?: { false },
    )
    // Only an attached card can acknowledge the handoff. Scheduling another move
    // would release the tab lock before focus has actually left the previous page.
    if (active && tab != null) {
        tab.focus.Restore(tab.index, grid, items.size, leading, cells::requestFocus)
    }
    return focus
}

@Composable
private fun <T> RestoreShelfSelection(
    grid: LazyGridState, returnId: Long?, items: List<T>, leading: Int,
    fallbackToVisible: Boolean, enabled: Boolean, id: (T) -> Long, request: (Int) -> Unit,
) {
    val target = remember(items, returnId) { if (returnId == null) -1 else items.indexOfFirst { id(it) == returnId } }
    if (!enabled) return
    if (items.isEmpty() || (!fallbackToVisible && target < 0)) return
    if (!LocalClientInput.current.mouse && !showsKeyboardFocus()) return
    LaunchedEffect(grid, returnId, target >= 0) {
        grid.restoreBrowseCard(target, leading, items.indices) {
            request(it)
            true
        }
    }
}
