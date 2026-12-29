package me.yummydroid.app.data

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer

class CommentThreadsTest {
    private val session = AuthStorage(InMemoryPlaybackPreferences()).apply {
        saveSession("profile-token", UserProfile(42, "reader", ""))
    }
    private val requests = mutableListOf<Request>()
    private val ownComment = AnimeComment(
        id = 9, userId = 42, userName = "", avatarUrl = "", text = "original",
        createdAtSeconds = 0, likes = 0, dislikes = 0, childrenCount = 0,
    )

    @Test
    fun animePostUsesTheSubmittingProfileAndAcceptsAnAcknowledgementWithoutARow() = runBlocking {
        val repository = repository("""{"success":true}""", """{"id":9,"user_id":42,"text":"Next"}""")
        assertNull(repository.addAnimeComment(42, 73, " Draft "))
        assertRequest(0, "POST", "/comments/anime/73", """{"text":"Draft"}""")
        assertEquals(9L, repository.addAnimeComment(42, 73, "Next")?.id)
        session.saveSession("replacement", UserProfile(84, "other", ""))
        assertFailsWith<IllegalStateException> { repository.addAnimeComment(42, 73, "Stale") }
        session.clear()
        assertFailsWith<IllegalStateException> { repository.addAnimeComment(42, 73, "Guest") }
        assertEquals(2, requests.size)
    }

    @Test
    fun threadsKeepRawSpoilersAndVotesButHideDeletedText() = runBlocking {
        val repository = repository(
            """{"comments":[{"id":5,"children_count":2,"vote":1,"avatars":{"small":"//cdn.test/avatar"}}]}""",
            """{"comments":[
                {"id":9,"name":"Reader","user_id":42,"vote":-1,"text":"[спойлер=\"Title\"]secret[/спойлер]"},
                {"id":10,"deleted_at":1725000000,"text":"removed"}
            ]}""",
            """{"comments":[]}""",
        )
        val parent = repository.getSortedComments(73, CommentSort.Popular, offset = 20, limit = 10).single()
        assertEquals(2, parent.childrenCount)
        assertEquals("https://cdn.test/avatar", parent.avatarUrl)
        assertEquals(1, parent.vote)
        assertRequest(0, "GET", "/comments/anime/73")
        assertEquals("nice", requests.first().url.queryParameter("sort"))
        assertEquals("20", requests.first().url.queryParameter("skip"))
        val (reply, deleted) = repository.getCommentReplies(parent.id)
        assertRequest(1, "GET", "/comments/5/children")
        assertEquals("Reader", reply.userName)
        assertEquals(-1, reply.vote)
        assertTrue(reply.spoiler)
        assertEquals("""[спойлер="Title"]secret[/спойлер]""", reply.rawText)
        assertTrue(deleted.deleted)
        assertEquals("", deleted.text)
        assertEquals("", deleted.rawText)

        session.clear()
        assertTrue(repository.getCommentReplies(parent.id).isEmpty())
        assertRequest(2, "GET", "/comments/5/children", signedIn = false)
    }

    @Test
    fun postAndReviewDiscussionsUseTheirOwnObjectIdsAndSession() = runBlocking {
        val repository = repository(
            """{"comments":[{"id":11,"text":"post comment"}]}""",
            """{"id":12,"user_id":42,"text":"new"}""",
            """{"id":13,"user_id":42,"text":"answer"}""",
        )
        val page = repository.getDiscussionPage(CommentTarget.Post, 81, null, CommentSort.Old, 20, 20)
        assertEquals(11L, page.single().id)
        assertRequest(0, "GET", "/comments/post/81", signedIn = false)
        assertEquals("20", requests[0].url.queryParameter("skip"))
        assertEquals("old", requests[0].url.queryParameter("sort"))
        repository.postDiscussionComment(42, CommentTarget.Review, 82, " new ")
        assertRequest(1, "POST", "/comments/review/82", """{"text":"new"}""")
        repository.postDiscussionComment(42, CommentTarget.Post, 81, "answer", 11, 11)
        assertRequest(2, "POST", "/comments/post/81", """{"text":"answer","parent_comment":11,"reply_to_comment":11}""")
    }

    @Test
    fun duplicateAndInvalidRepliesDoNotCreateAnotherRootOrDuplicateRows() = runBlocking {
        val repository = repository("""{"comments":[{"id":0},{"id":5},{"id":7},{"id":7},{"id":8}]}""")
        assertEquals(listOf(7L, 8L), repository.getCommentReplies(5, null).map { it.id })
        assertRequest(0, "GET", "/comments/5/children", signedIn = false)
    }

    @Test
    fun partialEditKeepsTheThreadAndRejectedResponsesCannotReplaceItsRows() = runBlocking {
        val root = ownComment.copy(childrenCount = 3, likes = 7, userName = "Author")
        val repository = repository(
            """{"id":9,"text":"edited"}""",
            """{"id":9,"user_id":18,"text":"another author"}""",
            """{"id":9,"user_id":42,"text":"echo of the root"}""",
            """"true"""",
        )
        val edited = repository.editComment(42, root, "edited")
        assertEquals(root.copy(text = "edited", rawText = "edited"), edited)
        assertFailsWith<IllegalStateException> { repository.editComment(42, root, "bad") }
        assertFailsWith<IllegalStateException> { repository.postCommentReply(42, 73, 9, 10, "echo") }
        assertFailsWith<IllegalStateException> { repository.deleteComment(42, root) }
        assertEquals(4, requests.size)
    }

    @Test
    fun nestedReplySendsBothThreadRootAndRecipientAndUsesServerComment() = runBlocking {
        val repository = repository("""{"id":11,"user_id":42,"time":123,"text":"published"}""")
        val created = repository.postCommentReply(42, 73, parentId = 5, replyToId = 9, text = "  reply  ")
        assertRequest(0, "POST", "/comments/anime/73", """{"text":"reply","parent_comment":5,"reply_to_comment":9}""")
        assertEquals(11L, created.id)
        assertEquals(123L, created.createdAtSeconds)
        assertEquals("published", created.text)
    }

    @Test
    fun lateVoteIsDiscardedWhenTheViewerChangesDuringTheRequest() = runBlocking {
        val repository = repository("""{"success":true,"likes":18,"dislikes":1}""") {
            session.saveSession("replacement", UserProfile(54, "Other", ""))
        }
        assertFailsWith<IllegalStateException> {
            repository.voteComment(42, ownComment.copy(userId = 7), 1)
        }
        assertRequest(0, "PUT", "/comments/9/vote", """{"action":1}""")
    }

    @Test
    fun switchingAndRemovingVotesUsesServerTotals() = runBlocking {
        val repository = repository(
            """{"likes":12,"dislikes":2,"success":true}""",
            """{"likes":11,"dislikes":4,"success":true}""",
            """{"likes":11,"dislikes":3,"success":true}""",
        )
        val original = ownComment.copy(userId = 84)
        val liked = repository.voteComment(42, original, 1)
        assertRequest(0, "PUT", "/comments/9/vote", """{"action":1}""")
        assertEquals(original.copy(likes = 12, dislikes = 2, vote = 1), liked)
        val disliked = repository.voteComment(42, liked, -1)
        assertRequest(1, "PUT", "/comments/9/vote", """{"action":-1}""")
        assertEquals(original.copy(likes = 11, dislikes = 4, vote = -1), disliked)
        val removed = repository.voteComment(42, disliked, 0)
        assertRequest(2, "DELETE", "/comments/9/vote")
        assertEquals(original.copy(likes = 11, dislikes = 3, vote = 0), removed)
    }

    @Test
    fun ownerCanEditAndDeleteAComment() = runBlocking {
        val repository = repository("""{"id":9,"user_id":42,"text":"edited","likes":3}""", "true")
        val updated = repository.editComment(42, ownComment, "  edited  ")
        assertRequest(0, "PATCH", "/comments/9", """{"text":"edited"}""")
        assertEquals("edited", updated.rawText)
        assertEquals(3L, updated.likes)
        repository.deleteComment(42, updated)
        assertRequest(1, "DELETE", "/comments/9", "{}")
    }

    @Test
    fun failedMutationsDoNotReportSuccessOnHttp200() = runBlocking {
        val repository = repository("""{"likes":0,"dislikes":0,"success":false}""", "false")
        assertFailsWith<IllegalStateException> { repository.voteComment(42, ownComment.copy(userId = 7), 1) }
        assertFailsWith<IllegalStateException> { repository.deleteComment(42, ownComment) }
        assertEquals(2, requests.size)
    }

    @Test
    fun invalidContentForeignOwnershipAndStaleProfilesNeverReachTheNetwork() = runBlocking {
        val repository = repository()
        val foreign = ownComment.copy(userId = 84)
        assertFailsWith<IllegalArgumentException> { repository.editComment(42, foreign, "edit") }
        assertFailsWith<IllegalArgumentException> { repository.deleteComment(42, foreign) }
        assertFailsWith<IllegalArgumentException> { repository.editComment(42, ownComment, " ") }
        assertFailsWith<IllegalArgumentException> { repository.postCommentReply(42, 73, 5, 9, " ") }
        assertFailsWith<IllegalArgumentException> { repository.voteComment(42, foreign, 2) }
        assertFailsWith<IllegalArgumentException> { repository.voteComment(42, ownComment, 1) }
        assertFailsWith<IllegalArgumentException> { repository.voteComment(42, foreign.copy(deleted = true), 1) }

        session.saveSession("replacement", UserProfile(84, "other", ""))
        assertFailsWith<IllegalStateException> { repository.postCommentReply(42, 73, 5, 9, "reply") }
        assertFailsWith<IllegalStateException> { repository.voteComment(42, foreign, 1) }
        assertFailsWith<IllegalStateException> { repository.editComment(42, ownComment, "edit") }
        assertFailsWith<IllegalStateException> { repository.deleteComment(42, ownComment) }
        assertTrue(requests.isEmpty())
    }

    @Test
    fun commentReportUsesTheActiveProfileAndOnlyAnExplicitBooleanConfirmsSubmission() = runBlocking {
        val target = ownComment.copy(userId = 7)
        val comments = repository("true", "false", "\"true\"")
        comments.reportComment(42, target)
        assertRequest(0, "PUT", "/comments/9/claim", "{}")
        assertFailsWith<IllegalStateException> { comments.reportComment(42, target) }
        assertFailsWith<IllegalStateException> { comments.reportComment(42, target) }
        val rejected = assertFailsWith<ApiHttpException> {
            repository("false", status = 400).reportComment(42, target)
        }
        assertEquals(400, rejected.statusCode)
        assertEquals(4, requests.size)
    }

    @Test
    fun guestsAndStaleProfilesCannotReportAndInvalidTargetsAreBlockedBeforeSending() = runBlocking {
        val target = ownComment.copy(userId = 7)
        val repository = repository()
        assertFailsWith<IllegalArgumentException> { repository.reportComment(42, ownComment) }
        assertFailsWith<IllegalArgumentException> { repository.reportComment(42, target.copy(deleted = true)) }
        assertFailsWith<IllegalArgumentException> { repository.reportComment(42, target.copy(userId = 0)) }
        assertFailsWith<IllegalArgumentException> { repository.reportComment(42, target.copy(id = 0)) }
        assertFailsWith<IllegalStateException> { repository.reportComment(84, target) }
        session.clear()
        assertFailsWith<IllegalStateException> { repository.reportComment(42, target) }
        assertTrue(requests.isEmpty())
    }

    @Test
    fun voterListsUseProfileIdsAndDoNotInventUnknownVoteDirections() = runBlocking {
        val repository = repository(
            """{"likes":[{"id":7,"nickname":"Jane"},{"id":7},{"id":0}],"dislikes":[{"user_id":9,"name":"Max"}]}""",
            """[{"user":{"id":12,"nickname":"Lee"},"vote":-1},{"user_id":14,"name":"Sam"},{"id":88,"user_id":0}]""",
        )
        val grouped = repository.getCommentVoters(5, viewerId = null)
        assertRequest(0, "GET", "/comments/5/vote/users", signedIn = false)
        assertEquals(listOf(CommentVoter(7, "Jane", "", 1), CommentVoter(9, "Max", "", -1)), grouped)
        val flat = repository.getCommentVoters(5, viewerId = 42)
        assertRequest(1, "GET", "/comments/5/vote/users")
        assertEquals(listOf(CommentVoter(12, "Lee", "", -1), CommentVoter(14, "Sam", "", null)), flat)
    }

    @Test
    fun historyPreservesSpoilerMetadataAndExcludesDeletedTextAndOtherModerationEvents() = runBlocking {
        val repository = repository(
            """{"history":[
                {"change_type":"delete","text":"removed"},
                {"deleted_at":123,"text":"not public"},
                {"change_type":"edit","user_id":7,"date":123,"new_text":"After &amp; now",
                 "old_text":"[spoiler]before[/spoiler]"}
            ]}""",
        )
        val revision = requireNotNull(repository.getCommentHistory(5, 42)).single()
        assertRequest(0, "GET", "/comments/5/history")
        assertEquals(7L, revision.current.userId)
        assertEquals(123L, revision.current.createdAtSeconds)
        assertEquals("After & now", revision.current.text)
        val previous = requireNotNull(revision.previous)
        assertTrue(previous.spoiler)
        assertEquals("before", previous.text)
    }

    @Test
    fun unavailableAndEmptyListsAreDistinctAndSessionChecksPrecedeReads() = runBlocking {
        val repository = repository("null", "[]", "{}", """{"users":[]}""")
        assertNull(repository.getCommentHistory(5, 42))
        assertEquals(emptyList(), repository.getCommentHistory(5, 42))
        assertNull(repository.getCommentVoters(5, 42))
        assertEquals(emptyList(), repository.getCommentVoters(5, 42))
        session.clear()
        assertFailsWith<IllegalStateException> { repository.getCommentHistory(5, 42) }
        assertFailsWith<IllegalStateException> { repository.getCommentVoters(5, 42) }
        assertEquals(4, requests.size)
    }

    @Test
    fun permissionDenialsAreUnavailableWhileServerErrorsRemainRetryable() = runBlocking {
        assertNull(repository("null", status = 401).getCommentHistory(5, 42))
        assertNull(repository("null", status = 403).getCommentVoters(5, 42))
        val failure = assertFailsWith<ApiHttpException> { repository("null", status = 503).getCommentHistory(5, 42) }
        assertEquals(503, failure.statusCode)
    }

    private fun repository(
        vararg responses: String,
        status: Int = 200,
        beforeResponse: () -> Unit = {},
    ): YummyAnimeRepository {
        var next = 0
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            requests += request
            val response = responses[next++]
            beforeResponse()
            Response.Builder()
                .request(request)
                .protocol(Protocol.HTTP_1_1)
                .code(status)
                .message("OK")
                .body("""{"response":$response}""".toResponseBody())
                .build()
        }.build()
        return YummyAnimeRepository(api = YummyAnimeApi(client), authStorage = session)
    }

    private fun assertRequest(index: Int, method: String, path: String, body: String? = null, signedIn: Boolean = true) {
        val request = requests[index]
        assertEquals(method, request.method)
        assertEquals(path, request.url.encodedPath)
        assertEquals(if (signedIn) "Bearer profile-token" else null, request.header("Authorization"))
        val buffer = Buffer()
        request.body?.writeTo(buffer)
        if (body == null) {
            assertEquals(0L, buffer.size)
        } else {
            assertEquals(Json.parseToJsonElement(body), Json.parseToJsonElement(buffer.readUtf8()))
        }
    }
}
