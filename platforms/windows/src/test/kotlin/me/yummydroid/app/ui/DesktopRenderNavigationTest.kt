package me.yummydroid.app.ui

import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsActions
import javax.imageio.ImageIO
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.swing.Swing
import kotlinx.coroutines.withTimeout
import me.yummydroid.app.BrowseSection
import me.yummydroid.app.R
import me.yummydroid.app.data.BrowseFilters
import me.yummydroid.app.data.PosterCardSize
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalComposeUiApi::class)
internal class DesktopRenderNavigationTest : DesktopRenderFixture() {
    @Test fun backDuringTabAnimationKeepsTheCatalogAndItsKeyboardEntry() = runBlocking(Dispatchers.Swing) {
        val state = startOffline(signedIn = false)
        withScene(state, 960, 540) {
            settle()
            scene.click(scene.action("Загрузки"))
            frame()
            frame()
            assertEquals(BrowseSection.Downloads, state.section)
            press(Key.Escape)
            state.awaitLoaded()
            settle()
            assertEquals(BrowseSection.Catalog, state.section)
            scene.focused("Каталог")
            press(Key.DirectionDown)
            scene.focused(titles.first())
        }
    }

    @Test fun browseDragsFollowTheToolbarOrderWithoutOpeningCardsOrWrapping() = runBlocking(Dispatchers.Swing) {
        val state = startOffline(signedIn = false)
        withScene(state, 960, 540) {
            settle()
            val card = scene.action(titles[2]).boundsInWindow.center
            drag(card, Offset(160f, 0f))
            drag(card, Offset(-20f, 0f))
            assertEquals(BrowseSection.Catalog, state.section)
            assertNull(state.selected)
            drag(card, Offset(-160f, 4f))
            assertEquals(BrowseSection.History, state.section)
            assertNull(state.selected)
            scene.focused("История")
            val center = Offset(480f, 300f)
            drag(center, Offset(-160f, 0f))
            state.awaitLoaded()
            settle()
            assertEquals(BrowseSection.Schedule, state.section)
            press(Key.F, ctrl = true)
            assertNull(state.panel)
            drag(center, Offset(-160f, 0f))
            scene.focused("Загрузки")
            drag(center, Offset(-160f, 0f))
            assertEquals(BrowseSection.Downloads, state.section)
            drag(center, Offset(160f, 0f))
            state.awaitLoaded()
            settle()
            assertEquals(BrowseSection.Schedule, state.section)
            scene.focused("График")
        }
    }

    @Test fun guestGridArrowsKeepTheSecondRowAcrossCatalogAndHistory() = runBlocking(Dispatchers.Swing) {
        val catalog = fixtures.offlineCatalog()
        val rows = catalog.search("", BrowseFilters(), 0, null).value
        val shelf = DesktopShelf(temporary.newFolder())
        rows.forEachIndexed { index, anime ->
            shelf.save(0, DesktopProgress(anime, 100L + index, "1", "Studio", 510_000, 1_440_000, index + 1L))
        }
        val state = DesktopState(
            this, catalog, shelf, DesktopPlayback(), DesktopDownloads(this, temporary.newFolder()),
        )
        state.preferences.save(state.preferences.current.copy(showContinue = false))
        state.start()
        state.awaitLoaded()
        withScene(state, 960, 780) {
            settle()
            val columns = state.grid.layoutInfo.maxSpan
            val outgoing = state.items[2 * columns - 1].title
            assertTrue(scene.action(outgoing).config[SemanticsActions.RequestFocus].action!!.invoke())
            settle()
            press(Key.DirectionRight)
            withTimeout(5_000) {
                while (state.historyLoading || state.historyFiltering) { settle(); delay(5) }
            }
            settle()
            assertEquals(BrowseSection.History, state.section)
            scene.focused(state.items[columns].title)
            press(Key.DirectionLeft)
            state.awaitLoaded()
            settle()
            assertEquals(BrowseSection.Catalog, state.section)
            scene.focused(outgoing)
        }
    }

    @Test fun returningFromDetailsFindsTheOpenedPosterOutsideTheNewViewport() = runBlocking(Dispatchers.Swing) {
        val state = startOffline(signedIn = false)
        state.preferences.save(state.preferences.current.copy(showContinue = false))
        withScene(state, 760, 500) {
            settle()
            val opened = state.items.first()
            press(Key.DirectionDown)
            scene.focused(opened.title)
            press(Key.Enter)
            state.awaitLoaded()
            settle()
            assertEquals(opened.id, state.selected)
            state.preferences.save(state.preferences.current.copy(posterCardSize = PosterCardSize.Large))
            state.grid.requestScrollToItem(state.items.lastIndex)
            settle()
            assertTrue(state.grid.firstVisibleItemIndex > 0)
            press(Key.Escape)
            settle()
            assertNull(state.selected)
            scene.focused(opened.title)
            press(Key.DirectionRight)
            scene.focused(state.items[1].title)
        }
    }

    @Test fun browseArrowsSwitchSectionsOnlyAtTheEndsOfRows() = runBlocking(Dispatchers.Swing) {
        val state = startOffline(signedIn = false)
        withScene(state, 1280, 780) {
            settle()
            val columns = state.grid.layoutInfo.visibleItemsInfo.count { it.row == 0 }
            assertTrue(columns > 3)
            press(Key.DirectionDown)
            for (index in 0 until columns) {
                scene.focused(titles[index])
                press(Key.DirectionRight)
            }
            assertEquals(BrowseSection.History, state.section)
            scene.focused("Открыть каталог")
            press(Key.DirectionUp)
            scene.focused("История")
            press(Key.DirectionDown)
            scene.focused("Открыть каталог")
            press(Key.DirectionRight)
            state.awaitLoaded()
            settle()
            assertEquals(BrowseSection.Schedule, state.section)
            press(Key.DirectionDown)
            press(Key.DirectionDown)
            // Three titles in the fixture leave an incomplete last row.
            repeat(2) { press(Key.DirectionRight) }
            scene.focused(titles[2])
            press(Key.DirectionRight)
            scene.focused("Загрузки")
            press(Key.DirectionDown)
            scene.focused("Обновить список")
            press(Key.DirectionLeft)
            state.awaitLoaded()
            settle()
            scene.focused("График")
            press(Key.DirectionDown)
            press(Key.DirectionLeft)
            scene.focused("История")
        }
    }

    @Test fun guestMenuRestoresHistoryAndRetriesRandomOnlyOnRequest() = runBlocking(Dispatchers.Swing) {
        val state = startOffline(signedIn = false)
        state.select(BrowseSection.History)
        withScene(state, 840, 480) {
            settle()
            scene.click(scene.action("Меню"))
            capture("site-menu")
            scene.assertAbsent("Открыть файл", "Обновить каталог", "Библиотека")
            scene.action("Обновить историю")
            for (action in SiteMenuAction.entries) {
                scene.collectionTitle(russianText(action.labelResource()))
            }
            for (mode in listOf(CatalogTarget.Ongoing, CatalogTarget.Announcements, CatalogTarget.Top)) {
                val label = russianText(checkNotNull(mode.siteAction).labelResource())
                chooseMenuItem(label)
                state.awaitLoaded()
                settle()
                assertEquals(mode, state.list)
                assertEquals(BrowseSection.Catalog, state.section)
                scene.assertMainPage(label)
                scene.assertAbsent("Аниме")
                val refresh = scene.action("Обновить").boundsInRoot
                val menu = scene.action("Меню").boundsInRoot
                assertEquals(menu.center.y, refresh.center.y, 1f)
                assertTrue(refresh.right <= menu.left)
                press(Key.Escape)
                assertEquals(BrowseSection.History, state.section)
                assertEquals(DesktopPanel.Shortcuts, state.panel)
                scene.focused(label)
            }
            chooseMenuItem("Случайное")
            awaitLabel(russianText(R.string.site_menu_random_failed))
            assertEquals(1, fixtures.randomRequests)
            scene.click(scene.action("Повторить"))
            awaitLabel("Серии", clickable = true)
            assertEquals(1L, state.selected)
            press(Key.Escape)
            scene.focused("Случайное")
            press(Key.Escape)
            assertEquals(2, fixtures.randomRequests)
            assertNull(state.panel)
            assertEquals(BrowseSection.History, state.section)
            assertNull(state.profile)
        }
    }

    @Test fun keyboardNavigatesFromStartupThroughDetailsDownloadsAndSettings() = runBlocking(Dispatchers.Swing) {
        val state = DesktopState(
            this, fixtures.offlineCatalog(), DesktopShelf(temporary.newFolder()), DesktopPlayback(),
            DesktopDownloads(this, temporary.newFolder()),
        )
        withScene(state, 1280, 780) {
            settle()
            state.start()
            state.awaitLoaded()
            val frame = ImageIO.read(capture("no-resume"))
            scene.focused("Каталог")
            val search = scene.action("Поиск")
            val shortcuts = scene.action("Меню")
            assertEquals(
                "Quick actions belong in the toolbar", search.boundsInRoot.center.y, shortcuts.boundsInRoot.center.y, 1f,
            )
            // Sample the sky between the rating badges and the title gradient, as in the Android audit.
            titles.take(8).forEach { title ->
                val card = scene.action(title).boundsInRoot
                val x = card.left.toInt() + 20
                val y = card.top.toInt() + 40
                assertTrue("Missing poster for $title", (y until y + 32).map { frame.getRGB(x, it) }.distinct().size > 4)
            }

            press(Key.DirectionDown)
            scene.focused(titles[0])
            press(Key.DirectionRight)
            scene.focused(titles[1])
            press(Key.DirectionLeft)
            scene.focused(titles[0])
            press(Key.DirectionRight)
            press(Key.Enter)
            state.awaitLoaded()
            settle()
            assertEquals(2L, state.details?.info?.id)
            scene.visible(titles[1])
            scene.action("Серии")
            press(Key.Escape)
            assertNull(state.selected)
            scene.focused(titles[1])

            press(Key.DirectionUp)
            scene.focused("Каталог")
            press(Key.Tab)
            scene.focused("История")
            press(Key.DirectionRight)
            scene.focused("График")
            press(Key.DirectionRight)
            scene.focused("Загрузки")
            press(Key.Enter)
            assertEquals(BrowseSection.Downloads, state.section)
            scene.focused("Загрузки")
            scene.visible("Скачанных серий пока нет")
            scene.assertAbsent("Открыть файл")
            capture("downloads")
            press(Key.DirectionDown)
            scene.focused("Обновить список")
            press(Key.DirectionUp)
            scene.focused("Загрузки")

            press(Key.DirectionRight)
            scene.focused("Меню")
            press(Key.Enter)
            scene.action("Анонсы")
            scene.assertAbsent("Обновить каталог")
            press(Key.Escape)
            press(Key.DirectionRight)
            scene.focused("Настройки")
            press(Key.Enter)
            assertEquals(DesktopPanel.Settings, state.panel)
            scene.action("Тема оформления", "Классическая")
            press(Key.F, ctrl = true)
            assertEquals(DesktopPanel.Settings, state.panel)
            press(Key.Escape)
            assertNull(state.panel)
            assertEquals(BrowseSection.Downloads, state.section)
            press(Key.F, ctrl = true)
            assertNull(state.panel)
            scene.rightClick(scene.action("Обновить список"))
            state.awaitLoaded()
            settle()
            assertEquals(BrowseSection.Catalog, state.section)
            scene.focused("Каталог")
            press(Key.F, ctrl = true)
            assertEquals(DesktopPanel.Search, state.panel)
            assertTrue("Search should focus the input field",
                scene.focusedNodes().any { SemanticsActions.SetText in it.config })
            press(Key.Escape)
            assertNull(state.panel)
            scene.rightClick(scene.action("Закрыть окно"))
            settle()
            assertEquals(BrowseSection.Catalog, state.section)
        }
    }
}
