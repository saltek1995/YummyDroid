package me.yummydroid.app.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.Density
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.swing.Swing
import kotlinx.coroutines.withTimeout
import me.yummydroid.app.LocalWatchHistoryMergePrompt
import me.yummydroid.app.data.PlaybackProgress
import me.yummydroid.app.data.UserProfile
import me.yummydroid.app.ui.theme.YummyDroidTheme

@OptIn(ExperimentalComposeUiApi::class, InternalComposeUiApi::class)
class DesktopAccountFormsTest {
    @Test
    fun switchingFromRegistrationToRecoveryClearsValidationAndReturnsTheSubmittedAddress() {
        val api = offlineCommunityApi { request ->
            assertEquals("POST /profile/reset-password", "${request.method} ${request.url.encodedPath}")
            """{"success":true}"""
        }
        val mode = mutableStateOf(AccountFormMode.Register)
        val dismissed = mutableListOf<String?>()
        render({
            DesktopAccountForms(
                api, mode.value, null, null, { error("Unexpected session change") },
                { dismissed += it }, initialEmail = " viewer@example.invalid ",
            )
        }) { frames ->
            click("Создать аккаунт")
            frames.settle()
            assertTrue(has("Введите никнейм."))
            mode.value = AccountFormMode.Recover
            frames.settle()
            assertFalse(has("Введите никнейм."))
            assertEquals(1, fields().size)
            click("Отправить ссылку")
            awaitLabel("Вход", frames)
            assertTrue(dismissed.isEmpty())
            click("Вход")
            assertEquals(listOf<String?>("viewer@example.invalid"), dismissed)
        }
    }

    @Test
    fun losingTheViewerDiscardsThePasswordDraftAndRequiresSignIn() {
        val viewer = mutableStateOf<Long?>(42L)
        val api = offlineCommunityApi { error("Unexpected request") }
        val dismissed = mutableListOf<String?>()
        render({
            DesktopAccountForms(
                api, AccountFormMode.Password, "session", viewer.value,
                { error("Unexpected session change") }, { dismissed += it },
            )
        }) { frames ->
            enterPasswords("current", "next", "mismatch")
            frames.settle()
            assertTrue(has("Новые пароли не совпадают."))
            viewer.value = null
            frames.settle()
            assertTrue(has("Чтобы изменить пароль, войдите в аккаунт заново."))
            assertTrue(fields().isEmpty())
            assertFalse(has("Новые пароли не совпадают."))
            click("Готово")
            assertEquals(listOf<String?>(null), dismissed)
        }
    }

    @Test
    fun confirmedPasswordChangeUsesTheLatestSessionCallback() {
        checkPasswordChange("""{"success":true,"token":"replacement"}""", "replacement", "Пароль изменён.")
    }

    @Test
    fun missingReplacementEndsTheSessionAndLeavesNoRetryAction() {
        checkPasswordChange(
            """{"success":true}""", null,
            "Пароль изменён. Чтобы продолжить, войдите в аккаунт заново с новым паролем.",
        )
    }

    private fun checkPasswordChange(response: String, expectedToken: String?, message: String) {
        val api = offlineCommunityApi { request ->
            assertEquals("PATCH /profile/password", "${request.method} ${request.url.encodedPath}")
            assertEquals("Bearer session", request.header("Authorization"))
            response
        }
        val commits = mutableListOf<Pair<Int, String?>>()
        val generation = mutableStateOf(1)
        render({
            val current = generation.value
            DesktopAccountForms(
                api, AccountFormMode.Password, "session", 42L,
                onPasswordChanged = { token ->
                    commits += current to token
                    true
                },
                onDismiss = { error("Dismissed before acknowledgement") },
            )
        }) { frames ->
            enterPasswords("current", "next", "next")
            generation.value = 2
            frames.settle()
            click("Изменить пароль")
            awaitLabel(message, frames)
            assertEquals(listOf(2 to expectedToken), commits)
            assertTrue(fields().isEmpty())
            assertTrue(has("Готово"))
            assertFalse(testNodes().any { it.hasTestLabel("Изменить пароль") && SemanticsActions.OnClick in it.config })
        }
    }

    @Test
    fun guestHistoryOfferIsBoundToOneViewerAndEscapeDeclinesIt() {
        val entry = PlaybackProgress(
            12, 21, groupKey = "voice", episode = "1", positionMs = 5_000, durationMs = 90_000, updatedAtMs = 1_000,
        )
        val prompt = LocalWatchHistoryMergePrompt(42, 1, listOf(entry))
        val viewer = mutableStateOf<UserProfile?>(null)
        val offer = mutableStateOf<LocalWatchHistoryMergePrompt?>(prompt)
        val answers = mutableListOf<Pair<LocalWatchHistoryMergePrompt, Boolean>>()
        render({
            GuestHistoryDialog(viewer.value, offer.value) { shown, accept ->
                answers += shown to accept
                offer.value = null
            }
        }) { frames ->
            assertFalse(has("Добавить"))
            viewer.value = UserProfile(7, "Другой", "")
            frames.settle()
            assertFalse(has("Добавить"))
            viewer.value = UserProfile(42, "Маша", "")
            frames.settle()
            assertTrue(has("Добавить гостевую историю в профиль «Маша»? Записей для переноса — 1."))
            frames.press(Key.Escape)
            assertEquals(listOf(prompt to false), answers)
            assertFalse(has("Добавить"))
            offer.value = prompt
            frames.settle()
            click("Добавить")
            assertEquals(listOf(prompt to false, prompt to true), answers)
        }
    }

    private fun render(
        content: @Composable () -> Unit,
        check: suspend ImageComposeScene.(DesktopDialogFrames) -> Unit,
    ) = runBlocking(Dispatchers.Swing) {
        val scene = ImageComposeScene(800, 700, Density(1f), coroutineContext = coroutineContext) {
            YummyDroidTheme { ShelfTheme(content) }
        }
        try {
            val frames = DesktopDialogFrames(scene, frames = 8, intervalNanos = 32_000_000L)
            frames.settle()
            scene.check(frames)
        } finally {
            scene.close()
        }
    }

    private fun ImageComposeScene.fields() = testNodes().filter { SemanticsActions.SetText in it.config }

    private fun ImageComposeScene.enterPasswords(current: String, replacement: String, confirmation: String) {
        val inputs = fields().sortedBy { it.boundsInWindow.top }
        assertEquals(3, inputs.size)
        for ((input, value) in inputs.zip(listOf(current, replacement, confirmation))) {
            assertTrue(input.config[SemanticsActions.SetText].action!!.invoke(AnnotatedString(value)))
        }
    }

    private fun ImageComposeScene.has(label: String) = testNodes().any { it.hasTestLabel(label) }

    private suspend fun ImageComposeScene.awaitLabel(label: String, frames: DesktopDialogFrames) {
        withTimeout(5_000) {
            while (!has(label)) {
                delay(5)
                frames.settle()
            }
        }
    }

    private fun ImageComposeScene.click(label: String) {
        val action = testNodes().single { it.hasTestLabel(label) && SemanticsActions.OnClick in it.config }
        assertFalse(SemanticsProperties.Disabled in action.config)
        assertTrue(action.config[SemanticsActions.OnClick].action!!.invoke())
    }
}
