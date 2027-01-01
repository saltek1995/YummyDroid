package me.yummydroid.app.ui

import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import javax.imageio.ImageIO
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.swing.Swing
import kotlinx.coroutines.withTimeout
import me.yummydroid.app.R
import me.yummydroid.app.data.UserProfile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalComposeUiApi::class)
internal class DesktopRenderLibraryTest : DesktopRenderFixture() {
    @Test fun subscriptionArrowsReachTheOnlyPosterAndItsSeparateAction() = runBlocking(Dispatchers.Swing) {
        val state = startOffline(signedIn = true, library = true)
        withScene(state, 760, 540) {
            openProfileAction("Подписки")
            awaitLabel("Только подписка", clickable = true)
            settle()
            capture("subscription-entry")
            press(Key.DirectionDown)
            scene.focused("Только подписка")
            press(Key.DirectionDown)
            scene.focused("Отписаться")
            assertTrue(scene.action("Отписаться").boundsInWindow.top >=
                scene.action("Только подписка").boundsInWindow.bottom)
            press(Key.Enter)
            awaitLabel("Отмена", clickable = true)
            press(Key.Escape)
            scene.focused("Отписаться")
            press(Key.DirectionUp)
            scene.focused("Только подписка")
            press(Key.DirectionUp)
            scene.focused("Все")
            press(Key.DirectionRight)
            scene.focused("Озвучка")
            press(Key.DirectionDown)
            scene.focused("Только подписка")
            press(Key.Enter)
            state.awaitLoaded()
            awaitLabel("Серии", clickable = true)
            press(Key.Escape)
            awaitLabel("Только подписка", clickable = true)
            scene.focused("Только подписка")
        }
    }

    @Test fun subscriptionsUseTheWindowGridAndRestoreTheCardAfterOpeningATitle() = runBlocking(Dispatchers.Swing) {
        val state = startOffline(signedIn = true)
        withScene(state, 960, 720) {
            settle()
            val catalogCard = scene.action(titles.first()).boundsInRoot
            scene.click(scene.action("Профиль"))
            settle()
            scene.click(scene.action("Подписки"))
            awaitLabel("Только подписка", clickable = true)
            scene.assertMainPage("Подписки")
            scene.assertAbsent(titles.first(), "Библиотека")
            capture("subscriptions")
            scene.assertAbsent("Название, озвучка или плеер")
            scene.click(scene.action("Поиск по подпискам"))
            settle()
            press(Key.DirectionDown)
            scene.focused("Только подписка")
            press(Key.DirectionUp)
            assertTrue(scene.focusedNodes().any { SemanticsActions.SetText in it.config })
            typeInFocusedField("Другой тайтл")
            scene.visible("Подходящих подписок нет")
            press(Key.Escape)
            scene.assertAbsent("Название, озвучка или плеер")
            assertEquals(catalogCard.width, scene.action("Только подписка").boundsInRoot.width, 1f)
            scene.click(scene.action("Озвучка"))
            settle()
            scene.click(scene.action("Только подписка"))
            state.awaitLoaded()
            awaitLabel("Серии", clickable = true)
            press(Key.Escape)
            awaitLabel("Только подписка", clickable = true)
            scene.focused("Только подписка")
            assertEquals(true, scene.action("Озвучка").config.getOrNull(SemanticsProperties.Selected))
            scene.click(scene.action("Настройки"))
            settle()
            press(Key.Escape)
            scene.assertMainPage("Подписки")
            scene.rightClick(scene.action("Только подписка"))
            settle()
            assertEquals(DesktopPanel.Profile, state.panel)
            scene.focused("Подписки")
            scene.action("Библиотека")
        }
    }

    @Test fun libraryTransferOpensFromActionsAndBackKeepsTheActiveList() = runBlocking(Dispatchers.Swing) {
        val state = DesktopState(
            this, fixtures.offlineCatalog(library = true), DesktopShelf(temporary.newFolder()), DesktopPlayback(),
            DesktopDownloads(this, temporary.newFolder()),
        )
        state.start()
        assertNull(state.libraryTransferAccess())
        state.login(UserProfile(42, "Юки", ""), "offline-session", remember = false)
        state.awaitLoaded()
        withScene(state, 1100, 720) {
            settle()
            scene.click(scene.action("Профиль"))
            settle()
            press(Key.Enter)
            state.awaitLoaded()
            settle()
            press(Key.DirectionRight)
            state.awaitLoaded()
            settle()
            val section = state.library.section
            val grid = state.grid
            scene.click(scene.action("Действия библиотеки"))
            awaitLabel("Импорт и экспорт списков", clickable = true)
            scene.click(scene.action("Импорт и экспорт списков"))
            awaitLabel(russianText(R.string.library_import), clickable = true)
            press(Key.Escape)
            awaitDismissal(russianText(R.string.library_import))
            assertEquals(section, state.library.section)
            assertTrue(state.grid === grid)
            scene.assertMainPage("Библиотека")
        }
    }

    @Test fun libraryScrollsBehindTheWindowControlsAndTabsTogether() = runBlocking(Dispatchers.Swing) {
        val state = DesktopState(
            this, fixtures.offlineCatalog(library = true), DesktopShelf(temporary.newFolder()), DesktopPlayback(),
            DesktopDownloads(this, temporary.newFolder()),
        )
        state.start()
        state.login(UserProfile(42, "Юки", ""), "offline-session", remember = false)
        state.awaitLoaded()
        withScene(state, 400, 480) {
            settle()
            scene.click(scene.action("Профиль"))
            settle()
            press(Key.Enter)
            state.awaitLoaded()
            settle()
            val tabs = listOf("Закрыть окно", "Каталог", "Все")
            val positions = tabs.associateWith { scene.action(it).boundsInRoot }
            assertTrue(scene.action(titles.first()).boundsInRoot.top >= positions.getValue("Все").bottom)
            val before = ImageIO.read(capture("library-before-scroll"))
            assertTrue(state.grid.dispatchRawDelta(217f) > 200f)
            val after = ImageIO.read(capture("library-overlay"))
            for ((label, bounds) in positions) {
                assertEquals(bounds, scene.action(label).boundsInRoot)
                val y = bounds.center.y.toInt()
                val visible = (0 until after.width).count { before.getRGB(it, y) != after.getRGB(it, y) }
                assertTrue("No posters behind $label, changed pixels: $visible", visible > 24)
            }
        }
    }

    @Test fun sharedLibraryRestoresTheGridAfterATitleAndKeepsSwipesInsideItsTabs() = runBlocking(Dispatchers.Swing) {
        val shelf = DesktopShelf(temporary.newFolder())
        val state = DesktopState(
            this, fixtures.offlineCatalog(library = true), shelf, DesktopPlayback(),
            DesktopDownloads(this, temporary.newFolder()),
        )
        state.start()
        state.login(UserProfile(42, "Юки", ""), "offline-session", remember = false)
        state.awaitLoaded()
        withScene(state, 1100, 620) {
            settle()
            scene.click(scene.action("Профиль"))
            settle()
            press(Key.Enter)
            state.awaitLoaded()
            settle()
            scene.assertMainPage("Библиотека")
            scene.focused("Все")
            assertEquals(5, state.items.size)
            capture("library")
            press(Key.DirectionRight)
            scene.focused("Смотрю")
            assertEquals(1L, state.items.single().id)
            press(Key.DirectionDown)
            scene.focused(titles[0])
            press(Key.DirectionRight)
            scene.focused(titles[1])
            // The badges on the focused card have the same labels as the tabs.
            fun selectedTab(label: String) = scene.semanticsOwners.flatMap { it.rootSemanticsNode.descendants() }
                .single { label in it.labels() && SemanticsProperties.Selected in it.config && it.isEnabledAction() }
                .config[SemanticsProperties.Selected]
            assertTrue(selectedTab("В планах"))
            press(Key.Enter)
            state.awaitLoaded()
            settle()
            assertEquals(2L, state.selected)
            press(Key.Escape)
            scene.focused(titles[1])
            drag(scene.action(titles[1]).boundsInWindow.center, Offset(-120f, 0f))
            assertTrue(selectedTab("Любимые"))
            assertEquals(CatalogTarget.Library, state.list)
            scene.click(scene.action("Действия библиотеки"))
            settle()
            scene.click(scene.action("Настройки библиотеки"))
            capture("library-options")
            scene.click(scene.action("Сортировка"))
            settle()
            scene.click(scene.action("Год"))
            settle()
            scene.click(scene.action("Запоминать открытую вкладку"))
            settle()
            scene.click(scene.action("Применить"))
            settle()
            assertEquals("Year", state.library.settings.sort.name)
            assertTrue(state.library.settings.reopenLastSection)
            press(Key.Escape)
            scene.focused("Библиотека")
            press(Key.Enter)
            state.awaitLoaded()
            settle()
            scene.focused("Любимые")
            assertEquals(listOf(2L), state.items.map { it.id })
        }
        withTimeout(5_000) {
            while (shelf.librarySelection(42) != state.library) delay(5)
        }
        assertTrue(!shelf.librarySelection(7).settings.reopenLastSection)
    }
}
