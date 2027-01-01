package me.yummydroid.app.ui

import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import javax.imageio.ImageIO
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.swing.Swing
import me.yummydroid.app.data.ContentLanguage
import me.yummydroid.app.data.PosterCardSize
import me.yummydroid.app.data.UiLanguagePreference
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalComposeUiApi::class)
internal class DesktopRenderSettingsTest : DesktopRenderFixture() {
    @Test fun changingUiLanguageKeepsSettingsOpenAndContentLanguageReloadsTheCatalog() = runBlocking(Dispatchers.Swing) {
        val languages = java.util.concurrent.CopyOnWriteArrayList<String?>()
        val state = DesktopState(
            this, fixtures.offlineCatalog(catalogLanguage = { languages.add(it) }), DesktopShelf(temporary.newFolder()),
            DesktopPlayback(), DesktopDownloads(this, temporary.newFolder()),
        )
        state.start()
        state.awaitLoaded()
        assertEquals(listOf("ru"), languages.toList())
        withScene(state, 1280, 900) {
            settle()
            scene.click(scene.action("Настройки"))
            awaitLabel("Язык интерфейса", clickable = true)
            scene.click(scene.action("Язык интерфейса"))
            awaitLabel("English", clickable = true)
            scene.click(scene.action("English"))
            awaitLabel("Content language", clickable = true)
            assertEquals(UiLanguagePreference.English, state.preferences.current.uiLanguagePreference)
            assertEquals(listOf("ru"), languages.toList())
            scene.click(scene.action("Content language"))
            awaitLabel("Ukrainian", clickable = true)
            scene.click(scene.action("Ukrainian"))
            state.awaitLoaded()
            settle()
            assertEquals(ContentLanguage.English, state.preferences.uiLanguage)
            assertEquals(ContentLanguage.Ukrainian, state.preferences.current.contentLanguage)
            assertEquals(listOf("ru", "uk"), languages.toList())
            press(Key.Escape)
            awaitLabel("Settings", clickable = true)
        }
    }

    @Test fun settingsSidebarShowsScrollPositionBeforeAndAfterWheelInput() = runBlocking(Dispatchers.Swing) {
        val state = startOffline(signedIn = false)
        withScene(state, 1024, 380) {
            settle()
            scene.click(scene.action("Настройки"))
            val before = ImageIO.read(capture("settings-sidebar-start"))
            val list = scene.semanticsOwners.last().rootSemanticsNode.descendants().single { node ->
                SemanticsActions.ScrollBy in node.config && node.descendants().any { row ->
                    "Интерфейс и каталог" in row.labels() && SemanticsProperties.Selected in row.config
                }
            }.boundsInRoot
            val x = list.right.toInt() + 9
            val top = list.top.toInt() + 8
            val bottom = list.bottom.toInt() - 8
            assertTrue(before.getRGB(x, top) != before.getRGB(x, bottom))
            scene.sendPointerEvent(PointerEventType.Scroll, list.center, scrollDelta = Offset(0f, 32f))
            val after = ImageIO.read(capture("settings-sidebar-end"))
            assertEquals(before.getRGB(x, top), after.getRGB(x, bottom))
            assertEquals(before.getRGB(x, bottom), after.getRGB(x, top))
            goToSettingsSection("Приложение")
            scene.assertSectionPage("Настройки")
        }
    }

    @Test fun settingsChangesHomeOrderAndPlayerSpeedAtNormalAndCompactSizes() = runBlocking(Dispatchers.Swing) {
        val state = startOffline(signedIn = false)
        val originalSections = state.preferences.sections
        val completion = "Считать серию просмотренной по времени до конца"
        withScene(state, 1280, 780) {
            settle()
            scene.click(scene.action("Настройки"))
            capture("settings-controls")
            scene.assertSectionPage("Настройки")
            assertTrue(scene.action("Приложение").boundsInRoot.right < scene.action("Масштаб интерфейса").boundsInRoot.left)
            scene.click(scene.action("Главный экран"))
            capture("settings-home")
            scene.click(scene.action("Показывать «Продолжить»"))
            settle()
            scene.click(scene.action("Переместить раздел «Каталог» вниз"))
            settle()
            assertEquals(true, state.preferences.current.showContinue)
            assertEquals(originalSections, state.preferences.sections)
            scene.click(scene.action("Отмена"))
            settle()
            assertEquals(true, state.preferences.current.showContinue)
            assertEquals(originalSections, state.preferences.sections)
            scene.click(scene.action("Главный экран"))
            settle()
            scene.click(scene.action("Показывать «Продолжить»"))
            settle()
            scene.click(scene.action("Переместить раздел «Каталог» вниз"))
            settle()
            scene.click(scene.action("Применить"))
            settle()
            assertEquals(false, state.preferences.current.showContinue)
            assertEquals(originalSections[1], state.preferences.sections.first())
            scene.click(scene.action("Главный экран"))
            settle()
            scene.click(scene.action("Сбросить порядок"))
            settle()
            assertEquals(originalSections[1], state.preferences.sections.first())
            scene.click(scene.action("Применить"))
            settle()
            assertEquals(DesktopPreferences.defaultSections, state.preferences.sections)
            assertEquals(false, state.preferences.current.showContinue)
            goToSettingsSection("Плеер")
            capture("settings-player")
            scene.action("Скорость воспроизведения")
            scene.assertAbsent("Главный экран", "Язык интерфейса", completion)
            goToSettingsSection("Завершение серии")
            scene.action(completion)
            scene.assertAbsent("Скорость воспроизведения", "Ограничение скорости")
            goToSettingsSection("Плеер")
            scene.action("Скорость воспроизведения")
            scene.assertAbsent(completion)
        }
        withScene(state, 560, 540) {
            fun assertOffscreen(label: String) {
                assertTrue("Still visible: $label", scene.semanticsOwners.last().rootSemanticsNode.descendants().none {
                    label in it.labels() && !it.boundsInRoot.isEmpty
                })
            }
            capture("settings-compact")
            scene.action("Язык интерфейса")
            goToSettingsSection("Плеер", compact = true)
            assertOffscreen("Язык интерфейса")
            scene.click(scene.action("Скорость воспроизведения"))
            settle()
            scene.click(scene.action("1,25×"))
            settle()
            assertEquals(1.25, state.preferences.player.client.playerSpeed.value.toDouble(), 0.0)
            goToSettingsSection("Завершение серии", compact = true)
            assertOffscreen("Скорость воспроизведения")
            scene.action(completion)
            scene.visible("Загрузки и хранилище")
            scene.visible("Ограничение скорости")
        }
    }

    @Test fun selectingEachSizeInSettingsReflowsTheCurrentGridAndKeepsNavigation() = runBlocking(Dispatchers.Swing) {
        val state = startOffline(signedIn = false)
        withScene(state, 1280, 720) {
            settle()
            fun choose(label: String): Float {
                scene.click(scene.action("Настройки"))
                settle()
                scene.click(scene.action("Размер карточек"))
                settle()
                scene.click(scene.action(label))
                settle()
                scene.action("Размер карточек", label)
                press(Key.Escape)
                assertNull(state.panel)
                scene.click(scene.action("Каталог"))
                settle()
                scene.focused(titles.first())
                press(Key.DirectionRight)
                scene.focused(titles[1])
                press(Key.DirectionLeft)
                scene.focused(titles.first())
                return scene.action(titles.first()).boundsInRoot.width
            }
            val initial = scene.action(titles.first()).boundsInRoot.width
            val compact = choose("Компактный")
            val large = choose("Большой")
            val normal = choose("Стандартный")
            assertEquals(initial, normal, 1f)
            assertTrue(compact < normal && normal < large)
        }
    }

    @Test fun changingPosterSizeResizesTheVisibleCardsWithoutReopeningTheCatalog() = runBlocking(Dispatchers.Swing) {
        val state = startOffline(signedIn = false)
        for ((width, height) in listOf(360 to 680, 411 to 812, 960 to 540, 1280 to 720, 1679 to 900, 640 to 300, 640 to 700)) {
            withScene(state, width, height) {
                fun firstCard(option: PosterCardSize): Rect {
                    state.preferences.save(state.preferences.current.copy(posterCardSize = option))
                    settle()
                    if (width == 360 || width == 960 || width == 640) capture("posters-$option")
                    return scene.action(titles.first()).boundsInRoot
                }
                val normal = firstCard(PosterCardSize.Standard)
                val compact = firstCard(PosterCardSize.Compact)
                val large = firstCard(PosterCardSize.Large)
                assertTrue("$width × $height, $compact, $normal, $large",
                    compact.height < normal.height && normal.height < large.height)
                assertEquals(normal.left, compact.left, 1f)
                assertEquals(normal.left, large.left, 1f)
                val firstButton = scene.action("Каталог").boundsInRoot
                val lastButton = scene.action("Закрыть окно").boundsInRoot
                for (card in listOf(compact, normal, large)) {
                    assertEquals("Cut off at $width × $height, $card", card.width * 1.5f, card.height, 1f)
                }
                if (width >= 640) assertEquals(firstButton.center.y, lastButton.center.y, 1f)
                assertEquals(normal.left, firstButton.left + firstButton.width / 16f, 1f)
                assertEquals(normal.left, width - lastButton.right + lastButton.width / 16f, 1f)
                assertEquals(normal, firstCard(PosterCardSize.Standard))
            }
        }
    }
}
