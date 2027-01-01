package me.yummydroid.app.data

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json

class PostSessionTest {
    private val server = AnimeApiStub()

    @Test
    fun publicCategoriesAndFilteredPagesUseApprovedValuesAndRawPagination() = runBlocking<Unit> {
        val api = server.api { request ->
            when (request.url.encodedPath) {
                "/posts/categories" -> """[
                    {"id":1,"title":"Anime &amp; news","uri":"anime_news"},
                    {"id":1,"title":"Duplicate","uri":"articles"},
                    {"id":4,"title":"Interview","uri":"interview"},
                    {"id":5,"title":"Future","uri":"site_news"},
                    {"id":2,"title":"Unknown","uri":"other"}
                ]"""
                "/posts" -> {
                    assertEquals("10", request.url.queryParameter("skip"))
                    assertEquals("10", request.url.queryParameter("limit"))
                    assertEquals("old", request.url.queryParameter("sort"))
                    assertEquals("18", request.url.queryParameter("anime_id"))
                    assertEquals("33", request.url.queryParameter("user_id"))
                    assertEquals("interview", request.url.queryParameter("category"))
                    (1..10).joinToString(prefix = "[", postfix = "]") { id ->
                        """{"id":$id,"user":{"id":${if (id == 1) 33 else 21}}}"""
                    }
                }
                else -> error("Unexpected URL ${request.url}")
            }
        }

        assertEquals(
            listOf(PostCategory(1, "Anime & news", "anime_news"), PostCategory(4, "Interview", "interview")),
            api.getPostCategories(),
        )
        val page = api.getNewsPage(10, 18, 33, ReadingOrder.Oldest, "interview")
        assertEquals(listOf(1L), page.entries.map { it.id })
        assertEquals(20, page.nextOffset)
        assertFailsWith<IllegalArgumentException> { api.getNewsPage(category = "other") }
        assertFailsWith<IllegalArgumentException> { api.getNewsPage(ownerId = 0) }
    }

    @Test
    fun ownerSessionRequiresConsistentAuthorWhileTokenOnlyNeverOwnsPosts() = runBlocking {
        val token = StubSessionToken("reader-token")
        val api = server.api { request ->
            assertEquals("Bearer reader-token", request.header("Authorization"))
            when (request.url.encodedPath) {
                "/posts/7" -> """{"id":7,"user":{"id":33},"user_id":44,"content":"Mine"}"""
                "/posts/8" -> """{"id":8,"user":{"id":33},"content":"<p>Text <b>here</b></p>",
                    "title":"Title","category":{"id":2},"animes":[{"anime_id":9,"title":"Show"}]}"""
                else -> error("Unexpected URL ${request.url}")
            }
        }
        val session = PostSession(api, 33, token)

        assertNull(session.getNewsArticle(7).ownedPost)
        val owned = assertNotNull(session.getNewsArticle(8).ownedPost)
        assertEquals(PostDraft("Title", "Text here", 2, listOf(ReadingAnime(9, "Show"))), owned.original)
        assertTrue(owned.formatted)
        assertNull(api.getNewsArticle(8, "reader-token").ownedPost)
    }

    @Test
    fun missingAndChangedTokensFailBeforeAndAfterSessionRequests() = runBlocking {
        val missing = PostSession(server.api { "{}" }, 33, StubSessionToken(null))
        assertFailsWith<IllegalStateException> { missing.getNewsArticle(7) }
        assertFailsWith<IllegalStateException> { missing.savePost(PostDraft("Title", "Text", 1)) }
        assertEquals(0, server.requests.size)

        val token = StubSessionToken("reader-token")
        val session = PostSession(server.api { request ->
            when (request.url.encodedPath) {
                "/posts/7" -> {
                    token.value = "replacement"
                    """{"id":7,"user":{"id":33}}"""
                }
                "/posts" -> {
                    token.value = null
                    """{"post_id":19}"""
                }
                else -> error("Unexpected URL ${request.url}")
            }
        }, 33, token)
        assertFailsWith<IllegalStateException> { session.getNewsArticle(7) }
        token.value = "reader-token"
        assertFailsWith<IllegalStateException> { session.savePost(PostDraft("Title", "Text", 1)) }
        assertEquals(2, server.requests.size)
    }

    @Test
    fun writesEscapeNewHtmlAndPatchOnlyMetadataOrClearedLinks() = runBlocking {
        val writes = mutableListOf<String>()
        val session = PostSession(server.api { request ->
            when ("${request.method} ${request.url.encodedPath}") {
                "POST /posts" -> {
                    writes += request.bodyText()
                    """{"post_id":19}"""
                }
                "PATCH /posts/7" -> {
                    writes += request.bodyText()
                    "true"
                }
                else -> error("Unexpected request ${request.method} ${request.url}")
            }
        }, 33, StubSessionToken("reader-token"))
        val original = PostDraft("Old", "Rendered text", 2, listOf(ReadingAnime(8, "First")))
        val owned = OwnedPost(7, 33, original, formatted = true)

        assertEquals(19L, session.savePost(PostDraft(" New ", "A & B\n<markup>", 1, listOf(ReadingAnime(9, "New")))))
        assertEquals(7L, session.savePost(original.copy(title = "New title"), owned))
        assertEquals(7L, session.savePost(original.copy(anime = emptyList()), owned))
        assertEquals(
            listOf(
                """{"title":"New","text":"A &amp; B<br>&lt;markup&gt;","category":1,"anime_ids":[9]}""",
                """{"title":"New title"}""",
                """{"anime_ids":[]}""",
            ).map(Json::parseToJsonElement),
            writes.map(Json::parseToJsonElement),
        )
    }

    @Test
    fun rejectsForeignPostsAndFalseWriteAcknowledgements() = runBlocking {
        val session = PostSession(server.api { request ->
            when (request.method) {
                "POST" -> """{"post_id":0}"""
                "PATCH", "DELETE" -> "false"
                else -> error("Unexpected request ${request.url}")
            }
        }, 33, StubSessionToken("reader-token"))
        val owned = OwnedPost(7, 33, PostDraft("Old", "Text", 1), false)
        val foreign = OwnedPost(8, 21, PostDraft("Other", "Text", 1), false)

        assertFailsWith<IllegalArgumentException> { session.savePost(foreign.original, foreign) }
        assertFailsWith<IllegalArgumentException> { session.deletePost(foreign) }
        assertEquals(0, server.requests.size)
        assertFailsWith<IllegalStateException> { session.savePost(PostDraft("New", "Text", 1)) }
        assertFailsWith<IllegalStateException> { session.savePost(owned.original.copy(title = "New"), owned) }
        assertFailsWith<IllegalStateException> { session.deletePost(owned) }
        assertEquals(3, server.requests.size)
    }
}
