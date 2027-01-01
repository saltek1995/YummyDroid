package me.yummydroid.app.ui

import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.focus.FocusManager
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.pressKey
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import me.yummydroid.app.BrowseSection
import me.yummydroid.app.InputAction
import me.yummydroid.app.LoadState
import me.yummydroid.app.YummyDroidUiState
import me.yummydroid.app.data.AppSettings
import me.yummydroid.app.data.BrowseFilters
import me.yummydroid.app.data.FilterCatalog
import me.yummydroid.app.data.InterfaceMode
import me.yummydroid.app.hostAnime
import org.junit.Test
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = ComposeTestApplication::class, qualifiers = "w960dp-h540dp-land-television-mdpi")
class BrowseHomeFocusTest : RobolectricComposeFixture() {
    private val catalog = YummyDroidUiState(
        featured = LoadState.Ready((1L..8L).map(::hostAnime)),
        filterCatalog = LoadState.Ready(FilterCatalog.Empty),
        settings = AppSettings(interfaceMode = InterfaceMode.Television),
    )
    private val state = mutableStateOf(catalog)
    private lateinit var focus: FocusManager
    private var recover: (() -> Boolean)? = null
    private var modal: ((InputAction) -> Boolean)? = null
    private val submitted = mutableListOf<String>()
    private val liveQueries = mutableListOf<String>()
    private val suggestions = mutableListOf<String>()
    private val applied = mutableListOf<BrowseFilters>()

    @Test fun keyboardRecoveryKeepsTheSelectedPosterAndDoesNotStealExistingFocus() {
        show()
        val second = compose.onNodeWithText("Anime 2")
        second.performSemanticsAction(SemanticsActions.RequestFocus).assertIsFocused()
        compose.runOnIdle { assertFalse(checkNotNull(recover)()) }
        recoverLostFocus()
        second.assertIsDisplayed().assertIsFocused()
        second.performKeyInput { pressKey(Key.DirectionLeft) }
        compose.onNodeWithText("Anime 1").assertIsFocused()
    }

    @Test fun leavingSearchWithDownReturnsToTheFirstPosterWithoutSubmittingTheDraft() {
        show()
        compose.onNodeWithText("Anime 2").performSemanticsAction(SemanticsActions.RequestFocus).assertIsFocused()
        openSearch()
        val field = compose.onNode(hasSetTextAction()).assertIsFocused()
        field.performTextInput("Winter")
        field.performKeyInput { pressKey(Key.DirectionDown) }
        settle()
        field.assertDoesNotExist()
        compose.onNodeWithText("Anime 1").assertIsFocused()
        compose.runOnIdle {
            assertNull(modal)
            assertTrue(submitted.isEmpty())
            assertTrue(liveQueries.isEmpty())
        }
    }

    @Test fun backDiscardsACatalogDraftAndEnterSubmitsOnlyTheNextQuery() {
        show()
        openSearch()
        compose.onNode(hasSetTextAction()).performTextInput("Discard")
        closeWithBack()
        compose.onNode(hasSetTextAction()).assertDoesNotExist()
        assertTrue(submitted.isEmpty())
        openSearch()
        val field = compose.onNode(hasSetTextAction()).assertIsFocused()
        field.performTextInput("Winter")
        field.performKeyInput { pressKey(Key.Enter) }
        settle()
        compose.onNode(hasSetTextAction()).assertDoesNotExist()
        assertEquals(listOf("Winter"), submitted)
        assertTrue(liveQueries.isEmpty())
    }

    @Test fun guestHistoryUsesItsOwnRecentQueriesAndAppliesOnlyConfirmedFilters() {
        show(catalog.copy(
            homeSection = BrowseSection.History,
            historyAnime = LoadState.Ready(listOf(hostAnime(31))),
            searchHistory = listOf("Catalog query"), historySearchHistory = listOf("Watched query"),
        ))
        openSearch()
        compose.onNodeWithText("Catalog query").assertDoesNotExist()
        val input = compose.onNode(hasSetTextAction()).assertIsFocused()
        input.performTextInput("Watched")
        input.performKeyInput { pressKey(Key.DirectionDown) }
        compose.onNodeWithText("Watched query").assertIsFocused().performKeyInput { pressKey(Key.Enter) }
        settle()
        assertEquals(listOf("Watched"), liveQueries)
        assertEquals(listOf("Watched query"), suggestions)
        assertTrue(submitted.isEmpty())

        val filters = compose.onNodeWithContentDescription("Filters")
        filters.performClick()
        compose.onNode(hasDialogTitle("History filters")).assertExists()
        compose.onNodeWithText("Unfinished").assertIsOff().performClick().assertIsOn()
        closeWithBack()
        compose.onNodeWithText("Apply").assertDoesNotExist()
        assertTrue(applied.isEmpty())
        filters.performClick()
        compose.onNodeWithText("Unfinished").assertIsOff().performClick()
        compose.onNodeWithText("Apply").performClick()
        settle()
        compose.onNodeWithText("Apply").assertDoesNotExist()
        assertTrue(applied.single().unfinishedOnly)
        assertNull(modal)
    }

    @Test fun loadingCatalogParksFocusOnTheTabUntilTheGuestEntersTheReadyGrid() {
        show(catalog.copy(featured = LoadState.Loading))
        recoverLostFocus()
        val tab = compose.onNodeWithContentDescription("Catalog").assertIsFocused()
        compose.runOnIdle { state.value = catalog }
        settle()
        tab.assertIsFocused()
        compose.onNodeWithText("Anime 1").assertIsNotFocused()
        tab.performKeyInput { pressKey(Key.DirectionDown) }
        settle()
        compose.onNodeWithText("Anime 1").assertIsFocused()
    }

    @Test fun loadingDownloadsParkOnTheirTabAndOfflineRecoveryUsesSettingsInstead() {
        val downloads = catalog.copy(homeSection = BrowseSection.Downloads, offlineEntries = LoadState.Loading)
        show(downloads)
        recoverLostFocus()
        compose.onNodeWithContentDescription("Downloads").assertIsFocused()
        compose.runOnIdle { state.value = downloads.copy(forcedOfflineMode = true) }
        settle()
        compose.onNodeWithContentDescription("Search").assertDoesNotExist()
        compose.onNodeWithContentDescription("Filters").assertDoesNotExist()
        compose.onNodeWithContentDescription("Downloads").assertDoesNotExist()
        recoverLostFocus()
        compose.onNodeWithContentDescription("Settings").assertIsFocused()
    }

    private fun openSearch() {
        compose.onNodeWithContentDescription("Search").performClick()
        settle()
        compose.onNode(hasSetTextAction()).assertIsDisplayed()
        compose.runOnIdle { assertFalse(checkNotNull(modal)(InputAction.Down)) }
    }

    private fun closeWithBack() {
        compose.runOnIdle { assertTrue(checkNotNull(modal)(InputAction.Back)) }
        settle()
        compose.runOnIdle { assertNull(modal) }
    }

    private fun recoverLostFocus() {
        compose.runOnIdle {
            focus.clearFocus(force = true)
            assertTrue(checkNotNull(recover)())
        }
        settle()
    }

    private fun settle() = compose.mainClock.advanceTimeBy(500)

    private fun show(initial: YummyDroidUiState = catalog) {
        state.value = initial
        setEnglishContent(
            LocalInterfaceMode provides InterfaceMode.Television,
            LocalImageNetworkAllowed provides false,
            initialSection = initial.homeSection,
        ) {
            focus = LocalFocusManager.current
            val mode = LocalInputModeManager.current
            LaunchedEffect(mode) { mode.requestInputMode(InputMode.Keyboard) }
            BrowseScreen(
                state = state.value,
                browseCoordinator = rememberBrowseRootUiCoordinator(
                    rememberLazyGridState(), rememberLazyGridState(), rememberLazyGridState(),
                ),
                activeFocusRequestNonce = 1L,
                onRegisterHomeBackToTopHandler = { _, _ -> },
                onRegisterModalInputActionHandler = { modal = it },
                onRegisterDpadFocusRecoveryHandler = { recover = it },
                onQueryChange = { liveQueries += it },
                onSearchSubmitted = { submitted += it },
                onSearchHistorySelected = { suggestions += it },
                onFiltersChange = { applied += it },
                onBrowseSectionChange = { state.value = state.value.copy(homeSection = it) },
                onRefresh = {}, onRefreshFilterCatalog = {}, onLoadMoreAnime = {},
                onResetFilters = {}, onOpenSettings = {}, onOpenDownloads = {},
                onClearDownloadHistory = {}, onCancelDownload = {}, onPauseDownload = {},
                onResumeDownload = {}, onOpenLogin = {}, onOpenProfile = {},
                onResumeFromShelf = {}, onOpenAnime = {},
            )
        }
        settle()
    }
}
