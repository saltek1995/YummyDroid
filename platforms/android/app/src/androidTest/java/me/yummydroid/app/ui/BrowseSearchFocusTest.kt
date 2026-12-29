package me.yummydroid.app.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import me.yummydroid.app.BrowseSection
import me.yummydroid.app.LoadState
import me.yummydroid.app.PagingUiState
import me.yummydroid.app.data.Anime
import me.yummydroid.app.ui.theme.YummyDroidTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class BrowseSearchFocusTest {
    @get:Rule val compose = createComposeRule()

    @Test fun searchKeepsFocusAcrossCurrentFocusRestoration() = checkFocus(firstRequest = false)
    @Test fun searchKeepsFocusAcrossFirstFocusRestoration() = checkFocus(firstRequest = true)

    @Test fun scrollingWithKeyboardFocusDisabledLoadsOnlyTheActivePage() {
        val active = mutableStateOf(false)
        val rows = LoadState.Ready((1L..80L).map(::anime))
        var loads = 0
        compose.setContent {
            CompositionLocalProvider(
                LocalAppNavigationController provides remember { AppNavigationController() },
                LocalBrowsePageActive provides active.value,
            ) {
                YummyDroidTheme {
                    AnimeGridSection(
                        contentState = rows, pagingState = PagingUiState(nextOffset = 80),
                        gridState = rememberLazyGridState(),
                        focusFirstRequest = FocusFirstRequest(), focusCurrentRequestNonce = 0L,
                        contentFocusEnabled = false, currentFocusedIndex = { -1 }, onFocusedIndexChange = {},
                        backToTopSection = BrowseSection.Catalog,
                        empty = BrowseEmptyState("Empty", null, "Error"),
                        onRetry = {}, onLoadMore = { loads++ }, onOpenAnime = {},
                    )
                }
            }
        }
        val grid = compose.onNode(hasScrollToIndexAction())
        grid.performScrollToIndex(79)
        compose.runOnIdle { org.junit.Assert.assertEquals(0, loads) }
        grid.performScrollToIndex(0)
        compose.runOnIdle { active.value = true }
        compose.runOnIdle { org.junit.Assert.assertEquals(0, loads) }
        // Start a real touch fling close enough to expose the last two rows on a narrow phone.
        grid.performScrollToIndex(72)
        grid.performTouchInput { swipeUp() }
        compose.waitUntil(5_000) { loads == 1 }
        compose.runOnIdle { org.junit.Assert.assertEquals(1, loads) }
    }

    @Test
    fun pendingReturnWaitsUntilTheWindowCanAcceptInput() {
        val foreground = mutableStateOf(false)
        val selection = BrowseGridSelection().apply { opened = 4L }
        val rows = LoadState.Ready(listOf(anime(3), anime(4)))
        val device = ClientInput(windowOwnsInput = { foreground.value })
        compose.setContent {
            val mode = LocalInputModeManager.current
            LaunchedEffect(Unit) { mode.requestInputMode(InputMode.Keyboard) }
            CompositionLocalProvider(LocalAppNavigationController provides remember { AppNavigationController() }) {
                YummyDroidTheme {
                    CompositionLocalProvider(LocalClientInput provides device, LocalBrowseSelection provides selection) {
                        AnimeGridSection(
                            contentState = rows, pagingState = PagingUiState(canLoadMore = false),
                            gridState = rememberLazyGridState(),
                            focusFirstRequest = FocusFirstRequest(), focusCurrentRequestNonce = 0L,
                            contentFocusEnabled = true, currentFocusedIndex = { 0 }, onFocusedIndexChange = {},
                            backToTopSection = BrowseSection.Catalog,
                            empty = BrowseEmptyState("Empty", null, "Error"),
                            onRetry = {}, onLoadMore = {}, onOpenAnime = {},
                        )
                    }
                }
            }
        }
        val focused = (hasText("Result 4") or hasAnyDescendant(hasText("Result 4"))) and isFocused()
        compose.onNode(focused).assertDoesNotExist()
        compose.runOnIdle {
            org.junit.Assert.assertEquals(4L, selection.opened)
            foreground.value = true
        }
        compose.waitUntil(5_000) { compose.onAllNodes(focused).fetchSemanticsNodes().isNotEmpty() }
        compose.runOnIdle { org.junit.Assert.assertNull(selection.opened) }
    }

    private fun checkFocus(firstRequest: Boolean) {
        val results = mutableStateOf<LoadState<List<Anime>>>(LoadState.Ready(listOf(anime(1))))
        val open = mutableStateOf(true)
        val query = androidx.compose.foundation.text.input.TextFieldState()
        val firstNonce = mutableLongStateOf(if (firstRequest) 1L else 0L)
        val navigation = AppNavigationController()
        compose.setContent {
            val mode = LocalInputModeManager.current
            val input = remember { FocusRequester() }
            LaunchedEffect(Unit) {
                mode.requestInputMode(InputMode.Keyboard)
                input.requestFocus()
            }
            CompositionLocalProvider(LocalAppNavigationController provides navigation) {
                YummyDroidTheme {
                    Box {
                        BrowseBackgroundFocusBoundary(dialogOpen = open.value) {
                            AnimeGridSection(
                                contentState = results.value,
                                pagingState = PagingUiState(canLoadMore = false),
                                gridState = rememberLazyGridState(),
                                focusFirstRequest = FocusFirstRequest(persistentNonce = firstNonce.longValue),
                                focusCurrentRequestNonce = 1L,
                                contentFocusEnabled = !open.value,
                                currentFocusedIndex = { 0 }, onFocusedIndexChange = {},
                                backToTopSection = BrowseSection.Catalog,
                                empty = BrowseEmptyState("Empty", null, "Error"), onRetry = {}, onLoadMore = {}, onOpenAnime = {},
                            )
                        }
                        if (open.value) BasicTextField(
                            state = query,
                            inputTransformation = { results.value = LoadState.Loading },
                            modifier = Modifier.focusRequester(input).testTag("search-input"),
                        )
                    }
                }
            }
        }
        val field = compose.onNodeWithTag("search-input")
        field.assertIsFocused()
        repeat(3) { index ->
            field.performTextInput("a")
            field.assertIsFocused()
            compose.runOnIdle { results.value = LoadState.Ready(listOf(anime(index + 2L))) }
            field.assertIsFocused()
        }
        compose.runOnIdle { results.value = LoadState.Error("Search failed") }
        field.assertIsFocused()
        field.performTextInput("b")
        compose.runOnIdle { results.value = LoadState.Ready(listOf(anime(10))) }
        field.assertIsFocused()
        field.assertTextEquals("aaab")
        // Down exits the overlay and issues a nonce, which must run after reactivation.
        compose.runOnIdle { open.value = false; firstNonce.longValue += 1 }
        val focusedResult = (hasText("Result 10") or hasAnyDescendant(hasText("Result 10"))) and isFocused()
        compose.waitUntil(5_000) { compose.onAllNodes(focusedResult).fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(focusedResult).assertExists()
    }

    private fun anime(id: Long) = Anime(
        id = id, title = "Result $id", description = "", posterUrl = "", animeUrl = "",
        year = 2026, rating = 8.0, views = 0, status = "", type = "", genres = emptyList(), blockedIn = emptyList(),
    )
}
