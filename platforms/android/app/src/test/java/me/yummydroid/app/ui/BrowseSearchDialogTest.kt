package me.yummydroid.app.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import me.yummydroid.app.data.ContentLanguage
import me.yummydroid.app.data.InterfaceMode
import me.yummydroid.app.ui.theme.YummyDroidTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = ComposeTestApplication::class)
class BrowseSearchDialogTest {
    @get:Rule val compose = createComposeRule()

    private fun showRecentQueries(layout: InterfaceMode): List<String> {
        val history = (1..6).map { "A long recent query number $it" }
        compose.setContent {
            val mode = LocalInputModeManager.current
            LaunchedEffect(Unit) { mode.requestInputMode(InputMode.Keyboard) }
            CompositionLocalProvider(
                LocalAppNavigationController provides remember { AppNavigationController() },
                LocalInterfaceMode provides layout,
                LocalUiLanguage provides ContentLanguage.English,
            ) {
                YummyDroidTheme {
                    SearchDialog(
                        query = "Draft", searchHistory = history, onQueryChange = {},
                        onHistorySelected = { error("Unexpected submission") },
                        onDismiss = { error("Unexpected dismissal") },
                    )
                }
            }
        }
        compose.mainClock.advanceTimeBy(250)
        return history
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Config(qualifiers = "w360dp-h260dp-land-television-mdpi", fontScale = 2f)
    fun remoteCanReachLastRecentQueryAndReturnToTheField() {
        val history = showRecentQueries(InterfaceMode.Television)
        val input = compose.onNode(hasSetTextAction()).assertIsFocused()
        history.forEach { query ->
            compose.onNode(isFocused()).performKeyInput { pressKey(Key.DirectionDown) }
            compose.onNodeWithText(query).assertIsFocused().assertIsDisplayed()
        }
        repeat(history.size) { compose.onNode(isFocused()).performKeyInput { pressKey(Key.DirectionUp) } }
        input.assertIsFocused().assertIsDisplayed()
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Config(qualifiers = "w360dp-h260dp-land-mdpi", fontScale = 1.8f)
    fun largePhoneTextKeepsTheWholeRecentQueryVisibleWhenFocusingRemove() {
        val history = showRecentQueries(InterfaceMode.Phone)
        val viewport = compose.onNode(
            SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange) and
                hasAnyDescendant(hasText(history.last())),
        )
        val range = viewport.fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange]
        compose.runOnIdle { assertTrue(range.maxValue() > 0f) }
        val remove = compose.onNodeWithContentDescription("Remove “${history.last()}” from history")
        remove.performSemanticsAction(SemanticsActions.RequestFocus)
        val button = remove.assertIsFocused().assertIsDisplayed().getUnclippedBoundsInRoot()
        val row = compose.onNodeWithText(history.last()).assertIsDisplayed().getUnclippedBoundsInRoot()
        val bounds = viewport.getUnclippedBoundsInRoot()
        assertTrue(row.top >= bounds.top - 1.dp && row.bottom <= bounds.bottom + 1.dp, "Row $row outside $bounds")
        assertTrue(row.bottom - row.top > 48.dp, "Expected two lines of enlarged text in $row")
        assertEquals(row.top, button.top)
        assertEquals(row.bottom, button.bottom)
        remove.performKeyInput { keyDown(Key.DirectionLeft); keyUp(Key.DirectionLeft) }
        compose.onNodeWithText(history.last()).assertIsFocused().assertIsDisplayed()
        compose.onNode(hasSetTextAction()).performSemanticsAction(SemanticsActions.RequestFocus)
        compose.onNode(hasSetTextAction()).assertIsFocused().assertIsDisplayed()
    }

    @Test
    fun remoteCanMoveBetweenHistoryAndRemoveThenUndoWithoutSubmitting() {
        val history = mutableStateOf(listOf("Naruto"))
        compose.setContent {
            val mode = LocalInputModeManager.current
            LaunchedEffect(Unit) { mode.requestInputMode(InputMode.Keyboard) }
            CompositionLocalProvider(
                LocalAppNavigationController provides remember { AppNavigationController() },
                LocalUiLanguage provides ContentLanguage.English,
                LocalEditSearchHistory provides { query, _, restoreAt ->
                    history.value = if (restoreAt != null) listOf(query) else history.value - query
                },
            ) {
                YummyDroidTheme {
                    SearchDialog(
                        query = "",
                        searchHistory = history.value,
                        onQueryChange = {},
                        onHistorySelected = { error("Unexpected submission") },
                        onDismiss = { error("Unexpected dismissal") },
                    )
                }
            }
        }
        val row = compose.onNodeWithText("Naruto")
        val remove = compose.onNodeWithContentDescription("Remove “Naruto” from history")
        row.performSemanticsAction(SemanticsActions.RequestFocus)
        row.assertIsFocused().performKeyInput { keyDown(Key.DirectionRight); keyUp(Key.DirectionRight) }
        remove.assertIsFocused().performKeyInput { keyDown(Key.DirectionLeft); keyUp(Key.DirectionLeft) }
        row.assertIsFocused().performKeyInput { keyDown(Key.DirectionRight); keyUp(Key.DirectionRight) }
        remove.assertIsFocused().performKeyInput { keyDown(Key.Enter); keyUp(Key.Enter) }
        row.assertDoesNotExist()
        compose.onNodeWithText("Undo · Naruto").performClick()
        row.assertExists()
    }

    @Test
    fun imeAndPhysicalEnterSubmitCurrentDraftAndClearResetsAppliedSearch() {
        val applied = mutableStateOf("")
        val submissions = mutableListOf<String>()
        var dismissals = 0
        compose.setContent {
            CompositionLocalProvider(
                LocalAppNavigationController provides remember { AppNavigationController() },
                LocalInterfaceMode provides InterfaceMode.Television,
                LocalUiLanguage provides ContentLanguage.English,
            ) {
                YummyDroidTheme {
                    SearchDialog(
                        query = applied.value,
                        onQueryChange = { applied.value = it },
                        onSubmitQuery = { submissions += it; applied.value = it },
                        onDismiss = { dismissals++ },
                    )
                }
            }
        }
        val input = compose.onNode(hasSetTextAction())
        input.performTextInput("Naruto")
        input.performImeAction()
        compose.runOnIdle { assertEquals(listOf("Naruto"), submissions) }
        val clear = compose.onNodeWithContentDescription("Clear")
        val fieldBounds = input.getUnclippedBoundsInRoot()
        val buttonBounds = clear.getUnclippedBoundsInRoot()
        assertTrue(fieldBounds.right - buttonBounds.right >= 4.dp)
        assertTrue(buttonBounds.right - buttonBounds.left >= 48.dp)
        assertTrue(buttonBounds.bottom - buttonBounds.top >= 48.dp)
        clear.performClick()
        input.assert(SemanticsMatcher.expectValue(SemanticsProperties.EditableText, AnnotatedString("")))
        input.assertIsFocused()
        compose.runOnIdle { assertEquals("", applied.value); assertEquals(1, dismissals) }
        input.performTextInput("Bleach")
        input.performKeyInput { keyDown(Key.Enter); keyUp(Key.Enter) }
        compose.runOnIdle {
            assertEquals(listOf("Naruto", "Bleach"), submissions)
            assertEquals("Bleach", applied.value)
            assertEquals(2, dismissals)
        }
    }
}
