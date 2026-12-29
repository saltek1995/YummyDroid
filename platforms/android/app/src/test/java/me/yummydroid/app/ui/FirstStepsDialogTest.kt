package me.yummydroid.app.ui

import androidx.activity.ComponentDialog
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeRight
import me.yummydroid.app.data.ContentLanguage
import me.yummydroid.app.ui.theme.YummyDroidTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowDialog
import org.robolectric.shadows.ShadowViewRootImpl

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = ComposeTestApplication::class, qualifiers = "w320dp-h568dp-mdpi")
class FirstStepsDialogTest {
    @get:Rule val compose = createComposeRule()
    private val language = mutableStateOf(ContentLanguage.English)

    @Test
    fun phoneCanExploreExamplesGoBackFinishAndRestartFromHelp() {
        showHelp()
        node("Search").assertDoesNotExist()
        tap("First steps")
        node("1 of 5 · Find an anime").assertIsDisplayed()
        node("Search").assertIsSelected()
        tap("Filters")
        hint("Expand Genres")
        tap("Next")
        hint("Profile → Library → Favorites")
        tap("Episode menu")
        hint("press Menu")
        hint("signed in with site history enabled")
        hint("mark it as watched or unwatched")
        compose.onNodeWithText("share a link", substring = true).assertDoesNotExist()
        node("Watch later").assertDoesNotExist()
        tap("Back")
        node("1 of 5 · Find an anime").assertIsDisplayed()
        tap("Next")
        tap("Next")
        node("Collections").assertIsSelected()
        hint("Menu → Community → Collections")
        tap("Find people")
        hint("Menu → Community → Users")
        tap("Next")
        tap("Touchscreen")
        hint("Double-tap")
        tap("TV remote")
        hint("Left or Right")
        tap("Next")
        hint("The Yummy source")
        tap("Downloads")
        hint("offline on this device")
        tap("Done")
        node("Downloads").assertDoesNotExist()
        tap("First steps")
        node("Search").assertIsSelected()
        node("1 of 5 · Find an anime").assertIsDisplayed()
    }

    @Test
    fun changingLanguageKeepsTheSelectedExampleAndSystemBackClosesOnlyTheGuide() {
        language.value = ContentLanguage.Russian
        showHelp()
        tap("Первые шаги")
        tap("Фильтры")
        hint("Раскройте «Жанры»")
        compose.runOnIdle { language.value = ContentLanguage.Ukrainian }
        node("Фільтри").assertIsSelected()
        hint("Розгорніть «Жанри»")
        compose.runOnIdle {
            ShadowDialog.getShownDialogs().filterIsInstance<ComponentDialog>().last { it.isShowing }
                .onBackPressedDispatcher.onBackPressed()
        }
        node("Фільтри").assertDoesNotExist()
        node("Перші кроки").assertIsDisplayed()
    }

    @Test
    fun arrowKeysSelectExamplesOnTheTabStripWithoutEnteringTheHint() {
        showHelp()
        tap("First steps")
        focusGuide()
        node("Search").performSemanticsAction(SemanticsActions.RequestFocus).assertIsFocused()
            .performKeyInput { pressKey(Key.DirectionRight) }
        node("Filters").assertIsSelected().assertIsFocused()
        hint("Expand Genres")
        node("Filters").performKeyInput { pressKey(Key.DirectionLeft) }
        node("Search").assertIsSelected().assertIsFocused()
        hint("Enter at least two characters")
    }

    @Test
    fun swipesAndHorizontalKeysOnHintsSwitchExamplesWithinTheSameLesson() {
        showHelp()
        tap("First steps")
        val query = compose.onNodeWithText("magnifying glass", substring = true)
        val filters = compose.onNodeWithText("Expand Genres", substring = true)
        query.performScrollTo().performTouchInput { swipeLeft() }
        node("Filters").assertIsSelected()
        filters.performScrollTo().performTouchInput { swipeLeft() }
        node("Filters").assertIsSelected()
        filters.performTouchInput { swipeRight() }
        node("Search").assertIsSelected()
        focusGuide()
        query.performSemanticsAction(SemanticsActions.RequestFocus).assertIsFocused()
            .performKeyInput { pressKey(Key.DirectionRight) }
        node("Filters").assertIsSelected()
        filters.assertIsFocused().performKeyInput { pressKey(Key.DirectionLeft) }
        node("Search").assertIsSelected()
        node("1 of 5 · Find an anime").assertIsDisplayed()
    }

    private fun focusGuide() {
        compose.runOnIdle {
            val dialog = ShadowDialog.getShownDialogs().filterIsInstance<ComponentDialog>().last { it.isShowing }
            val decor = checkNotNull(dialog.window).decorView
            Shadow.extract<ShadowViewRootImpl>(decor.parent).callWindowFocusChanged(true)
            decor.requestFocusFromTouch()
        }
    }

    private fun showHelp() {
        compose.setContent {
            CompositionLocalProvider(
                LocalAppNavigationController provides remember { AppNavigationController() },
                LocalUiLanguage provides language.value,
            ) {
                YummyDroidTheme { HelpDialog { error("The guide must not close Help") } }
            }
        }
    }

    private fun node(text: String) = compose.onNodeWithText(text)
    private fun tap(text: String) = node(text).performScrollTo().assertIsDisplayed().performClick()
    private fun hint(text: String) = compose.onNodeWithText(text, substring = true).performScrollTo().assertIsDisplayed()
}
