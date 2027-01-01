package me.yummydroid.app.ui

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import me.yummydroid.app.PagingUiState

class BrowseGridFocusRestoreTest {
    @Test
    fun retainedOpenIndexWinsOverIndexChangedDuringLayerTransition() {
        assertEquals(
            7,
            preferredBrowseGridRestoreIndex(
                retainedIndexOnOpen = 7,
                currentFocusedIndex = 9,
                itemCount = 20,
            ),
        )
    }

    @Test
    fun paginationStartsOnlyWithinLastTwoRows() {
        val page = VisualGridPage(itemCount = 20, columns = 4)
        assertFalse(
            shouldLoadMoreNearBrowseIndex(
                index = 3,
                page = page,
                paging = PagingUiState(),
                lastRequestItemCount = -1,
            ),
        )
        assertTrue(
            shouldLoadMoreNearBrowseIndex(
                index = 12,
                page = page,
                paging = PagingUiState(),
                lastRequestItemCount = -1,
            ),
        )
    }

    @Test
    fun paginationRejectsDuplicateLoadingAndErrorRequests() {
        val page = VisualGridPage(itemCount = 20, columns = 4)
        assertFalse(shouldLoadMoreNearBrowseIndex(12, page, PagingUiState(canLoadMore = false), -1))
        assertFalse(shouldLoadMoreNearBrowseIndex(12, page, PagingUiState(isLoadingMore = true), -1))
        assertFalse(shouldLoadMoreNearBrowseIndex(12, page, PagingUiState(error = "failure"), -1))
        assertFalse(shouldLoadMoreNearBrowseIndex(12, page, PagingUiState(retainedRefresh = true), -1))
        assertFalse(shouldLoadMoreNearBrowseIndex(12, page, PagingUiState(), 20))
    }

    @Test
    fun focusedIndexBoundsMatchExistingGridPolicy() {
        assertEquals(-1, boundedAnimeFocusedIndexUpdate(itemCount = 0, currentIndex = 5))
        assertEquals(4, boundedAnimeFocusedIndexUpdate(itemCount = 5, currentIndex = 8))
        assertEquals(null, boundedAnimeFocusedIndexUpdate(itemCount = 5, currentIndex = -1))
        assertEquals(null, boundedAnimeFocusedIndexUpdate(itemCount = 5, currentIndex = 3))
    }
}
