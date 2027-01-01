package me.yummydroid.app.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusManager
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.InputModeManager
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.unit.dp
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.awaitCancellation
import me.yummydroid.app.BrowseSection
import me.yummydroid.app.InputAction
import me.yummydroid.app.InputActionEvent
import me.yummydroid.app.LoadState
import me.yummydroid.app.YummyDroidUiState
import me.yummydroid.app.hostAnime
import org.junit.Test
import org.robolectric.annotation.GraphicsMode

@GraphicsMode(GraphicsMode.Mode.NATIVE)
class HomeScrollRecoveryTest : RobolectricComposeFixture() {
    private val input = AppNavigationController()
    private val navigation = mutableListOf<String>()
    private lateinit var scope: CoroutineScope
    private lateinit var grids: BrowseRootUiCoordinator
    private lateinit var focus: FocusManager

    @Test fun pointerBackCancelsPendingMovementAndScrollsTheSelectedGridBeforeExit() {
        show()
        compose.runOnIdle {
            input.homeBrowseBackState = HomeBrowseBackState(BrowseSection.History, settledAtStateSection = false)
            val pending = listOf(UiControlOperation.ContentScrollLatest, UiControlOperation.RelocationLatest)
            pending.forEach { operation ->
                input.launch(scope, this, operation) { awaitCancellation() }
                assertTrue(input.isActive(operation))
            }
            back(pointer = true)
            pending.forEach { assertFalse(input.isActive(it)) }
            assertTrue(input.activeLayerHadPointerInput)
            back(repeat = 1)
            assertTrue(navigation.isEmpty())
        }
        compose.mainClock.advanceTimeBy(1_000)
        compose.runOnIdle {
            assertEquals(0, grids.catalogGridState.firstVisibleItemIndex)
            assertEquals(0, grids.catalogGridState.firstVisibleItemScrollOffset)
            assertEquals(8, grids.historyGridState.firstVisibleItemIndex)
            back()
            assertTrue(navigation.isEmpty())
            input.homeBrowseBackState = HomeBrowseBackState(BrowseSection.Catalog, settledAtStateSection = true)
            back()
            assertEquals(listOf("exit"), navigation)
        }
    }

    @Test fun keyboardBackFallsBackToTheVisibleGridWhenItsFocusHandlerDeclines() {
        show()
        val requests = mutableListOf<Boolean>()
        compose.runOnIdle {
            val history = BrowseSection.History
            input.homeBrowseBackState = HomeBrowseBackState(history, settledAtStateSection = false)
            input.registerHomeBackToTopHandler(history, HomeBackToTopHandler(history, {
                grids.historyGridState.canScrollBackward
            }) { withFocus ->
                requests.add(withFocus)
                false
            })
            back()
            back(repeat = 1)
        }
        compose.mainClock.advanceTimeBy(1_000)
        compose.runOnIdle {
            assertEquals(listOf(true), requests)
            assertFalse(input.activeLayerHadPointerInput)
            assertEquals(0, grids.historyGridState.firstVisibleItemIndex)
            assertEquals(0, grids.historyGridState.firstVisibleItemScrollOffset)
            assertEquals(4, grids.catalogGridState.firstVisibleItemIndex)
            assertTrue(navigation.isEmpty())
            back()
            assertEquals(listOf("back"), navigation)
        }
    }

    @Test fun offlineDownloadsNeverRedirectBackToARetainedCatalogGrid() {
        val downloads = BrowseSection.Downloads
        show(YummyDroidUiState(homeSection = downloads, forcedOfflineMode = true))
        compose.runOnIdle {
            input.registerHomeBackToTopHandler(downloads, HomeBackToTopHandler(downloads, { true }) { false })
            back()
            assertFalse(input.isActive(UiControlOperation.NavigationLatest))
            assertTrue(navigation.isEmpty())
            input.registerHomeBackToTopHandler(downloads, null)
            back()
            assertEquals(listOf("exit"), navigation)
            assertEquals(4, grids.catalogGridState.firstVisibleItemIndex)
        }
    }

    private fun back(pointer: Boolean = false, repeat: Int = 0) {
        val event = InputActionEvent(InputAction.Back, repeatCount = repeat, followsPointerInput = pointer)
        assertTrue(input.handleInput(event))
    }

    private fun show(state: YummyDroidUiState = YummyDroidUiState(
        featured = LoadState.Ready((1L..24L).map(::hostAnime)),
        historyAnime = LoadState.Ready((25L..48L).map(::hostAnime)),
    )) {
        compose.setContent {
            scope = rememberCoroutineScope()
            focus = LocalFocusManager.current
            grids = rememberBrowseRootUiCoordinator(
                rememberLazyGridState(4, 9), rememberLazyGridState(), rememberLazyGridState(8, 7),
            )
            Row {
                for (grid in listOf(grids.catalogGridState, grids.historyGridState)) {
                    LazyVerticalGrid(GridCells.Fixed(2), Modifier.size(100.dp), state = grid) {
                        items(24) { Box(Modifier.size(40.dp)) }
                    }
                }
            }
        }
        val modes = object : InputModeManager {
            override var inputMode = InputMode.Keyboard
            override fun requestInputMode(inputMode: InputMode): Boolean {
                this.inputMode = inputMode
                return true
            }
        }
        compose.runOnIdle {
            input.synchronizeInputContext(AppScreenKey.Home, state.homeSection, null)
            input.homeBrowseBackState = HomeBrowseBackState(state.homeSection, settledAtStateSection = true)
            input.bindInput(AppNavigationBinding(
                state, noOpActions(back = { navigation.add("back") }, exit = { navigation.add("exit") }),
                YummyDroidAppModalState(), input, grids, modes, focus, scope, AppScreenKey.Home,
                emptyMap(), ClientDialogs(null, null, playing = false), isInPictureInPicture = false,
            ))
        }
    }
}
