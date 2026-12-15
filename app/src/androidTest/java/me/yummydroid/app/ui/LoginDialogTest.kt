package me.yummydroid.app.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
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
        val submissions = mutableListOf<Pair<String, String>>()
        compose.setContent {
            CompositionLocalProvider(
                LocalAppNavigationController provides remember { AppNavigationController() },
                LocalUiLanguage provides ContentLanguage.English,
            ) {
                YummyDroidTheme {
                    LoginDialog(AuthUiState(), "https://example.invalid", { email, password, _ ->
                        submissions += email to password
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
        compose.runOnIdle { assertEquals(listOf("test@example.invalid" to "test value"), submissions) }
    }
}
