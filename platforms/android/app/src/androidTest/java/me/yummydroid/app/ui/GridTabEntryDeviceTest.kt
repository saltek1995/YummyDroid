package me.yummydroid.app.ui

import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.InputModeManager
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class GridTabEntryDeviceTest {
    @get:Rule val compose = createComposeRule()

    @Test fun delayedGridWithAHeaderReceivesTheSameRowInBothDirections() {
        val tabs = GridTabFocus()
        var page by mutableIntStateOf(0)
        var loaded by mutableStateOf(false)
        lateinit var input: InputModeManager
        lateinit var step: (Int, Int) -> Boolean
        compose.setContent {
            input = LocalInputModeManager.current
            CompositionLocalProvider(LocalAppNavigationController provides remember { AppNavigationController() }) {
                key(page) {
                    val grid = rememberLazyGridState()
                    val tab = remember { GridTabPage(tabs, page) }
                    val cards = if (page == 1 && !loaded) emptyList() else (1L..9L).toList()
                    val focus = rememberClientGridFocus(grid, cards, null, tab, leading = 1) { it }
                    step = { index, delta ->
                        tabs.step(tab.index, delta, grid, index + 1) { page += it; true }
                    }
                    LazyVerticalGrid(GridCells.Fixed(3), Modifier.size(240.dp, 210.dp), state = grid) {
                        item(span = { GridItemSpan(maxLineSpan) }) { Box(Modifier.height(32.dp)) }
                        items(cards.size) { index ->
                            Box(Modifier.height(56.dp).testTag("card-$index")
                                .focusRequester(focus.requester(index)).focusable())
                        }
                    }
                }
            }
        }
        compose.runOnIdle { input.requestInputMode(InputMode.Keyboard) }
        compose.onNodeWithTag("card-5").performSemanticsAction(SemanticsActions.RequestFocus)
        compose.onNodeWithTag("card-5").assertIsFocused()
        compose.runOnIdle { assertTrue(step(5, 1)) }
        compose.runOnIdle {
            assertTrue(tabs.hasPending)
            loaded = true
        }
        compose.onNodeWithTag("card-3").assertIsFocused()
        compose.runOnIdle {
            assertFalse(tabs.hasPending)
            assertTrue(step(3, -1))
        }
        compose.onNodeWithTag("card-5").assertIsFocused()
        compose.runOnIdle { assertFalse(tabs.hasPending) }
    }
}
