package me.yummydroid.app.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import java.awt.image.BufferedImage
import javax.imageio.ImageIO
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.swing.Swing
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import me.yummydroid.app.BrowseSection
import me.yummydroid.app.data.Anime
import me.yummydroid.app.data.AppAppearance
import me.yummydroid.app.data.BrowseFilters
import me.yummydroid.app.data.PlaybackProgress
import me.yummydroid.app.data.PosterCardSize
import me.yummydroid.app.ui.theme.YummyDroidTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalComposeUiApi::class)
internal class DesktopRenderHistoryTest : DesktopRenderFixture() {
    @Test fun historyProgressStaysInsideFocusedPostersAtDifferentScales() = runBlocking(Dispatchers.Swing) {
        val anime = Anime(
            id = 7L, title = "Ветер", description = "", posterUrl = "", animeUrl = "", year = 2025,
            rating = 8.5, views = 300L, status = "", type = "ТВ", genres = emptyList(), blockedIn = emptyList(),
        )
        val history = PlaybackProgress(
            animeId = anime.id, videoId = 1L, episode = "5", groupKey = "Студия",
            positionMs = 0L, durationMs = 1_440_000L, updatedAtMs = 1L,
        )
        for ((widthDp, heightDp, scale) in listOf(
            Triple(144, 216, 1), Triple(192, 288, 2), Triple(102, 153, 1), Triple(224, 336, 2),
        )) {
            val name = "poster-$widthDp"
            val width = widthDp * scale * 2
            val height = heightDp * scale
            lateinit var input: ClientInput
            val focused = mutableStateOf(false)
            val scene = ImageComposeScene(width, height, Density(scale.toFloat()), coroutineContext = coroutineContext) {
                YummyDroidTheme {
                    input = LocalClientInput.current
                    AppAppearanceTheme(AppAppearance.Classic) {
                        // Compare empty and full tracks at exactly the same phase of the animated outline.
                        Row {
                            for (position in listOf(0L, history.durationMs)) {
                                val progress = history.copy(positionMs = position)
                                CompositionLocalProvider(LocalHistoryProgress provides mapOf(anime.id to progress)) {
                                    Box(Modifier.width(widthDp.dp)) {
                                        AdaptiveAnimeCard(
                                            anime, anime.meta, extra = null, focused = focused.value,
                                            expanded = focused.value,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
            try {
                val session = RenderSession(scene, width, height)
                val before = ImageIO.read(session.capture("history-focus-$name-off"))
                input.navigationKeyUsed()
                focused.value = true
                repeat(3) { yield(); session.settle() }
                val after = ImageIO.read(session.capture("history-focus-$name-on"))
                assertHistoryProgressPixels(before, after, scale)
            } finally {
                scene.close()
            }
        }
    }

    private fun assertHistoryProgressPixels(before: BufferedImage, after: BufferedImage, scale: Int) {
        val width = before.width / 2
        val height = before.height
        val left = 10 * scale
        val right = width - left
        val bottom = height - 7 * scale
        val top = bottom - 4 * scale
        val radius = 2 * scale
        val middle = width + width / 2
        val accent = before.getRGB(middle, top + radius)
        assertTrue("Missing focus outline at ${width}x$height",
            before.getRGB(middle, height - 2 * scale) != after.getRGB(middle, height - 2 * scale))
        // Only the fill should differ between the two cards below the caption, including at the curved ends.
        fun checkPixel(x: Int, y: Int) {
            val at = "($x, $y) in ${width}x$height"
            if (x in left until right && y in top until bottom) {
                assertEquals("Track moved at $at", before.getRGB(x, y), after.getRGB(x, y))
                assertEquals("Fill moved at $at", before.getRGB(width + x, y), after.getRGB(width + x, y))
                if (x in left + radius until right - radius) {
                    assertEquals("Missing fill at $at", accent, after.getRGB(width + x, y))
                    assertTrue("Empty track matches fill at $at", after.getRGB(x, y) != accent)
                }
            } else {
                assertOutsideTrack(before, after, x, y, at)
            }
        }
        for (y in height - 14 * scale until height) {
            for (x in 0 until width) checkPixel(x, y)
        }
        for (x in listOf(left, right - 1)) {
            assertTrue("Missing end at $x", after.getRGB(x, top + radius) != after.getRGB(width + x, top + radius))
            assertTrue("Square end at $x", after.getRGB(width + x, top) != accent)
        }
    }

    private fun assertOutsideTrack(before: BufferedImage, after: BufferedImage, x: Int, y: Int, at: String) {
        val width = before.width / 2
        assertEquals("Fill outside track at $at", before.getRGB(x, y), before.getRGB(width + x, y))
        // Skia can round translated antialiased edges differently by 1–2 RGB levels.
        val empty = after.getRGB(x, y)
        val full = after.getRGB(width + x, y)
        for (shift in 0..24 step 8) {
            val delta = ((empty ushr shift) and 255) - ((full ushr shift) and 255)
            assertTrue("Fill under outline at $at, channel $shift changed by $delta", delta in -2..2)
        }
    }

    @Test fun guestHistorySearchAndFiltersStayWithinTheLocalShelf() = runBlocking(Dispatchers.Swing) {
        val catalog = fixtures.offlineCatalog()
        val anime = catalog.search("", BrowseFilters(), 0, null).value.associateBy { it.id }
        val island = anime.getValue(8L)
        val finished = anime.getValue(13L)
        val series = anime.getValue(1L)
        val shelf = DesktopShelf(temporary.newFolder())
        shelf.save(0, DesktopProgress(island, 801, "1", "Студия|Ветер", 510_000, 1_440_000, 3))
        shelf.save(0, DesktopProgress(finished, 1301, "1", "Студия|Ветер", 5_400_000, 5_400_000, 2))
        shelf.save(0, DesktopProgress(series, 102, "2", "Студия|Ветер", 920_000, 1_440_000, 1))
        val state = startWithCatalog(catalog, shelf)
        assertNull(state.profile)
        withScene(state, 960, 540) {
            suspend fun assertHistory(vararg expected: Anime) {
                settle()
                withTimeout(5_000) { while (state.loading || state.historyLoading) { settle(); delay(5) } }
                settle()
                assertNull(state.panel)
                assertEquals(BrowseSection.History, state.section)
                assertEquals(expected.map { it.id }, state.items.map { it.id })
                expected.forEach { scene.action(it.title) }
                for (other in listOf(island, finished, series)) {
                    if (other !in expected) scene.assertAbsent(other.title)
                }
                assertEquals("", state.query)
                assertEquals(BrowseFilters(), state.filters)
            }

            settle()
            scene.click(scene.action("История"))
            assertHistory(island, finished, series)
            scene.click(scene.action("Поиск"))
            settle()
            assertEquals(DesktopPanel.Search, state.panel)
            scene.visible("Поиск в истории")
            press(Key.Escape)
            press(Key.F, ctrl = true)
            assertEquals(DesktopPanel.Search, state.panel)
            typeInFocusedField("Остров")
            scene.assertNoDialogHeader("Поиск в истории")
            capture("history-search")
            scene.assertInsetClearButton()
            scene.click(scene.action("Очистить"))
            settle()
            scene.assertAbsent("Очистить")
            typeInFocusedField("Остров")
            press(Key.Enter)
            assertHistory(island, finished)
            assertEquals("Остров", state.historyQuery)
            scene.click(scene.action("Изменить запрос"))
            settle()
            assertEquals(DesktopPanel.Search, state.panel)
            assertTrue(scene.focusedNodes().any { SemanticsActions.SetText in it.config })
            press(Key.Escape)
            assertHistory(island, finished)
            scene.focused("Изменить запрос")
            press(Key.DirectionUp)
            press(Key.DirectionDown)
            scene.focused("Изменить запрос")
            press(Key.DirectionDown)
            scene.focused(island.title)
            capture("history-active-query")

            scene.click(scene.action("Фильтры"))
            settle()
            assertEquals(DesktopPanel.Filters, state.panel)
            scene.assertNoDialogHeader("Фильтры истории")
            scene.click(scene.action("Недосмотренные"))
            capture("history-filters")
            scene.click(scene.action("Применить"))
            assertHistory(island)
            assertTrue(state.historyFilters.unfinishedOnly)
            assertEquals("Остров", state.historyQuery)

            scene.click(scene.action("Сбросить поиск"))
            assertHistory(island, series)
            assertTrue(state.historyFilters.unfinishedOnly)
            assertEquals("", state.historyQuery)
            scene.assertAbsent("Изменить запрос", "Сбросить поиск")
            scene.click(scene.action(series.title))
            state.awaitLoaded()
            awaitLabel("Серии")
            assertEquals(series.id, state.selected)
            press(Key.Escape)
            assertHistory(island, series)
            scene.focused(series.title)
            scene.click(scene.action("Фильтры"))
            settle()
            scene.click(scene.action("Сбросить"))
            assertHistory(island, finished, series)
            assertEquals(BrowseFilters(), state.historyFilters)
            assertEquals(0, fixtures.historyGets)
        }
    }

    @Test fun signedInHistoryRefreshUsesGetAndAccountSettingsPersistControls() = runBlocking(Dispatchers.Swing) {
        val state = startOffline(signedIn = true)
        withScene(state, 960, 540) {
            settle()
            scene.click(scene.action("История"))
            withTimeout(5_000) { while (state.historyLoading) { settle(); delay(5) } }
            val beforeManualRefresh = fixtures.historyGets
            capture("history-manual-controls")
            scene.click(scene.action("Обновить историю"))
            withTimeout(5_000) {
                while (fixtures.historyGets == beforeManualRefresh || state.historyLoading) { settle(); delay(5) }
            }
            assertTrue(fixtures.historyGets > beforeManualRefresh)

            scene.click(scene.action("Настройки"))
            settle()
            goToSettingsSection("Загрузки и хранилище")
            scene.visible("Ограничение скорости")
            scene.action("Автоматически экспортировать новые загрузки в MP4")
            scene.assertAbsent("Сохранять открытые обсуждения")
            goToSettingsSection("Сохранённые обсуждения")
            scene.action("Сохранять открытые обсуждения")
            scene.assertAbsent("Ограничение скорости", "История на сайте")
            goToSettingsSection("История")
            scene.assertAbsent("Сохранять открытые обсуждения")
            scene.click(scene.action("История на сайте"))
            capture("history-settings")
            scene.action("Загружать историю с сайта")
            scene.action("Отправлять прогресс на сайт")
            scene.click(scene.action("Загружать историю с сайта"))
            withTimeout(5_000) { while (state.siteHistory) { settle(); delay(5) } }
            assertEquals(false, state.siteHistory)
            assertEquals(false, state.sync)
            awaitLabel("Готово", clickable = true)
            press(Key.Escape)
            scene.action("История на сайте")
            press(Key.Escape)
            scene.visible("На устройстве нет истории")
            scene.assertAbsent("Настройки истории")
            scene.action("Открыть каталог")
        }
    }

    @Test fun hidingAndRestoringContinueKeepsViewingHistory() = runBlocking(Dispatchers.Swing) {
        val state = startWithResumeRow()
        withScene(state, 1280, 900) {
            settle()
            scene.click(scene.action("Скрыть из «Продолжить»"))
            awaitDismissal("Продолжить воспроизведение")
            assertTrue(state.history.isNotEmpty())
            scene.click(scene.action("Настройки"))
            val undo = "Вернуть последний тайтл в «Продолжить»"
            awaitLabel(undo, clickable = true)
            scene.click(scene.action(undo))
            awaitDismissal(undo)
            press(Key.Escape)
            awaitLabel("Продолжить воспроизведение")
        }
    }

    @Test fun keyboardSurvivesGridReflowAndRemovingTheFocusedResumeRow() = runBlocking(Dispatchers.Swing) {
        val state = startWithResumeRow()
        val density = mutableStateOf(Density(1f))
        val scene = ImageComposeScene(1280, 780, Density(1f), coroutineContext = coroutineContext) {
            CompositionLocalProvider(LocalDesktopPoster provides fixtures.artwork::load, LocalDensity provides density.value) {
                DesktopContent(state)
            }
        }
        AutoCloseable { scene.close() }.use {
            with(RenderSession(scene, 1280, 780)) {
                settle()
                press(Key.DirectionDown)
                scene.focused("Продолжить воспроизведение")
                state.preferences.save(state.preferences.current.copy(showContinue = false))
                settle()
                scene.focused(titles.first())
                press(Key.DirectionRight)
                scene.focused(titles[1])
                density.value = Density(1.5f)
                state.preferences.save(state.preferences.current.copy(posterCardSize = PosterCardSize.Large))
                settle()
                scene.focused(titles[1])
                press(Key.DirectionLeft)
                scene.focused(titles.first())
                press(Key.F, ctrl = true)
                assertEquals(DesktopPanel.Search, state.panel)
            }
        }
    }
}
