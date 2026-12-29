package me.yummydroid.app.data

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer

class ReviewSessionTest {
    @Test
    fun reviewPagesUseRawOffsetsAndOnlyExposeReadableRows() = runBlocking {
        val token = Token("reader-token")
        val session = ReviewSession(api { request ->
            assertEquals("GET", request.method)
            assertEquals("Bearer reader-token", request.header("Authorization"))
            assertEquals("/anime/13/reviews", request.url.encodedPath)
            assertEquals("10", request.url.queryParameter("offset"))
            assertEquals("10", request.url.queryParameter("limit"))
            assertEquals("top", request.url.queryParameter("sort"))
            """{"reviews":[
                {"review_id":7,"anime_id":13,"author":{"id":33,"nickname":"Reader"},"type":"approved"},
                {"review_id":7,"anime_id":13,"type":"approved"},
                {"review_id":8,"anime_id":14,"type":"approved"},
                {"review_id":9,"anime_id":13,"author":{"id":33},"user_id":44,"type":"waiting"},
                {"review_id":10,"anime_id":13,"author":{"id":33},"type":"waiting"},
                {"review_id":11,"anime_id":13,"type":"declined"},
                {"review_id":12,"anime_id":13,"type":"approved"},
                {"review_id":0,"anime_id":13,"type":"approved"},
                {"review_id":13,"anime_id":13,"type":"approved"},
                {"review_id":14,"anime_id":13,"type":"approved"}
            ],"can_add":true}"""
        }, 33, token)

        val page = session.getAnimeReviewPage(13, offset = 10, order = ReadingOrder.Best)

        assertEquals(listOf(7L, 10L, 12L, 13L, 14L), page.entries.map { it.id })
        assertEquals(ReviewStatus.Waiting, page.entries.single { it.id == 10L }.reviewStatus)
        assertEquals(20, page.nextOffset)
        assertTrue(page.canAdd)
    }

    @Test
    fun userStatusFilteringKeepsOwnersModerationAndRejectsPrivateOtherArticles() = runBlocking {
        val token = Token("reader-token")
        val session = ReviewSession(api { request ->
            when (request.url.encodedPath) {
                "/users/33/reviews" -> {
                    assertEquals("waiting", request.url.queryParameter("type"))
                    assertEquals("20", request.url.queryParameter("offset"))
                    """[
                        {"review_id":1,"anime_id":13,"author":{"id":33},"type":"waiting"},
                        {"review_id":2,"anime_id":13,"author":{"id":21},"type":"waiting"},
                        {"review_id":3,"anime_id":13,"author":{"id":33},"user_id":21,"type":"waiting"},
                        {"review_id":4,"anime_id":13,"author":{"id":33},"type":"approved"}
                    ]"""
                }
                "/reviews/1" -> """{"review_id":1,"anime_id":13,"author":{"id":33},"type":"waiting",
                    "text_html":"Mine","check_comment":"<p>Needs <b>work</b></p>"}"""
                "/reviews/2" -> """{"review_id":2,"anime_id":13,"author":{"id":21},"type":"waiting",
                    "text_html":"Private","check_comment":"Secret"}"""
                else -> error("Unexpected URL ${request.url}")
            }
        }, 33, token)

        assertEquals(listOf(1L), session.getUserReviews(33, 20, ReviewStatus.Waiting).entries.map { it.id })
        val article = session.getReviewArticle(13, 1)
        assertEquals("Needs work", article.moderationNote)
        assertEquals(ReviewStatus.Waiting, article.ownedReview?.status)
        assertFailsWith<IllegalStateException> { session.getReviewArticle(13, 2) }
        assertFailsWith<IllegalArgumentException> { session.getUserReviews(22, status = ReviewStatus.Declined) }
        Unit
    }

    @Test
    fun invalidatedOrMissingTokensFailBeforeAndAfterNetworkOperations() = runBlocking {
        var requests = 0
        val missing = ReviewSession(api { requests++; "[]" }, 33, Token(null))
        assertFailsWith<IllegalStateException> { missing.getUserReviews(33) }
        assertFailsWith<IllegalStateException> { missing.createReview(13, ReviewDraft("Thoughts", 8)) }
        assertEquals(0, requests)

        val token = Token("reader-token")
        val session = ReviewSession(api { request ->
            requests++
            when (request.url.encodedPath) {
                "/anime/13/reviews" -> {
                    token.value = null
                    """{"reviews":[]}"""
                }
                "/reviews" -> {
                    token.value = "replacement"
                    """{"review_id":77}"""
                }
                else -> error("Unexpected URL ${request.url}")
            }
        }, 33, token)
        assertFailsWith<IllegalStateException> { session.getAnimeReviewPage(13) }
        token.value = "reader-token"
        assertFailsWith<IllegalStateException> { session.createReview(13, ReviewDraft("Thoughts", 8)) }
        assertEquals(2, requests)
    }

    @Test
    fun richTextUnknownScoresPatchOnlyChangedFieldsAndForeignWritesAreRejected() = runBlocking {
        val token = Token("reader-token")
        val writes = mutableListOf<String>()
        var deletions = 0
        val session = ReviewSession(api { request ->
            when ("${request.method} ${request.url.encodedPath}") {
                "GET /reviews/7" -> """{"review_id":7,"anime_id":13,"author":{"id":33},
                    "text_html":"<p>Text <b>here</b></p>","rating":{"average":8.5},"commentable":false}"""
                "PATCH /reviews/7" -> {
                    writes += request.bodyText()
                    """{"review_id":7}"""
                }
                "POST /reviews" -> {
                    writes += request.bodyText()
                    """{"review_id":19}"""
                }
                "DELETE /reviews/7" -> {
                    deletions++
                    "true"
                }
                else -> error("Unexpected request ${request.method} ${request.url}")
            }
        }, 33, token)

        val owned = assertNotNull(session.getReviewArticle(13, 7).ownedReview)
        assertEquals(ReviewDraft("Text here", null, false), owned.original)
        assertTrue(owned.formatted)
        assertFailsWith<IllegalArgumentException> {
            session.editReview(OwnedReview(8, 13, 21, ReviewDraft("Other", 1), false), ReviewDraft("New", 1))
        }
        assertFailsWith<IllegalArgumentException> {
            session.deleteReview(OwnedReview(8, 13, 21, ReviewDraft("Other", 1), false))
        }

        session.editReview(owned, owned.original.copy(score = 10))
        assertEquals(19L, session.createReview(13, ReviewDraft(" Thoughts ", 0, false)))
        session.deleteReview(owned)
        assertEquals(
            listOf(
                """{"rating":{"average":10}}""",
                """{"anime_id":13,"text":"Thoughts","rating":{"average":0},"commentable":false}""",
            ).map(Json::parseToJsonElement),
            writes.take(2).map(Json::parseToJsonElement),
        )
        assertEquals(1, deletions)
    }

    private class Token(var value: String?) : () -> String? {
        override fun invoke(): String? = value
    }

    private fun api(response: (Request) -> String): YummyAnimeApi {
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body("""{"response":${response(request)}}""".toResponseBody()).build()
        }.build()
        return YummyAnimeApi(client)
    }

    private fun Request.bodyText(): String = Buffer().also { body?.writeTo(it) }.readUtf8()
}
