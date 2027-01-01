package me.yummydroid.app.ui

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import me.yummydroid.app.data.*
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody

class ClientCommentBackendTest {
    private fun api(respond: (Request) -> String) = YummyAnimeApi(
        OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val payload = respond(request)
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("Test")
                .body("""{"response":$payload}""".toResponseBody()).build()
        }.build(),
    )

    private fun discussion(respond: (Request) -> String) = AnimeDiscussionState(
        ClientCommentBackend.forSession(api(respond), CommentTarget.Anime, "session", 42), 11,
    )

    @Test
    fun unsupportedVerificationPreservesTheDraftAndEditor() = runBlocking {
        assertDraftSurvivesVerification(declined = false)
    }

    @Test
    fun declinedVerificationPreservesTheDraftAndEditor() = runBlocking {
        assertDraftSurvivesVerification(declined = true)
    }

    private suspend fun assertDraftSurvivesVerification(declined: Boolean) {
        val state = discussion { request ->
            if (request.method == "GET") """{"comments":[{"id":7,"user_id":9,"text":"Root"}]}"""
            else throw CaptchaRequiredException("challenge")
        }
        if (declined) state.captchaRetry = { _, _ -> false }
        state.send("Unsent")
        assertEquals(CommentFailure.Captcha, state.error)
        assertEquals("Unsent", state.draft)
        assertFalse(state.sending)
        state.feed.load()
        state.begin(DiscussionAction.Reply, 7)
        assertNotNull(state.editor).draft = "Reply"
        state.submitEditor { error("Unconfirmed submission") }
        assertEquals(CommentFailure.Captcha, state.error)
        assertEquals("Reply", state.editor?.draft)
        assertEquals(0, state.posted)
    }

    @Test
    fun verificationResumesOnlyTheOriginalReplyEditVoteOrReportOnce() = runBlocking {
        val writes = mutableListOf<String>()
        val state = discussion { request ->
            if (request.method == "GET") return@discussion """{"comments":[
                {"id":7,"user_id":9,"text":"Root"},{"id":8,"user_id":42,"text":"Mine"}]}"""
            val operation = "${request.method} ${request.url.encodedPath}"
            writes += operation
            if (writes.size % 2 == 1) throw CaptchaRequiredException("challenge")
            when (operation) {
                "POST /comments/anime/11" -> """{"id":12,"user_id":42,"text":"Reply"}"""
                "PATCH /comments/8" -> """{"id":8,"text":"Edited"}"""
                "PUT /comments/7/vote" -> """{"likes":1,"dislikes":0,"success":true}"""
                "PUT /comments/7/claim" -> "true"
                else -> throw AssertionError(operation)
            }
        }
        val pending = ArrayDeque<suspend () -> Unit>()
        state.captchaRetry = { failure, action ->
            assertIs<CaptchaRequiredException>(failure)
            pending.addLast(action)
            true
        }
        suspend fun verify() {
            assertNull(state.error)
            assertFalse(state.sending)
            val action = pending.removeFirst()
            action()
            action()
            assertTrue(pending.isEmpty())
            assertNull(state.error)
            assertEquals(writes.last(), writes[writes.lastIndex - 1])
        }
        state.feed.load()
        state.begin(DiscussionAction.Reply, 7)
        assertNotNull(state.editor).draft = "Reply"
        var saved = 0
        state.submitEditor { saved++ }
        assertEquals(0, saved)
        verify()
        assertEquals(1, saved)
        assertNull(state.editor)
        assertEquals(1, state.feed.rows.first().childrenCount)
        state.begin(DiscussionAction.Edit, 8)
        assertNotNull(state.editor).draft = "Edited"
        state.submitEditor()
        verify()
        assertEquals("Edited", state.feed.rows.last().text)
        state.vote(7, 1)
        verify()
        assertEquals(1, state.feed.rows.first().vote)
        state.openActions(7)
        state.requestReport()
        state.confirmReport()
        assertFalse(state.hasReported(7))
        verify()
        assertTrue(state.hasReported(7))
        assertEquals(8, writes.size)
    }

    @Test
    fun staleVerificationCannotSubmitChangedReopenedOrAlreadySubmittedDrafts() = runBlocking {
        var writes = 0
        var reject = true
        val state = discussion { request ->
            if (request.method == "GET") return@discussion """{"comments":[{"id":7,"user_id":9,"text":"Root"}]}"""
            writes++
            if (reject) throw CaptchaRequiredException("challenge")
            "true"
        }
        val pending = ArrayDeque<suspend () -> Unit>()
        state.captchaRetry = { _, action -> pending.addLast(action); true }
        state.feed.load()
        state.begin(DiscussionAction.Reply, 7)
        val form = assertNotNull(state.editor)
        form.draft = "Reply"
        state.submitEditor()
        form.spoiler = true
        pending.removeFirst()()
        state.submitEditor()
        state.back()
        state.begin(DiscussionAction.Reply, 7)
        assertNotNull(state.editor).apply { draft = "Reply"; spoiler = true }
        pending.removeFirst()()
        assertEquals(2, writes)
        state.back()
        state.send("First")
        state.draft = "Second"
        pending.removeFirst()()
        assertEquals(3, writes)
        state.send()
        reject = false
        state.send()
        pending.removeFirst()()
        assertEquals(5, writes)
        assertEquals(1, state.posted)
    }

    @Test
    fun anotherChallengeStopsAfterOneRetryAndDetachingCancelsPendingVerification() = runBlocking {
        var writes = 0
        val state = discussion { writes++; throw CaptchaRequiredException("challenge") }
        val pending = ArrayDeque<suspend () -> Unit>()
        state.captchaRetry = { _, action -> pending.addLast(action); true }
        state.send("Draft")
        pending.removeFirst()()
        assertEquals(CommentFailure.Captcha, state.error)
        assertTrue(pending.isEmpty())
        assertEquals("Draft", state.draft)
        state.send()
        state.captchaRetry = null
        pending.removeFirst()()
        assertEquals(3, writes)
    }

    @Test
    fun aChallengeDuringConfirmationOrRefreshNeverResubmitsAnAcceptedPost() = runBlocking {
        var writes = 0
        val state = discussion { request ->
            if (request.method == "GET") throw CaptchaRequiredException("refresh")
            writes++
            "true"
        }
        state.captchaRetry = { _, _ -> throw AssertionError("Unexpected retry") }
        state.send("Published") { throw CaptchaRequiredException("after confirmation") }
        assertNull(state.error)
        state.feed.load()
        assertTrue(state.feed.failed)
        assertEquals(1, writes)
        assertEquals(1, state.posted)
        assertEquals("", state.draft)
    }

    @Test
    fun onlyAConfirmedAnimePostClearsTheDraftAndRefreshDoesNotResend() = runBlocking {
        for (stored in listOf(false, true)) {
            val rejected = listOf(
                "false", "{}", """{"success":false}""", """{"id":7,"user_id":81,"text":"Other"}""",
                """{"id":0,"user_id":42,"text":"Finale"}""", """{"id":7,"user_id":42,"text":" "}""",
                """{"success":true,"comment":{"id":7,"user_id":42,"text":"Finale","deleted_at":1}}""",
            )
            val responses = ArrayDeque(rejected + "true")
            var reads = 0
            val api = api { request ->
                assertEquals("/comments/anime/11", request.url.encodedPath)
                assertEquals("Bearer session", request.header("Authorization"))
                if (request.method == "POST") responses.removeFirst() else {
                    reads++
                    """{"comments":[{"id":9,"user_id":42,"text":"Finale"}]}"""
                }
            }
            val backend = if (stored) ClientCommentBackend.forProfile(api, 42, { "session" })
                else ClientCommentBackend.forSession(api, CommentTarget.Anime, "session", 42)
            val discussion = AnimeDiscussionState(backend, 11)
            discussion.draft = "Finale"
            repeat(rejected.size) {
                discussion.send()
                assertEquals(CommentFailure.Send, discussion.error)
                assertEquals("Finale", discussion.draft)
                assertEquals(0, discussion.posted)
            }
            discussion.send()
            assertNull(discussion.error)
            assertEquals(1, discussion.posted)
            assertEquals("", discussion.draft)
            assertTrue(discussion.feed.rows.isEmpty())
            assertTrue(responses.isEmpty())
            discussion.feed.load()
            assertEquals(9L, discussion.feed.rows.single().id)
            assertEquals(1, reads)
        }
    }

    @Test
    fun blankOrThreadSubmissionsCannotReplaceTheFeedDraft() = runBlocking {
        val state = discussion { request ->
            assertEquals("GET", request.method)
            """{"comments":[{"id":7,"user_id":9,"text":"Root"}]}"""
        }
        state.feed.load()
        state.draft = "Existing draft"
        state.requestPost("   ") { error("Blank submission") }
        state.send("   ")
        state.openRoot(state.feed.rows.single())
        assertNotNull(state.thread)
        state.requestPost("In thread") { error("Thread submission") }
        state.send("In thread")
        assertTrue(state.back())
        assertEquals("Existing draft", state.draft)
        assertNull(state.error)
        assertEquals(0, state.posted)
    }

    @Test
    fun guestsReadPublicPagesWithoutLookingUpAStoredSession() = runBlocking {
        val api = api { request ->
            assertNull(request.header("Authorization"))
            assertEquals("GET", request.method)
            """{"comments":[{"id":7,"text":"Hello"}]}"""
        }
        for (backend in listOf(
            ClientCommentBackend.forProfile(api, null, { error("Guest credential lookup") }),
            ClientCommentBackend.forSession(api, CommentTarget.Post, "   ", 42),
            ClientCommentBackend.forSession(api, CommentTarget.Post, "session", null),
        )) {
            val discussion = AnimeDiscussionState(backend, 11, CommentTarget.Post)
            discussion.feed.load()
            assertEquals(7L, discussion.feed.rows.single().id)
            assertFalse(discussion.canPost)
            assertNull(discussion.viewer)
            discussion.requestPost("Guest") { error("Guest submission") }
            discussion.send("Guest")
            assertEquals("", discussion.draft)
            assertNull(discussion.error)
        }
    }

    @Test
    fun changedOrMissingCredentialsRejectResultsEvenForTheSameProfile() = runBlocking {
        var token: String? = "original"
        var requests = 0
        val backend = ClientCommentBackend.forProfile(api { request ->
            requests++
            assertEquals("Bearer original", request.header("Authorization"))
            token = "replacement"
            """{"comments":[{"id":7,"text":"Stale"}]}"""
        }, 42, { token })
        assertFailsWith<IllegalStateException> { backend.replies(5) }
        token = null
        assertFailsWith<IllegalStateException> { backend.history(5) }
        assertEquals(1, requests)
    }

    @Test
    fun pendingVotesKeepTotalsAndCancellationDoesNotMarkTheWriteFailed() = runBlocking {
        val api = api { """{"comments":[{"id":7,"user_id":9,"text":"Hello","likes":4}]}""" }
        val choices = mutableListOf<Int>()
        val votes = CommentVotes(42, submit = { target, value ->
            assertEquals(VoteTarget(VoteKind.Comment, 7), target)
            choices += value
            if (value == 0) throw CancellationException()
            null
        }, selection = { _, server, _ -> choices.lastOrNull() ?: server })
        val discussion = AnimeDiscussionState(
            ClientCommentBackend.forSession(api, CommentTarget.Anime, "session", 42, votes), 11,
        )
        discussion.feed.load()
        discussion.vote(7, 0)
        discussion.vote(7, 2)
        discussion.openActions(7)
        discussion.vote(7, -1)
        assertTrue(discussion.back())
        assertTrue(choices.isEmpty())
        discussion.vote(7, 1)
        assertEquals(4L, discussion.feed.rows.single().likes)
        assertFailsWith<CancellationException> { discussion.vote(7, 1) }
        assertEquals(listOf(1, 0), choices)
        assertFalse(discussion.sending)
        assertNull(discussion.error)
    }
}
