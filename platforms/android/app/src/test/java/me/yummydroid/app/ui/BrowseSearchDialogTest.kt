package me.yummydroid.app.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performTextInput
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

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = ComposeTestApplication::class)
class BrowseSearchDialogTest {
    @get:Rule val compose = createComposeRule()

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
