package me.yummydroid.app.ui

import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.InputModeManager
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.dp
import kotlin.test.assertFalse
import kotlin.test.assertEquals
import kotlin.test.assertTrue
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
