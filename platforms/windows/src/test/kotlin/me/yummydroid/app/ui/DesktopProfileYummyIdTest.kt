package me.yummydroid.app.ui

import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.Density
import java.awt.EventQueue
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.swing.Swing
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import me.yummydroid.app.data.AppAppearance
import me.yummydroid.app.data.UserProfile
import me.yummydroid.app.ui.theme.YummyDroidTheme

@OptIn(ExperimentalComposeUiApi::class, InternalComposeUiApi::class)
class DesktopProfileYummyIdTest {
    @Test
    fun signedInRowOpensOnlyThePublicLinkAndRetriesInPlace() = runBlocking(Dispatchers.Swing) {
        val viewer = mutableStateOf<UserProfile?>(null)
        val attempts = CopyOnWriteArrayList<Pair<String, Boolean>>()
        var dismissed = false
        var returns = 0
        val scene = ImageComposeScene(1280, 900, Density(1f), coroutineContext = coroutineContext) {
            YummyDroidTheme {
                AppAppearanceTheme(AppAppearance.Classic) {
                    DesktopProfile(
                        viewer.value, null,
                        onLogout = { error("Unexpected logout") },
                        onPage = { error("Unexpected page") },
                        onDismiss = { dismissed = true },
                        openBrowser = { url ->
                            attempts += url to EventQueue.isDispatchThread()
                            if (attempts.size == 1) throw IOException("browser unavailable")
                        },
                        onSiteReturn = { returns++ },
                    )
                }
            }
        }
        try {
            var time = 0L
            fun render() {
                scene.render(time).close()
                time += 200_000_000L
            }
            fun nodes(label: String) = scene.semanticsOwners.flatMap { it.rootSemanticsNode.descendants() }
                .filter { node -> node.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == label } }
            suspend fun await(condition: () -> Boolean) = withTimeout(5_000) {
                do {
                    delay(5)
                    render()
                } while (!condition())
            }
            fun press(key: Key) {
                scene.sendKeyEvent(KeyEvent(key, KeyEventType.KeyDown))
                scene.sendKeyEvent(KeyEvent(key, KeyEventType.KeyUp))
                repeat(5) { render() }
            }
            repeat(5) { render() }
            assertTrue(nodes("Войти с телефона").isNotEmpty())
            val removed = listOf("Избранное на компьютере", "Сохранённые профили", "Сохранённые обсуждения")
            for (label in removed + listOf("Библиотека", "Подписки", "Уведомления", "Любимые", "Выйти")) {
                assertTrue(nodes(label).isEmpty(), label)
            }
            assertTrue(nodes("YummyID").isEmpty())
            viewer.value = UserProfile(42, "Юки", "")
            repeat(5) { render() }
            for (label in removed) assertTrue(nodes(label).isEmpty(), label)
            assertEquals(1, nodes("Библиотека").size)
            assertTrue(nodes("Войти с телефона").isEmpty())
            val row = nodes("YummyID").single()
            assertEquals(row.id, nodes("Профили и сеансы на сайте").single().id)
            assertTrue(row.boundsInWindow.width > nodes("Изменить пароль").single().boundsInWindow.width)
            assertTrue(nodes("Редактировать профиль").single().boundsInWindow.bottom <= row.boundsInWindow.top)
            assertTrue(row.boundsInWindow.bottom <= nodes("Аккаунты").single().boundsInWindow.top)
            val directory = java.io.File("build/reports/gui-audit").apply { mkdirs() }
            scene.render(time).use { image ->
                checkNotNull(image.encodeToData(org.jetbrains.skia.EncodedImageFormat.PNG)).use { png ->
                    java.io.File(directory, "desktop-1280x900-profile-yummyid.png").writeBytes(png.bytes)
                }
            }
            time += 200_000_000L
            val point = row.boundsInWindow.center
            scene.sendPointerEvent(PointerEventType.Press, point)
            scene.sendPointerEvent(PointerEventType.Release, point)
            val failure = "Не удалось открыть браузер."
            await { nodes(failure).isNotEmpty() }
            assertTrue(nodes("Изменить пароль").single().config[SemanticsActions.RequestFocus].action!!.invoke())
            press(Key.DirectionDown)
            assertTrue(nodes("YummyID").single().config[SemanticsProperties.Focused])
            press(Key.Enter)
            await { attempts.size == 2 && nodes(failure).isEmpty() }
            assertEquals(List(2) { "https://auth.yummyid.me/account" to false }, attempts.toList())
            assertEquals(0, returns)
            assertFalse(dismissed)
            press(Key.Escape)
            assertTrue(dismissed)
        } finally {
            scene.close()
        }
    }

    @Test
    fun focusMayLeaveAndReturnBeforeTheBrowserLaunchFinishes() = runBlocking {
        val focused = mutableStateOf(true)
        val started = CompletableDeferred<Unit>()
        val release = CountDownLatch(1)
        val visit = launch {
            browseYummyIdAccount(YUMMY_ID_ACCOUNT_URL, {
                started.complete(Unit)
                check(release.await(5, TimeUnit.SECONDS))
            }) { focused.value }
        }
        withTimeout(5_000) {
            started.await()
            for (value in listOf(false, true)) {
                focused.value = value
                Snapshot.sendApplyNotifications()
                yield()
            }
            assertTrue(visit.isActive)
            release.countDown()
            visit.join()
        }
    }

    private fun SemanticsNode.descendants(): Sequence<SemanticsNode> = sequence {
        yield(this@descendants)
        for (child in children) yieldAll(child.descendants())
    }
}
