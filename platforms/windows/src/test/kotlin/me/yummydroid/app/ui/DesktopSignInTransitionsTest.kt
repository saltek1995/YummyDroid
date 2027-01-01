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
import java.net.Inet4Address
import java.net.InetAddress
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.swing.Swing
import kotlinx.coroutines.withTimeout
import me.yummydroid.app.data.CaptchaRequiredException
import me.yummydroid.app.data.UserProfile
import me.yummydroid.app.ui.theme.YummyDroidTheme
import org.junit.Rule
import org.junit.rules.TemporaryFolder

@OptIn(ExperimentalComposeUiApi::class, InternalComposeUiApi::class)
class DesktopSignInTransitionsTest {
    @get:Rule val folder = TemporaryFolder()
    private val rememberLabel = "Запомнить меня на этом компьютере"
    private val viewer = UserProfile(42, "Маша", "")

    @Test
    fun rejectedPasswordCanBeRetriedAndOnlyAValidatedViewerIsRemembered() = runBlocking(Dispatchers.Swing) {
        val attempts = AtomicInteger()
        val state = state { path ->
            when (path) {
                "/profile/login" -> if (attempts.incrementAndGet() == 1) """{"success":false,"token":""}"""
                    else """{"success":true,"token":"fixture-session"}"""
                "/profile" -> """{"id":42,"nickname":"Маша"}"""
                "/anime", "/video/watch-history" -> "[]"
                else -> error("Unexpected request to $path")
            }
        }
        dialog({
            if (state.profile == null) {
                DesktopLoginDialog(state, ClientAccountPage.SignIn(), { error("Unexpected route") }, {})
            }
        }) { frames ->
            assertFalse(has("Войти с телефона"))
            assertSignInDisabled()
            enterCredentials()
            click(rememberLabel)
            frames.settle()
            click("Войти")
            frames.until { has("Не удалось войти. Проверьте подключение, логин и пароль.") }
            assertNull(state.profile)
            assertTrue(state.savedAccounts.isEmpty())
            click("Войти")
            frames.until { state.profile != null }
            assertEquals(viewer, state.profile)
            assertEquals(2, attempts.get())
            assertTrue(state.rememberSession)
            assertEquals(listOf(viewer.id), state.savedAccounts.map { it.id })
            assertFalse(has(rememberLabel))
        }
    }

    @Test
    fun recoveryAfterAChallengeKeepsTheAddressButClearsThePasswordAndError() = runBlocking(Dispatchers.Swing) {
        val state = state { path ->
            when (path) {
                "/profile/login" -> throw CaptchaRequiredException("internal challenge details")
                "/profile/reset-password" -> """{"success":true}"""
                else -> error("Unexpected request to $path")
            }
        }
        val address = "viewer@example.invalid"
        val challenge = "Сайт требует пройти проверку CAPTCHA. Продолжите на сайте."
        dialog({ DesktopLoginDialog(state, ClientAccountPage.SignIn(), {}, {}) }) { frames ->
            enterCredentials(address)
            frames.settle()
            click("Войти")
            frames.until { has(challenge) }
            assertFalse(has("internal challenge details"))
            click("Забыли пароль?")
            frames.settle()
            val email = testNodes().single { SemanticsActions.SetText in it.config }
            assertEquals(address, email.config[SemanticsProperties.EditableText].text)
            click("Отправить ссылку")
            frames.until { has("Вход") }
            click("Вход")
            frames.settle()
            assertFalse(has(challenge))
            assertSignInDisabled()
            assertNull(state.profile)
        }
    }

    @Test
    fun dismissingWhileProfileValidationIsPendingCannotSaveTheLateReply() = runBlocking(Dispatchers.Swing) {
        val validating = CompletableDeferred<Unit>()
        val release = CountDownLatch(1)
        val replied = CompletableDeferred<Unit>()
        val state = state { path ->
            when (path) {
                "/profile/login" -> """{"success":true,"token":"fixture-session"}"""
                "/profile" -> {
                    validating.complete(Unit)
                    check(release.await(10, TimeUnit.SECONDS))
                    replied.complete(Unit)
                    """{"id":42,"nickname":"Маша"}"""
                }
                else -> error("Unexpected request to $path")
            }
        }
        val open = mutableStateOf(true)
        val revision = state.sessionRevision
        try {
            dialog({
                if (open.value) {
                    DesktopLoginDialog(state, ClientAccountPage.SignIn(), {}, { open.value = false })
                }
            }) { frames ->
                enterCredentials()
                click(rememberLabel)
                frames.settle()
                click("Войти")
                frames.until { validating.isCompleted }
                click("Отмена")
                frames.settle()
                assertFalse(open.value)
                assertFalse(has(rememberLabel))
                release.countDown()
                frames.until { replied.isCompleted }
            }
        } finally {
            release.countDown()
        }
        assertEquals(revision, state.sessionRevision)
        assertNull(state.profile)
        assertTrue(state.savedAccounts.isEmpty())
    }

    @Test
    fun phoneHandoffCarriesBothChoicesAndBackCancelsTheRetriedReceiver() = runBlocking(Dispatchers.Swing) {
        val state = state { error("Unexpected site request") }
        val route = ClientAccountPage.SignIn(rememberOutgoing = true)
        var handoff: ClientAccountPage? = null
        dialog({ DesktopLoginDialog(state, route, { handoff = it }, {}) }) { frames ->
            enterCredentials()
            click(rememberLabel)
            frames.settle()
            click("Войти с телефона")
            frames.settle()
            assertSignInDisabled()
        }
        val phone = assertIs<ClientAccountPage.PhoneLogin>(handoff)
        assertTrue(phone.remember && phone.rememberOutgoing)
        val searches = AtomicInteger()
        val started = CompletableDeferred<Unit>()
        val cancelled = CompletableDeferred<Unit>()
        val address = InetAddress.getByAddress(byteArrayOf(10, 0, 0, 5)) as Inet4Address
        val pairing = DesktopPhonePairing(
            this, { error("Unexpected profile lookup") }, { _, _, _ -> error("Unexpected save") },
            networks = {
                if (searches.incrementAndGet() == 1) emptyList() else listOf(DesktopPairingNetwork(address, 24))
            },
            exchange = { _, _, _, _ ->
                started.complete(Unit)
                try {
                    awaitCancellation()
                } finally {
                    cancelled.complete(Unit)
                }
            },
        )
        var dismissed = false
        try {
            val receiver: (Boolean) -> DesktopPhonePairing = { rememberOutgoing ->
                assertTrue(rememberOutgoing)
                pairing
            }
            dialog({ DesktopPhoneLogin(receiver, phone) { dismissed = true } }) { frames ->
                frames.until { has("Получить новый код") }
                assertTrue(has("Нет подключения к локальной сети. Подключите ПК к Wi-Fi или Ethernet."))
                click("Получить новый код")
                frames.until { started.isCompleted }
                assertTrue(pairing.rememberAccount)
                frames.press(Key.Escape)
                frames.until { cancelled.isCompleted }
                assertTrue(dismissed)
            }
        } finally {
            pairing.close()
        }
    }

    @Test
    fun signOutBlocksBackWhileSavingAndAllowsRetryAfterFailure() = runBlocking(Dispatchers.Swing) {
        val release = CompletableDeferred<Unit>()
        var attempts = 0
        var dismissed = false
        dialog({
            DesktopProfile(
                viewer, null,
                onLogout = {
                    if (++attempts == 1) {
                        release.await()
                        throw DesktopAccountProblem("Сеанс уже изменился.")
                    }
                    error("private storage detail")
                },
                onPage = { error("Unexpected page") }, onDismiss = { dismissed = true },
                preferred = ProfileMenuEntry.SignOut, openBrowser = { error("Unexpected browser") },
            )
        }) { frames ->
            confirmSignOut(frames)
            frames.press(Key.Escape)
            assertFalse(dismissed)
            release.complete(Unit)
            frames.until { has("Сеанс уже изменился.") }
            confirmSignOut(frames)
            frames.until { has("Не удалось переключить аккаунт. Попробуйте ещё раз.") }
            assertFalse(has("private storage detail"))
            assertEquals(2, attempts)
            frames.press(Key.Escape)
            assertTrue(dismissed)
        }
    }

    private fun CoroutineScope.state(reply: (String) -> String): DesktopState {
        val api = offlineCommunityApi { reply(it.url.encodedPath) }
        return DesktopState(
            this, DesktopCatalog(api) { true }, DesktopShelf(folder.newFolder()),
            DesktopPlayback(), DesktopDownloads(this, folder.newFolder()),
        )
    }

    private suspend fun CoroutineScope.dialog(
        content: @Composable () -> Unit,
        check: suspend ImageComposeScene.(DesktopDialogFrames) -> Unit,
    ) {
        val scene = ImageComposeScene(1100, 940, Density(1f), coroutineContext = coroutineContext) {
            YummyDroidTheme { ShelfTheme(content) }
        }
        try {
            val frames = DesktopDialogFrames(scene, frames = 6, intervalNanos = 50_000_000L)
            frames.settle()
            scene.check(frames)
        } finally {
            scene.close()
        }
    }

    private suspend fun DesktopDialogFrames.until(condition: () -> Boolean) = withTimeout(5_000) {
        do {
            delay(5)
            settle()
        } while (!condition())
    }

    private fun ImageComposeScene.enterCredentials(login: String = "viewer") {
        val fields = testNodes().filter { SemanticsActions.SetText in it.config }.sortedBy { it.boundsInWindow.top }
        assertEquals(2, fields.size)
        for ((field, value) in fields.zip(listOf(login, "fixture-password"))) {
            assertTrue(field.config[SemanticsActions.SetText].action!!.invoke(AnnotatedString(value)))
        }
    }

    private suspend fun ImageComposeScene.confirmSignOut(frames: DesktopDialogFrames) {
        click("Выйти")
        frames.settle()
        assertTrue(has("Отмена"))
        click("Выйти")
        frames.settle()
    }

    private fun ImageComposeScene.has(label: String) = testNodes().any { it.hasTestLabel(label) }

    private fun ImageComposeScene.assertSignInDisabled() {
        val button = testNodes().single { it.hasTestLabel("Войти") }
        assertTrue(SemanticsProperties.Disabled in button.config)
        assertFalse(SemanticsActions.OnClick in button.config)
    }

    private fun ImageComposeScene.action(label: String) =
        testNodes().last { it.hasTestLabel(label) && SemanticsActions.OnClick in it.config }

    private fun ImageComposeScene.click(label: String) {
        val control = action(label)
        assertFalse(SemanticsProperties.Disabled in control.config, label)
        assertTrue(control.config[SemanticsActions.OnClick].action!!.invoke())
    }
}
