package me.yummydroid.app.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import kotlin.test.assertEquals
import me.yummydroid.app.AuthUiState
import me.yummydroid.app.data.ContentLanguage
import me.yummydroid.app.ui.theme.YummyDroidTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = ComposeTestApplication::class)
class PasskeyDialogTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun unavailableAssociationKeepsPasswordFormUsableWithoutOfferingABrokenAction() {
        var checks = 0
        var submitted = false
        compose.setContent {
            CompositionLocalProvider(
                LocalAppNavigationController provides remember { AppNavigationController() },
                LocalUiLanguage provides ContentLanguage.English,
            ) {
                YummyDroidTheme {
                    LoginDialog(
                        auth = AuthUiState(),
                        siteBaseUrl = "https://example.invalid",
                        onLogin = { _, _, _ -> submitted = true },
                        onDismiss = { error("Unexpected dismissal") },
                        onPasskeyLogin = { error("Unverified association") },
                        verifyPasskey = { _, _ -> checks++; false },
                    )
                }
            }
        }
        val fields = compose.onAllNodes(hasSetTextAction())
        fields[0].performTextInput("user@example.invalid")
        fields[1].performTextInput("fixture")
        compose.onNodeWithText("Sign in with a passkey").assertDoesNotExist()
        fields[1].performImeAction()
        compose.runOnIdle {
            assertEquals(1, checks)
            assertEquals(true, submitted)
        }
    }

    @Test
    fun onlyATapStartsPasskeyLoginAndCancellationPreservesPasswordFallback() {
        var requests = 0
        val passwordAttempts = mutableListOf<Pair<String, String>>()
        val loading = mutableStateOf(false)
        compose.setContent {
            CompositionLocalProvider(
                LocalAppNavigationController provides remember { AppNavigationController() },
                LocalUiLanguage provides ContentLanguage.English,
            ) {
                YummyDroidTheme {
                    LoginDialog(
                        auth = AuthUiState(loading = loading.value),
                        siteBaseUrl = "https://example.invalid",
                        onLogin = { email, password, _ -> passwordAttempts += email to password },
                        onDismiss = { error("Unexpected dismissal") },
                        verifyPasskey = { _, _ -> true },
                        onPasskeyLogin = {
                            requests++
                            loading.value = true
                        },
                    )
                }
            }
        }
        val fields = compose.onAllNodes(hasSetTextAction())
        fields[0].performTextInput("user@example.invalid")
        fields[1].performTextInput("test password")
        compose.runOnIdle { assertEquals(0, requests) }
        val passkey = compose.onNodeWithText("Sign in with a passkey")
        passkey.performScrollTo().performClick()
        passkey.assertIsNotEnabled()
        compose.runOnIdle {
            assertEquals(1, requests)
            assertEquals(0, passwordAttempts.size)
            loading.value = false
        }
        fields[1].performImeAction()
        compose.runOnIdle { assertEquals(listOf("user@example.invalid" to "test password"), passwordAttempts) }
    }
}
