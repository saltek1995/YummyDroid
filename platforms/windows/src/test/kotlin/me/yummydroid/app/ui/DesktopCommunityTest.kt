package me.yummydroid.app.ui

import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import me.yummydroid.app.data.CollectionAccess
import me.yummydroid.app.data.CommentSort
import me.yummydroid.app.data.YummyAnimeApi
import me.yummydroid.app.data.deleteComment
import me.yummydroid.app.data.editComment
import me.yummydroid.app.data.getNewsArticle
import me.yummydroid.app.data.getPublicProfile
import me.yummydroid.app.data.voteComment
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer

internal fun offlineCommunityApi(reply: (Request) -> String): YummyAnimeApi {
    val client = OkHttpClient.Builder().addInterceptor { chain ->
        val request = chain.request()
        val payload = reply(request)
        Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("OK")
            .body("""{"response":$payload}""".toResponseBody()).build()
    }
    return YummyAnimeApi(client.build())
}

class DesktopCommunityTest {
    private fun Request.payload() = Buffer().also { checkNotNull(body).writeTo(it) }.readUtf8()

    @Test
    fun publicCollectionsCountAllRowsButDoNotShowPrivateOrMismatchedDetails() = runBlocking {
        val api = offlineCommunityApi { request ->
            assertNull(request.header("Authorization"))
            when (request.url.encodedPath) {
                "/collection" -> when (request.url.queryParameter("offset")) {
                    "0" -> (1..24).joinToString(prefix = "[", postfix = "]") { """{"id":$it,"public":false}""" }
                    "24" -> """[{"id":25},{"id":25},{"id":26,"public":true}]"""
                    else -> throw AssertionError("Unexpected offset")
                }
                "/collection/25" -> """{"id":25,"animes":[{"anime_id":4,"title":"Аниме"}]}"""
                "/collection/26" -> """{"id":26,"public":false}"""
                "/collection/27" -> """{"id":28}"""
                else -> throw AssertionError("Unexpected collection")
            }
        }
        val feed = api.desktopCollectionFeed(null, CollectionAccess(null, null))
        feed.load()
        assertTrue(feed.rows.isEmpty())
        assertEquals(24, feed.nextOffset)
        feed.load()
        assertEquals(listOf(25L, 26L), feed.rows.map { it.id })
        assertNull(feed.nextOffset)
        assertEquals(4L, api.publicCollection(25).animes.single().id)
        assertFailsWith<IllegalStateException> { api.publicCollection(26) }
        assertFailsWith<IllegalStateException> { api.publicCollection(27) }
        Unit
    }

    @Test
    fun peopleAndNewsUsePublicRequestsAndKeepServiceOffsets() = runBlocking {
        val api = offlineCommunityApi { request ->
            assertNull(request.header("Authorization"))
            when (request.url.encodedPath) {
                "/users" -> {
                    assertEquals("Аня +", request.url.queryParameter("nickname"))
                    val rows = (1..24).joinToString { """{"id":1,"nickname":"Аня"}""" }
                    """{"items":[$rows]}"""
                }
                "/users/id1" -> """{"id":1,"nickname":"Аня","about":"<b>Кино</b>"}"""
                "/posts" -> """[{"id":3,"title":"Премьера","content_preview":"Анонс"}]"""
                "/posts/3" -> """{"id":3,"content":"<p>Текст</p>","animes":[{"anime_id":12,"title":"Фильм"}]}"""
                else -> throw AssertionError("Unexpected public page")
            }
        }
        val users = api.communityPeople("  Аня + ")
        users.load()
        assertEquals(24, users.nextOffset)
        assertEquals("Кино", api.getPublicProfile(users.rows.single().id).about)
        val news = api.communityNews()
        news.load()
        val post = api.getNewsArticle(news.rows.single().id)
        assertEquals("Текст", post.text)
        assertEquals(12L, post.linkedAnime.single().id)
    }

    @Test
    fun pagingRetriesTheSameOffsetAndPropagatesCancellation() = runBlocking {
        val requests = mutableListOf<Int>()
        val feed = CommunityFeed<Long>({ it }) { offset ->
            requests += offset
            when (requests.size) {
                1 -> CommunityBatch(listOf(1L, 1L, 0L), 3)
                2 -> throw IOException()
                3 -> CommunityBatch(listOf(1L, 2L), 5)
                else -> throw CancellationException()
            }
        }
        feed.load()
        feed.load()
        assertTrue(feed.failed)
        assertEquals(listOf(1L), feed.rows)
        feed.load()
        assertFalse(feed.failed)
        assertEquals(listOf(1L, 2L), feed.rows)
        assertFailsWith<CancellationException> { feed.load() }
        assertEquals(listOf(0, 3, 3, 5), requests)
    }

    @Test
    fun guestCanReadButCannotPost() = runBlocking {
        val discussion = AnimeDiscussionState(offlineCommunityApi { request ->
            assertEquals("GET", request.method)
            assertNull(request.header("Authorization"))
            assertEquals("/comments/anime/11", request.url.encodedPath)
            assertEquals("nice", request.url.queryParameter("sort"))
            """{"comments":[{"id":1,"text":"[spoiler]тайна[/spoiler]"},{"id":2,"deleted_at":42,"text":"скрыто"}]}"""
        }, 11, null)
        discussion.sortBy(CommentSort.Popular)
        discussion.feed.load()
        assertTrue(discussion.feed.rows.first().spoiler)
        assertEquals("", discussion.feed.rows.last().text)
        discussion.draft = "Черновик"
        discussion.send()
        assertEquals("Черновик", discussion.draft)
    }

    @Test
    fun failedPostKeepsDraftAndSuccessfulPostDoesNotRepeatOnRefresh() = runBlocking {
        var writes = 0
        val discussion = AnimeDiscussionState(offlineCommunityApi { request ->
            assertEquals("Bearer session", request.header("Authorization"))
            assertEquals("/comments/anime/7", request.url.encodedPath)
            if (request.method == "POST") {
                val json = request.payload()
                assertTrue(json.contains(""""text":"Привет""""))
                if (++writes == 1) throw IOException()
                """{"comment":{"id":8,"text":"Привет"}}"""
            } else {
                assertEquals("new", request.url.queryParameter("sort"))
                """{"comments":[{"id":8,"text":"Привет","name":"Ира"},{"id":6,"text":"И вам"}]}"""
            }
        }, 7, "session")
        discussion.sortBy(CommentSort.Old)
        discussion.draft = "  "
        discussion.send()
        assertEquals(0, writes)
        discussion.draft = "  Привет "
        discussion.send()
        assertTrue(discussion.failed)
        assertEquals("  Привет ", discussion.draft)
        discussion.send()
        assertFalse(discussion.failed)
        assertFalse(discussion.sending)
        assertEquals("", discussion.draft)
        assertEquals(CommentSort.New, discussion.order)
        assertEquals(8L, discussion.feed.rows.single().id)
        discussion.feed.load()
        assertEquals(listOf(8L, 6L), discussion.feed.rows.map { it.id })
        assertEquals("Ира", discussion.feed.rows.first().userName)
        assertEquals(2, writes)
    }

    @Test
    fun guestCanReadAndRetryRepliesToDeletedRootsButCannotMutate() = runBlocking {
        var reads = 0
        val discussion = AnimeDiscussionState(offlineCommunityApi { request ->
            assertNull(request.header("Authorization"))
            assertEquals("GET", request.method)
            when (request.url.encodedPath) {
                "/comments/anime/11" -> """{"comments":[{"id":2,"deleted_at":42,"text":"hidden","children_count":2}]}"""
                "/comments/2/children" -> {
                    if (++reads == 1) throw IOException()
                    """{"comments":[{"id":2},{"id":0},{"id":3,"text":"[спойлер]Секрет[/спойлер]"},{"id":3},
                       {"id":4,"deleted_at":42,"text":"removed"}]}"""
                }
                else -> throw AssertionError("Unexpected request")
            }
        }, 11, null, viewerId = 42)
        discussion.feed.load()
        discussion.openThread(2)
        val thread = assertNotNull(discussion.thread)
        thread.load()
        assertTrue(thread.failed)
        assertTrue(thread.rows.single().deleted)
        thread.load()
        assertFalse(thread.failed)
        assertEquals(listOf(2L, 3L, 4L), thread.rows.map { it.id })
        assertTrue(thread.rows[1].spoiler)
        assertEquals("Секрет", thread.rows[1].text)
        assertEquals("", thread.rows.last().rawText)
        discussion.begin(DiscussionAction.Reply, 3)
        discussion.vote(3, 1)
        assertNull(discussion.editor)
        assertTrue(discussion.back())
        assertNull(discussion.thread)
        assertFalse(discussion.back())
        assertEquals(2, reads)
    }

    @Test
    fun replyUsesRootAndRecipientAndKeepsSeparateDraftOnFailure() = runBlocking {
        var attempts = 0
        val discussion = AnimeDiscussionState(offlineCommunityApi { request ->
            assertEquals("Bearer session", request.header("Authorization"))
            when ("${request.method} ${request.url.encodedPath}") {
                "GET /comments/anime/7" -> """{"comments":[{"id":5,"user_id":7,"text":"Root","children_count":1}]}"""
                "GET /comments/5/children" -> """{"comments":[{"id":9,"user_id":8,"text":"Reply"}]}"""
                "POST /comments/anime/7" -> {
                    assertEquals("""{"text":"[spoiler]тайна[/spoiler]","parent_comment":5,"reply_to_comment":9}""",
                        request.payload())
                    if (++attempts == 1) """{"id":5,"user_id":42,"text":"echo"}"""
                    else """{"comment":{"id":10,"user_id":42,"text":"[spoiler]тайна[/spoiler]"}}"""
                }
                else -> throw AssertionError("Unexpected thread request")
            }
        }, 7, "session", 42)
        discussion.draft = "Черновик верхнего уровня"
        discussion.feed.load()
        discussion.openThread(5)
        val thread = assertNotNull(discussion.thread)
        thread.load()
        discussion.begin(DiscussionAction.Edit, 9)
        assertNull(discussion.editor)
        discussion.begin(DiscussionAction.Reply, 9)
        val form = assertNotNull(discussion.editor)
        form.draft = "  тайна "
        form.spoiler = true
        discussion.submitEditor()
        assertTrue(discussion.failed)
        assertEquals("  тайна ", discussion.editor?.draft)
        discussion.submitEditor()
        assertFalse(discussion.failed)
        assertNull(discussion.editor)
        assertEquals(listOf(5L, 9L, 10L), thread.rows.map { it.id })
        assertTrue(thread.rows.last().spoiler)
        assertEquals(2, thread.rows.first().childrenCount)
        assertEquals(2, discussion.feed.rows.single().childrenCount)
        discussion.begin(DiscussionAction.Delete, 10)
        assertTrue(discussion.back())
        assertNull(discussion.editor)
        assertNotNull(discussion.thread)
        assertTrue(discussion.back())
        assertEquals("Черновик верхнего уровня", discussion.draft)
        assertFalse(discussion.back())
        assertEquals(2, attempts)
    }

    @Test
    fun ownerEditsRawMarkupAndDeletionNeedsPositiveAcknowledgement() = runBlocking {
        var deletes = 0
        val discussion = AnimeDiscussionState(offlineCommunityApi { request ->
            assertEquals("Bearer session", request.header("Authorization"))
            when ("${request.method} ${request.url.encodedPath}") {
                "GET /comments/anime/7" ->
                    """{"comments":[{"id":4,"user_id":42,"text":"[spoiler]secret[/spoiler]","likes":9,"children_count":1}]}"""
                "GET /comments/4/children" -> """{"comments":[{"id":6,"user_id":1,"text":"child"}]}"""
                "PATCH /comments/4" -> {
                    assertEquals("""{"text":"edited"}""", request.payload())
                    """{"id":4,"text":"edited"}"""
                }
                "DELETE /comments/4" -> if (++deletes == 1) "false" else "true"
                else -> throw AssertionError("Unexpected edit request")
            }
        }, 7, "session", 42)
        discussion.feed.load()
        discussion.openThread(4)
        val thread = assertNotNull(discussion.thread)
        thread.load()
        discussion.begin(DiscussionAction.Delete, 6)
        assertNull(discussion.editor)
        discussion.begin(DiscussionAction.Edit, 4)
        val form = assertNotNull(discussion.editor)
        assertEquals("[spoiler]secret[/spoiler]", form.draft)
        form.draft = " edited "
        discussion.submitEditor()
        val edited = discussion.feed.rows.single()
        assertEquals(thread.rows.first(), edited)
        assertEquals("edited", edited.text)
        assertFalse(edited.spoiler)
        assertEquals(9L, edited.likes)
        assertEquals(1, edited.childrenCount)
        discussion.begin(DiscussionAction.Delete, 4)
        discussion.submitEditor()
        assertTrue(discussion.failed)
        assertFalse(thread.rows.first().deleted)
        discussion.submitEditor()
        assertTrue(thread.rows.first().deleted)
        assertEquals("", discussion.feed.rows.single().rawText)
        assertEquals("child", thread.rows.last().text)
        discussion.begin(DiscussionAction.Reply, 4)
        assertNull(discussion.editor)
    }

    @Test
    fun votesUseServerTotalsAndToggleToDeleteWithoutTouchingOtherRows() = runBlocking {
        var writes = 0
        val api = offlineCommunityApi { request ->
            assertEquals("Bearer session", request.header("Authorization"))
            when ("${request.method} ${request.url.encodedPath}") {
                "GET /comments/anime/7" -> """{"comments":[{"id":4,"user_id":42,"children_count":1}]}"""
                "GET /comments/4/children" -> """{"comments":[{"id":6,"user_id":7,"text":"child"}]}"""
                "PUT /comments/6/vote" -> when (++writes) {
                    1 -> {
                        assertEquals("""{"action":1}""", request.payload())
                        """{"likes":15,"dislikes":1,"success":true}"""
                    }
                    2 -> """{"likes":0,"dislikes":0,"success":false}"""
                    else -> {
                        assertEquals("""{"action":-1}""", request.payload())
                        """{"likes":14,"dislikes":3,"success":true}"""
                    }
                }
                "DELETE /comments/6/vote" -> """{"likes":14,"dislikes":2,"success":true}"""
                else -> throw AssertionError("Unexpected vote request")
            }
        }
        val discussion = AnimeDiscussionState(api, 7, "session", 42)
        discussion.feed.load()
        discussion.openThread(4)
        val thread = assertNotNull(discussion.thread)
        thread.load()
        val root = thread.rows.first()
        val child = thread.rows.last()
        assertFailsWith<IllegalArgumentException> { api.editComment(42, child, "oops", "session") }
        assertFailsWith<IllegalArgumentException> { api.deleteComment(42, child, "session") }
        assertFailsWith<IllegalArgumentException> { api.voteComment(42, root, 1, "session") }
        discussion.vote(4, 1)
        discussion.vote(6, 1)
        val liked = child.copy(likes = 15, dislikes = 1, vote = 1)
        assertEquals(liked, thread.rows.last())
        discussion.vote(6, -1)
        assertTrue(discussion.failed)
        assertEquals(liked, thread.rows.last())
        discussion.vote(6, -1)
        assertEquals(child.copy(likes = 14, dislikes = 3, vote = -1), thread.rows.last())
        discussion.vote(6, -1)
        assertEquals(child.copy(likes = 14, dislikes = 2, vote = 0), thread.rows.last())
        assertEquals(root, discussion.feed.rows.single())
        assertEquals(3, writes)
    }
}
