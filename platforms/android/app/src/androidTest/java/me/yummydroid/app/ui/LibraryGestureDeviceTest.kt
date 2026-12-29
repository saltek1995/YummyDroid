package me.yummydroid.app.ui

import android.view.KeyEvent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.unit.dp
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeRight
import androidx.compose.ui.test.swipeUp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import me.yummydroid.app.AuthUiState
import me.yummydroid.app.YummyDroidUiState
import me.yummydroid.app.data.Anime
import me.yummydroid.app.data.ContentLanguage
import me.yummydroid.app.data.RepositoryContent
import me.yummydroid.app.data.UserProfile
import me.yummydroid.app.ui.theme.YummyDroidTheme
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LibraryGestureDeviceTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun horizontalSwipesMoveBetweenNonemptyAllAndWatchingWithoutOpeningACard() {
        val opened = mutableStateListOf<Long>()
        showLibrary(opened = opened, profileId = 912_345_681L)

        compose.onNodeWithText("All 1").performTouchInput { swipeLeft() }
        awaitText("Watching 1")
        compose.onNodeWithText("Watching").assertIsSelected()
        compose.onNodeWithText("Watching 1").performTouchInput { swipeRight() }
        awaitText("All 1")
        compose.onNodeWithText("All").assertIsSelected()
        assertTrue(opened.isEmpty())
    }

    @Test
    fun verticalSwipeAndFirstBoundarySwipeDoNotChangeSectionOrOpenACard() {
        val opened = mutableStateListOf<Long>()
        showLibrary(opened = opened, profileId = 912_345_682L)

        compose.onNodeWithText("All 1").performTouchInput { swipeUp() }
        compose.onNodeWithText("All").assertIsSelected()
        compose.onNodeWithText("All 1").performTouchInput { swipeRight() }
        compose.onNodeWithText("All").assertIsSelected()
        assertTrue(opened.isEmpty())
    }

    @Test
    fun remoteCanEnterTheActiveGridAfterASwipeAndReturnToPreviousTab() {
        val opened = mutableStateListOf<Long>()
        showLibrary(opened = opened, profileId = 912_345_684L)
        compose.onNodeWithText("All 1").performTouchInput { swipeLeft() }
        awaitText("Watching 1")
        compose.onNodeWithText("Watching").assertIsSelected()

        // Send through Android so the activity switches out of touch mode.
        val device = InstrumentationRegistry.getInstrumentation()
        device.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_DOWN)
        compose.waitForIdle()
        if (compose.onAllNodes(hasText("Watching") and isFocused()).fetchSemanticsNodes().isNotEmpty()) {
            device.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_DOWN)
        }
        awaitCardFocus("Watching 1")
        device.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_LEFT)
        awaitCardFocus("All 1")
        compose.onNodeWithText("All").assertIsSelected()
        assertTrue(opened.isEmpty())
    }

    @Test
    fun dpadRightFromLastCardOfShortAllRowEntersNextTab() {
        showLibrary(keyboard = true, allCount = 2, profileId = 912_345_683L)

        val lastCard = compose.onNodeWithText("All 2")
        lastCard.performSemanticsAction(SemanticsActions.RequestFocus)
        repeat(2) {
            lastCard.assertIsFocused().performKeyInput { keyDown(Key.DirectionRight); keyUp(Key.DirectionRight) }
            awaitCardFocus("Watching 1")
            compose.onNodeWithText("Watching").assertIsSelected()
            compose.onNodeWithText("Watching 1").performKeyInput { keyDown(Key.DirectionLeft); keyUp(Key.DirectionLeft) }
            awaitCardFocus("All 2")
            compose.onNodeWithText("All").assertIsSelected()
        }
    }

    @Test
    fun returnFromDetailsRestoresTheSamePosterAfterReorderAndResizeWithHeaders() {
        val titles = (1L..80L).map { anime(it, "Poster $it") }
        val opened = mutableStateOf(false)
        val returned = mutableStateOf(false)
        compose.setContent {
            val mode = LocalInputModeManager.current
            val ready = remember { mutableStateOf(false) }
            LaunchedEffect(mode) {
                mode.requestInputMode(InputMode.Keyboard)
                ready.value = true
            }
            if (!ready.value) return@setContent
            val grid = rememberLazyGridState()
            if (opened.value) return@setContent
            CompositionLocalProvider(LocalAppNavigationController provides remember { AppNavigationController() }) {
                YummyDroidTheme {
                    val rows = if (returned.value) titles.drop(6) + titles.take(6) else titles
                    val focus = rememberShelfGridFocus(grid, rows, 3L, leading = 2)
                    ShelfGrid(grid, Modifier.width(if (returned.value) 300.dp else 680.dp).height(280.dp)) { _, width ->
                        repeat(2) { item(span = { GridItemSpan(maxLineSpan) }) { Box(Modifier.height(32.dp)) } }
                        itemsIndexed(rows, key = { _, row -> row.id }) { index, row ->
                            AnimeCard(row, width, Modifier.focusRequester(focus.requester(index))) {
                                opened.value = true
                            }
                        }
                    }
                }
            }
        }
        awaitCardFocus("Poster 3")
        compose.onNodeWithText("Poster 3").performSemanticsAction(SemanticsActions.OnClick)
        compose.runOnIdle {
            assertTrue(opened.value)
            returned.value = true
            opened.value = false
        }
        awaitCardFocus("Poster 3")
    }

    private fun awaitCardFocus(title: String) {
        // Grid focus runs after layout, one frame after the title first appears.
        val focusedCard = hasText(title) and isFocused()
        compose.waitUntil(5_000) { compose.onAllNodes(focusedCard).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText(title).assertIsFocused()
    }

    private fun showLibrary(
        opened: MutableList<Long> = mutableListOf(),
        keyboard: Boolean = false,
        allCount: Int = 1,
        profileId: Long,
    ) {
        val state = YummyDroidUiState(auth = AuthUiState(profile = UserProfile(profileId, "Reader", "")))
        compose.setContent {
            val inputMode = LocalInputModeManager.current
            val ready = remember(inputMode) { mutableStateOf(!keyboard) }
            if (keyboard) LaunchedEffect(inputMode) {
                inputMode.requestInputMode(InputMode.Keyboard)
                ready.value = true
            }
            if (!ready.value) return@setContent
            CompositionLocalProvider(
                LocalAppNavigationController provides remember { AppNavigationController() },
                LocalUiLanguage provides ContentLanguage.English,
            ) {
                YummyDroidTheme {
                    LibraryDialog(
                        state = state,
                        loadPage = { filters, _, _ ->
                            val all = filters.userMarks.size > 1
                            val prefix = if (all) "All" else "Watching"
                            val count = if (all) allCount else 1
                            RepositoryContent((1..count).map { anime(it.toLong(), "$prefix $it") })
                        },
                        onOpenAnime = { opened += it },
                        onDismiss = { error("Unexpected dismissal") },
                    )
                }
            }
        }
        awaitText("All 1")
        compose.assertCatalogPage("Library")
    }

    private fun anime(id: Long, title: String) = Anime(
        id = id,
        title = title,
        description = "",
        posterUrl = "",
        animeUrl = "",
        year = null,
        rating = null,
        views = 0,
        status = "",
        type = "",
        genres = emptyList(),
        blockedIn = emptyList(),
    )

    private fun awaitText(text: String) {
        compose.waitUntil(5_000) { compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
    }
}
