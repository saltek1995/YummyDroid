package me.yummydroid.app.ui

import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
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
import me.yummydroid.app.ui.theme.YummyDroidTheme

@OptIn(ExperimentalComposeUiApi::class, InternalComposeUiApi::class)
class DesktopDialogGeometryTest {
    @Test
    fun communityPagesFillTheWindowAndKeepTheirLayoutAcrossLoadingAndRepeatedSwitches() {
        for ((width, height) in listOf(360 to 320, 960 to 600)) checkCommunity(width, height)
    }

    private fun checkCommunity(width: Int, height: Int) = runBlocking(Dispatchers.Swing) {
        val release = CountDownLatch(1)
        val collections = DesktopCommunityState()
        val news = ReadingBrowserState()
        val reviews = ReadingBrowserState()
        val destination = mutableStateOf(SiteMenuAction.News)
        val api = offlineCommunityApi { request ->
            when (request.url.encodedPath) {
                "/posts" -> """[{"id":7,"title":"Премьера"}]"""
                "/reviews" -> """[{"review_id":7,"anime_id":17,"anime":{"title":"Прощание с летом"}}]"""
                "/collection" -> {
                    check(release.await(10, TimeUnit.SECONDS))
                    (1..20).joinToString(prefix = "[", postfix = "]") { """{"id":$it,"title":"Подборка $it"}""" }
                }
                else -> error("Unexpected request: ${request.url}")
            }
        }
        val pages = desktopReadingPages(api)
        news.retainedFeed(pages, news.query(ReadingRoute(true, null, null, null)), null).load()
        reviews.retainedFeed(pages, reviews.query(ReadingRoute(false, null, null, null)), null).load()
        val scene = ImageComposeScene(width, height, Density(1f), coroutineContext = coroutineContext) {
            YummyDroidTheme {
                when (destination.value) {
                    SiteMenuAction.News -> news.News(api, null, null, {}, {}, {})
                    SiteMenuAction.Reviews -> reviews.Reviews(api, null, null, null, null, {}, {}, {})
                    SiteMenuAction.Collections -> DesktopCommunity(api, null, null, {}, {}, browser = collections)
                    else -> error("Unexpected location")
                }
            }
        }
        try {
            var time = 0L
            suspend fun render() {
                yield()
                time += 16_000_000L
                scene.render(time).close()
            }
            repeat(12) { render() }
            val previousBounds = mutableMapOf<SiteMenuAction, androidx.compose.ui.geometry.Rect>()
            suspend fun advance(frames: Int) {
                val section = destination.value
                val inCollections = section == SiteMenuAction.Collections
                val row = if (section == SiteMenuAction.News) "Премьера" else "Прощание с летом"
                val otherRow = if (section == SiteMenuAction.News) "Прощание с летом" else "Премьера"
                withTimeout(5_000) {
                    while (scene.visible().none { if (inCollections) it.isCollectionSearch() else it.hasText(row) }) render()
                }
                repeat(frames) {
                    render()
                    val nodes = scene.visible()
                    val context = "${width}x$height at ${time / 1_000_000} ms, $section"
                    assertTrue(nodes.none { SemanticsProperties.PaneTitle in it.config }, context)
                    if (inCollections) {
                        val search = nodes.single { it.isCollectionSearch() }.boundsInWindow
                        assertEquals(previousBounds.getOrPut(section) { search }, search, context)
                    } else {
                        val title = russianText(section.labelResource())
                        val heading = nodes.single { it.hasText(title) }.boundsInWindow
                        assertTrue(nodes.none {
                            SemanticsActions.OnClick in it.config &&
                                "Назад" in it.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty()
                        }, context)
                        val list = nodes.single { SemanticsActions.ScrollToIndex in it.config }.boundsInWindow
                        val gutter = shelfHorizontalPadding(width.dp).value
                        assertEquals(width / 2f, heading.center.x, 1f, "$context $heading")
                        assertTrue(heading.bottom <= list.top, "$context $heading")
                        assertEquals(gutter, list.left, 1f, context)
                        // The list reserves a separate strip for the desktop scrollbar.
                        assertTrue(list.right in (width - gutter - 12f)..(width - gutter), "$context $list")
                        assertTrue(list.bottom >= height - gutter, "$context $list")
                        assertEquals(previousBounds.getOrPut(section) { list }, list, context)
                        assertTrue(nodes.any { it.hasText(row) }, context)
                        val otherTitle = if (section == SiteMenuAction.News) "Рецензии" else "Новости"
                        assertTrue(nodes.none { it.hasText(otherRow) || it.hasText(otherTitle) }, context)
                    }
                    assertTrue(nodes.none { it.config.getOrNull(SemanticsProperties.Role) == Role.Tab }, context)
                }
            }
            suspend fun show(section: SiteMenuAction, frames: Int) {
                destination.value = section
                advance(frames)
            }
            advance(6)
            show(SiteMenuAction.Reviews, 8)
            show(SiteMenuAction.Collections, 8)
            assertTrue(scene.visible().any { SemanticsProperties.ProgressBarRangeInfo in it.config })
            release.countDown()
            withTimeout(5_000) {
                while (scene.visible().none { it.hasText("Подборка 1") }) advance(1)
            }
            advance(36)
            assertTrue(collections.collections.scroll.canScrollForward)
            val firstRow = scene.visible().first { it.hasText("Подборка 1") }.boundsInWindow

            // Every destination retains its own geometry when the menu opens it again.
            repeat(2) {
                show(SiteMenuAction.Reviews, 6)
                show(SiteMenuAction.News, 6)
                show(SiteMenuAction.Collections, 6)
            }
            advance(44)
            assertEquals(firstRow, scene.visible().first { it.hasText("Подборка 1") }.boundsInWindow)
        } finally {
            release.countDown()
            scene.close()
        }
    }

    private fun SemanticsNode.descendants(): List<SemanticsNode> = listOf(this) + children.flatMap { it.descendants() }

    private fun ImageComposeScene.visible() =
        semanticsOwners.flatMap { it.rootSemanticsNode.descendants() }.filterNot { it.boundsInRoot.isEmpty }

    private fun SemanticsNode.hasText(label: String) =
        config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == label }

    private fun SemanticsNode.isCollectionSearch() =
        "Поиск в загруженных коллекциях" in config.getOrNull(SemanticsProperties.ContentDescription).orEmpty()
}
