package me.yummydroid.app.ui

import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.pointer.PointerButton
import androidx.compose.ui.input.pointer.PointerButtons
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.Density
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.swing.Swing
import kotlinx.coroutines.withTimeout
import me.yummydroid.app.data.ReadingOrder
import me.yummydroid.app.ui.theme.YummyDroidTheme

@OptIn(ExperimentalComposeUiApi::class, InternalComposeUiApi::class)
class DesktopCommunityTabsTest {
    @Test
    fun personalCollectionsPreserveSeparateSearchAndResetForAnotherViewer() {
        val browser = DesktopCommunityState()
        browser.collections.search("public")
        browser.showMine(42L, true)
        browser.collections.search("private")
        browser.showMine(42L, false)
        assertEquals("public", browser.collections.query)
        browser.showMine(42L, true)
        assertEquals("private", browser.collections.query)
        browser.collections.open(5L)
        assertFalse(browser.hasForeignCollections(42L))
        assertTrue(browser.hasForeignCollections(7L))
        assertTrue(browser.hasForeignCollections(null))
        browser.bindCollectionViewer(null)
        assertFalse(browser.hasForeignCollections(7L))
        assertFalse(browser.mine)
        assertEquals("public", browser.collections.query)
        browser.showMine(7L, true)
        assertEquals("", browser.collections.query)
        assertTrue(browser.collections.selected == null)
    }

    @Test
    fun usersOpenSearchForGuestsAndMembersWithoutChangingTheFriendsEntry() {
        for (viewer in listOf(null, 42L)) {
            val directory = ClientAccountPage.Person(directory = true)
            assertTrue(directory.routes(viewer).page is PeopleRoute.Search)
        }
        assertTrue(ClientAccountPage.Person().routes(42L).page is PeopleRoute.Friends)
    }

    @Test
    fun newsAndReviewsHaveSeparateHistoryAndSelection() {
        val navigation = DesktopAccountNavigation(DesktopPanel.Shortcuts)
        val news = ClientAccountPage.Posts()
        val reviews = ClientAccountPage.Reviews()
        navigation.show(news)
        news.browser.order = ReadingOrder.Best
        navigation.person(42L)
        val owner = navigation.pages.last()
        val ownerReviews = ClientAccountPage.Reviews(42L)
        navigation.show(ownerReviews)
        assertEquals(listOf(news, owner, ownerReviews), navigation.pages)
        navigation.dismiss(ownerReviews)
        navigation.dismiss(owner)
        assertTrue(navigation.pages.single() === news)
        assertEquals(ReadingOrder.Best, news.browser.order)
        navigation.dismiss(news)
        navigation.show(reviews)
        assertTrue(navigation.pages.single() === reviews)
        assertEquals(ReadingOrder.Newest, reviews.browser.order)
        navigation.dismiss(reviews)
        assertTrue(navigation.pages.isEmpty())
    }

    @Test
    fun newsArrowsAndDragsStayOnTheNewsPage() = withFeed {
        val row = action("Премьера")
        assertPage("Новости")
        assertTrue(visible().none { it.config.getOrNull(SemanticsProperties.Role) == Role.Tab })
        assertTrue(row.config[SemanticsActions.RequestFocus].action!!.invoke())
        arrow(Key.DirectionLeft)
        arrow(Key.DirectionRight)
        drag(action("Премьера"), -128f)
        drag(action("Премьера"), 128f)
        assertPage("Новости")
        assertEquals(listOf("/posts"), requests.toList())
    }

    @Test
    fun reviewArrowsAndDragsKeepTheLocalSortAndReturnToTheSameRow() = withFeed(review = true) {
        action("История маленького города")
        assertPage("Рецензии")
        assertTrue(visible().none { it.config.getOrNull(SemanticsProperties.Role) == Role.Tab })
        click("Сортировка")
        assertOnlyPane("Сортировка")
        assertTrue(action("Сначала новые").config[SemanticsProperties.Selected])
        click("Сначала лучшие")
        val row = action("Свет в окнах")
        assertTrue(action("Сортировка").config[SemanticsProperties.Focused])
        assertTrue(row.config[SemanticsActions.RequestFocus].action!!.invoke())
        arrow(Key.DirectionLeft)
        drag(action("Свет в окнах"), 128f)
        assertPage("Рецензии")
        click("Свет в окнах")
        action("Комментарии")
        assertPage("Рецензия")
        arrow(Key.Escape)
        assertPage("Рецензии")
        assertTrue(action("Свет в окнах").config[SemanticsProperties.Focused])
        // A semantics click alone leaves focus on the row, unlike opening the picker with the keyboard.
        assertTrue(action("Сортировка").config[SemanticsActions.RequestFocus].action!!.invoke())
        arrow(Key.Enter)
        assertTrue(action("Сначала лучшие").config[SemanticsProperties.Selected])
        assertTrue(action("Сначала лучшие").config[SemanticsProperties.Focused])
        arrow(Key.Escape)
        assertTrue(action("Сортировка").config[SemanticsProperties.Focused])
        assertEquals(listOf("/reviews", "/reviews", "/reviews/7"), requests.toList())
    }

    @Test
    fun movingFocusDoesNotChangeTheNewsOrderUntilSelection() = withFeed {
        action("Премьера")
        click("Сортировка")
        val first = action("Сначала новые")
        assertTrue(first.config[SemanticsProperties.Selected])
        assertTrue(first.config[SemanticsActions.RequestFocus].action!!.invoke())
        settle()
        arrow(Key.DirectionDown)
        assertTrue(action("Сначала старые").config[SemanticsProperties.Focused])
        assertTrue(action("Сначала новые").config[SemanticsProperties.Selected])
        assertOnlyPane("Сортировка")
        arrow(Key.Escape)
        assertEquals(listOf("/posts"), requests.toList())
        click("Сортировка")
        click("Сначала старые")
        action("Премьера")
        click("Сортировка")
        assertTrue(action("Сначала старые").config[SemanticsProperties.Selected])
        assertEquals(listOf("/posts", "/posts"), requests.toList())
    }

    @Test
    fun filtersOpenInADialogAndBackFromTheArticlePageRefocusesTheSelectedNews() = withFeed {
        action("Премьера")
        click("Категория")
        arrow(Key.DirectionRight)
        drag(action("Статьи"), 128f)
        assertOnlyPane("Категория")
        arrow(Key.Escape)
        assertPage("Новости")
        click("Премьера")
        action("Комментарии")
        assertPage("Новость")
        arrow(Key.DirectionLeft)
        arrow(Key.Escape)
        assertTrue(action("Премьера").config[SemanticsProperties.Focused])
        assertPage("Новости")
        assertTrue(requests.all { it.startsWith("/posts") })
        assertEquals(1, requests.count { it == "/posts" })
    }

    private fun withFeed(
        review: Boolean = false, test: suspend FeedScene.() -> Unit,
    ) = runBlocking(Dispatchers.Swing) {
        val news = ReadingBrowserState()
        val reviews = ReadingBrowserState()
        val requests = CopyOnWriteArrayList<String>()
        val posts = DesktopPostFixture()
        val reviewFixture = DesktopReviewFixture()
        val api = offlineCommunityApi { request ->
            val path = request.url.encodedPath
            requests += path
            when (path) {
                "/posts" -> """[{"id":7,"title":"Премьера"}]"""
                "/posts/7" -> """{"id":7,"title":"Премьера","content":"Анонс","commentable":true}"""
                "/posts/categories" -> posts.response(request)
                "/reviews" -> reviewFixture.response(request)
                "/reviews/7" -> """{"review_id":7,"anime_id":3,"type":"approved","text_html":"<p>Анонс</p>","commentable":true}"""
                else -> error("Unexpected request: ${request.url}")
            }
        }
        val scene = ImageComposeScene(960, 600, Density(1f), coroutineContext = coroutineContext) {
            YummyDroidTheme {
                if (review) reviews.Reviews(api, null, null, null, null, {}, {}, {})
                else news.News(api, null, null, {}, {}, {})
            }
        }
        try {
            FeedScene(scene, requests).test()
        } finally {
            scene.close()
        }
    }

    private class FeedScene(val scene: ImageComposeScene, val requests: List<String>) {
        private var time = 0L
        fun settle() {
            repeat(5) {
                scene.render(time).close()
                time += 200_000_000L
            }
        }
        fun assertOnlyPane(title: String) {
            assertEquals(listOf(title), visible().mapNotNull { it.config.getOrNull(SemanticsProperties.PaneTitle) })
        }
        fun assertPage(title: String) {
            val nodes = visible()
            assertTrue(nodes.none { SemanticsProperties.PaneTitle in it.config })
            assertTrue(nodes.any { node ->
                node.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == title }
            }, "Missing page title $title")
            assertTrue(nodes.none {
                SemanticsActions.OnClick in it.config &&
                    "Назад" in it.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty()
            }, "Unexpected Back action on $title")
        }
        fun descendants(node: SemanticsNode): List<SemanticsNode> = listOf(node) + node.children.flatMap(::descendants)
        fun visible() = scene.semanticsOwners.flatMap { descendants(it.rootSemanticsNode) }.filterNot { it.boundsInRoot.isEmpty }
        suspend fun action(label: String): SemanticsNode = withTimeout(5_000) {
            var result: SemanticsNode?
            do {
                settle()
                result = visible().find { node ->
                    SemanticsActions.OnClick in node.config && (
                        node.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == label } ||
                            label in node.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty()
                        )
                }
                if (result == null) delay(5)
            } while (result == null)
            checkNotNull(result)
        }
        suspend fun click(label: String) {
            assertTrue(action(label).config[SemanticsActions.OnClick].action!!.invoke())
            settle()
        }
        fun arrow(key: Key) {
            scene.sendKeyEvent(KeyEvent(key, KeyEventType.KeyDown))
            scene.sendKeyEvent(KeyEvent(key, KeyEventType.KeyUp))
            settle()
        }
        fun drag(from: SemanticsNode, distance: Float) {
            val start = from.boundsInWindow.center
            val held = PointerButtons(isPrimaryPressed = true)
            scene.sendPointerEvent(PointerEventType.Press, start, buttons = held, button = PointerButton.Primary)
            for (i in 1..4) scene.sendPointerEvent(PointerEventType.Move, start + Offset(distance * i / 4f, 0f), buttons = held)
            settle()
            scene.sendPointerEvent(PointerEventType.Release, start + Offset(distance, 0f), buttons = PointerButtons(),
                button = PointerButton.Primary)
            settle()
        }
    }
}
