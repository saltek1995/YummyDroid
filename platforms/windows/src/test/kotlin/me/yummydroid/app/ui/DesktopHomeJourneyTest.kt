package me.yummydroid.app.ui

import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.input.key.Key
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.swing.Swing
import me.yummydroid.app.BrowseSection
import me.yummydroid.app.data.AppAppearance
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

@OptIn(ExperimentalComposeUiApi::class)
internal class DesktopHomeJourneyTest : DesktopRenderFixture() {
    @Test fun guestCanBackOutOfSignInAndSaveAThemeFromTheCatalog() = runBlocking(Dispatchers.Swing) {
        val store = DesktopTestPreferences()
        val state = DesktopState(
            this, fixtures.offlineCatalog(), DesktopShelf(temporary.newFolder()), DesktopPlayback(),
            DesktopDownloads(this, temporary.newFolder()), DesktopPreferences(store),
        )
        state.start()
        state.awaitLoaded()
        withScene(state, 1024, 720) {
            settle()
            scene.click(scene.action("Аккаунт"))
            settle()
            val signIn = "Вход с логином/паролем"
            scene.assertAbsent("Библиотека", "Сообщения", "Подписки")
            scene.click(scene.action(signIn))
            awaitLabel("Логин или email")
            press(Key.Escape)
            scene.focused(signIn)
            scene.rightClick(scene.action(signIn))
            settle()
            scene.assertAbsent(signIn, "Логин или email")
            assertNull(state.accountNavigation)
            assertNull(state.profile)

            scene.click(scene.action("Настройки"))
            settle()
            scene.click(scene.action("Тема оформления", "Классическая"))
            settle()
            scene.click(scene.action("Полночь"))
            settle()
            scene.action("Тема оформления", "Полночь")
            press(Key.Escape)
            scene.action(titles.first())
            assertNull(state.panel)
            assertEquals(BrowseSection.Catalog, state.section)
        }
        assertEquals(AppAppearance.Midnight, DesktopPreferences(store).current.appearance)
    }

    @Test fun backDiscardsTheDraftThenRestoresTheResultAndFinallyTheCatalog() = runBlocking(Dispatchers.Swing) {
        val state = startOffline(signedIn = false)
        val result = titles[1]
        withScene(state, 960, 540) {
            settle()
            scene.click(scene.action("Поиск"))
            settle()
            typeInFocusedField("маяк")
            press(Key.Enter)
            state.awaitLoaded()
            settle()
            scene.action(result)
            scene.assertAbsent(titles.first())
            assertEquals(listOf(result), state.items.map { it.title })

            scene.click(scene.action("Изменить запрос"))
            settle()
            typeInFocusedField("город")
            press(Key.Escape)
            scene.focused("Изменить запрос")
            assertEquals("маяк", state.query)
            press(Key.DirectionDown)
            scene.focused(result)
            press(Key.Enter)
            awaitLabel("Серии", clickable = true)
            scene.rightClick(scene.action("Серии"))
            settle()
            scene.focused(result)
            scene.action("Изменить запрос")
            assertEquals("маяк", state.query)

            press(Key.Escape)
            awaitLabel(titles.first(), clickable = true)
            scene.assertAbsent("Изменить запрос", "Сбросить поиск")
            assertEquals("", state.query)
            assertEquals(BrowseSection.Catalog, state.section)
            assertEquals(listOf("маяк"), state.searchHistory)
        }
    }
}
