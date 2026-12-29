package me.yummydroid.app.ui

import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.Density
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.swing.Swing
import kotlinx.coroutines.withTimeout
import me.yummydroid.app.data.ReadingOrder
import me.yummydroid.app.data.ReviewSession
import me.yummydroid.app.data.ReviewStatus
import org.junit.Rule
import org.junit.rules.TemporaryFolder

@OptIn(ExperimentalComposeUiApi::class, InternalComposeUiApi::class)
class DesktopReviewProfileTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test
    fun guestCanVisitBothAuthorsAndReturnToTheSameDiscussionAndReview() = runBlocking(Dispatchers.Swing) {
        val requests = CopyOnWriteArrayList<String>()
        val api = offlineCommunityApi { request ->
            assertNull(request.header("Authorization"))
            val path = request.url.encodedPath
            requests += path
            when (path) {
                "/anime", "/anime/3/recommendations" -> "[]"
                "/anime/3" -> """{"anime_id":3,"title":"Город"}"""
                "/comments/anime/3" -> """{"comments":[]}"""
                "/anime/3/reviews" -> """{"reviews":[{"review_id":7,"anime_id":3,"type":"approved",
                    "author":{"id":12,"nickname":"Лена"},"text_preview":"Вечер у причала"}],"can_add":true}"""
                "/reviews/7" -> """{"review_id":7,"anime_id":3,"type":"approved","commentable":true,
                    "author":{"id":12,"nickname":"Лена"},"text_html":"<p>История города</p>"}"""
                "/comments/review/7" -> """{"comments":[{"id":71,"user_id":17,"name":"Мика","text":"Согласна"}]}"""
                "/users/id12" -> """{"id":12,"nickname":"Лена"}"""
                "/users/id17" -> """{"id":17,"nickname":"Мика"}"""
                else -> error("Unexpected request: $path")
            }
        }
        val state = DesktopState(
            this, DesktopCatalog(api), DesktopShelf(temporary.newFolder()), DesktopPlayback(),
            DesktopDownloads(this, temporary.newFolder()),
        )
        state.start()
        state.open(3)
        val scene = ImageComposeScene(960, 600, Density(1f), coroutineContext = coroutineContext) {
            DesktopContent(state)
        }
        try {
            var time = 0L
            fun settle() {
                repeat(5) {
                    scene.render(time).close()
                    time += 200_000_000L
                }
            }
            fun nodes(node: SemanticsNode): List<SemanticsNode> = listOf(node) + node.children.flatMap(::nodes)
            // The title behind the review also has a clickable "Комментарии" accordion.
            // Restrict input to the top dialog and its article discussion action.
            fun find(label: String) = nodes(scene.semanticsOwners.last().rootSemanticsNode).firstOrNull {
                !it.boundsInRoot.isEmpty && SemanticsActions.OnClick in it.config &&
                    (label != "Комментарии" || label in it.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty()) &&
                    (it.config.getOrNull(SemanticsProperties.Text).orEmpty().any { text -> text.text == label } ||
                        label in it.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty())
            }
            suspend fun action(label: String): SemanticsNode = withTimeout(5_000) {
                settle()
                while (find(label) == null) {
                    delay(5)
                    settle()
                }
                checkNotNull(find(label))
            }
            suspend fun click(label: String) {
                assertTrue(action(label).config[SemanticsActions.OnClick].action!!.invoke())
                settle()
            }
            fun back() {
                scene.sendKeyEvent(KeyEvent(Key.Escape, KeyEventType.KeyDown))
                scene.sendKeyEvent(KeyEvent(Key.Escape, KeyEventType.KeyUp))
                settle()
            }
            click("Материалы и обсуждения")
            click("Рецензии")
            val navigation = checkNotNull(state.accountNavigation)
            val page = state.mainPage as ClientAccountPage.Reviews
            assertEquals(3L, page.animeId)
            assertNull(state.panel)
            action("Вечер у причала")
            assertNull(find("Написать рецензию"))
            click("Вечер у причала")
            action("Комментарии")
            val scroll = page.browser.articleScroll
            suspend fun visit(name: String, id: Long) {
                click(name)
                action("Статистика просмотров")
                val person = navigation.overlays.single() as ClientAccountPage.Person
                assertEquals(id, person.id)
                assertNull(find("Написать"))
                back()
                assertTrue(navigation.overlays.isEmpty())
                assertSame(page, state.mainPage)
                assertSame(navigation, state.accountNavigation)
                assertSame(scroll, page.browser.articleScroll)
                assertEquals(7L, page.browser.current(null)?.id)
            }
            visit("Лена", 12L)
            click("Комментарии")
            visit("Мика", 17L)
            action("Мика")
            back()
            action("Комментарии")
            back()
            assertTrue(action("Вечер у причала").config[SemanticsProperties.Focused])
            back()
            assertNull(state.panel)
            assertTrue(action("Рецензии").config[SemanticsProperties.Focused])
            back()
            action("Материалы и обсуждения")
            assertEquals(3L, state.selected)
            for (path in listOf("/anime/3/reviews", "/reviews/7", "/comments/review/7")) {
                assertEquals(1, requests.count { it == path }, path)
            }
        } finally {
            scene.close()
        }
    }

    @Test
    fun titleFeedSurvivesNavigationButNeverCrossesTitlesSortsOrSessions() = runBlocking {
        val fixture = DesktopReviewFixture()
        val api = offlineCommunityApi(fixture::response)
        val viewer = ReviewSession(api, 42) { "offline-session" }
        val changes = ReadingChanges()
        val browser = ReadingBrowserState()
        fun feed(id: Long = 3, session: ReviewSession = viewer) = browser.retainedFeed(
            desktopReadingPages(api, session), browser.query(ReadingRoute(false, id, null, 42)), changes,
        )
        val original = feed()
        original.feed.load()
        assertTrue(original.canWrite)
        assertSame(original, feed())
        assertNotSame(original, feed(4))
        val restored = feed()
        browser.order = ReadingOrder.Best
        val sorted = feed()
        assertNotSame(restored, sorted)
        changes.changed(7)
        val revised = feed()
        assertNotSame(sorted, revised)
        val signedInAgain = feed(session = ReviewSession(api, 42) { "new-session" })
        assertNotSame(revised, signedInAgain)
        val guest = browser.retainedFeed(
            desktopReadingPages(api), browser.query(ReadingRoute(false, 3, null, null)), null,
        )
        assertNotSame(signedInAgain, guest)
        assertFalse(guest.canWrite)
    }
}
