package me.yummydroid.app.ui

import android.view.View
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHasNoClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import me.yummydroid.app.AnimeCommentSubmission
import me.yummydroid.app.CommentSubmissionStatus
import me.yummydroid.app.data.AnimeComment
import me.yummydroid.app.data.CommentSnapshotStorage
import me.yummydroid.app.data.CommentTarget
import me.yummydroid.app.data.ContentLanguage
import me.yummydroid.app.data.SocialDraft
import me.yummydroid.app.data.SocialDraftKey
import me.yummydroid.app.data.SocialDraftKind
import me.yummydroid.app.data.UserProfile
import me.yummydroid.app.data.YummyAnimeApi
import me.yummydroid.app.data.YummyAnimeRepository
import me.yummydroid.app.data.commentBackend
import me.yummydroid.app.ui.theme.YummyDroidTheme
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowViewRootImpl

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = ComposeTestApplication::class, qualifiers = "w412dp-h900dp")
class CommentThreadDialogTest {
    @get:Rule val compose = createComposeRule()

    private val requests = CopyOnWriteArrayList<Request>()

    @Test
    @Config(qualifiers = "w412dp-h900dp-mdpi")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun guestSpoilerKeepsTheMenuBesideTheAuthorAcrossAResize() {
        val width = mutableStateOf(252.dp)
        val reply = AnimeComment(9, 8, "Sora".repeat(12), "", "Ending", 0, 2, 0, 0, spoiler = true)
        lateinit var decor: View
        showGuest { community ->
            decor = LocalView.current.rootView
            val discussion = remember { AnimeDiscussionState(community.repository.commentBackend(null), 73) }
            Box(Modifier.width(width.value).testTag("reply")) {
                CommentRow(
                    reply, discussion, nested = true, enabled = true, profile = {},
                    vote = { error("Guest vote") }, preferred = null, onOpen = {},
                )
            }
        }
        val menu = compose.onNodeWithContentDescription("Comment actions")
        val total = compose.onNodeWithContentDescription("Dislike").assertHasNoClickAction()
        fun assertGrouped() {
            val icon = total.getUnclippedBoundsInRoot()
            val action = menu.assertIsDisplayed().getUnclippedBoundsInRoot()
            val author = compose.onNodeWithText(reply.userName).getUnclippedBoundsInRoot()
            assertTrue(author.right <= action.left && author.top < action.bottom && author.bottom > action.top)
            assertTrue(icon.top >= action.bottom)
            assertTrue(action.right <= compose.onNodeWithTag("reply").getUnclippedBoundsInRoot().right)
            assertTrue(action.bottom < compose.onNodeWithTag("reply").getUnclippedBoundsInRoot().bottom)
        }
        assertGrouped()
        compose.runOnIdle {
            Shadow.extract<ShadowViewRootImpl>(decor.parent).callWindowFocusChanged(true)
            decor.requestFocusFromTouch()
        }
        menu.performSemanticsAction(SemanticsActions.RequestFocus).assertIsFocused()
        compose.runOnIdle { width.value = 400.dp }
        menu.assertIsFocused()
        assertGrouped()
        compose.onNodeWithText("Ending").assertDoesNotExist()
        compose.onNodeWithText("Reveal spoiler").performClick()
        compose.onNodeWithText("Ending").assertIsDisplayed()
        assertTrue(requests.isEmpty())
    }

    @Test
    fun draftProgressIsCenteredInTheComposerAndGivesWayToTheRestoredField() {
        val ready = mutableStateOf(false)
        showGuest { community ->
            val discussion = remember { AnimeDiscussionState(community.repository.commentBackend(42), 73) }
            val draft = CommentDraft("My draft", ready.value, error = false, change = {})
            Box(Modifier.width(304.dp).testTag("composer")) {
                DiscussionComposer(discussion, draft, rememberCoroutineScope(), Modifier.width(304.dp))
            }
        }
        val progress = compose.onNode(
            SemanticsMatcher.expectValue(SemanticsProperties.ProgressBarRangeInfo, ProgressBarRangeInfo.Indeterminate),
        )
        val spinner = progress.assertIsDisplayed().getUnclippedBoundsInRoot()
        val host = compose.onNodeWithTag("composer").getUnclippedBoundsInRoot()
        assertTrue(kotlin.math.abs((spinner.left - host.left - (host.right - spinner.right)).value) <= 1f)
        compose.runOnIdle { ready.value = true }
        progress.assertDoesNotExist()
        compose.onNode(hasSetTextAction() and hasText("My draft")).assertIsDisplayed().assertIsNotFocused()
        compose.onNodeWithContentDescription("Send").assertIsDisplayed()
        assertTrue(requests.isEmpty())
    }

    @Test
    @Config(qualifiers = "w960dp-h540dp-land-television-mdpi")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun inlineEditorKeepsSpoilerAndSendButtonsReachableWhenWidthChanges() {
        val width = mutableStateOf(320.dp)
        val posted = mutableListOf<String>()
        showGuest {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale = 1.6f)) {
                Box(Modifier.width(width.value)) {
                    DetailsCommentsSection(73, 42, null, 0, { posted += it }, active = false)
                }
            }
        }
        val field = compose.onNode(hasSetTextAction())
        val narrow = field.getUnclippedBoundsInRoot()
        val spoiler = compose.onNodeWithContentDescription("Mark as spoiler")
        val send = compose.onNodeWithContentDescription("Send")
        assertTrue(narrow.right <= spoiler.getUnclippedBoundsInRoot().left)
        assertTrue(spoiler.getUnclippedBoundsInRoot().right <= send.getUnclippedBoundsInRoot().left)
        field.performTextInput("Finale")
        spoiler.performClick()
        compose.runOnIdle { width.value = 960.dp }
        val wide = field.getUnclippedBoundsInRoot()
        assertTrue(wide.right - wide.left > narrow.right - narrow.left)
        send.performClick()
        assertEquals(listOf("[spoiler]Finale[/spoiler]"), posted)
    }

    @Test
    fun firstPageErrorIsRetryableOnTheGuestCardAndTheThreadDoesNotRevealSpoilersOnReturn() {
        showGuest(
            beforeResponse = { if (requests.size == 1) throw java.io.IOException("offline") },
            firstPage = """{"comments":[{"id":5,"name":"Alice","user_id":7,"text":"[spoiler]Secret ending[/spoiler]","children_count":1}]}""",
        ) {
            DetailsCommentsSection(73, null, null, 1, { error("Guest write") })
        }
        awaitText("Retry")
        compose.onNodeWithText("Retry").performClick()
        awaitText("Spoiler hidden")
        compose.onNodeWithText("Secret ending").assertDoesNotExist()
        compose.onNodeWithText("Spoiler hidden").performClick()
        awaitText("A public reply")
        compose.onNodeWithText("Reveal spoiler").performClick()
        compose.onNodeWithText("Secret ending").assertExists()
        compose.runOnIdle { pressDialogBack() }
        compose.onNodeWithText("A public reply").assertDoesNotExist()
        compose.onNodeWithText("Secret ending").assertDoesNotExist()
        compose.onNodeWithText("Spoiler hidden").assertExists()
        assertEquals(listOf("/comments/anime/73", "/comments/anime/73", "/comments/5/children"),
            requests.map { it.url.encodedPath })
    }

    @Test
    @Config(qualifiers = "w412dp-h900dp-mdpi")
    fun pagingWaitsForTheSectionAndUsesItsOwnEndWhenMoreTitleSectionsFollow() {
        val scroll = ScrollState(0)
        val rows = (1..20).joinToString(",") { """{"id":${100 + it},"text":"Row $it"}""" }
        showGuest(firstPage = """{"comments":[$rows]}""") {
            Column(Modifier.verticalScroll(scroll)) {
                Spacer(Modifier.height(2000.dp))
                DetailsCommentsSection(73, null, null, 21, { error("Guest write") })
                Spacer(Modifier.height(2000.dp))
            }
        }
        compose.runOnIdle {
            assertTrue(requests.isEmpty())
            scroll.dispatchRawDelta(2000f)
        }
        awaitText("Row 20")
        compose.runOnIdle {
            assertEquals(listOf("0"), requests.map { it.url.queryParameter("skip") })
            scroll.dispatchRawDelta((scroll.maxValue - 2000 - scroll.value).toFloat())
        }
        awaitText("Newest comment")
        assertEquals(listOf("0", "20"), requests.map { it.url.queryParameter("skip") })
        compose.onNodeWithText("Row 1").assertExists()
    }

    @Test
    fun failedCardSubmissionKeepsTheDraftAndAcknowledgingAnEarlierSendDoesNotEraseNewText() {
        val visible = mutableStateOf(true)
        val viewer = mutableStateOf(42L)
        val retained = DetailsDiscussionState()
        val submission = mutableStateOf<AnimeCommentSubmission?>(null)
        showGuest {
            if (!visible.value) return@showGuest
            DetailsCommentsSection(
                animeId = 73, profileId = viewer.value, submission = submission.value,
                state = retained, totalComments = 0, active = false,
                onAddAnimeComment = { submission.value = AnimeCommentSubmission(73, 42, it, CommentSubmissionStatus.Failed) },
            )
        }
        compose.onNode(hasSetTextAction()).performTextInput("Keep this")
        compose.onNodeWithContentDescription("Send").performClick()
        compose.onNodeWithText("Could not post your comment. Your draft is still here.").assertExists()
        compose.onNodeWithText("Comments").performClick()
        compose.onAllNodes(hasSetTextAction()).assertCountEquals(0)
        compose.onNodeWithText("Comments").performClick()
        compose.onNode(hasSetTextAction() and hasText("Keep this")).performTextReplacement("New draft")
        compose.runOnIdle { submission.value = submission.value!!.copy(status = CommentSubmissionStatus.Sent) }
        compose.onNode(hasSetTextAction() and hasText("New draft")).assertExists()
        compose.runOnIdle { visible.value = false }
        compose.runOnIdle { visible.value = true }
        compose.onNode(hasSetTextAction() and hasText("New draft")).assertExists()
        compose.runOnIdle { viewer.value = 43L }
        compose.onNode(hasSetTextAction() and hasText("New draft")).assertDoesNotExist()
        assertTrue(requests.isEmpty())
    }

    @Test
    fun offlineDraftIsPrivateAndRestoresWithoutFocusOrSubmission() {
        val viewer = mutableStateOf<Long?>(null)
        val offline = mutableStateOf(true)
        val key = SocialDraftKey(42, SocialDraftKind.AnimeComment, 73)
        val reads = mutableListOf<SocialDraftKey>()
        val stored = mutableMapOf<SocialDraftKey, SocialDraft>()
        val drafts = SocialDrafts(
            read = { reads += it; stored[it] },
            save = { target, value -> if (value == null) stored.remove(target) else stored[target] = value },
            clear = { _, _ -> error("Only the view model acknowledges a send") },
        )
        val submission = mutableStateOf<AnimeCommentSubmission?>(null)
        val posted = mutableListOf<String>()
        showGuest {
            CompositionLocalProvider(LocalSocialDrafts provides drafts) {
                if (offline.value) {
                    OfflineCommentThreadsButton(73, viewer.value, rememberVisualFocusGridState(2), 0)
                } else DetailsCommentsSection(
                    animeId = 73, profileId = viewer.value, submission = submission.value,
                    totalComments = 0, active = false,
                    onAddAnimeComment = {
                        posted += it
                        submission.value = AnimeCommentSubmission(73, 42, it, CommentSubmissionStatus.Failed)
                    },
                )
            }
        }
        compose.onNodeWithText("Comment draft").assertDoesNotExist()
        compose.runOnIdle { viewer.value = 42 }
        compose.onNodeWithText("Comment draft").performClick()
        compose.onNodeWithContentDescription("Send").assertDoesNotExist()
        compose.onNode(hasSetTextAction()).performTextInput("  New draft  ")
        compose.onNodeWithText("Done").performClick()
        compose.runOnIdle {
            assertEquals(SocialDraft("  New draft  "), stored[key])
            offline.value = false
        }
        compose.onNodeWithText("Comments").assertExists()
        val field = compose.onNode(hasSetTextAction() and hasText("  New draft  "))
        field.assertIsNotFocused()
        compose.runOnIdle {
            assertEquals(listOf(key, key), reads)
            assertTrue(posted.isEmpty())
            // Replaying the previous success must not erase a freshly typed identical comment.
            submission.value = AnimeCommentSubmission(73, 42, "New draft", CommentSubmissionStatus.Sent)
        }
        field.assertExists()
        compose.onNodeWithContentDescription("Send").performClick()
        compose.onNodeWithText("Could not post your comment. Your draft is still here.").assertExists()
        field.performTextReplacement("Revised")
        compose.onNodeWithText("Could not post your comment. Your draft is still here.").assertDoesNotExist()
        assertEquals(listOf("New draft"), posted)
        assertTrue(requests.isEmpty())
    }

    @Test
    fun postDirectoryRetriesTheSameOffsetAndDeduplicatesOverlappingPages() {
        showGuest { CommentDirectory(81, CommentTarget.Post) { error("Unexpected dismissal") } }
        awaitText("First entry")
        compose.onNodeWithText("Load more").performClick()
        awaitText("Retry")
        compose.onNodeWithText("First entry").assertExists()
        compose.onNodeWithText("Retry").performClick()
        awaitText("Last entry")
        compose.onAllNodesWithText("First entry").assertCountEquals(1)
        compose.onNodeWithText("Load more").assertDoesNotExist()
        assertEquals(listOf("0", "20", "20"), requests.map { it.url.queryParameter("skip") })
        assertTrue(requests.all { it.url.encodedPath == "/comments/post/81" && it.header("Authorization") == null })
    }

    @Test
    fun failedReplySurvivesReopeningTheEditorButIsIsolatedFromAnotherProfile() {
        val viewerId = mutableStateOf(42L)
        val root = AnimeComment(5, 7, "Alice", "", "Opening", 0, 0, 0, 0)
        showGuest { guest ->
            // Stale credentials must fail locally without losing the text or sending an anonymous request.
            val community = CommunityContext(guest.repository, UserProfile(viewerId.value, "Me", "")) { _, _ ->
                error("Unexpected update")
            }
            CommentThreadDialog(community, 73, root, { error("Unexpected update") }) { error("Unexpected dismissal") }
        }
        compose.onNodeWithText("Reply").performClick()
        compose.onNode(hasSetTextAction()).performTextInput("A private draft")
        compose.onNodeWithText("Send").performClick()
        awaitText("Could not save your changes")
        compose.onNode(hasSetTextAction() and hasText("A private draft")).assertExists()
        compose.onNodeWithText("Cancel").performClick()
        compose.onNodeWithText("Reply").performClick()
        compose.onNode(hasSetTextAction() and hasText("A private draft")).assertExists()
        compose.runOnIdle { viewerId.value = 43 }
        compose.onNodeWithText("Reply").performClick()
        compose.onNodeWithText("A private draft").assertDoesNotExist()
        assertTrue(requests.isEmpty())
    }

    @Test
    fun optedInThreadReopensOfflineWithAttributionAndSpoilerProtectionWithoutNewRequests() {
        val storage = CommentSnapshotStorage(RuntimeEnvironment.getApplication(), null)
        val offline = mutableStateOf(false)
        val root = AnimeComment(
            id = 5, userId = 7, userName = "Alice", avatarUrl = "",
            text = "Final reveal", spoiler = true, createdAtSeconds = 0, likes = 1, dislikes = 0, childrenCount = 1,
        )
        runBlocking { storage.setEnabled(true) }
        try {
            showGuest { community ->
                if (offline.value) {
                    CompositionLocalProvider(LocalCommunity provides null) {
                        OfflineThreadsDialog(null) { error("Unexpected dismissal") }
                    }
                } else {
                    CommentThreadDialog(community, 73, root, { error("Unexpected update") }) { error("Unexpected dismissal") }
                }
            }
            awaitText("A public reply")
            compose.waitUntil(5_000) { runBlocking { storage.list(73).size == 1 } }
            compose.runOnIdle { offline.value = true }
            awaitText("Spoiler hidden")
            compose.onNodeWithText("Final reveal").assertDoesNotExist()
            compose.onNodeWithText("Alice").performClick()
            awaitText("A public reply")
            compose.onNodeWithText("Bob").assertExists()
            compose.onNodeWithText("Final reveal").assertDoesNotExist()
            compose.onNodeWithText("Reveal spoiler").performClick()
            compose.onNodeWithText("Final reveal").assertExists()
            compose.onNodeWithText("Reply").assertDoesNotExist()
            compose.onNodeWithContentDescription("Like").assertDoesNotExist()
            compose.onNodeWithContentDescription("Comment actions").assertDoesNotExist()
            compose.onNodeWithText("Report comment").assertDoesNotExist()
            compose.onAllNodes(hasSetTextAction()).assertCountEquals(0)
            assertEquals(listOf("/comments/5/children"), requests.map { it.url.encodedPath })
        } finally {
            runBlocking { storage.setEnabled(false) }
        }
    }

    @Test
    fun guestCanReadRepliesAndRevealASpoilerWithoutWriting() {
        val root = AnimeComment(
            id = 5, userId = 7, userName = "Alice", avatarUrl = "",
            text = "The ending", rawText = "[spoiler]The ending[/spoiler]", spoiler = true,
            createdAtSeconds = 0, likes = 2, dislikes = 1, childrenCount = 1,
        )
        showGuest { community ->
            CommentThreadDialog(
                community, 73, root,
                onUpdate = { error("Unexpected guest update") },
                onDismiss = { error("Unexpected dismissal") },
            )
        }

        awaitText("A public reply")
        compose.onNodeWithText("The ending", substring = true).assertDoesNotExist()
        compose.onNode(hasText("Reveal spoiler") and hasClickAction()).performClick()
        compose.onNodeWithText("The ending").assertExists()
        compose.onNodeWithText("A public reply").assertExists()
        compose.onNodeWithText("Reply").assertDoesNotExist()
        compose.onNodeWithContentDescription("Report comment").assertDoesNotExist()
        compose.onAllNodes(hasSetTextAction()).assertCountEquals(0)
        assertEquals(listOf("GET /comments/5/children"), requests.map { "${it.method} ${it.url.encodedPath}" })
        assertTrue(requests.all { it.header("Authorization") == null })
    }

    @Test
    fun changingSortKeepsTheToolbarAndViewportInPlaceWithoutOfferingThePreviousOrder() {
        val release = CountDownLatch(1)
        showGuest(beforeResponse = { request ->
            if (request.url.queryParameter("sort") == "nice") check(release.await(10, TimeUnit.SECONDS))
        }) { CommentDirectory(73) { error("Unexpected dismissal") } }
        awaitText("Newest comment")
        val sort = compose.onNodeWithText("Most popular")
        val list = compose.onNode(hasScrollToIndexAction())
        val toolbarBounds = sort.getUnclippedBoundsInRoot()
        val viewport = list.getUnclippedBoundsInRoot()
        try {
            sort.performClick()
            compose.waitUntil(5_000) { requests.size == 2 }
            compose.onNodeWithText("Newest comment").assertDoesNotExist()
            compose.onNodeWithText("Popular comment").assertDoesNotExist()
            assertEquals(toolbarBounds, sort.getUnclippedBoundsInRoot())
            assertEquals(viewport, list.getUnclippedBoundsInRoot())
        } finally {
            release.countDown()
        }
        awaitText("Popular comment")
        assertEquals(toolbarBounds, sort.getUnclippedBoundsInRoot())
        assertEquals(viewport, list.getUnclippedBoundsInRoot())
        compose.onNodeWithText("Newest comment").assertDoesNotExist()
        assertEquals(listOf("new", "nice"), requests.map { it.url.queryParameter("sort") })
        assertTrue(requests.all { it.method == "GET" && it.url.queryParameter("skip") == "0" })
    }

    @Test
    @Config(qualifiers = "w360dp-h640dp-mdpi")
    fun guestCanInspectFeedVotesAndReturnThroughTheMenuWithoutOpeningAThread() {
        showGuest(firstPage = """{"comments":[{"id":5,"user_id":7,"name":"Alice","text":"Opening","likes":1}]}""") {
            CommentDirectory(73) { error("Back must remain in the discussion") }
        }
        awaitText("Opening")
        compose.onNodeWithText("Sign in to leave a comment").assertExists()
        compose.onAllNodes(hasSetTextAction()).assertCountEquals(0)
        compose.onNodeWithText("Reply").assertDoesNotExist()
        compose.onNodeWithContentDescription("Saved discussions").assertDoesNotExist()
        compose.onNodeWithContentDescription("Comment actions").performClick()
        compose.onNodeWithText("Edit history").assertDoesNotExist()
        compose.onNodeWithText("Report comment").assertDoesNotExist()
        compose.onNodeWithText("Who voted").performClick()
        awaitText("Robin")
        compose.runOnIdle { pressDialogBack() }
        compose.onNodeWithText("Who voted").assertExists()
        compose.onNodeWithText("Robin").assertDoesNotExist()
        compose.runOnIdle { pressDialogBack() }
        compose.onNodeWithText("Opening").assertExists()
        compose.onNodeWithText("Newest").assertExists()
        assertEquals(listOf("/comments/anime/73", "/comments/5/vote/users"), requests.map { it.url.encodedPath })
        assertTrue(requests.all { it.method == "GET" && it.header("Authorization") == null })
    }

    @Test
    fun guestCanOpenAVoterProfileWithoutLoadingPrivateHistory() {
        val root = AnimeComment(
            id = 5, userId = 7, userName = "Alice", avatarUrl = "", text = "Discussion",
            createdAtSeconds = 0, likes = 1, dislikes = 0, childrenCount = 0,
        )
        showGuest { community ->
            CommentThreadDialog(community, 73, root, { error("Unexpected update") }) { error("Unexpected dismissal") }
        }
        compose.onNodeWithContentDescription("Comment actions").performClick()
        compose.onNodeWithText("Edit history").assertDoesNotExist()
        compose.onNodeWithText("Report comment").assertDoesNotExist()
        compose.onNodeWithText("Who voted").performClick()
        awaitText("Robin")
        compose.onNodeWithText("Robin").performClick()
        awaitText("Profile opened")
        assertEquals(listOf("/comments/5/vote/users", "/users/id17"), requests.map { it.url.encodedPath })
        assertTrue(requests.all { it.method == "GET" && it.header("Authorization") == null })
    }

    private fun showGuest(
        beforeResponse: (Request) -> Unit = {}, firstPage: String? = null,
        content: @Composable (CommunityContext) -> Unit,
    ) {
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            requests += request
            beforeResponse(request)
            val response = when (request.url.encodedPath) {
                "/comments/post/81" -> when (requests.size) {
                    1 -> List(20) { """{"id":12,"text":"First entry"}""" }.joinToString(
                        prefix = """{"comments":[""", postfix = "]}",
                    )
                    2 -> "{}"
                    else -> """{"comments":[{"id":12,"text":"First entry"},{"id":13,"text":"Last entry"}]}"""
                }
                "/comments/5/vote/users" -> """[{"id":17,"nickname":"Robin","vote":1}]"""
                "/users/id17" -> """{"id":17,"nickname":"Robin","about":"Profile opened"}"""
                "/comments/5/children" -> """{"comments":[{"id":9,"name":"Bob","user_id":8,"text":"A public reply"}]}"""
                "/comments/anime/73" -> firstPage?.takeIf { request.url.queryParameter("skip") == "0" } ?: when (request.url.queryParameter("sort")) {
                    "new" -> """{"comments":[{"id":12,"name":"Carol","user_id":10,"text":"Newest comment"}]}"""
                    "nice" -> """{"comments":[{"id":11,"name":"Dan","user_id":13,"text":"Popular comment"}]}"""
                    else -> error("Unexpected sort order")
                }
                else -> error("Unexpected request: ${request.url}")
            }
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body("""{"response":$response}""".toResponseBody()).build()
        }.build()
        val repository = YummyAnimeRepository(api = YummyAnimeApi(client))
        val guest = CommunityContext(repository, null) { _, _ -> error("Unexpected guest mutation") }
        compose.setContent {
            CompositionLocalProvider(
                LocalAppNavigationController provides remember { AppNavigationController() },
                LocalUiLanguage provides ContentLanguage.English,
                LocalCommunity provides guest,
            ) {
                YummyDroidTheme { content(guest) }
            }
        }
    }

    private fun awaitText(text: String) {
        compose.waitUntil(timeoutMillis = 5_000) {
            compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()
        }
    }
}
