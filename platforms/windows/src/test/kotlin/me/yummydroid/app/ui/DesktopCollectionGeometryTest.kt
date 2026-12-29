package me.yummydroid.app.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.Density
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.swing.Swing
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import me.yummydroid.app.data.YummyAnimeApi
import me.yummydroid.app.ui.theme.YummyDroidTheme

@OptIn(ExperimentalComposeUiApi::class, InternalComposeUiApi::class)
class DesktopCollectionGeometryTest {
    @Test
    fun searchFitsItsResultsAndKeepsFieldAndFooterAccessible() = checkPanel(
        title = "Добавить аниме",
        reply = (1..18).joinToString(prefix = "[", postfix = "]") { """{"anime_id":$it,"title":"Аниме $it"}""" },
        content = { CollectionLookupDialog(collectionLookup(it, null), emptySet(), {}, {}, onRemove = {}) },
    ) { release ->
        awaitText("Введите минимум 2 символа")
        val hint = panel()
        edit("Аниме")
        // The request must start without Enter. The server is blocked until we release it.
        awaitLoading()
        awaitText("Идёт поиск…")
        release.countDown()
        awaitText("Аниме 1")
        assertTrue(panel().height > hint.height && panel().width >= hint.width)
        edit("")
        awaitText("Введите минимум 2 символа")
        assertEquals(hint, panel())
    }

    @Test
    fun emptyTitleCollectionsStayInTheWindowWithoutPersonalActionsForGuests() = checkPanel(
        title = "Коллекции с этим аниме", mainPage = true, expectedPath = "/anime/17/collections",
        reply = "[]",
        content = { api ->
            val browser = remember { DesktopCommunityState(animeId = 17) }
            DesktopCommunity(api, null, null, {}, {}, browser = browser)
        },
    ) { release ->
        awaitLoading()
        release.countDown()
        awaitText("Это аниме пока не добавили ни в одну коллекцию")
        assertTrue(nodes.none {
            "Создать коллекцию" in it.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty() ||
                it.config.getOrNull(SemanticsProperties.Text).orEmpty().any { text -> text.text == "Мои коллекции" }
        })
    }

    @Test
    fun ownerSearchKeepsItsPositionWhenTheSavedPageLoadsAndFiltersToNothing() = checkPanel(
        title = "Коллекции пользователя", mainPage = true,
        reply = (1..20).joinToString(prefix = "[", postfix = "]") {
            val count = if (it == 9) ""","count":124""" else ""
            """{"id":$it,"owner":{"id":17,"nickname":"Мира"},"title":"Подборка $it"$count}"""
        },
        content = { api ->
            val browser = remember { DesktopCollectionListState().apply { scroll.requestScrollToItem(8) } }
            DesktopOwnerCollections(api, null, null, 17, {}, {}, collections = browser)
        },
    ) { release ->
        awaitLoading()
        release.countDown()
        awaitText("Подборка 9")
        val first = card("Подборка 9")
        val second = card("Подборка 10")
        fun SemanticsNode.labels() = config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text }
        assertTrue("124 аниме • Мира" in first.labels(), first.labels().toString())
        assertTrue("Мира" in second.labels(), second.labels().toString())
        assertTrue(second.labels().none { "0 аниме" in it })
        assertEquals(first.positionInRoot.y, second.positionInRoot.y)
        assertTrue(second.positionInRoot.x > first.positionInRoot.x + first.size.width)
        assertEquals(first.size.width / AnimeCardPosterAspectRatio, first.size.height.toFloat(), 1f)
        assertTrue(nodes.none { SemanticsActions.SetText in it.config })
        val toggle = nodes.single {
            "Поиск в загруженных коллекциях" in it.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty()
        }
        assertTrue(toggle.config[SemanticsActions.OnClick].action!!.invoke())
        repeat(5) { render() }
        edit("Зима")
        awaitText("Среди загруженных ничего не найдено")
        edit("")
        awaitText("Подборка 1")
    }

    @Test
    fun collectionAndProfileKeepTheirBoundsAfterLoading() {
        checkPanel(
            title = "Коллекция", mainPage = true,
            reply = """{"id":7,"title":"Классика","animes":[{"anime_id":2,"title":"Кино"}]}""",
            content = { DesktopCollectionViewer(it, null, null, remember { DesktopSelectedCollection(7) }, {}, {}, {}) },
        ) { release ->
            awaitLoading()
            release.countDown()
            awaitText("Классика")
        }
        checkPanel(
            title = "Профиль", reply = """{"id":7,"nickname":"Аня","about":"Кино"}""",
            content = { api -> DesktopDialog("Профиль", {}) { ProfileDetails(api, 7) } },
        ) { release ->
            awaitLoading()
            release.countDown()
            awaitText("Аня")
        }
    }

    private fun checkPanel(
        title: String, reply: String, mainPage: Boolean = false, content: @Composable (YummyAnimeApi) -> Unit,
        expectedPath: String? = null,
        exercise: suspend Panel.(CountDownLatch) -> Unit,
    ) = runBlocking(Dispatchers.Swing) {
        for ((width, height) in listOf(360 to 320, 960 to 600)) {
            val release = CountDownLatch(1)
            val api = offlineCommunityApi {
                if (expectedPath != null) assertEquals(expectedPath, it.url.encodedPath)
                check(release.await(10, TimeUnit.SECONDS))
                reply
            }
            val scene = ImageComposeScene(width, height, Density(1f), coroutineContext = coroutineContext) {
                YummyDroidTheme { content(api) }
            }
            try {
                Panel(scene, title, mainPage).apply {
                    repeat(10) { render() }
                    val bounds = panel()
                    if (mainPage) {
                        assertEquals(width.toFloat(), bounds.width)
                        assertEquals(height.toFloat(), bounds.height)
                    } else assertTrue(bounds.top > 0 && bounds.bottom < height)
                    exercise(release)
                }
            } finally {
                release.countDown()
                scene.close()
            }
        }
    }

    private class Panel(private val scene: ImageComposeScene, private val title: String, private val mainPage: Boolean) {
        private var time = 0L
        var nodes = emptyList<SemanticsNode>()
            private set

        private fun SemanticsNode.descendants(): List<SemanticsNode> = listOf(this) + children.flatMap { it.descendants() }
        private fun SemanticsNode.hasText(label: String) =
            config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == label }

        fun card(title: String) = nodes.single { it.hasText(title) && SemanticsActions.OnClick in it.config }

        fun panel() = if (mainPage) {
            assertTrue(nodes.none { SemanticsProperties.PaneTitle in it.config })
            scene.semanticsOwners.single().rootSemanticsNode.boundsInWindow
        } else nodes.single { it.config.getOrNull(SemanticsProperties.PaneTitle) == title }.boundsInWindow
        private fun editor() = nodes.singleOrNull { SemanticsActions.SetText in it.config }
        private fun footer() = nodes.singleOrNull { it.hasText("Готово") }?.boundsInWindow

        suspend fun render() {
            yield()
            time += 16_000_000L
            scene.render(time).close()
            nodes = scene.semanticsOwners.flatMap { it.rootSemanticsNode.descendants() }.filterNot { it.boundsInRoot.isEmpty }
        }

        fun edit(text: String) {
            assertTrue(checkNotNull(editor()).config[SemanticsActions.SetText].action!!.invoke(AnnotatedString(text)))
        }

        suspend fun awaitText(text: String) = await { it.hasText(text) }
        suspend fun awaitLoading() = await { SemanticsProperties.ProgressBarRangeInfo in it.config }

        private suspend fun await(matches: (SemanticsNode) -> Boolean) = withTimeout(5_000) {
            val bounds = panel()
            val fieldTop = editor()?.boundsInWindow?.top
            val bottom = footer()
            do {
                render()
                if (fieldTop == null || bottom == null) {
                    assertEquals(bounds, panel(), title)
                    assertEquals(fieldTop, editor()?.boundsInWindow?.top, title)
                    assertEquals(bottom, footer(), title)
                } else {
                    val field = checkNotNull(editor()).boundsInWindow
                    val done = checkNotNull(footer())
                    val area = panel()
                    assertEquals(bounds.center, area.center)
                    assertTrue(field.top > area.top && field.bottom <= done.top && done.bottom < area.bottom)
                    assertTrue(field.left > area.left && done.right < area.right)
                }
            } while (nodes.none(matches))
        }
    }
}
