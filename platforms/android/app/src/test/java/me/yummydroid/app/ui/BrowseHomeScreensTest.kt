package me.yummydroid.app.ui

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import me.yummydroid.app.BrowseSection
import me.yummydroid.app.InputAction
import me.yummydroid.app.LoadState
import me.yummydroid.app.YummyDroidUiState

class BrowseHomeScreensTest {
    @Test
    fun emptyHistoryOffersCatalogAndLoadingDoesNotStealFocus() {
        val sections = browseFocusableContentSections(
            state = YummyDroidUiState(historyAnime = LoadState.Ready(emptyList())),
            isSearching = false,
        )

        assertTrue(BrowseSection.History in sections)
        assertTrue(BrowseSection.Downloads in sections)
        val waiting = YummyDroidUiState(historyAnime = LoadState.Loading)
        assertFalse(BrowseSection.History in browseFocusableContentSections(waiting, isSearching = false))
        val syncing = waiting.copy(historyAnime = LoadState.Ready(emptyList()), historyRefreshing = true)
        assertFalse(BrowseSection.History in browseFocusableContentSections(syncing, isSearching = false))
    }

    @Test
    fun searchBackUsesLiveKeyboardVisibilityInsteadOfThePreviousComposition() {
        var keyboardVisible = false
        val runtime = BrowseCatalogDialogRuntime { keyboardVisible }.apply {
            searchDialogOpen = true
            searchKeyboardVisible = true
        }
        assertTrue(runtime.handleInputAction(InputAction.Back))
        assertFalse(runtime.searchDialogOpen)
        assertEquals(0L, runtime.searchKeyboardDismissRequest)

        runtime.openSearch()
        runtime.searchKeyboardVisible = false
        keyboardVisible = true
        assertTrue(runtime.handleInputAction(InputAction.Back))
        assertTrue(runtime.searchDialogOpen)
        assertEquals(1L, runtime.searchKeyboardDismissRequest)
        keyboardVisible = false
        assertTrue(runtime.handleInputAction(InputAction.Back))
        assertFalse(runtime.searchDialogOpen)
    }

    @Test
    fun searchBackDismissesKeyboardBeforeClosingDialog() {
        val runtime = BrowseCatalogDialogRuntime().apply { searchDialogOpen = true; searchKeyboardVisible = true }

        assertTrue(runtime.handleInputAction(InputAction.Back))
        assertTrue(runtime.searchDialogOpen)
        assertEquals(1L, runtime.searchKeyboardDismissRequest)
        runtime.searchKeyboardVisible = false

        assertTrue(runtime.handleInputAction(InputAction.Back))
        assertFalse(runtime.searchDialogOpen)
    }

    @Test
    fun modalInputRoutesNavigationOnlyToOpenCatalogDialog() {
        val runtime = BrowseCatalogDialogRuntime().apply { searchDialogOpen = true }

        assertFalse(runtime.handleInputAction(InputAction.Right))
        assertTrue(runtime.searchDialogOpen)

        runtime.searchDialogOpen = false
        runtime.filtersDialogOpen = true
        assertFalse(runtime.handleInputAction(InputAction.Right))
        assertTrue(runtime.handleInputAction(InputAction.Back))
        assertFalse(runtime.filtersDialogOpen)
    }
}
