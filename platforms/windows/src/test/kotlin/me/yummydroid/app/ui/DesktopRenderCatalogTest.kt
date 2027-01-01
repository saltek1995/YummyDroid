package me.yummydroid.app.ui

import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.pointer.PointerEventType
import javax.imageio.ImageIO
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.swing.Swing
import kotlinx.coroutines.withTimeout
import me.yummydroid.app.data.CatalogPageRequest
import me.yummydroid.app.data.ContentLanguage
import me.yummydroid.app.data.PosterCardSize
import me.yummydroid.app.data.UiLanguagePreference
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalComposeUiApi::class)
internal class DesktopRenderCatalogTest : DesktopRenderFixture() {
    @Test fun recommendationsKeepPosterSizingFocusAndSeparateSourcesOnRefresh() = runBlocking(Dispatchers.Swing) {
        val state = startWithResumeRow()
        withScene(state, 960, 540) {
            settle()
            val normal = scene.action(titles[1]).boundsInRoot.width
            scene.click(scene.action("Меню"))
            settle()
            scene.click(scene.action("Рекомендации"))
            awaitLabel(titles[1], clickable = true)
            scene.assertMainPage("Рекомендации")
            val session = checkNotNull(state.recommendations)
            assertEquals(normal, scene.action(titles[1]).boundsInRoot.width, 1f)
            state.preferences.save(state.preferences.current.copy(posterCardSize = PosterCardSize.Compact))
            settle()
            assertTrue(scene.action(titles[1]).boundsInRoot.width < normal)
            state.preferences.save(state.preferences.current.copy(posterCardSize = PosterCardSize.Large))
            settle()
            assertTrue(scene.action(titles[1]).boundsInRoot.width > normal)
            state.preferences.save(state.preferences.current.copy(posterCardSize = PosterCardSize.Standard))
            capture("recommendations")
            scene.assertAbsent(titles[3])
            scene.click(scene.action("Похожие"))
            awaitLabel(titles[3], clickable = true)
            assertTrue(session.similar)
            scene.click(scene.action(titles[1]))
            state.awaitLoaded()
            settle()
            assertEquals(2L, state.selected)
            press(Key.Escape)
            awaitLabel(titles[1], clickable = true)
            assertTrue(session === state.recommendations && session.similar)
            scene.focused(titles[1])
            press(Key.DirectionRight)
            scene.focused(titles[2])
            press(Key.DirectionUp)
            scene.focused("Обновить")
            press(Key.DirectionDown)
            scene.focused(titles[1])
            scene.click(scene.action("Выбор сайта"))
            awaitDismissal(titles[3])
            assertTrue(!session.similar)
            scene.action(titles[2])
            scene.click(scene.action("Обновить"))
            awaitLabel(titles[3], clickable = true)
            scene.assertAbsent(titles[2])
            scene.click(scene.action("Похожие"))
            awaitLabel(titles[2], clickable = true)
            assertTrue(session.similar)

            val previous = session.pages
            assertEquals(2, previous.size)
            state.saveSettings(state.preferences.current.copy(
                contentLanguage = ContentLanguage.English, uiLanguagePreference = UiLanguagePreference.Russian,
            ))
            settle()
            awaitLabel(titles[2], clickable = true)
            assertTrue(session.pages !== previous)
            assertTrue(session.similar)
            assertFalse(session.pages.containsKey(null))
            scene.click(scene.action("Выбор сайта"))
            awaitLabel(titles[3], clickable = true)
            assertEquals(2, session.pages.size)
        }
    }

    @Test fun arrowsStayInRecommendationsUntilBackIsPressed() = runBlocking(Dispatchers.Swing) {
        val state = startOffline(signedIn = false)
        withScene(state, 960, 540) {
            settle()
            scene.click(scene.action("Меню"))
            settle()
            scene.assertAbsent("Новые серии", "Библиотека", "Избранное", "Открыть файл", "Продолжить")
            scene.action("Обновить каталог")
            scene.focused("Главная")
            press(Key.DirectionDown)
            scene.focused("Рекомендации")
            press(Key.DirectionDown)
            scene.focused("Онгоинги")
            press(Key.DirectionUp)
            scene.focused("Рекомендации")
            press(Key.Enter)
            state.awaitLoaded()
            settle()
            assertEquals(CatalogTarget.Recommendations, state.list)
            awaitLabel(titles[1], clickable = true)
            scene.assertMainPage("Рекомендации")
            scene.focused("Каталог")
            press(Key.F, ctrl = true)
            assertNull(state.panel)
            press(Key.DirectionDown)
            scene.focused(titles[1])
            press(Key.DirectionRight)
            scene.focused(titles[2])
            press(Key.DirectionRight)
            scene.focused(titles[2])
            press(Key.DirectionLeft)
            press(Key.DirectionLeft)
            scene.focused(titles[1])
            assertEquals(CatalogTarget.Recommendations, state.list)
            press(Key.Escape)
            assertEquals(CatalogTarget.All, state.list)
            assertEquals(DesktopPanel.Shortcuts, state.panel)
            scene.focused("Рекомендации")
            press(Key.Escape)
            scene.focused("Каталог")
        }
    }

    @Test fun firstCatalogFailureHasAnExplanationAndRetriesInPlace() = runBlocking(Dispatchers.Swing) {
        val offline = java.util.concurrent.atomic.AtomicBoolean(true)
        val catalog = fixtures.offlineCatalog {
            if (offline.get()) throw java.io.IOException("Connection reset")
        }
        val state = DesktopState(
            this, catalog, DesktopShelf(temporary.newFolder()), DesktopPlayback(),
            DesktopDownloads(this, temporary.newFolder()),
        )
        state.start()
        withTimeout(5_000) { while (state.loading) delay(5) }
        assertTrue(state.items.isEmpty() && state.error != null)
        withScene(state, 960, 540) {
            settle()
            scene.visible("Не удалось загрузить каталог")
            scene.assertAbsent("Каталог пуст", titles.first())
            offline.set(false)
            scene.click(scene.action("Повторить"))
            state.awaitLoaded()
            settle()
            scene.action(titles.first())
            scene.assertAbsent("Не удалось загрузить каталог", "Повторить")
        }
    }

    @Test fun catalogScrollsBehindFixedToolbarWithoutCoveringFocusedRows() = runBlocking(Dispatchers.Swing) {
        val state = startOffline(signedIn = false)
        withScene(state, 960, 540) {
            settle()
            val tab = scene.action("Каталог").boundsInRoot
            val first = scene.action(titles.first()).boundsInRoot
            assertTrue(first.top >= tab.bottom)
            val before = ImageIO.read(capture("catalog-before-scroll"))
            assertTrue(state.grid.dispatchRawDelta(126f) > 100f)
            val scrolled = ImageIO.read(capture("catalog-overlay"))
            assertEquals(tab, scene.action("Каталог").boundsInRoot)
            val y = tab.center.y.toInt()
            val changes = (0 until scrolled.width).count { before.getRGB(it, y) != scrolled.getRGB(it, y) }
            assertTrue("Posters must be visible between toolbar buttons, changed pixels: $changes", changes > 120)
            press(Key.DirectionDown)
            scene.focused(titles.first())
            assertTrue(scene.action(titles.first()).boundsInRoot.top >= tab.bottom)
            state.grid.dispatchRawDelta(10000f)
            settle()
            assertTrue(scene.action(titles.last()).boundsInRoot.bottom <= 540f)
        }
    }

    @Test fun catalogPaginatesFromWheelAndKeyboardAndRetriesOnlyOnRequest() = runBlocking(Dispatchers.Swing) {
        val offsets = java.util.concurrent.CopyOnWriteArrayList<Int>()
        val page = CatalogPageRequest.DEFAULT_LIMIT
        val api = pagedCatalogApi(offsets, page)
        val state = DesktopState(
            this, DesktopCatalog(api), DesktopShelf(temporary.newFolder()), DesktopPlayback(),
            DesktopDownloads(this, temporary.newFolder()),
        )
        withScene(state, 960, 540) {
            state.start()
            state.awaitLoaded()
            awaitLabel("Аниме 1")
            scene.assertAbsent("Показать ещё")
            assertEquals(listOf(0), offsets.toList())
            withTimeout(5_000) {
                while (state.error == null) {
                    scene.sendPointerEvent(PointerEventType.Scroll, Offset(450f, 385f), scrollDelta = Offset(0f, 8f))
                    settle()
                    delay(5)
                }
            }
            repeat(3) {
                scene.sendPointerEvent(PointerEventType.Scroll, Offset(450f, 385f), scrollDelta = Offset(0f, 8f))
                settle()
            }
            assertEquals(listOf(0, page), offsets.toList())
            assertEquals(page, state.items.size)
            scene.click(scene.action("Повторить"))
            state.awaitLoaded()
            settle()
            assertEquals(page * 2, state.items.size)
            assertTrue(state.grid.firstVisibleItemIndex > 0)
            assertEquals(listOf(0, page, page), offsets.toList())
            // The first visible poster regains focus from the toolbar, then we only use the keyboard.
            scene.click(scene.action("Каталог"))
            settle()
            withTimeout(5_000) {
                while (state.hasMore) {
                    press(Key.DirectionDown)
                    delay(5)
                }
            }
            state.awaitLoaded()
            settle()
            assertEquals((1L..(page * 2 + 2).toLong()).toList(), state.items.map { it.id })
            assertEquals(listOf(0, page, page, page * 2), offsets.toList())
            scene.assertAbsent("Показать ещё", "Повторить")
        }
    }

    private fun pagedCatalogApi(offsets: MutableList<Int>, page: Int) = offlineCommunityApi { request ->
        check(request.url.encodedPath == "/anime")
        val start = request.url.queryParameter("offset")!!.toInt()
        offsets += start
        if (start == page && offsets.count { it == page } == 1) throw java.io.IOException("offline")
        val chunk = when (start) {
            0 -> 1..page
            page -> page + 1..page * 2
            page * 2 -> page * 2..page * 2 + 2 // A repeated boundary id and a short final page.
            else -> error("Unexpected offset $start")
        }
        chunk.joinToString(prefix = "[", postfix = "]") {
            """{"anime_id":$it,"title":"Аниме $it","year":2024,"rating":8.0}"""
        }
    }
}
