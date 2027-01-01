package me.yummydroid.app.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import me.yummydroid.app.ClientBrowseState
import me.yummydroid.app.BrowseSection
import me.yummydroid.app.LoadState
import me.yummydroid.app.PagingUiState

// A saved query is still editable when the viewer has no history. It cannot
// explain an empty list until the unfiltered source actually has rows.
internal class BrowseResults(browse: ClientBrowseState, hasHistory: Boolean) {
    val section = browse.section
    private val criteria = if (section == BrowseSection.History) browse.history else browse.catalog
    private val applies = section != BrowseSection.History || hasHistory
    val searching = criteria.query.isNotBlank()
    val emptySearch = applies && searching
    val emptyFilters = applies && criteria.filters.activeCount > 0
}

// Do not confuse an unknown cursor with loading. A retained refresh leaves
// the previous cards in place and only affects the footer.
internal fun PagingUiState.displayPaging(
    busy: Boolean = false,
    failure: String? = error,
): PagingUiState {
    val loading = busy || isLoadingMore || (retainedRefresh && failure == null)
    val message = failure.takeUnless { loading }
    return if (loading == isLoadingMore && message == error) this
        else copy(isLoadingMore = loading, error = message)
}

internal class BrowseResultStatus(val loading: Boolean, val error: String?) {
    constructor(state: LoadState<*>, paging: PagingUiState) : this(
        state is LoadState.Loading || paging.isLoadingMore,
        (state as? LoadState.Error)?.message ?: paging.error,
    )

    fun canEnter(hasAction: Boolean) = !loading && (error != null || hasAction)
}

@Composable
internal fun LoadingPane(modifier: Modifier = Modifier) {
    Box(modifier = modifier, contentAlignment = Alignment.Center) {
        LoadingIndicator()
    }
}

// The host supplies the focus modifier and safe area. Measure the actual
// calendar/resume row, so short windows can still reach the action.
@Composable
internal fun ClientBrowsePane(
    status: BrowseResultStatus,
    empty: BrowseEmptyState,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
    lead: BrowseLead? = null,
    gutter: Dp = 0.dp,
    tab: GridTabPage? = LocalGridTabPage.current,
    active: Boolean = LocalBrowsePageActive.current,
    fallback: () -> Boolean = { false },
    action: @Composable () -> Modifier = { Modifier },
) {
    val target = remember { FocusRequester() }
    val canEnter = status.canEnter(empty.action != null)
    if (active && LocalUiControlEffectsEnabled.current && !status.loading) {
        tab?.RestoreStatusFocus(target, canEnter, fallback)
    }

    BrowsePaneLayout(modifier, lead, gutter) { area ->
        if (status.loading) LoadingPane(area)
        else BrowseStatus(
            empty, status.error, onRetry, area,
            actionModifier = if (canEnter) Modifier.focusRequester(target).then(action()) else Modifier,
        )
    }
}

@Composable
private fun BrowsePaneLayout(
    modifier: Modifier, lead: BrowseLead?, gutter: Dp, body: @Composable (Modifier) -> Unit,
) {
    BoxWithConstraints(modifier.fillMaxSize()) {
        if (!constraints.hasBoundedHeight) {
            // The scrolling grid already hosts the lead and owns scrolling.
            body(Modifier.fillMaxWidth().padding(vertical = BrowseGridVerticalGap))
            return@BoxWithConstraints
        }
        val compact = lead != null && maxHeight < 240.dp
        val scroll = if (compact) Modifier.navigationVerticalScroll(rememberScrollState()) else Modifier
        Column(Modifier.fillMaxSize().then(scroll)) {
            if (lead != null) Box(Modifier.padding(horizontal = gutter)) { lead.content() }
            Box(if (compact) Modifier.height(136.dp) else Modifier.weight(1f)) {
                body(Modifier.fillMaxSize())
            }
        }
    }
}

@Composable
private fun GridTabPage.RestoreStatusFocus(
    target: FocusRequester, canEnter: Boolean, fallback: () -> Boolean,
) {
    val pending = entry ?: return
    if (!LocalClientInput.current.windowOwnsInput()) return
    val latestFallback by rememberUpdatedState(fallback)
    LaunchedEffect(focus, pending, canEnter) {
        val focused = canEnter && restoreBrowseFocusAfterLayout(4, { entry === pending }) {
            target.requestFocusSafely()
        }
        if (entry === pending) {
            if (!focused) latestFallback()
            if (entry === pending) focus.cancel()
        }
    }
}
