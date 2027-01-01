package me.yummydroid.app.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.pointer.PointerButton
import androidx.compose.ui.input.pointer.PointerButtons
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.swing.Swing
import kotlinx.coroutines.withTimeout
import me.yummydroid.app.data.AnimeDetails
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalComposeUiApi::class)
internal class DesktopRenderTitleTest : DesktopRenderFixture() {
    @Test fun similarTitleBackRestoresParentRowAndFocusWithoutJumpingToPlay() = runBlocking(Dispatchers.Swing) {
        val state = startAtTitle(3L, signedIn = true)
        withScene(state, 1280, 780) {
            val child = "Далёкий маяк"
            withTimeout(5_000) {
                do {
                    settle()
                    delay(5)
                } while (scene.semanticsOwners.first().rootSemanticsNode.descendants().none { child in it.labels() })
            }
            scrollToTitleSection("Похожие")
            val original = state.detailsScroll.value
            assertTrue(original > 0)
            scene.click(scene.action(child))
            settle()
            state.awaitLoaded()
            settle()
            assertEquals(2L, state.selected)
            assertEquals(0, state.detailsScroll.value)
            press(Key.Escape)
            settle()
            assertEquals(3L, state.selected)
            scene.visible("Похожие")
            scene.focused(child)
            assertEquals(original, state.detailsScroll.value)
        }
    }

    @Test fun titleIncludesSimilarTitlesAndInlineCommentsAfterTheScreenshots() = runBlocking(Dispatchers.Swing) {
        val state = startAtTitle(3L, signedIn = true)
        withScene(state, 1280, 780) {
            val comment = "Особенно понравился эпизод у пристани."
            withTimeout(5_000) {
                do {
                    settle()
                    delay(5)
                } while (scene.semanticsOwners.first().rootSemanticsNode.descendants().none { comment in it.labels() })
            }
            scrollToTitleSection("Похожие")
            capture("title-related-and-discussion")
            scene.visible("Похожие")
            scrollToTitleSection("Комментарии")
            scene.assertAbsent("Все комментарии")
            scene.action(comment)
            capture("title-inline-comments")
            scene.click(scene.action(comment))
            awaitLabel("Показать спойлер", clickable = true)
            assertNull(state.panel)
            press(Key.Escape)
            awaitDismissal("Показать спойлер")
            scene.action(comment)
            assertEquals(3L, state.selected)
            fun offset() = scene.semanticsOwners.first().rootSemanticsNode.descendants().first {
                SemanticsProperties.VerticalScrollAxisRange in it.config
            }.config[SemanticsProperties.VerticalScrollAxisRange].value()
            assertTrue(offset() > 0f)
            press(Key.Escape)
            settle()
            assertEquals(0f, offset(), 0.1f)
            assertEquals(3L, state.selected)
            scrollToTitleSection("Комментарии")
            scene.rightClick(scene.action(comment))
            settle()
            assertEquals(0f, offset(), 0.1f)
            assertEquals(3L, state.selected)
            scene.rightClick(scene.action("Серии"))
            settle()
            assertNull(state.selected)
        }
    }

    @Test fun titleShareIsAvailableFromTheActionStripWithAndWithoutASession() = runBlocking(Dispatchers.Swing) {
        for (signedIn in listOf(false, true)) {
            val state = startAtTitle(3L, signedIn = signedIn)
            withScene(state, if (signedIn) 960 else 360, if (signedIn) 540 else 260) {
                settle()
                if (!signedIn) {
                    // In the smallest supported window the secondary actions can be below the fold.
                    assertEquals(0, state.detailsScroll.value)
                    val caption = scene.visible("Тихий город").boundsInRoot
                    val minimize = scene.action("Свернуть").boundsInRoot
                    assertTrue(caption.top < minimize.bottom && caption.right <= minimize.left)
                    for (label in listOf("Смотреть", "Серии")) {
                        val button = scene.action(label)
                        assertTrue("$label clipped at launch", button.boundsInRoot.height >= button.size.height - 1f)
                        assertTrue(button.boundsInRoot.bottom <= 260f)
                    }
                    capture("compact-title")
                    scrollToTitleSection("Смотреть")
                }
                val share = scene.action("Поделиться")
                scene.click(share)
                settle()
                val copy = scene.action("Скопировать ссылку")
                val url = scene.visible("https://ru.yummyani.me/catalog/item/3").boundsInWindow
                val qr = scene.visible("QR-код со ссылкой на аниме").boundsInWindow
                val button = copy.boundsInWindow
                assertTrue(button.left >= qr.right + 8f && button.top >= url.bottom)
                assertEquals(qr.width, qr.height, 1f)
                assertEquals(copy.size.height.toFloat(), button.height, 1f)
                capture("share-title")
                press(Key.Escape)
                scene.focused("Поделиться")
            }
        }
    }

    @Test fun titleCaptionTogglesByMouseWithoutKeyboardFocus() = runBlocking(Dispatchers.Swing) {
        val state = startAtTitle(fixtures.denseTitleId, signedIn = false)
        val frame = DesktopFrame(
            titleDrag = Modifier.windowCaptionInput(null),
            dragArea = { Box(it.windowCaptionInput(null) {}) },
        )
        withScene(state, 1710, 1505, density = 2.5f, frame = frame) {
            settle()
            fun clickHeading(label: String, onArrow: Boolean) {
                val area = scene.action(label).boundsInWindow
                val point = Offset(if (onArrow) area.right - 50f else area.left + 90f, area.center.y)
                scene.sendPointerEvent(PointerEventType.Press, point, buttons = PointerButtons(isPrimaryPressed = true), button = PointerButton.Primary)
                scene.sendPointerEvent(PointerEventType.Release, point, button = PointerButton.Primary)
                settle()
            }
            clickHeading("Все названия", onArrow = false)
            clickHeading("Свернуть названия", onArrow = true)
            scene.action("Все названия")
            clickHeading("Все названия", onArrow = true)
            state.detailsScroll.scrollTo(25)
            settle()
            clickHeading("Свернуть названия", onArrow = false)
            scene.action("Все названия")
            assertEquals(0, state.detailsScroll.value)
        }
    }

    @Test fun rightPosterTracksTheActionStripAndAcceptsKeyboardNavigation() = runBlocking(Dispatchers.Swing) {
        val state = startAtTitle(fixtures.denseTitleId, signedIn = false)
        val title = checkNotNull(state.details).info.title
        withScene(state, 960, 540) {
            settle()
            fun poster() = scene.semanticsOwners.flatMap { it.rootSemanticsNode.descendants() }.single {
                title in it.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty() && it.isEnabledAction()
            }
            fun verify(label: String): Int {
                val art = poster()
                val heading = scene.action(label)
                val strip = scene.action("Поделиться")
                scene.assertAbsent("Назад")
                assertTrue(heading.boundsInRoot.left in 0f..ToolbarTarget.value)
                assertTrue(heading.boundsInRoot.right < scene.action("Свернуть").boundsInRoot.left)
                val firstLine = heading.labels().first { it != label }
                assertTrue("Header text lost during line wrapping", title.startsWith(firstLine))
                val rest = title.removePrefix(firstLine).trimStart()
                assertTrue(rest.isNotEmpty())
                val lines = scene.semanticsOwners.first().unmergedRootSemanticsNode.descendants()
                val first = lines.first { firstLine in it.labels() }
                val continuation = lines.first { rest in it.labels() }
                assertEquals(10f, first.boundsInRoot.left - heading.boundsInRoot.left, .5f)
                assertEquals(continuation.boundsInRoot.left, first.boundsInRoot.left, .5f)
                assertTrue(heading.boundsInRoot.right - first.boundsInRoot.right >= 10f)
                assertTrue(continuation.boundsInRoot.top >= scene.action("Свернуть").boundsInRoot.bottom)
                assertEquals(16f, continuation.boundsInRoot.left, 0.5f)
                assertEquals(944f, continuation.boundsInRoot.right, 0.5f)
                assertEquals(944f, art.positionInRoot.x + art.size.width, 0.5f)
                assertTrue(heading.positionInRoot.y < scene.action("Закрыть окно").boundsInRoot.bottom)
                assertTrue(heading.positionInRoot.y + heading.size.height <= art.positionInRoot.y)
                assertEquals(art.size.width * 1.5f, art.size.height.toFloat(), 1f)
                val bottom = strip.positionInRoot.y + strip.size.height
                assertEquals(minOf(bottom, art.positionInRoot.y + 429f), art.positionInRoot.y + art.size.height, 0.5f)
                return (art.positionInRoot.y - heading.positionInRoot.y).toInt()
            }
            val shortHeight = verify("Все названия")
            scene.focused("Смотреть")
            press(Key.DirectionRight)
            scene.focused("Серии")
            press(Key.DirectionRight)
            scene.focused(title)
            press(Key.DirectionLeft)
            scene.focused("Смотреть")
            scene.click(scene.action("Все названия"))
            capture("dense-title-names")
            assertTrue(verify("Свернуть названия") > shortHeight)
            scene.click(scene.action("Свернуть названия"))
            settle()
            assertEquals(shortHeight, verify("Все названия"))
        }
    }

    @Test fun revisitingTitleKeepsItsExpandedHeadingWithoutAnIntermediateLoad() = runBlocking(Dispatchers.Swing) {
        val state = startAtTitle(fixtures.denseTitleId, signedIn = true)
        val initial = checkNotNull(state.details)
        withScene(state, 960, 540) {
            settle()
            scene.focused("Смотреть")
            scene.click(scene.action("Все названия"))
            settle()
            scene.action("Свернуть названия")
            state.open(3)
            state.awaitLoaded()
            settle()
            state.open(fixtures.denseTitleId)
            assertTrue(state.details === initial)
            settle()
            scene.action("Свернуть названия")
            state.back()
            settle()
            assertEquals(3L, state.selected)
            state.back()
            settle()
            scene.action("Свернуть названия")
        }
    }

    @Test fun denseTitleExpandsAndKeepsEveryEpisodeReachableInASmallWindow() = runBlocking(Dispatchers.Swing) {
        val state = startAtTitle(fixtures.denseTitleId, signedIn = false)
        val info = checkNotNull(state.details).info
        withScene(state, 960, 540) {
            expandHeadingAndGenres(info)
            checkGenreReturnPaths(state, info)
            checkSynopsisExpansion(info.description)
            checkEpisodeGrid()
            scrollTo("Об аниме")
            openLastGenre(state, info)
        }
    }

    private fun RenderSession.viewport() = scene.semanticsOwners.flatMap { it.rootSemanticsNode.descendants() }
        .single { SemanticsProperties.VerticalScrollAxisRange in it.config }

    private fun RenderSession.scrollTo(label: String) {
        val viewport = viewport()
        val target = viewport.descendants().first { label in it.labels() }
        val scrollBy = checkNotNull(viewport.config[SemanticsActions.ScrollBy].action)
        // Scroll the paragraph into the reading area, below the fixed window controls.
        val top = scene.action("Закрыть окно").boundsInRoot.bottom + 12f
        assertTrue(scrollBy(0f, target.positionInRoot.y - top))
        settle()
    }

    private fun RenderSession.expandHeadingAndGenres(info: AnimeDetails) {
        capture("dense-title")
        scene.focused("Смотреть")
        val heading = scene.action("Все названия")
        val collapsedTop = scene.action("Смотреть").positionInRoot.y
        assertTrue(heading.boundsInWindow.bottom <= scene.action("Смотреть").boundsInWindow.top)
        scene.click(heading)
        settle()
        val expanded = scene.action("Свернуть названия")
        assertTrue(scene.action("Смотреть").positionInRoot.y > collapsedTop)
        scene.assertAbsent("Назад")
        assertEquals(heading.boundsInRoot.left, expanded.boundsInRoot.left, 1f)
        assertTrue(expanded.boundsInRoot.right < scene.action("Свернуть").boundsInRoot.left)
        assertTrue("Last alternate title missing", viewport().descendants().any { node ->
            node.labels().any { info.otherTitles.last() in it }
        })

        scrollTo("Об аниме")
        val firstGenre = scene.visible(info.genres.first()).boundsInWindow
        val studio = scene.visible(info.studios.single().title).boundsInWindow
        val director = scene.visible(info.creators.single().title).boundsInWindow
        assertTrue("Credits must precede genres", maxOf(studio.bottom, director.bottom) <= firstGenre.top)
        scene.click(scene.action("+2"))
        settle()
        assertTrue("Genres must wrap", scene.visible(info.genres.last()).boundsInWindow.top >= firstGenre.bottom)
    }

    private suspend fun RenderSession.checkGenreReturnPaths(state: DesktopState, info: AnimeDetails) {
        // A title link opens the filtered catalog directly. Both Back inputs restore
        // the same expanded title and the untouched query of its original catalog.
        state.query = " маяк "
        val original = state.filters
        openLastGenre(state, info)
        press(Key.Escape)
        assertEquals(info.id, state.selected)
        assertEquals(original, state.filters)
        assertEquals(" маяк ", state.query)
        scrollTo("Об аниме")
        openLastGenre(state, info)
        scene.rightClick(scene.action("Каталог"))
        settle()
        assertNull(state.panel)
        assertEquals(info.id, state.selected)
        assertEquals(original, state.filters)
        assertEquals(" маяк ", state.query)
    }

    private suspend fun RenderSession.openLastGenre(state: DesktopState, info: AnimeDetails) {
        scene.click(scene.action(info.genres.last()))
        settle()
        state.awaitLoaded()
        settle()
        assertNull(state.panel)
        assertNull(state.selected)
        assertEquals(setOf(info.genreTags.last().value), state.filters.genres)
        assertEquals("", state.query)
    }

    private fun RenderSession.checkSynopsisExpansion(description: String) {
        scrollTo(description)
        val more = scene.action(description, "Читать полностью")
        val synopsisHeight = more.size.height
        // Click the paragraph itself, above the disclosure label.
        val point = more.boundsInWindow.topLeft + Offset(16f, 10f)
        scene.sendPointerEvent(PointerEventType.Press, point)
        scene.sendPointerEvent(PointerEventType.Release, point)
        capture("dense-title-expanded")
        scene.click(scene.visible(description))
        settle()
        val synopsis = scene.visible(description)
        assertTrue(synopsis.size.height > maxOf(540, synopsisHeight))
        assertTrue(checkNotNull(synopsis.config[SemanticsActions.RequestFocus].action)())
        settle()
        fun readingTop() = scene.focusedNodes().single { description in it.labels() }.positionInRoot.y
        val top = readingTop()
        press(Key.DirectionDown)
        val nextPage = readingTop()
        assertTrue("Reading skipped from $top to $nextPage", nextPage < top && top - nextPage < 540)
        press(Key.DirectionUp)
        assertTrue(readingTop() > nextPage)
        // Scope the collapse action to the content. The window has a minimize button with the same label.
        scrollTo("Свернуть")
        scene.click(viewport().descendants().single { it.isEnabledAction() && "Свернуть" in it.labels() })
        settle()
        scrollTo(description)
        assertEquals(synopsisHeight, scene.action(description, "Читать полностью").size.height)
    }

    private fun RenderSession.checkEpisodeGrid() {
        scrollTo("Серии")
        scene.assertAbsent("Серия 1")
        scene.click(scene.action("Серии"))
        settle()
        for (episode in 1..12) {
            val card = scene.action("Серия $episode")
            assertEquals("Clipped episode $episode", card.size.height.toFloat(), card.boundsInWindow.height, 1f)
        }
        press(Key.Escape)
        scene.focused("Серии")
        scene.assertAbsent("Серия 1")
    }

    @Test fun signedInTitleShowsListsRatingsAndVoiceSubscriptionsInASmallWindow() = runBlocking(Dispatchers.Swing) {
        val state = startAtTitle(3L, signedIn = true, downloadable = true)
        withScene(state, 960, 540) {
            settle()
            awaitLabel("В планах")
            awaitLabel("Добавить в любимые на сайте")
            scene.click(scene.action("Статус просмотра"))
            capture("lists")
            scene.assertNoDialogHeader("Статус просмотра")
            scene.action("Без статуса")
            scene.action("Просмотрено")
            press(Key.Escape)
            scene.assertAbsent("Ещё", "На сайт", "Видео о тайтле", "Рецензии", "Новости", "Все обсуждения")
            val badge = me.yummydroid.app.formatRating(checkNotNull(state.details?.info?.rating))
            scene.click(scene.action(badge))
            capture("rating")
            scene.action("Оценка 10")
            press(Key.Escape)
            scene.action(badge)
            openTitleMaterials()
            scene.assertNoDialogHeader("Материалы и обсуждения", "Любимые", "Статус просмотра", "Подписки на новые серии")
            scene.focused("Трейлеры")
            scene.assertAbsent("Оценить аниме")
            press(Key.Escape)
            scene.focused("Материалы")
            scene.assertAbsent("В коллекцию")
            listOf("В планах", "Любимые", "Скачать", "Подписки", "Материалы", "Поделиться").map {
                scene.action(it).boundsInWindow
            }.zipWithNext().forEach { (a, b) ->
                assertTrue(a.right <= b.left)
                assertEquals(a.top, b.top, 1f)
            }
            capture("signed-title")
            scene.assertAbsent("Серия 1")
            scene.click(scene.action("Серии"))
            capture("signed-episodes")
            assertTrue("Last episode clipped in a small window", scene.action("Серия 5").boundsInWindow.bottom <= 540f)
            press(Key.Escape)
            scene.focused("Серии")
            scene.click(scene.action("Подписки на новые серии"))
            awaitLabel("Подписаться")
            capture("voice-subscriptions")
            scene.rightClick(scene.action("Подписаться"))
            settle()
            assertEquals(3L, state.selected)
            scene.action("Статус просмотра")
        }
    }
}
