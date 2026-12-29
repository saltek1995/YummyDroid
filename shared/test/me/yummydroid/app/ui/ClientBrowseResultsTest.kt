package me.yummydroid.app.ui

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import me.yummydroid.app.BrowseCriteria
import me.yummydroid.app.ClientBrowseState
import me.yummydroid.app.BrowseSection
import me.yummydroid.app.LoadState
import me.yummydroid.app.PagingUiState
import me.yummydroid.app.data.BrowseFilters

class ClientBrowseResultsTest {
    @Test fun noHistoryAndNoMatchesHaveDifferentActionsEvenWithPersistedCriteria() {
        val query = BrowseCriteria("Остров", BrowseFilters(unfinishedOnly = true))
        val state = ClientBrowseState(BrowseSection.History, history = query)
        val firstVisit = BrowseResults(state, hasHistory = false)
        assertFalse(BrowseResults(state.select(BrowseSection.Catalog), hasHistory = true).searching)
        assertTrue(firstVisit.searching)
        assertFalse(firstVisit.emptySearch)
        assertFalse(firstVisit.emptyFilters)
        val filtered = BrowseResults(state.copy(history = query.copy(query = "")), hasHistory = true)
        assertFalse(filtered.emptySearch)
        assertTrue(filtered.emptyFilters)
        assertTrue(BrowseResults(state, hasHistory = true).emptySearch)
        assertTrue(BrowseResults(ClientBrowseState(catalog = query), hasHistory = false).emptySearch)
    }

    @Test fun firstLoadHasNoFocusableActionUntilFailureOrEmptySuccess() {
        val cursor = PagingUiState()
        val pending = BrowseResultStatus(LoadState.Loading, cursor)
        assertTrue(pending.loading)
        assertFalse(pending.canEnter(hasAction = true))
        val failure = BrowseResultStatus(LoadState.Error("network"), cursor)
        assertTrue(failure.canEnter(hasAction = false))
        assertEquals("network", failure.error)
        val empty = BrowseResultStatus(LoadState.Ready(emptyList<Int>()), cursor)
        assertFalse(empty.loading)
        assertTrue(empty.canEnter(hasAction = true))
        assertFalse(empty.canEnter(hasAction = false))
    }

    @Test fun retainedRefreshShowsProgressThenRetriesWithoutChangingTheCursor() {
        val pending = PagingUiState(nextOffset = 72, retainedRefresh = true)
        assertTrue(pending.displayPaging().isLoadingMore)
        val retry = pending.copy(error = "timeout").displayPaging()
        assertTrue(retry.retryRefresh)
        assertFalse(retry.isLoadingMore)
        assertEquals(72, retry.nextOffset)
        val append = retry.copy(retainedRefresh = false).displayPaging()
        assertFalse(append.retryRefresh)
        assertEquals(72, append.nextOffset)
        val refreshing = append.displayPaging(busy = true)
        assertTrue(refreshing.isLoadingMore)
        assertEquals(null, refreshing.error)
        assertEquals("timeout", append.error)
    }
}
