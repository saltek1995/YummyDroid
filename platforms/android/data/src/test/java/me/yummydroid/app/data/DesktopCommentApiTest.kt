package me.yummydroid.app.data

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer

class DesktopCommentApiTest {
    private val requests = mutableListOf<Request>()
    private val comment = AnimeComment(
        id = 9, userId = 7, userName = "", avatarUrl = "", text = "original",
        createdAtSeconds = 0, likes = 0, dislikes = 0, childrenCount = 0,
    )

    @Test
    fun discussionPagesPreserveRowCountForSkipAndUseTheRequestedTargetAndViewer() = runBlocking {
        val api = api { 200 to """{"comments":[{"id":2},{"id":2},{"id":4,"deleted_at":1,"text":"hidden"}]}""" }
        val targets = listOf(CommentTarget.Anime to "anime", CommentTarget.Post to "post", CommentTarget.Review to "review")
        for ((target, path) in targets) {
            val token = if (target == CommentTarget.Post) null else "session"
            val rows = api.getDiscussionPage(target, 81, token, CommentSort.Popular, PageWindow(6, 3))
            assertEquals(listOf(2L, 2L, 4L), rows.map { it.id })
            assertTrue(rows.last().deleted && rows.last().rawText.isEmpty())
            val request = requests.last()
            assertEquals("/comments/$path/81", request.url.encodedPath)
            assertEquals("6", request.url.queryParameter("skip"))
            assertEquals("3", request.url.queryParameter("limit"))
            assertEquals("nice", request.url.queryParameter("sort"))
            assertEquals(token?.let { "Bearer $it" }, request.header("Authorization"))
        }
    }

    @Test
    fun invalidPagesAndMissingCredentialsCannotSilentlyUseGuestAccess() = runBlocking {
        val api = api { 200 to "null" }
        suspend fun page(id: Long = 1, token: String? = null, offset: Int = 0, limit: Int = 10) =
            api.getDiscussionPage(CommentTarget.Post, id, token, CommentSort.New, PageWindow(offset, limit))

        assertFailsWith<IllegalArgumentException> { page(id = 0) }
        assertFailsWith<IllegalArgumentException> { page(offset = -1) }
        assertFailsWith<IllegalArgumentException> { page(limit = 0) }
        assertFailsWith<IllegalArgumentException> { page(limit = 101) }
        assertFailsWith<IllegalArgumentException> { page(token = " ") }
        assertFailsWith<IllegalArgumentException> { api.getCommentReplies(9, "") }
        assertFailsWith<IllegalArgumentException> { api.getCommentHistory(9, " ") }
        assertFailsWith<IllegalArgumentException> { api.getCommentVoters(0, null) }
        assertFailsWith<IllegalArgumentException> { api.getCommentVoters(9, "") }
        assertTrue(requests.isEmpty())
    }

    @Test
    fun reportingRequiresAnActiveViewerAndAnotherUsersUndeletedComment() = runBlocking {
        val api = api { 200 to if (requests.size == 1) "true" else "\"true\"" }
        assertFailsWith<IllegalArgumentException> { api.reportComment(0, comment, "session") }
        assertFailsWith<IllegalArgumentException> { api.reportComment(42, comment, " ") }
        assertFailsWith<IllegalArgumentException> { api.reportComment(7, comment, "session") }
        assertFailsWith<IllegalArgumentException> { api.reportComment(42, comment.copy(deleted = true), "session") }
        assertFailsWith<IllegalArgumentException> { api.reportComment(42, comment.copy(userId = 0), "session") }
        assertTrue(requests.isEmpty())

        api.reportComment(42, comment, "session")
        val request = requests.single()
        assertEquals("PUT", request.method)
        assertEquals("/comments/9/claim", request.url.encodedPath)
        assertEquals("Bearer session", request.header("Authorization"))
        assertEquals("{}", Buffer().also { request.body!!.writeTo(it) }.readUtf8())
        assertFailsWith<IllegalStateException> { api.reportComment(42, comment, "session") }
        assertEquals(2, requests.size)
    }

    @Test
    fun voterAndHistoryReadsDistinguishRestrictedEmptyAndRetryableResponses() = runBlocking {
        val api = api {
            when (requests.size) {
                1 -> 200 to """{"likes":[{"id":7,"name":"Lee"}]}"""
                2 -> 200 to """[{"new_text":"after","old_text":"[spoiler]before[/spoiler]"}]"""
                3 -> 403 to "null"
                4 -> 401 to "null"
                5 -> 200 to """{"history":[]}"""
                else -> 503 to "null"
            }
        }
        assertEquals(listOf(CommentVoter(7, "Lee", "", 1)), api.getCommentVoters(9, null))
        assertNull(requests.first().header("Authorization"))
        assertEquals("/comments/9/vote/users", requests.first().url.encodedPath)
        val revision = requireNotNull(api.getCommentHistory(9, "session")).single()
        assertEquals("after", revision.current.text)
        assertTrue(requireNotNull(revision.previous).spoiler)
        assertEquals("Bearer session", requests.last().header("Authorization"))
        assertEquals("/comments/9/history", requests.last().url.encodedPath)
        assertNull(api.getCommentHistory(9, "session"))
        assertNull(api.getCommentVoters(9, "session"))
        assertEquals(emptyList(), api.getCommentHistory(9, "session"))
        val error = assertFailsWith<ApiHttpException> { api.getCommentVoters(9, "session") }
        assertEquals(503, error.statusCode)
    }

    @Test
    fun repositoryRechecksTheViewerEvenWhenTheServerWithholdsHistory() = runBlocking {
        val storage = AuthStorage(InMemoryPlaybackPreferences()).apply {
            saveSession("session", UserProfile(42, "reader", ""))
        }
        val api = api {
            storage.saveSession("replacement", UserProfile(42, "reader", ""))
            403 to "null"
        }
        val repository = YummyAnimeRepository(api = api, authStorage = storage)
        assertFailsWith<IllegalStateException> { repository.getCommentHistory(9, 42) }
        assertEquals("Bearer session", requests.single().header("Authorization"))
    }

    private fun api(respond: () -> Pair<Int, String>): YummyAnimeApi {
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            requests += request
            val (code, payload) = respond()
            Response.Builder()
                .request(request)
                .protocol(Protocol.HTTP_1_1)
                .code(code)
                .message("test")
                .body("""{"response":$payload}""".toResponseBody())
                .build()
        }.build()
        return YummyAnimeApi(client)
    }
}
