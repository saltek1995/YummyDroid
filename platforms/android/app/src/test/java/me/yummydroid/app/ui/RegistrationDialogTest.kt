package me.yummydroid.app.ui

import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performTextInput
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import me.yummydroid.app.AuthUiState
import me.yummydroid.app.data.ContentLanguage
import me.yummydroid.app.data.YummyAnimeApi
import me.yummydroid.app.data.YummyAnimeRepository
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = ComposeTestApplication::class, qualifiers = "w360dp-h800dp-mdpi")
class RegistrationDialogTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private val paths = CopyOnWriteArrayList<String>()

    @Test
    fun systemBackReturnsFromBothEmailFormsToSignInWithoutSubmitting() {
        showLogin()
        for ((request, fields) in listOf("Sign up" to 3, "Forgot password?" to 1)) {
            compose.onNodeWithText(request).performClick()
            compose.onAllNodes(hasSetTextAction()).assertCountEquals(fields)
            compose.onNodeWithText("Back").assertDoesNotExist()
            compose.runOnIdle { pressDialogBack() }
            compose.onAllNodes(hasSetTextAction()).assertCountEquals(2)
            compose.onNodeWithText("Cancel").assertExists()
        }
        assertTrue(paths.isEmpty())
    }

    @Test
    fun registrationValidatesBeforeSendingAndReturnsOnlyTheEmailToSignIn() {
        showLogin()
        compose.captureDialog("android-auth-phone-form")
        val fields = compose.onAllNodes(hasSetTextAction())
        fields[0].performTextInput("test@example.invalid")
        fields[1].performTextInput("previous password")
        compose.onNodeWithText("Sign up").performClick()
        fields.assertCountEquals(3)
        fields[1].performTextClearance()
        compose.captureDialog("android-auth-registration")
        compose.onNodeWithText("Create account").performClick()
        compose.onNodeWithText("Enter a username.").assertExists()
        fields[1].performTextInput("Example")
        compose.onNodeWithText("Create account").performClick()
        compose.onNodeWithText("Enter a password.").assertExists()
        assertTrue(paths.isEmpty())
        fields[2].performTextInput("test value")
        fields[2].performImeAction()
        checkConfirmation("/users")
    }

    @Test
    fun passwordResetNeedsOnlyAnEmailAndAllowsSubmissionFromTheKeyboard() {
        showLogin()
        compose.onNodeWithText("Forgot password?").performClick()
        val email = compose.onNode(hasSetTextAction())
        compose.onNodeWithText("Send link").performClick()
        compose.onNodeWithText("Enter a valid email address.").assertExists()
        compose.captureDialog("android-auth-recovery-validation")
        assertTrue(paths.isEmpty())
        email.performTextInput("test@example.invalid")
        email.performImeAction()
        checkConfirmation("/profile/reset-password")
    }

    private fun showLogin() {
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            paths.add(chain.request().url.encodedPath)
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(200).message("OK")
                .body("""{"response":{"success":true}}""".toResponseBody()).build()
        }.build()
        val repository = YummyAnimeRepository(api = YummyAnimeApi(client))
        compose.setContent {
            CompositionLocalProvider(
                LocalAppNavigationController provides remember { AppNavigationController() },
                LocalUiLanguage provides ContentLanguage.English,
                LocalCommunity provides remember { CommunityContext(repository, null) { _, _ -> } },
            ) {
                ClassicAuditTheme {
                    LoginDialog(
                        AuthUiState(),
                        "https://example.invalid",
                        onLogin = { _, _, _ -> error("Unexpected sign-in") },
                        onDismiss = { error("Unexpected dismissal") },
                    )
                }
            }
        }
    }

    private fun checkConfirmation(path: String) {
        compose.waitUntil(timeoutMillis = 5_000) {
            compose.onAllNodesWithText("We sent an email to test@example.invalid.", substring = true)
                .fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNode(hasDialogTitle("Check your email")).assertExists()
        compose.onAllNodes(hasSetTextAction()).assertCountEquals(0)
        compose.onNodeWithText("Sign in").performClick()
        assertEquals(listOf(path), paths.toList())
        val fields = compose.onAllNodes(hasSetTextAction()).fetchSemanticsNodes()
        assertEquals(2, fields.size)
        assertEquals("test@example.invalid", fields[0].config[SemanticsProperties.EditableText].text)
        assertEquals("", fields[1].config[SemanticsProperties.EditableText].text)
    }
}
