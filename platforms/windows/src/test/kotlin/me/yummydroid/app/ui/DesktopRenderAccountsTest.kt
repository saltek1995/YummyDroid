package me.yummydroid.app.ui

import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.Density
import com.google.zxing.BinaryBitmap
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import java.awt.image.BufferedImage
import java.net.Inet4Address
import java.net.InetAddress
import javax.imageio.ImageIO
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.swing.Swing
import kotlinx.coroutines.withTimeout
import me.yummydroid.app.BrowseSection
import me.yummydroid.app.data.AppAppearance
import me.yummydroid.app.data.TvPairingOffer
import me.yummydroid.app.data.UserProfile
import me.yummydroid.app.data.isValidTvPairingTarget
import me.yummydroid.app.ui.theme.YummyDroidTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

@OptIn(ExperimentalComposeUiApi::class)
internal class DesktopRenderAccountsTest : DesktopRenderFixture() {
    @Test fun guestAccountsRestoreTheProfileAndThePreviousPrimarySection() = runBlocking(Dispatchers.Swing) {
        val state = startOffline(signedIn = false)
        state.select(BrowseSection.History)
        withScene(state, 960, 720) {
            openAccounts(guest = true)
            scene.visible("Гость")
            press(Key.Escape)
            assertEquals(BrowseSection.History, state.section)
            scene.focused("Аккаунты на устройстве")
            scene.action("Войти с телефона")
            scene.assertAbsent("Библиотека", "Подписки", "Уведомления", "Сообщения", "Друзья")
            press(Key.Escape)
            scene.action("Обновить историю")
            assertNull(state.accountNavigation)
        }
    }

    @Test fun guestAndAdditionalAccountOfferPhoneSignIn() = runBlocking(Dispatchers.Swing) {
        val state = startOffline(signedIn = false)
        withScene(state, 960, 540) {
            settle()
            scene.click(scene.action("Аккаунт"))
            settle()
            val phone = scene.action("Войти с телефона").boundsInWindow
            val login = scene.action("Вход с логином/паролем")
            val accounts = scene.action("Аккаунты на устройстве").boundsInWindow
            assertEquals(phone.width, login.boundsInWindow.width, 1f)
            assertTrue(phone.bottom <= login.boundsInWindow.top && login.boundsInWindow.bottom <= accounts.top)
            scene.assertAbsent("Вход")
            capture("guest-login")
            scene.click(login)
            awaitLabel("Логин или email")
            assertFalse(scene.visible("Войти").isEnabledAction())
            scene.assertAbsent("Аккаунты на устройстве")
            val fields = scene.semanticsOwners.last().rootSemanticsNode.descendants()
                .filter { SemanticsActions.SetText in it.config }.toList()
            assertEquals(2, fields.size)
            for ((field, value) in fields.zip(listOf("viewer", "fixture-password"))) {
                assertTrue(checkNotNull(field.config[SemanticsActions.SetText].action)(AnnotatedString(value)))
            }
            awaitLabel("Войти", clickable = true)
            press(Key.Escape)
            awaitLabel("Аккаунты на устройстве", clickable = true)
            scene.click(scene.action("Аккаунты на устройстве"))
            awaitLabel("Вход", clickable = true)
            scene.click(scene.action("Вход"))
            awaitLabel("Войти с телефона", clickable = true)
            val top = scene.semanticsOwners.last().rootSemanticsNode.descendants()
            assertTrue(top.any { "Войти с телефона" in it.labels() && it.isEnabledAction() })
            press(Key.Escape)
            awaitLabel("Вход", clickable = true)
            scene.assertAbsent("Логин или email")
            scene.visible("Гость")
        }
    }

    @Test fun phoneLoginRendersScannableQrThenOneCodeWithoutPcApprovalAtDifferentScales() = runBlocking(Dispatchers.Swing) {
        checkPhoneLogin(width = 840, height = 480, density = 1f)
        checkPhoneLogin(width = 1280, height = 780, density = 1.5f)
    }

    private suspend fun CoroutineScope.checkPhoneLogin(width: Int, height: Int, density: Float) {
        val ip = "192.168.10.24"
        val address = "$ip:54128"
        val payload = "yummydroid-pair://$address/" + "0123456789abcdef".repeat(4) + "/" + "ab".repeat(16)
        val qrLabel = "QR-код для входа с телефона"
        val rememberLabel = "Запомнить на этом компьютере"
        val scan = CompletableDeferred<Unit>()
        val pairing = DesktopPhonePairing(
            this, { error("No login expected") }, { _, _, _ -> error("No commit expected") },
            networks = { listOf(DesktopPairingNetwork(InetAddress.getByName(ip) as Inet4Address, 24)) },
            exchange = { _, ready, onCode, _ ->
                ready(TvPairingOffer(payload))
                scan.await()
                onCode("482915")
                awaitCancellation()
            },
        )
        var dismissed = false
        val scene = ImageComposeScene(width, height, Density(density), coroutineContext = coroutineContext) {
            YummyDroidTheme {
                AppAppearanceTheme(AppAppearance.Classic) {
                    PhoneLoginPanel(pairing) { dismissed = true; pairing.close() }
                }
            }
        }
        try {
            pairing.start()
            with(RenderSession(scene, width, height)) {
                awaitLabel(qrLabel)
                scene.assertAbsent(address, "Адрес для ручного ввода")
                scene.click(scene.action(rememberLabel))
                settle()
                assertTrue(pairing.rememberAccount)
                val screenshot = ImageIO.read(capture("phone-login"))
                val offer = scene.activePanelBounds()
                val qr = scene.visible(qrLabel).boundsInWindow
                assertTrue("Unexpected QR padding: $offer, $qr", (offer.height - qr.height) / density in 24f..58f)
                assertScannableQr(screenshot, payload)
                scan.complete(Unit)
                awaitLabel("482 915")
                scene.visible("Если коды совпадают, подтвердите вход на телефоне.")
                scene.assertAbsent(qrLabel, rememberLabel, "Обе совпадают", "Не совпадают")
                capture("phone-compare")
                val comparison = scene.activePanelBounds()
                assertTrue(comparison.width < offer.width && comparison.height < offer.height)
                val prompt = scene.visible("Сверьте код на обоих экранах").boundsInWindow
                assertTrue((prompt.top - comparison.top) / density in 8f..22f)
                press(Key.Escape)
                assertTrue(dismissed)
            }
        } finally {
            pairing.close()
            scene.close()
        }
    }

    private fun assertScannableQr(screenshot: BufferedImage, payload: String) {
        val width = screenshot.width
        val height = screenshot.height
        val pixels = screenshot.getRGB(0, 0, width, height, null, 0, width)
        val source = RGBLuminanceSource(width, height, pixels)
        val decoded = QRCodeReader().decode(BinaryBitmap(HybridBinarizer(source))).text
        assertEquals(payload, decoded)
        assertTrue(isValidTvPairingTarget(decoded))
    }

    @Test fun accountsRememberSwitchAndForgetWithoutRemovingOtherSavedLogins() = runBlocking(Dispatchers.Swing) {
        val state = startWithSavedAccount()
        withScene(state, 1280, 780) {
            openAccounts()
            scene.visible("Текущий аккаунт · #42")
            scene.click(scene.action("Сохранить этот аккаунт"))
            awaitLabel("Забыть аккаунт Юки", clickable = true)
            scene.visible("Текущий аккаунт · сохранён · #42")
            scene.action("Забыть аккаунт Рен")
            capture("accounts")
            scene.assertNoDialogHeader("Аккаунты на устройстве")
            scene.click(scene.action("Рен", "Переключиться · #71"))
            awaitLabel("Переключиться", clickable = true)
            scene.assertNoDialogHeader("Переключиться на Рен?")
            scene.focused("Отмена")
            press(Key.Escape)
            assertEquals(42L, state.profile?.id)
            scene.click(scene.action("Рен", "Переключиться · #71"))
            awaitLabel("Переключиться", clickable = true)
            scene.click(scene.action("Переключиться"))
            awaitAccountChange(state, 71L)
            assertTrue(state.rememberSession)
            assertEquals(setOf(42L, 71L), state.savedAccounts.map { it.id }.toSet())

            openAccounts()
            scene.action("Юки", "Переключиться · #42")
            scene.click(scene.action("Перейти в гостевой режим"))
            awaitAccountChange(state, null)
            openAccounts(guest = true)
            scene.visible("Гость")
            scene.assertAbsent("Перейти в гостевой режим")
            scene.action("Рен", "Переключиться · #71")
            scene.click(scene.action("Юки", "Переключиться · #42"))
            awaitLabel("Переключиться", clickable = true)
            assertNull(state.profile)
            scene.click(scene.action("Переключиться"))
            awaitAccountChange(state, 42L)

            openAccounts()
            scene.click(scene.action("Забыть аккаунт Юки"))
            awaitLabel("Отмена", clickable = true)
            scene.focused("Отмена")
            press(Key.Escape)
            scene.visible("Текущий аккаунт · сохранён · #42")
            scene.click(scene.action("Забыть аккаунт Юки"))
            awaitLabel("Отмена", clickable = true)
            scene.click(scene.action("Забыть"))
            awaitLabel("Сохранить этот аккаунт", clickable = true)
            scene.visible("Текущий аккаунт · #42")
            assertEquals(42L, state.profile?.id)
            assertEquals(71L, state.savedAccounts.single().id)
            scene.click(scene.action("Перейти в гостевой режим"))
            awaitLabel("Сохранить и продолжить", clickable = true)
            scene.click(scene.action("Продолжить без сохранения"))
            awaitAccountChange(state, null)
            assertEquals(71L, state.savedAccounts.single().id)
        }
    }

    @Test fun accountsAskBeforeLeavingATemporaryLoginAndAllowBackingOutOfAdd() = runBlocking(Dispatchers.Swing) {
        val state = startWithSavedAccount()
        withScene(state, 960, 540) {
            openAccounts()
            scene.focused("Рен")
            press(Key.Enter)
            scene.action("Сохранить и продолжить")
            scene.focused("Отмена")
            capture("account-switch")
            val commands = listOf("Отмена", "Продолжить без сохранения", "Сохранить и продолжить")
                .map { scene.action(it).boundsInWindow }
            commands.zipWithNext().forEach { (left, right) ->
                assertEquals(left.top, right.top, 1f)
                assertEquals(left.height, right.height, 1f)
                assertEquals(8f, right.left - left.right, 1f)
            }
            press(Key.Enter)
            scene.visible("Текущий аккаунт · #42")
            assertEquals(42L, state.profile?.id)
            assertEquals(71L, state.savedAccounts.single().id)

            scene.click(scene.action("Добавить аккаунт"))
            awaitLabel("Сохранить и продолжить", clickable = true)
            scene.click(scene.action("Продолжить без сохранения"))
            awaitLabel("Логин или email")
            scene.visible("Пароль")
            scene.action("Запомнить меня на этом компьютере")
            capture("account-add")
            scene.rightClick(scene.action("Запомнить меня на этом компьютере"))
            awaitLabel("Рен", clickable = true)
            scene.assertAbsent("Логин или email")
            assertEquals(42L, state.profile?.id)
            assertEquals(71L, state.savedAccounts.single().id)

            scene.click(scene.action("Рен", "Переключиться · #71"))
            awaitLabel("Продолжить без сохранения", clickable = true)
            scene.click(scene.action("Сохранить и продолжить"))
            awaitAccountChange(state, 71L)
            openAccounts()
            scene.visible("Текущий аккаунт · сохранён · #71")
            scene.action("Юки", "Переключиться · #42")
        }
    }

    private suspend fun CoroutineScope.startWithSavedAccount(): DesktopState {
        // The temporary shelf uses the same per-user Windows DPAPI vault as the desktop app.
        assumeTrue(System.getProperty("os.name").startsWith("Windows"))
        val state = startOffline(signedIn = false)
        state.login(UserProfile(71, "Рен", ""), "offline-session-71", remember = true)
        state.login(UserProfile(42, "Юки", ""), "offline-session", remember = false)
        state.awaitLoaded()
        return state
    }

    private suspend fun RenderSession.openAccounts(guest: Boolean = false) {
        settle()
        scene.click(scene.action(if (guest) "Аккаунт" else "Профиль"))
        settle()
        if (!guest) {
            val menu = scene.semanticsOwners.flatMap { it.rootSemanticsNode.descendants() }
                .first { "Аккаунты" in it.labels() }
            if (menu.boundsInRoot.height < menu.size.height) scrollDownFrom("Моя страница")
        }
        scene.click(scene.action(if (guest) "Аккаунты на устройстве" else "Аккаунты"))
        // The list is rendered before the vault refresh enables its actions.
        awaitLabel(if (guest) "Вход" else "Добавить аккаунт", clickable = true)
    }

    private suspend fun RenderSession.awaitAccountChange(state: DesktopState, id: Long?) {
        withTimeout(5_000) {
            while (state.panel != null) { settle(); delay(5) }
        }
        state.awaitLoaded()
        settle()
        scene.assertAbsent("Аккаунты")
        assertEquals(id, state.profile?.id)
    }
}
