package me.yummydroid.app.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.InputModeManager
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertHasNoClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeRight
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.util.concurrent.CopyOnWriteArrayList
import me.yummydroid.app.data.AuthStorage
import me.yummydroid.app.data.ContentLanguage
import me.yummydroid.app.data.InterfaceMode
import me.yummydroid.app.data.UserProfile
import me.yummydroid.app.data.YummyAnimeApi
import me.yummydroid.app.data.YummyAnimeRepository
import me.yummydroid.app.isolatedAuthContext
import me.yummydroid.app.ui.theme.YummyDroidTheme
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class CommunityReadingDialogTest {
    @get:Rule val compose = createComposeRule()
    private val requests = CopyOnWriteArrayList<Request>()
    private val Request.route get() = "$method ${url.encodedPath}"

    @Test
    fun guestNewsKeepsCategoryAndScrolledRowThroughSwipeAndArticleBack() {
        showGuestFeed(reviews = false) { request ->
            when (request.url.encodedPath) {
                "/posts/categories" -> """[{"id":1,"title":"Anime news","uri":"anime_news"}]"""
                "/posts" -> if (request.url.queryParameter("category") == "anime_news") {
                    (1..9).joinToString(prefix = "[", postfix = "]") {
                        """{"id":$it,"title":"Post $it","user":{"id":42,"nickname":"Reporter"},
                            "content_preview":"${"Long preview ".repeat(14)}"}"""
                    }
                } else "[]"
                "/posts/9" -> """{"id":9,"title":"Post 9","user":{"id":42,"nickname":"Reporter"},
                    "content":"<p>A studio interview</p>"}"""
                else -> error("Unexpected request ${request.url}")
            }
        }
        awaitText("No news yet")
        assertPage("News")
        compose.onNodeWithText("Reviews").assertDoesNotExist()
        compose.onNodeWithContentDescription("All reviews").assertDoesNotExist()
        compose.onNode(labelled("Write a post")).assertDoesNotExist()
        val category = compose.onNodeWithContentDescription("Category")
        category.performClick()
        awaitText("Anime news")
        compose.onNode(hasText("Anime news") and hasAnyAncestor(isDialog())).performClick()
        awaitText("Post 1")
        val list = compose.onNode(hasScrollToIndexAction())
        list.performScrollToNode(hasText("Post 9"))
        list.performTouchInput { swipeLeft() }
        val row = compose.onNodeWithText("Post 9")
        row.assertIsDisplayed().performClick()
        awaitText("A studio interview")
        assertPage("News article")
        compose.onNodeWithText("Reporter").assertHasClickAction()
        compose.onNodeWithText("News article").pressPageBack()
        compose.onNodeWithText("A studio interview").assertDoesNotExist()
        assertPage("News")
        category.assertIsSelected()
        row.assertIsDisplayed().pressPageBack()
        compose.onNodeWithText("News").assertDoesNotExist()
        row.assertDoesNotExist()
        compose.onNode(isDialog()).assertDoesNotExist()
        assertEquals(
            listOf("/posts", "/posts/categories", "/posts", "/posts/9"),
            requests.map { it.url.encodedPath },
        )
    }

    @Test
    fun guestReviewsKeepSortAndRemoteFocusWithoutOpeningNews() {
        showGuestFeed(reviews = true) { request ->
            when (request.url.encodedPath) {
                "/reviews" -> if (request.url.queryParameter("sort") == "top") {
                    """[{"review_id":6,"anime_id":17,"anime":{"title":"First pick"}},
                        {"review_id":7,"anime_id":18,"anime":{"title":"Second pick"}}]"""
                } else """[{"review_id":8,"anime_id":19,"anime":{"title":"Latest review"}}]"""
                "/reviews/7" -> """{"review_id":7,"anime_id":18,"text_html":"Full review","commentable":false}"""
                else -> error("Unexpected request ${request.url}")
            }
        }
        awaitText("Latest review")
        assertPage("Reviews")
        compose.onNodeWithText("News").assertDoesNotExist()
        compose.onNodeWithContentDescription("Category").assertDoesNotExist()
        compose.onNode(labelled("Write a review")).assertDoesNotExist()
        val sorting = compose.onNodeWithContentDescription("Sorting")
        sorting.performClick()
        val bestFirst = compose.onNode(hasText("Best first") and hasAnyAncestor(isDialog()))
        bestFirst.performClick()
        awaitText("Second pick")
        val row = compose.onNodeWithText("Second pick")
        row.performSemanticsAction(SemanticsActions.RequestFocus)
        row.assertIsFocused().performKeyInput { pressKey(Key.DirectionLeft) }
        row.assertIsFocused().performKeyInput { pressKey(Key.DirectionCenter) }
        awaitText("Full review")
        assertPage("Review")
        compose.onNode(labelled("Comments")).assertDoesNotExist()
        compose.onNodeWithText("Full review").pressPageBack()
        assertPage("Reviews")
        row.assertIsDisplayed().assertIsFocused()
        compose.onNode(hasScrollToIndexAction()).performTouchInput { swipeRight() }
        row.assertIsDisplayed()
        sorting.performClick()
        bestFirst.assertIsSelected().pressDialogBack()
        assertPage("Reviews")
        row.pressPageBack()
        row.assertDoesNotExist()
        compose.onNodeWithText("Reviews").assertDoesNotExist()
        compose.onNode(isDialog()).assertDoesNotExist()
        assertEquals(listOf("/reviews", "/reviews", "/reviews/7"), requests.map { it.url.encodedPath })
        assertEquals(listOf("new", "top"), requests.take(2).map { it.url.queryParameter("sort") })
    }

    @Test
    fun failedSubmissionKeepsTheDraftUntilConfirmedRetrySucceeds() {
        val submissions = CopyOnWriteArrayList<String>()
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            requests += request
            val (code, response) = when (request.route) {
                "GET /anime/18/reviews" -> 200 to """{"reviews":[],"can_add":${submissions.isEmpty()}}"""
                "POST /reviews" -> {
                    submissions.add(Buffer().also { request.body!!.writeTo(it) }.readUtf8())
                    if (submissions.size == 1) 503 to "{}" else 200 to """{"review_id":12}"""
                }
                else -> error("Unexpected request ${request.url}")
            }
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(code).message("fixture")
                .body("""{"response":$response}""".toResponseBody()).build()
        }.build()
        val profile = UserProfile(42, "Reviewer", "")
        val auth = AuthStorage(isolatedAuthContext("CommunityReadingDialogTest"))
        auth.saveSession("token", profile)
        val repository = YummyAnimeRepository(api = YummyAnimeApi(client), authStorage = auth)
        val community = CommunityContext(repository, profile, onCommentChanged = { _, _ -> })
        compose.setContent {
            CompositionLocalProvider(
                LocalAppNavigationController provides remember { AppNavigationController() },
                LocalUiLanguage provides ContentLanguage.English,
                LocalCommunity provides community,
            ) {
                YummyDroidTheme {
                    CommunityReading(repository, 18) { error("Unexpected dismissal") }
                }
            }
        }

        awaitAction(labelled("Write a review")).performClick()
        compose.onNodeWithText("Submit review").assertHasNoClickAction()
        compose.onNodeWithText("8").performScrollTo().performClick()
        compose.onNode(hasSetTextAction()).performScrollTo().performTextInput("A careful review")
        awaitAction(hasText("Submit review")).performClick()
        awaitText("Send your review for moderation?")
        assertTrue(submissions.isEmpty())
        compose.onNodeWithText("Send").performClick()
        awaitText("Could not save your review. Try again.")
        compose.onNodeWithText("Cancel").performClick()
        compose.onNodeWithText("A careful review").assertExists()
        awaitAction(hasText("Submit review")).performClick()
        compose.onNodeWithText("Send").performClick()
        awaitText("Review submitted for moderation")
        compose.onNodeWithText("A careful review").assertDoesNotExist()
        assertEquals(2, submissions.size)
        assertEquals(submissions.first(), submissions.last())
        assertTrue(submissions.first().contains("A careful review"))
        assertTrue(submissions.first().contains("\"average\":8"))
    }

    @Test
    fun authorCanUndoTheirVoteEditOnlyTheTitleAndCancelBeforeDeleting() {
        val patches = CopyOnWriteArrayList<String>()
        showAuthorPosts(patches)
        awaitAction(hasText("Before")).performClick()
        awaitText("Original formatting")
        awaitAction(hasContentDescription("Like · 4")).assertIsNotSelected().performClick()
        awaitAction(hasContentDescription("Like · 5")).assertIsSelected().performClick()
        awaitAction(hasContentDescription("Like · 4")).assertIsNotSelected()
        assertEquals(
            listOf("PUT /posts/7/vote", "DELETE /posts/7/vote"),
            requests.filter { it.url.encodedPath.endsWith("/vote") }.map { it.route },
        )
        awaitAction(hasContentDescription("Edit post")).performClick()
        awaitText("Anime news")
        compose.onNode(hasSetTextAction() and hasText("Before")).performTextReplacement("After")
        awaitAction(hasText("Save")).performClick()
        awaitText("Save your changes to this post?")
        val confirmation = hasAnyAncestor(hasAnyDescendant(hasText("Save your changes to this post?")))
        awaitAction(hasText("Save") and confirmation).performClick()
        awaitText("Changes saved")
        assertEquals(listOf("""{"title":"After"}"""), patches.toList())
        awaitAction(hasText("After")).performClick()
        awaitText("Original formatting")
        awaitAction(hasContentDescription("Delete post")).performClick()
        compose.onNodeWithText("Cancel").performClick()
        assertTrue(requests.none { it.route == "DELETE /posts/7" })
        awaitAction(hasContentDescription("Delete post")).performClick()
        compose.onNodeWithText("Delete").performClick()
        awaitText("Post deleted")
        awaitText("This user has no posts yet")
        assertEquals(1, requests.count { it.route == "DELETE /posts/7" })
    }

    private fun showAuthorPosts(patches: CopyOnWriteArrayList<String>) {
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            requests += request
            val title = if (patches.isEmpty()) "Before" else "After"
            val response = when (val route = request.route) {
                "GET /posts" -> if (requests.any { it.route == "DELETE /posts/7" }) "[]" else {
                    """[{"id":7,"title":"$title","user":{"id":42}}]"""
                }
                "GET /posts/7" -> """{"id":7,"title":"$title","user":{"id":42},"category":{"id":1},
                    "content":"<p>Original <b>formatting</b></p>","likes":{"likes":4,"dislikes":1}}"""
                "GET /posts/categories" -> """[{"id":1,"title":"Anime news","uri":"anime_news"}]"""
                "PUT /posts/7/vote" -> """{"likes":5,"dislikes":1}"""
                "DELETE /posts/7/vote" -> """{"likes":4,"dislikes":1}"""
                "PATCH /posts/7" -> {
                    patches += Buffer().also { request.body!!.writeTo(it) }.readUtf8()
                    "true"
                }
                "DELETE /posts/7" -> "true"
                else -> error("Unexpected request $route")
            }
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("fixture")
                .body("""{"response":$response}""".toResponseBody()).build()
        }.build()
        val profile = UserProfile(42, "Writer", "")
        val auth = AuthStorage(isolatedAuthContext("ReadingPostActions"))
        auth.saveSession("token", profile)
        val repository = YummyAnimeRepository(api = YummyAnimeApi(client), authStorage = auth)
        val community = CommunityContext(repository, profile, onCommentChanged = { _, _ -> })
        compose.setContent {
            CompositionLocalProvider(
                LocalAppNavigationController provides remember { AppNavigationController() },
                LocalUiLanguage provides ContentLanguage.English,
                LocalCommunity provides community,
            ) {
                YummyDroidTheme { UserNews(repository, 42) { error("Unexpected dismissal") } }
            }
        }
    }

    private fun showGuestFeed(reviews: Boolean, respond: (Request) -> String) {
        val api = profileNavigationApi { request ->
            requests += request
            check(request.method == "GET" && request.header("Authorization") == null)
            respond(request)
        }
        val repository = YummyAnimeRepository(api = api)
        val community = CommunityContext(repository, null) { _, _ -> error("Guest write") }
        val open = mutableStateOf(false)
        lateinit var input: InputModeManager
        compose.setContent {
            input = LocalInputModeManager.current
            CompositionLocalProvider(
                LocalAppNavigationController provides remember { AppNavigationController() },
                LocalUiLanguage provides ContentLanguage.English,
                LocalInterfaceMode provides if (reviews) InterfaceMode.Television else InterfaceMode.Phone,
                LocalCommunity provides community,
            ) {
                YummyDroidTheme {
                    if (open.value) {
                        if (reviews) CommunityReviews(repository) { open.value = false }
                        else CommunityReading(repository, null) { open.value = false }
                    }
                }
            }
        }
        compose.runOnIdle {
            if (reviews) input.requestInputMode(InputMode.Keyboard)
            open.value = true
        }
    }

    private fun assertPage(title: String) {
        compose.onNode(isDialog()).assertDoesNotExist()
        compose.onNodeWithText(title).assertIsDisplayed()
        compose.onNodeWithContentDescription("Back").assertDoesNotExist()
    }

    private fun labelled(label: String) = hasText(label) or hasContentDescription(label)

    private fun awaitText(text: String) = awaitNode(hasText(text))

    private fun awaitAction(matcher: SemanticsMatcher) = awaitNode(matcher and isEnabled() and hasClickAction())

    private fun awaitNode(matcher: SemanticsMatcher): SemanticsNodeInteraction {
        try {
            compose.waitUntil(timeoutMillis = 5_000) {
                compose.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty()
            }
        } catch (timeout: ComposeTimeoutException) {
            throw AssertionError(
                "Timed out waiting for ${matcher.description}. Requests: ${requests.map { it.route }}",
                timeout,
            )
        }
        return compose.onNode(matcher)
    }
}
