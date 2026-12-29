package me.yummydroid.app.ui

import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusManager
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.InputModeManager
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.dp
import kotlin.test.assertFalse
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import me.yummydroid.app.InputAction
import me.yummydroid.app.InputActionEvent
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = ComposeTestApplication::class)
class GridFocusRequestersTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun removingTheFocusedChildAllowsKeyboardRecoveryAfterRelayout() {
        val controller = AppNavigationController()
        val requester = FocusRequester()
        val attached = mutableStateOf(true)
        val arrow = InputActionEvent(InputAction.Down)
        controller.registerDpadFocusRecoveryHandler(AppScreenKey.Home) { requester.requestFocusSafely() }
        compose.setContent {
            Box(Modifier.trackAppContentFocus(controller)) {
                if (attached.value) BasicText("Card", Modifier.focusRequester(requester).focusable())
            }
        }
        compose.runOnIdle { assertTrue(requester.requestFocusSafely()) }
        compose.runOnIdle {
            assertFalse(controller.restoreScreenFocusBeforeDispatch(arrow, AppScreenKey.Home, false))
            attached.value = false
        }
        compose.runOnIdle {
            assertFalse(controller.contentHasFocus)
            attached.value = true
        }
        compose.runOnIdle { assertTrue(controller.restoreScreenFocusBeforeDispatch(arrow, AppScreenKey.Home, false)) }
        compose.onNodeWithText("Card").assertIsFocused()
    }

    @Test
    fun pointerOnlyClearsFocusWhenTheWindowActuallyEntersTouchMode() {
        val modes = object : InputModeManager {
            override var inputMode = InputMode.Keyboard
            override fun requestInputMode(inputMode: InputMode) = false
        }
        lateinit var focus: FocusManager
        var clears = 0
        compose.setContent {
            val platform = LocalFocusManager.current
            focus = object : FocusManager by platform {
                override fun clearFocus(force: Boolean) { clears++ }
            }
        }
        compose.runOnIdle {
            modes.clearFocusInTouchMode(focus)
            assertEquals(0, clears)
            modes.inputMode = InputMode.Touch
            modes.clearFocusInTouchMode(focus)
            assertEquals(1, clears)
        }
    }

    @Test
    fun unavailableGridTargetReportsFailureAndCanBeRetriedAfterLayout() {
        val requesters = GridFocusRequesters()
        val job = FocusRequestJobRef()
        val attached = mutableStateOf(false)
        val results = mutableListOf<Boolean>()
        compose.setContent {
            val grid = rememberLazyGridState()
            val controller = browseGridFocusController(
                gridState = grid,
                itemFocusRequesters = requesters,
                itemCount = 1,
                columns = 1,
                leadingGridItemCount = 0,
                currentFocusedIndex = { 0 },
                updateFocusedIndex = {},
                protectedTopPx = 0f,
                protectedBottomPx = 0f,
                focusedItemHeightPx = 50f,
                focusScope = rememberCoroutineScope(),
                focusRequestJob = job,
            )
            LazyVerticalGrid(GridCells.Fixed(1), Modifier.requiredSize(200.dp, 120.dp), state = grid) {
                item {
                    if (attached.value) BasicText("Card", Modifier.focusRequester(requesters.rememberRequester(0)).focusable())
                }
            }
            LaunchedEffect(attached.value) { results += controller.focusItemWhenVisible(0) }
        }
        compose.runOnIdle {
            assertEquals(listOf(false), results)
            attached.value = true
        }
        compose.runOnIdle { assertEquals(listOf(false, true), results) }
        compose.onNodeWithText("Card").assertIsFocused()
    }

    @Test
    fun hiddenGridIgnoresPlayerInputAndKeepsCellsWhenReturningToTouch() {
        val active = mutableStateOf(true)
        val mode = mutableStateOf(InputMode.Keyboard)
        val manager = object : InputModeManager {
            override val inputMode get() = mode.value
            override fun requestInputMode(inputMode: InputMode) = false
        }
        var mounted = 0
        var disposed = 0
        var touch = false
        compose.setContent {
            CompositionLocalProvider(
                LocalUiControlEffectsEnabled provides active.value,
                LocalInputModeManager provides manager,
            ) {
                touch = browseUsesTouchInput()
                BrowseGridScrollLocalProvider(touch) {
                    DisposableEffect(Unit) {
                        mounted++
                        onDispose { disposed++ }
                    }
                    BasicText("Grid")
                }
            }
        }
        compose.runOnIdle { active.value = false }
        compose.runOnIdle { mode.value = InputMode.Touch }
        compose.runOnIdle {
            assertFalse(touch)
            active.value = true
        }
        compose.runOnIdle {
            assertTrue(touch)
            mode.value = InputMode.Keyboard
        }
        compose.runOnIdle {
            assertFalse(touch)
            assertEquals(1, mounted)
            assertEquals(0, disposed)
        }
    }

    @Test
    fun focusFollowsReorderedCellsAndNewRowsAfterLayout() {
        val requesters = GridFocusRequesters()
        val ids = mutableStateOf((0 until 10_000).toList())
        lateinit var grid: LazyGridState
        compose.setContent {
            grid = rememberLazyGridState()
            val items = ids.value
            LazyVerticalGrid(GridCells.Fixed(2), Modifier.requiredSize(200.dp, 120.dp), state = grid) {
                items(items.size, key = { items[it] }) { index ->
                    BasicText(
                        "Item ${items[index]}",
                        Modifier.requiredSize(100.dp, 60.dp)
                            .focusRequester(requesters.rememberRequester(index)).focusable(),
                    )
                }
            }
        }
        compose.runOnIdle {
            assertFalse(requesters.requestFocus(9_999))
            assertTrue(requesters.requestFocus(1))
        }
        compose.onNodeWithText("Item 1").assertIsFocused()
        compose.runOnIdle {
            ids.value = ids.value.toMutableList().apply {
                set(1, 2)
                set(2, 1)
                add(10_000)
            }
        }
        compose.runOnIdle { assertTrue(requesters.requestFocus(1)) }
        compose.onNodeWithText("Item 2").assertIsFocused()
        compose.runOnIdle { grid.requestScrollToItem(10_000) }
        compose.runOnIdle { assertTrue(requesters.requestFocus(10_000)) }
        compose.onNodeWithText("Item 10000").assertIsFocused()
    }
}
