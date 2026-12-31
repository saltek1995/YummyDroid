package me.yummydroid.app.ui

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertHasNoClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeRight
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import me.yummydroid.app.data.ContentLanguage
import me.yummydroid.app.data.ReadingSummary
import me.yummydroid.app.data.UserProfile
import me.yummydroid.app.data.YummyAnimeRepository
import me.yummydroid.app.ui.theme.YummyDroidTheme
import okhttp3.Request
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowViewRootImpl

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = ComposeTestApplication::class, qualifiers = "w360dp-h720dp-mdpi")
class CommunityReadingFlowsTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val requests = CopyOnWriteArrayList<Request>()

    @Test
    @Config(qualifiers = "w640dp-h720dp-mdpi")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun largeNewsCardKeepsTheDateTogetherAndRejoinsTheBylineWhenWidened() {
        val width = mutableStateOf(296.dp)
        val title = CommunityReadingRenderFixture.NEWS
        val author = "Вероника Снежная"
        val date = "25.12.2026 16:00"
        val entry = ReadingSummary(71, title, author, 1798203600L, "")
        var opened = false
        compose.setContent {
            CompositionLocalProvider(
                LocalAppNavigationController provides remember { AppNavigationController() },
                LocalDensity provides Density(LocalDensity.current.density, fontScale = 1.6f),
            ) {
                YummyDroidTheme {
                    ReadingListEntry(entry, false, title, date, "", Modifier.width(width.value)) { opened = true }
                }
            }
        }
        fun layout(text: String): TextLayoutResult {
            val result = mutableListOf<TextLayoutResult>()
            compose.onNodeWithText(text, useUnmergedTree = true)
                .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(result) }
            return result.single()
        }
        val headline = layout(title)
        assertTrue(headline.lineCount <= 4)
        assertFalse(headline.isLineEllipsized(headline.lineCount - 1))
        assertEquals(1, layout(date).lineCount)
        val by = compose.onNodeWithText(author, useUnmergedTree = true).getUnclippedBoundsInRoot()
        val stamp = compose.onNodeWithText(date, useUnmergedTree = true).getUnclippedBoundsInRoot()
        assertTrue(stamp.top >= by.bottom)
        assertEquals(by.left, stamp.left)
        compose.runOnIdle { width.value = 590.dp }
        assertEquals(1, layout("$author  ·  $date").lineCount)
        compose.onNodeWithText(title).assertHasClickAction().performClick()
        compose.runOnIdle { assertTrue(opened) }
    }

    @Test
    fun guestCanContinueAfterADuplicatePageRetryAnArticleAndOpenLinkedAnime() {
        val repository = repository { request ->
            when (request.url.encodedPath) {
                "/posts" -> {
                    val count = if (request.url.queryParameter("skip") == "20") 1 else 10
                    val id = if (count == 1) 2 else 1
                    List(count) { """{"id":$id,"title":"Post $id","content_preview":"Teaser $id"}""" }
                        .joinToString(prefix = "[", postfix = "]")
                }
                "/posts/2" -> if (requests.count { it.url.encodedPath == "/posts/2" } == 1) {
                    """{"id":3}"""
                } else {
                    """{"id":2,"content":"<p>Complete article</p>","animes":[{"anime_id":72,"title":"Film"}],
                        "likes":{"likes":27,"dislikes":3}}"""
                }
                else -> error("Unexpected request")
            }
        }
        var opened: Long? = null
        compose.setContent {
            Fixture(repository, open = { opened = it }) {
                AnimeNews(repository, 18) { error("Unexpected dismissal") }
            }
        }
        awaitText("Load more")
        compose.onNodeWithText("Reviews").assertDoesNotExist()
        compose.onNodeWithText("Write a post").assertDoesNotExist()
        compose.onNodeWithContentDescription("Write a post").assertDoesNotExist()
        compose.onNodeWithText("Load more").performClick()
        awaitText("Teaser 2")
        compose.onNodeWithText("Post 2").performClick()
        awaitText("Retry")
        compose.onNodeWithText("Retry").performClick()
        awaitText("Complete article")
        compose.onNodeWithContentDescription("Edit post").assertDoesNotExist()
        compose.onNodeWithContentDescription("Like · 27").assertIsDisplayed().assertHasNoClickAction()
        compose.onNodeWithContentDescription("Dislike · 3").assertIsDisplayed().assertHasNoClickAction()
        compose.onNodeWithText("Film").performClick()
        compose.runOnIdle { assertEquals(72L, opened) }
        assertEquals(listOf("0", "10", "20"), requests.take(3).map { it.url.queryParameter("skip") })
        assertTrue(requests.take(3).all { it.url.queryParameter("anime_id") == "18" })
        assertTrue(requests.all { it.method == "GET" && it.header("Authorization") == null })
    }

    @Test
    fun allReviewsOpenTheReviewEndpointAndRespectDisabledComments() {
        val repository = repository { request ->
            when (request.url.encodedPath) {
                "/reviews" -> """[{"review_id":7,"anime_id":18,"anime":{"title":"First title"}}]"""
                "/reviews/7" -> """{"review_id":7,"anime_id":18,"text_html":"Full review","commentable":false}"""
                else -> error("Unexpected request")
            }
        }
        var dismissed = false
        compose.setContent {
            Fixture(repository) { CommunityReviews(repository) { dismissed = true } }
        }
        awaitText("First title")
        assertPage("Reviews")
        compose.onNodeWithText("News").assertDoesNotExist()
        compose.onNodeWithContentDescription("Category").assertDoesNotExist()
        compose.onNodeWithText("First title").performClick()
        awaitText("Full review")
        compose.onNodeWithText("Reviews").assertDoesNotExist()
        assertPage("Review")
        compose.onNodeWithText("Comments").assertDoesNotExist()
        compose.onNodeWithContentDescription("Comments").assertDoesNotExist()
        compose.onNodeWithContentDescription("Edit review").assertDoesNotExist()
        pressPageBack()
        compose.onNodeWithText("Full review").assertDoesNotExist()
        assertPage("Reviews")
        compose.onNodeWithText("First title").assertIsDisplayed()
        compose.runOnIdle { assertFalse(dismissed) }
        pressPageBack()
        compose.runOnIdle { assertTrue(dismissed) }
        assertEquals(listOf("/reviews", "/reviews/7"), requests.map { it.url.encodedPath })
    }

    @Test
    fun guestCanReadVideoDetailsAndReturnThroughTheAuthorsListWithoutReloading() {
        val repository = repository { request ->
            when (request.url.encodedPath) {
                "/bloggers" -> """{"bloggers":[{"id":7,"nickname":"Reporter","videos_count":1}]}"""
                "/bloggers/videos" -> {
                    check(request.url.queryParameter("blogger_id") == "7")
                    """[{"id":8,"title":"Studio tour","descriptions":{"big":"Behind the scenes"}}]"""
                }
                else -> error("Unexpected request")
            }
        }
        var exits = 0
        compose.setContent {
            Fixture(repository) { CommunityBloggers(repository, null, onDismiss = { exits++ }) }
        }
        awaitText("Reporter")
        assertPage("Video bloggers")
        compose.onNodeWithText("Reporter").performClick()
        awaitText("Studio tour")
        assertPage("Reporter")
        compose.onNodeWithText("Subscribe").assertDoesNotExist()
        compose.onNodeWithText("Studio tour").performClick()
        assertPage("Videos")
        compose.onNodeWithText("Behind the scenes").assertIsDisplayed()
        pressPageBack()
        assertPage("Reporter")
        compose.onNodeWithText("Studio tour").assertHasClickAction().assertIsDisplayed()
        pressPageBack()
        assertPage("Video bloggers")
        compose.onNodeWithText("Reporter").assertHasClickAction().assertIsDisplayed()
        compose.runOnIdle { assertEquals(0, exits) }
        pressPageBack()
        compose.runOnIdle { assertEquals(1, exits) }
        assertEquals(listOf("/bloggers", "/bloggers/videos"), requests.map { it.url.encodedPath })
        assertTrue(requests.all { it.method == "GET" && it.header("Authorization") == null })
    }

    @Test
    fun newsKeepsItsCategoryAndPositionAfterSwipingAndReadingTheLastPost() {
        val repository = repository { request ->
            when (request.url.encodedPath) {
                "/posts/categories" -> """[{"id":1,"title":"Anime news","uri":"anime_news"}]"""
                "/posts" -> if (request.url.queryParameter("category") == "anime_news") {
                    (1..9).joinToString(prefix = "[", postfix = "]") {
                        """{"id":$it,"title":"Post $it","content_preview":"${"Long preview ".repeat(12)}"}"""
                    }
                } else "[]"
                "/posts/9" -> """{"id":9,"content":"<p>Last article</p>"}"""
                else -> error("Unexpected request")
            }
        }
        compose.setContent {
            Fixture(repository) { CommunityReading(repository, null) { error("Unexpected dismissal") } }
        }
        awaitText("No news yet")
        compose.onNodeWithContentDescription("Category").performClick()
        awaitDialogOption("Anime news").performClick()
        awaitText("Post 1")
        val list = compose.onNode(hasScrollToIndexAction())
        list.performScrollToNode(hasText("Post 9"))
        swipeInFeed("News", compose.onNodeWithText("Post 9"), left = true)
        compose.onNodeWithText("Reviews").assertDoesNotExist()
        compose.onNodeWithText("Post 9").assertIsDisplayed().performClick()
        awaitText("Last article")
        assertPage("News article")
        pressPageBack()
        assertPage("News")
        compose.onNodeWithText("Post 9").assertIsDisplayed()
        compose.onNodeWithContentDescription("Category").assertIsSelected()
        compose.onNodeWithContentDescription("Sorting").performClick()
        awaitDialogOption("Newest first").assertIsSelected()
        compose.runOnIdle { pressDialogBack() }
        assertPage("News")
        assertEquals(listOf("/posts", "/posts/categories", "/posts", "/posts/9"),
            requests.map { it.url.encodedPath })
    }

    @Test
    fun reviewsKeepTheirOwnSortOrderAfterSwiping() {
        val repository = repository { request ->
            check(request.url.encodedPath == "/reviews")
            val sort = request.url.queryParameter("sort")
            """[{"review_id":7,"anime_id":18,"anime":{"title":"Review $sort"}}]"""
        }
        compose.setContent {
            Fixture(repository) { CommunityReviews(repository) { error("Unexpected dismissal") } }
        }
        awaitText("Review new")
        compose.onNodeWithContentDescription("Sorting").performClick()
        awaitDialogOption("Best first").performClick()
        awaitText("Review top")
        swipeInFeed("Reviews", compose.onNodeWithText("Review top"), left = false)
        compose.onNodeWithText("Review top").assertIsDisplayed()
        compose.onNodeWithContentDescription("Category").assertDoesNotExist()
        compose.onNodeWithText("News").assertDoesNotExist()
        assertEquals(listOf("new", "top"), requests.map { it.url.queryParameter("sort") })
        assertTrue(requests.all { it.url.encodedPath == "/reviews" })
    }

    private fun swipeInFeed(title: String, row: SemanticsNodeInteraction, left: Boolean) {
        // Restore the activity's focus after the picker window closes in Robolectric.
        focusActivity()
        assertPage(title)
        val rowId = row.fetchSemanticsNode().id
        val before = requests.map { it.url.encodedPath }
        // Keep the entire gesture inside one clickable row. A horizontal drag is not an article tap.
        row.assertIsDisplayed().assertHasClickAction().performTouchInput {
            if (left) swipeLeft() else swipeRight()
        }
        assertPage(title)
        assertEquals(rowId, row.fetchSemanticsNode().id, "$title swipe replaced the feed row")
        assertEquals(before, requests.map { it.url.encodedPath }, "$title swipe dispatched a request")
    }

    private fun assertPage(title: String) {
        compose.onNode(isDialog()).assertDoesNotExist()
        compose.onNodeWithText(title).assertIsDisplayed()
        compose.onNodeWithContentDescription("Back").assertDoesNotExist()
    }

    private fun pressPageBack() {
        compose.runOnIdle { compose.activity.onBackPressedDispatcher.onBackPressed() }
    }

    private fun focusActivity() {
        compose.runOnIdle {
            val decor = compose.activity.window.decorView
            Shadow.extract<ShadowViewRootImpl>(decor.parent).callWindowFocusChanged(true)
            decor.requestFocusFromTouch()
        }
    }

    @Test
    fun horizontalArrowsKeepFocusInTheNewsList() {
        val repository = repository { request ->
            check(request.url.encodedPath == "/posts")
            """[{"id":7,"title":"First post"},{"id":8,"title":"Second post"}]"""
        }
        compose.setContent {
            Fixture(repository) { CommunityReading(repository, null) { error("Unexpected dismissal") } }
        }
        awaitText("First post")
        focusActivity()
        compose.onNodeWithText("First post").performSemanticsAction(SemanticsActions.RequestFocus)
            .assertIsFocused().performKeyInput { pressKey(Key.DirectionRight) }
            .assertIsFocused().performKeyInput { pressKey(Key.DirectionDown) }
        compose.onNodeWithText("Second post").assertIsFocused()
            .performKeyInput { pressKey(Key.DirectionLeft) }.assertIsFocused()
        compose.onNodeWithText("Reviews").assertDoesNotExist()
        assertEquals(listOf("/posts"), requests.map { it.url.encodedPath })
    }

    @Test
    fun unsentPostRetainsFieldsCategoryAndAnimeAfterSessionFailureAndRecreation() {
        val repository = repository { request ->
            when (request.url.encodedPath) {
                "/posts" -> "[]"
                "/posts/categories" -> """[{"id":1,"title":"Anime news","uri":"anime_news"}]"""
                else -> error("Unexpected request")
            }
        }
        val restoration = StateRestorationTester(compose)
        restoration.setContent {
            Fixture(repository, UserProfile(42, "Reviewer", "")) {
                AnimeNews(repository, 18) { error("Unexpected dismissal") }
            }
        }
        awaitText("No news yet")
        compose.onNodeWithContentDescription("Write a post").performClick()
        val category = awaitDialogOption("Anime news")
        compose.onNodeWithText("Submit post").assertHasNoClickAction()
        compose.onNode(hasSetTextAction() and hasText("Title")).performTextInput("Festival")
        compose.onNode(hasSetTextAction() and hasText("Post text")).performTextInput("Opening day")
        category.performScrollTo().performClick()
        compose.onNodeWithText("Submit post").performClick()
        awaitText("Submit this post for publication?")
        compose.onNodeWithText("Send").performClick()
        awaitText("Could not save your post. Try again.")
        restoration.emulateSavedInstanceStateRestore()
        awaitDialogOption("Anime news").assertIsSelected()
        compose.onNode(hasSetTextAction() and hasText("Festival")).assertExists()
        compose.onNode(hasSetTextAction() and hasText("Opening day")).assertExists()
        compose.onNodeWithText("Anime #18").assertExists()
        compose.onNodeWithText("Submit post").assertHasClickAction()
        compose.onNodeWithText("Cancel").performClick()
        awaitText("Discard your unsaved changes?")
        compose.onNodeWithText("Continue").assertIsDisplayed().performClick()
        awaitDialogOption("Anime news").assertIsSelected()
        compose.onNode(hasSetTextAction() and hasText("Opening day")).assertExists()
        compose.onNodeWithText("Cancel").performClick()
        awaitText("Discard your unsaved changes?")
        compose.onNodeWithText("Discard").performClick()
        compose.onNodeWithText("Opening day").assertDoesNotExist()
        assertTrue(requests.all { it.method == "GET" })
    }

    @Composable
    private fun Fixture(
        repository: YummyAnimeRepository,
        viewer: UserProfile? = null,
        open: (Long) -> Unit = {},
        content: @Composable () -> Unit,
    ) {
        CompositionLocalProvider(
            LocalAppNavigationController provides remember { AppNavigationController() },
            LocalUiLanguage provides ContentLanguage.English,
            LocalCommunity provides remember { CommunityContext(repository, viewer) { _, _ -> } },
            LocalOpenCommunityAnime provides open,
        ) { YummyDroidTheme { content() } }
    }

    private fun repository(response: (Request) -> String) =
        YummyAnimeRepository(api = profileNavigationApi { request ->
            requests += request
            response(request)
        })

    private fun awaitText(text: String) {
        compose.waitUntil(timeoutMillis = 5_000) {
            compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun awaitDialogOption(text: String): SemanticsNodeInteraction {
        val option = hasText(text) and hasAnyAncestor(isDialog())
        compose.waitUntil(timeoutMillis = 5_000) { compose.onAllNodes(option).fetchSemanticsNodes().isNotEmpty() }
        return compose.onNode(option)
    }
}
