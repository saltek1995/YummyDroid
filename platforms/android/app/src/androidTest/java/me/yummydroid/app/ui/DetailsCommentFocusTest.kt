package me.yummydroid.app.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.unit.dp
import me.yummydroid.app.data.AnimeComment
import me.yummydroid.app.ui.theme.YummyDroidTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

@OptIn(ExperimentalFoundationApi::class)
class DetailsCommentFocusTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun tallCommentScrollsInBothDirectionsBeforeFocusLeaves() {
        val scroll = ScrollState(0)
        val grid = VisualFocusGridState(3)
        val controller = AppNavigationController()
        val comments = listOf("Before", (1..30).joinToString("\n") { "Line $it" }, "After")
        compose.setContent {
            val inputMode = LocalInputModeManager.current
            LaunchedEffect(inputMode) { inputMode.requestInputMode(InputMode.Keyboard) }
            CompositionLocalProvider(
                LocalAppNavigationController provides controller,
                LocalBringIntoViewSpec provides DetailsBringIntoViewSpec,
            ) {
                YummyDroidTheme {
                    Column(Modifier.size(320.dp, 200.dp).detailsVerticalScroll(scroll, grid)) {
                        comments.forEachIndexed { index, text ->
                            CommentCard(
                                AnimeComment(index.toLong(), 1L, "Author", "", text, 0, 0, 0, 0),
                                Modifier.visualFocusGridItemIfPresent(grid, index, "comments", 0),
                                onOpen = {},
                            )
                        }
                    }
                }
            }
        }
        compose.runOnIdle { assertTrue(grid.requestFocusAt(0)) }

        fun press(key: Key) {
            compose.onNode(isFocused()).performKeyInput { keyDown(key); keyUp(key) }
            compose.runOnIdle { assertFalse(scroll.isScrollInProgress) }
        }

        fun read(key: Key, destination: Int) {
            press(key)
            assertEquals(1, grid.focusedIndex)
            var pages = 0
            while (grid.focusedIndex == 1 && pages < 20) {
                val before = scroll.value
                press(key)
                if (grid.focusedIndex == 1) {
                    val delta = if (key == Key.DirectionDown) scroll.value - before else before - scroll.value
                    assertTrue("Unexpected page step of $delta px", delta in 1..scroll.viewportSize)
                    pages++
                }
            }
            assertTrue(pages >= 2)
            assertEquals(destination, grid.focusedIndex)
        }
        read(Key.DirectionDown, 2)
        read(Key.DirectionUp, 0)
    }
}
