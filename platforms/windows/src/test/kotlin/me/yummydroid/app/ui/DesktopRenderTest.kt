package me.yummydroid.app.ui

import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.swing.Swing
import kotlinx.coroutines.withTimeout
import me.yummydroid.app.BrowseSection
import me.yummydroid.app.R
import me.yummydroid.app.data.Anime
import me.yummydroid.app.data.BrowseFilters
import me.yummydroid.app.data.CatalogPageRequest
import me.yummydroid.app.data.ContentLanguage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalComposeUiApi::class)
internal class DesktopRenderTest : DesktopRenderFixture() {
    @Test fun smallWindow() = audit(960, 540)
    @Test fun regularWindow() = audit(1280, 780)

    private fun audit(width: Int, height: Int) = runBlocking(Dispatchers.Swing) {
        val catalog = fixtures.offlineCatalog()
        val anime = catalog.search("", BrowseFilters(), 0, null).value.first()
        val shelf = DesktopShelf(temporary.newFolder())
        shelf.save(0, DesktopProgress(anime, 102, "2", "Студия|Ветер", 510_000, 1_400_000, 1))
        val state = DesktopState(
            this, catalog, shelf, DesktopPlayback(resolve = { _, _ -> throw java.io.IOException("Offline fixture") }),
            DesktopDownloads(this, temporary.newFolder()),
        )
        state.start()
        state.awaitLoaded()
        assertEquals(minOf(titles.size, CatalogPageRequest.DEFAULT_LIMIT), state.items.size)

        withScene(state, width, height) {
            auditCatalog(state, anime)
            auditSettings(state)
            auditTitle(state, anime)
            auditEpisodeDialogs(state, anime)
            auditFailedPlaybackAndHistory(state, anime)
        }
    }

    private suspend fun RenderSession.auditCatalog(state: DesktopState, anime: Anime) {
        capture("catalog")
        scene.visible("Каталог")
        val right = scene.action("Поиск").boundsInRoot
        val left = scene.action("Загрузки").boundsInRoot
        val heading = scene.semanticsOwners.first().rootSemanticsNode.descendants().first { node ->
            node.config.getOrNull(SemanticsProperties.Text)?.any { it.text == "Каталог" } == true
        }.boundsInRoot
        assertTrue("Heading $heading between $left and $right", heading.left >= left.right && heading.right <= right.left)
        assertEquals((left.right + right.left) / 2f, heading.center.x, 2f)
        assertTrue(scene.action("Каталог").boundsInRoot.left < 30f)
        scene.action("Закрыть окно")
        val resume = scene.action("Продолжить воспроизведение")
        assertTrue(resume.labels().containsAll(listOf("Продолжить", anime.title, "Серия 2")))
        press(Key.DirectionDown)
        scene.focused("Продолжить воспроизведение")
        press(Key.DirectionUp)
        scene.focused("Каталог")
        scene.action(titles[1])
        scene.click(scene.action("Аккаунт"))
        settle()
        scene.assertAbsent("Новые серии", "Сообщество", "Видеоблогеры")
        press(Key.Escape)
        assertNull(state.panel)
        scene.click(scene.action("Меню"))
        settle()
        assertEquals(DesktopPanel.Shortcuts, state.panel)
        scene.click(scene.action("Рекомендации"))
        state.awaitLoaded()
        settle()
        assertEquals(CatalogTarget.Recommendations, state.list)
        awaitLabel(titles[1], clickable = true)
        assertEquals(listOf(titles[1], titles[2]), state.recommendations?.pages?.get(null)?.map { it.title })
        scene.click(scene.action("Каталог"))
        state.awaitLoaded()
        settle()
        assertEquals(BrowseSection.Catalog, state.section)
        assertEquals(CatalogTarget.All, state.list)
    }

    private suspend fun RenderSession.auditSettings(state: DesktopState) {
        scene.click(scene.action("Настройки"))
        capture("settings")
        assertEquals(DesktopPanel.Settings, state.panel)
        scene.assertSectionPage("Настройки")
        scene.action("Тема оформления", "Классическая")
        scene.action("Размер карточек", "Стандартный")
        goToSettingsSection("Приложение")
        state.saveSettings(state.preferences.current.copy(seekSeconds = 15))
        settle()
        scene.click(scene.action("О приложении"))
        capture("about")
        assertEquals(DesktopPanel.Settings, state.panel)
        scene.assertNoDialogHeader("О приложении")
        scene.visible("YummyDroid")
        scene.click(scene.action("Проверять обновления при запуске"))
        settle()
        assertFalse(state.preferences.current.autoCheckUpdates)
        scene.assertAbsent("Загружать обновления заранее")
        scene.click(scene.action("Проверить обновления"))
        val unpackaged = desktopText(ContentLanguage.Russian, R.string.update_windows_unpacked)
        awaitLabel(unpackaged)
        press(Key.Escape)
        scene.assertAbsent(unpackaged)
        scene.action("Проверить обновления")
        val navigation = scene.visible("Навигация").boundsInWindow
        val player = scene.semanticsOwners.last().rootSemanticsNode.descendants()
            .first { "Плеер" in it.labels() && !it.boundsInRoot.isEmpty }
        assertTrue(navigation.right < player.boundsInWindow.left)
        assertEquals(navigation.top, player.boundsInWindow.top, 1f)
        scene.visible("Выбрать", "Enter")
        scene.visible("Обновить", "F5")
        scene.visible("Пауза / продолжить", "Пробел", "K")
        scene.visible("Перемотка на 15 с", "←", "→")
        scene.visible("Сменить серию", "PgUp", "PgDn")
        scene.rightClick(player)
        settle()
        assertEquals(DesktopPanel.Settings, state.panel)
        scene.action("О приложении")
        press(Key.Escape)
        assertNull(state.panel)
        scene.visible("Каталог")
    }

    private suspend fun RenderSession.auditTitle(state: DesktopState, anime: Anime) {
        // The same title appears on the resume shortcut, which would start the player.
        scene.click(scene.action(anime.title, "Просмотры"))
        state.awaitLoaded()
        assertEquals(anime.id, state.details?.info?.id)

        capture("details")
        scene.action(anime.title)
        val resumeButton = scene.action("Продолжить")
        assertTrue("Resume point missing: ${resumeButton.labels()}", "Серия 2 · 08:30" in resumeButton.labels())
        scene.focused("Продолжить")
        press(Key.DirectionRight)
        scene.focused("Серии")
        press(Key.DirectionRight)
        scene.focused(anime.title)
        press(Key.DirectionLeft)
        scene.focused("Продолжить")
        scene.assertAbsent("Любимые", "Добавить в любимые на сайте", "Статус просмотра")
        scene.assertAbsent("Серия 1", "Озвучка · Ветер · 12 серий")
        scene.click(scene.action("Серии"))
    }

    private fun RenderSession.auditEpisodeDialogs(state: DesktopState, anime: Anime) {
        capture("episodes")
        scene.assertNoDialogHeader("Серии")
        scene.focused("Серия 2")
        scene.action("Озвучка · Ветер · 12 серий")
        assertEquals(true, scene.action("Серия 2").config.getOrNull(SemanticsProperties.Selected))
        val first = scene.action("Серия 1")
        assertEquals(false, first.config.getOrNull(SemanticsProperties.Selected))
        val last = scene.action("Серия 12")
        assertEquals("Last episode must be fully visible", first.boundsInRoot.height, last.boundsInRoot.height, 1f)
        press(Key.Enter)
        capture("episode-resume")
        scene.assertNoDialogHeader("Продолжить просмотр?")
        scene.action("С начала")
        scene.focused("Продолжить с 08:30")
        press(Key.Escape)
        scene.focused("Серия 2")
        scene.click(scene.action("Озвучка · Ветер · 12 серий"))
        capture("episode-sources")
        scene.assertNoDialogHeader("Выбери озвучку")
        scene.rightClick(scene.action("Ветер"))
        settle()
        assertEquals(anime.id, state.selected)
        scene.focused("Озвучка · Ветер · 12 серий")
        scene.rightClick(scene.action("Серия 2"))
        settle()
        scene.focused("Серии")
        scene.assertAbsent("Серия 1")
        assertEquals(anime.id, state.selected)
        scene.rightClick(scene.action("Серии"))
        settle()
        assertNull(state.selected)
        scene.focused(anime.title)
        // While a dialog is open, a click on the backdrop must never reach the page beneath it.
        scene.click(scene.action("Настройки"))
        settle()
        scene.rightClick(scene.action("Закрыть окно"))
        settle()
        assertNull(state.panel)
        assertEquals(BrowseSection.Catalog, state.section)
    }

    private suspend fun RenderSession.auditFailedPlaybackAndHistory(state: DesktopState, anime: Anime) {
        // A failed attempt still owns input. Back must return through the title to its launcher.
        scene.click(scene.action("Продолжить воспроизведение"))
        state.awaitLoaded()
        // The player session is published after the separate local-position lookup.
        withTimeout(5_000) { while (state.player.session == null) delay(5) }
        settle()
        assertEquals(anime.id, state.selected)
        assertNotNull(state.player.session)
        scene.action("Серии")
        scene.assertAbsent("Назад")
        scene.rightClick(scene.action("Серии"))
        withTimeout(5_000) { while (state.player.session != null) delay(5) }
        settle()
        assertNull(state.player.session)
        assertEquals(anime.id, state.selected)
        scene.rightClick(scene.action("Продолжить"))
        settle()
        scene.focused("Продолжить воспроизведение")
        if (state.message != null) {
            scene.click(scene.action("Скрыть"))
            settle()
        }
        scene.click(scene.action("История"))
        state.awaitLoaded()
        capture("history")
        assertEquals(BrowseSection.History, state.section)
        scene.action(anime.title)
    }
}
