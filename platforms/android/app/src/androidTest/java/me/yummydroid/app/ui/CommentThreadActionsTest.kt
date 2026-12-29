package me.yummydroid.app.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isSelected
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import me.yummydroid.app.data.AnimeComment
import me.yummydroid.app.data.AuthStorage
import me.yummydroid.app.data.CommentTarget
import me.yummydroid.app.data.ContentLanguage
import me.yummydroid.app.data.SocialDraft
import me.yummydroid.app.data.SocialDraftKey
import me.yummydroid.app.data.SocialDraftKind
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
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class CommentThreadActionsTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun postingFromTheDirectoryReturnsTheNewRootOnceEvenWhenTheListAlreadyIncludesIt() {
        val requests = CopyOnWriteArrayList<Request>()
        val added = CopyOnWriteArrayList<Pair<Long, AnimeComment>>()
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            requests += request
            val row = """{"id":91,"user_id":42,"name":"Me","text":"Published root"}"""
            val result = when (request.route) {
                "GET /comments/anime/73" -> if (requests.size == 1) """{"comments":[]}""" else """{"comments":[$row]}"""
                "POST /comments/anime/73" -> row
                else -> error("Unexpected request: ${request.route}")
            }
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body("""{"response":$result}""".toResponseBody()).build()
        }.build()
        showSignedIn(client, added = { id, row -> added += id to row }) {
            CommentDirectory(73) { error("Unexpected dismissal") }
        }
        awaitText("No comments yet")
        compose.onNodeWithContentDescription("Write a comment").assertDoesNotExist()
        compose.onAllNodes(hasSetTextAction()).assertCountEquals(1)
        compose.onNode(hasSetTextAction()).performTextInput("  New root  ")
        compose.onNodeWithContentDescription("Send").performClick()
        awaitText("Published root")
        compose.waitUntil(5_000) { requests.size >= 3 }
        compose.onAllNodesWithText("Published root").assertCountEquals(1)
        assertEquals(73L, added.single().first)
        assertEquals(91L, added.single().second.id)
        assertEquals(listOf("GET", "POST", "GET"), requests.map { it.method })
        assertEquals("New root", requests[1].jsonBody().getString("text"))
        assertEquals(1, requests[1].jsonBody().length())
    }

    @Test
    fun postAndReviewDraftsSurviveSwitchingDirectoriesAndOnlyTheSentDraftIsCleared() {
        val post = SocialDraftKey(42, SocialDraftKind.Discussion, 73, target = CommentTarget.Post.name)
        val review = post.copy(target = CommentTarget.Review.name)
        val stored = ConcurrentHashMap<SocialDraftKey, SocialDraft>()
        stored[post] = SocialDraft("Post draft")
        stored[review] = SocialDraft("Review draft")
        val drafts = SocialDrafts(
            read = { key -> stored[key] },
            save = { key, value -> if (value == null) stored.remove(key) else stored[key] = value },
            clear = { key, value -> stored.remove(key, value) },
        )
        val requests = CopyOnWriteArrayList<Request>()
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            requests += request
            val result = when (request.route) {
                "GET /comments/post/73", "GET /comments/review/73" -> """{"comments":[]}"""
                "POST /comments/post/73" -> if (requests.count { it.method == "POST" } == 1) {
                    """{"success":false}"""
                } else {
                    """{"id":91,"user_id":42,"name":"Me","text":"Published post comment"}"""
                }
                else -> error("Unexpected request: ${request.route}")
            }
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body("""{"response":$result}""".toResponseBody()).build()
        }.build()
        val target = mutableStateOf(CommentTarget.Post)
        showSignedIn(client) {
            CompositionLocalProvider(LocalSocialDrafts provides drafts) {
                CommentDirectory(73, target.value) { error("Unexpected dismissal") }
            }
        }
        awaitText("Post draft")
        compose.onNode(hasSetTextAction()).performTextReplacement("  Revised draft  ")
        compose.runOnIdle { target.value = CommentTarget.Review }
        compose.waitUntil(5_000) { stored[post]?.text == "  Revised draft  " }
        awaitText("Review draft")
        compose.runOnIdle { target.value = CommentTarget.Post }
        awaitText("  Revised draft  ")
        assertTrue(requests.all { it.method == "GET" })
        compose.onNodeWithContentDescription("Send").performClick()
        awaitText("Could not post the comment")
        compose.onNode(hasSetTextAction() and hasText("  Revised draft  ")).assertExists()
        assertEquals(SocialDraft("  Revised draft  "), stored[post])
        compose.onNodeWithContentDescription("Send").performClick()
        awaitText("Published post comment")
        compose.waitUntil(5_000) { !stored.containsKey(post) }
        assertEquals(SocialDraft("Review draft"), stored[review])
        assertEquals(listOf("Revised draft", "Revised draft"), requests.filter { it.method == "POST" }
            .map { it.jsonBody().getString("text") })
    }

    @Test
    fun directReplyUsesTheFeedRootAndKeepsThePublicationDraft() {
        val publication = SocialDraftKey(42, SocialDraftKind.Discussion, 73, target = CommentTarget.Post.name)
        val reply = SocialDraftKey(
            42, SocialDraftKind.Reply, 73, threadId = 5, recipientId = 5, target = CommentTarget.Post.name,
        )
        val stored = ConcurrentHashMap<SocialDraftKey, SocialDraft>()
        stored[publication] = SocialDraft("Post draft")
        stored[reply] = SocialDraft("Private reply")
        val drafts = SocialDrafts(
            read = { key -> stored[key] },
            save = { key, value -> if (value == null) stored.remove(key) else stored[key] = value },
            clear = { key, value -> stored.remove(key, value) },
        )
        val requests = CopyOnWriteArrayList<Request>()
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            requests += request
            val result = when (request.route) {
                "GET /comments/post/73" -> """{"comments":[{"id":5,"user_id":7,"name":"Alice","text":"Opening"}]}"""
                "POST /comments/post/73" -> """{"id":9,"user_id":42,"name":"Me","text":"Private reply"}"""
                else -> error("Unexpected request: ${request.route}")
            }
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body("""{"response":$result}""".toResponseBody()).build()
        }.build()
        showSignedIn(client) {
            CompositionLocalProvider(LocalSocialDrafts provides drafts) {
                CommentDirectory(73, CommentTarget.Post) { error("Unexpected dismissal") }
            }
        }
        awaitText("Post draft")
        awaitText("Opening")
        compose.onNodeWithContentDescription("Saved discussions").assertDoesNotExist()
        compose.onNodeWithText("Reply").performClick()
        awaitText("Private reply")
        compose.onAllNodes(hasSetTextAction()).assertCountEquals(1)
        compose.onNodeWithContentDescription("Mark as spoiler").performClick()
        compose.onNodeWithText("Send").performClick()
        awaitText("Replies · 1")
        compose.onNode(hasSetTextAction() and hasText("Post draft")).assertExists()
        compose.waitUntil(5_000) { !stored.containsKey(reply) }
        assertEquals(SocialDraft("Post draft"), stored[publication])
        assertEquals(listOf("GET /comments/post/73", "POST /comments/post/73"), requests.map { it.route })
        val body = requests.last().jsonBody()
        assertEquals(5L, body.getLong("parent_comment"))
        assertEquals(5L, body.getLong("reply_to_comment"))
        assertEquals("[spoiler]Private reply[/spoiler]", body.getString("text"))
    }

    @Test
    fun voteAndAcceptedReportSurviveReturningToTheDetailsCardAndReopeningIt() {
        val requests = CopyOnWriteArrayList<Request>()
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            requests += request
            val result = when (request.route) {
                "GET /comments/anime/73" -> """{"comments":[{"id":5,"user_id":7,"name":"Alice","text":"Card comment","likes":4}]}"""
                "PUT /comments/5/vote" -> """{"success":true,"likes":23,"dislikes":0}"""
                "PUT /comments/5/claim" -> "true"
                else -> error("Unexpected request: ${request.route}")
            }
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body("""{"response":$result}""".toResponseBody()).build()
        }.build()
        val root = mutableStateOf(AnimeComment(5, 7, "Alice", "", "Card comment", 0, 4, 0, 0))
        showSignedIn(client, changed = { id, updated ->
            assertEquals(73L, id)
            root.value = updated
        }) { community ->
            DetailsCommentsSection(
                animeId = 73, profileId = community.profile?.id, submission = null, totalComments = 1,
                onAddAnimeComment = { error("Unexpected write") },
            )
        }
        awaitText("Card comment")
        compose.onNodeWithText("Card comment").performClick()
        compose.onNode(hasContentDescription("Like") and hasText("4") and !hasText("Card comment")).performClick()
        compose.waitUntil(5_000) { root.value.vote == 1 }
        compose.onNodeWithContentDescription("Comment actions").performClick()
        compose.onNodeWithText("Report comment").performClick()
        compose.onNodeWithText("Send report").performClick()
        awaitText("Report sent")
        compose.onNodeWithText("Report sent").pressDialogBack()
        compose.onNodeWithText("Reply").pressDialogBack()
        compose.onNode(hasText("Card comment") and hasText("23")).performClick()
        compose.onNode(hasContentDescription("Like") and isSelected()).assertExists()
        compose.onNodeWithContentDescription("Comment actions").performClick()
        compose.onNodeWithText("Report sent").assertExists()
        compose.onNodeWithText("Report comment").assertDoesNotExist()
        assertEquals(listOf("GET /comments/anime/73", "PUT /comments/5/vote", "PUT /comments/5/claim"), requests.map { it.route })
    }

    @Test
    fun reportingRequiresConfirmationAndCannotBeRepeatedAfterAcceptance() {
        val requests = CopyOnWriteArrayList<Request>()
        showThread(reportClient(requests, 200))
        compose.onNodeWithContentDescription("Comment actions").performClick()
        compose.onNodeWithText("Report comment").performClick()
        compose.onNodeWithText("Send a report to the moderators about this comment by Alice?").assertExists()
        compose.onNodeWithText("Cancel").performClick()
        assertTrue(requests.isEmpty())
        compose.onNodeWithText("Report comment").performClick()
        compose.onNodeWithText("Send report").performClick()
        awaitText("Report sent")
        compose.onNodeWithText("Report comment").assertDoesNotExist()
        val request = requests.single()
        assertEquals("PUT /comments/5/claim", request.route)
        assertEquals("Bearer token", request.header("Authorization"))
        assertEquals(0, request.jsonBody().length())
    }

    @Test
    fun rejectedReportOffersTheWebsiteWithoutClaimingSuccessOrAutomaticallyRetrying() {
        val requests = CopyOnWriteArrayList<Request>()
        showThread(reportClient(requests, 400))
        compose.onNodeWithContentDescription("Comment actions").performClick()
        compose.onNodeWithText("Report comment").performClick()
        compose.onNodeWithText("Send report").performClick()
        awaitText("Open anime on website")
        compose.onNodeWithText("Report sent").assertDoesNotExist()
        compose.onNodeWithText("Send report").assertDoesNotExist()
        assertEquals("PUT /comments/5/claim", requests.single().route)
    }

    private fun reportClient(requests: MutableList<Request>, status: Int) = OkHttpClient.Builder()
        .addInterceptor { chain ->
            val request = chain.request()
            requests.add(request)
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(status).message("fixture")
                .body("""{"response":${status == 200}}""".toResponseBody()).build()
        }.build()

    @Test
    fun previousVersionsStayHiddenUntilTheirSpoilerIsRevealed() {
        val requests = CopyOnWriteArrayList<Request>()
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            requests.add(request)
            val history = """[{"change_type":"edit","user_id":7,"nickname":"Alice","date":123,
                "old_text":"[spoiler]Hidden draft[/spoiler]","new_text":"Revised version"}]"""
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body("""{"response":$history}""".toResponseBody()).build()
        }.build()
        showThread(client)
        compose.onNodeWithContentDescription("Comment actions").performClick()
        compose.onNodeWithText("Edit history").performClick()
        awaitText("Reveal spoiler")
        compose.onNodeWithText("Hidden draft", substring = true).assertDoesNotExist()
        compose.onNodeWithText("Reveal spoiler").performClick()
        compose.onNodeWithText("Hidden draft", substring = true).assertExists()
        compose.onNodeWithText("Revised version", substring = true).assertExists()
        compose.onNodeWithText("Hide spoiler").performClick()
        compose.onNodeWithText("Hidden draft", substring = true).assertDoesNotExist()
        assertEquals("GET /comments/5/history", requests.single().route)
        assertEquals("Bearer token", requests.single().header("Authorization"))
    }

    @Test
    fun rejectedVoteLeavesThreadUnchangedThenViewerCanVoteReplyEditAndDelete() {
        val requests = CopyOnWriteArrayList<Request>()
        val releaseVote = CountDownLatch(1)
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            requests.add(request)
            val response = when (request.route) {
                "PUT /comments/5/vote" -> if (requests.size == 1) {
                    check(releaseVote.await(10, TimeUnit.SECONDS))
                    """{"success":false,"likes":100,"dislikes":0}"""
                } else {
                    """{"success":true,"likes":23,"dislikes":1}"""
                }
                "POST /comments/anime/73" -> """{"id":9,"user_id":42,"name":"Me","text":"Posted reply"}"""
                "PATCH /comments/9" -> """{"id":9,"user_id":42,"name":"Me","text":"Edited reply"}"""
                "DELETE /comments/9" -> "true"
                else -> error("Unexpected request: ${request.route}")
            }
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body("""{"response":$response}""".toResponseBody()).build()
        }.build()
        val root = showThread(client)
        val original = root.value
        compose.onNodeWithText("Edit").assertDoesNotExist()
        compose.onNodeWithText("Delete").assertDoesNotExist()
        val like = compose.onNodeWithContentDescription("Like")
        val bounds = like.getUnclippedBoundsInRoot()
        try {
            like.performClick()
            compose.waitUntil(5_000) { requests.isNotEmpty() }
            assertEquals(bounds, like.assertIsNotEnabled().getUnclippedBoundsInRoot())
        } finally {
            releaseVote.countDown()
        }
        awaitText("Could not submit your vote")
        compose.onNodeWithText("4").assertExists()
        compose.runOnIdle { assertEquals(original, root.value) }
        compose.onNodeWithContentDescription("Like").assertIsNotSelected().performClick()
        awaitText("23")
        compose.onNodeWithContentDescription("Like").assertIsSelected()
        compose.onNodeWithText("Could not submit your vote").assertDoesNotExist()

        compose.onNodeWithText("Reply").performClick()
        compose.onNode(hasDialogTitle("Reply to Alice")).assertExists()
        compose.onNode(hasSetTextAction() and hasText("Reply to Alice")).performTextInput("My draft")
        compose.onNodeWithText("Cancel").performClick()
        compose.onNodeWithText("Reply").performClick()
        compose.onNode(hasSetTextAction() and hasText("My draft")).assertExists()
        compose.onNodeWithText("Send").performClick()
        awaitText("Posted reply")
        compose.runOnIdle { assertEquals(original.copy(likes = 23, vote = 1, childrenCount = 1), root.value) }

        compose.onNodeWithText("Edit").performClick()
        compose.onNode(hasSetTextAction() and hasText("Posted reply")).performTextReplacement("My revision")
        compose.onNodeWithText("Save").performClick()
        awaitText("Edited reply")
        compose.onNodeWithText("Posted reply").assertDoesNotExist()
        compose.onNodeWithText("Delete").performClick()
        val confirmation = hasAnyAncestor(hasDialogTitle("Delete comment?"))
        compose.onNode(hasText("Delete") and confirmation).performClick()
        awaitText("Comment deleted")
        compose.onNodeWithText("Edited reply").assertDoesNotExist()
        compose.onNodeWithText("Edit").assertDoesNotExist()

        assertEquals(
            listOf("PUT /comments/5/vote", "PUT /comments/5/vote", "POST /comments/anime/73",
                "PATCH /comments/9", "DELETE /comments/9"),
            requests.map { it.route },
        )
        assertTrue(requests.all { it.header("Authorization") == "Bearer token" })
        assertEquals(1, requests[1].jsonBody().getInt("action"))
        val reply = requests[2].jsonBody()
        assertEquals(5L, reply.getLong("parent_comment"))
        assertEquals(5L, reply.getLong("reply_to_comment"))
        assertEquals("My draft", reply.getString("text"))
        assertEquals("My revision", requests[3].jsonBody().getString("text"))
    }

    private fun showThread(client: OkHttpClient): State<AnimeComment> {
        val root = mutableStateOf(
            AnimeComment(
                id = 5, userId = 7, userName = "Alice", avatarUrl = "", text = "Discussion starter",
                createdAtSeconds = 0, likes = 4, dislikes = 1, childrenCount = 0,
            ),
        )
        showSignedIn(client) { community ->
            CommentThreadDialog(community, 73, root.value, onUpdate = { root.value = it }) {
                error("Unexpected dismissal")
            }
        }
        return root
    }

    private fun showSignedIn(
        client: OkHttpClient,
        added: (Long, AnimeComment) -> Unit = { _, _ -> error("Unexpected post") },
        changed: (Long, AnimeComment) -> Unit = { _, _ -> error("Unexpected edit") },
        content: @Composable (CommunityContext) -> Unit,
    ) {
        val viewer = UserProfile(42, "Me", "")
        val auth = AuthStorage(isolatedAuthContext("CommentThreadActionsTest"))
        auth.saveSession("token", viewer)
        val repository = YummyAnimeRepository(api = YummyAnimeApi(client), authStorage = auth)
        val community = CommunityContext(repository, viewer, onCommentAdded = added, onCommentChanged = changed)
        compose.setContent {
            CompositionLocalProvider(
                LocalAppNavigationController provides remember { AppNavigationController() },
                LocalUiLanguage provides ContentLanguage.English,
                LocalCommunity provides community,
            ) {
                YummyDroidTheme { content(community) }
            }
        }
    }

    private val Request.route: String get() = "$method ${url.encodedPath}"

    private fun Request.jsonBody(): JSONObject {
        val buffer = Buffer()
        requireNotNull(body).writeTo(buffer)
        return JSONObject(buffer.readUtf8())
    }

    private fun awaitText(text: String) {
        compose.waitUntil(timeoutMillis = 5_000) {
            compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()
        }
    }
}
