package me.yummydroid.app.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import org.junit.Assert.assertEquals
import me.yummydroid.app.AuthUiState
import me.yummydroid.app.data.ContentLanguage
import me.yummydroid.app.ui.theme.YummyDroidTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import androidx.test.ext.junit.runners.AndroidJUnit4

@RunWith(AndroidJUnit4::class)
class LoginDialogTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun passwordRemasksAndImeSubmitsTheUnmodifiedValueOnce() {
        val submissions = mutableListOf<Triple<String, String, Boolean>>()
        compose.setContent {
            CompositionLocalProvider(
                LocalAppNavigationController provides remember { AppNavigationController() },
                LocalUiLanguage provides ContentLanguage.English,
            ) {
                YummyDroidTheme {
                    LoginDialog(AuthUiState(), "https://example.invalid", { email, password, remember ->
                        submissions += Triple(email, password, remember)
                    }, {})
                }
            }
        }
        val fields = compose.onAllNodes(hasSetTextAction())
        fields[0].performTextInput("test@example.invalid")
        fields[1].performTextInput("test value")
        compose.onNodeWithContentDescription("Show password").performClick()
        compose.onNodeWithContentDescription("Hide password").assertExists()
        compose.mainClock.advanceTimeBy(5100)
        compose.onNodeWithContentDescription("Show password").assertExists()
        fields[1].performImeAction()
        val initial = Triple("test@example.invalid", "test value", false)
        compose.runOnIdle { assertEquals(listOf(initial), submissions) }
        val remember = compose.onNodeWithText("Save this account")
        remember.performScrollTo().assertIsOff().performClick()
        remember.assertIsOn()
        fields[1].performImeAction()
        compose.runOnIdle { assertEquals(listOf(initial, initial.copy(third = true)), submissions) }
    }
}
