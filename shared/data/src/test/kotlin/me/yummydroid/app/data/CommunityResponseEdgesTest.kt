package me.yummydroid.app.data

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
import kotlinx.serialization.json.JsonPrimitive

class CommunityResponseEdgesTest {
    @Test
    fun articleKeepsTableColumnsSeparateAndSkipsOnlyMalformedIllustrations() = runBlocking {
        val markup = """
            <table><tr><th>Season</th><th>Episodes</th></tr>
            <tr><td>Spring</td><td>1&ndash;12</td></tr></table>
            <img src='https://static.yani.tv/bad%zz.jpg'>
            [img]https://static.yani.tv/broken url.jpg[/img]
            <img src='//static.yani.tv/cover.jpg' alt='&quot;Spring&quot; &gt; Winter'>
            <p>More&hellip;</p>
        """.trimIndent()
        val article = AnimeApiStub().api {
            """{"id":7,"content":${JsonPrimitive(markup)}}"""
        }.getNewsArticle(7)
        assertEquals("Season Episodes\nSpring 1–12\nMore…", article.text)
        assertEquals(
            listOf(
                ReadingBlock.Paragraph("Season Episodes"),
                ReadingBlock.Paragraph("Spring 1–12"),
                ReadingBlock.Image("https://static.yani.tv/cover.jpg", "\"Spring\" > Winter"),
                ReadingBlock.Paragraph("More…"),
            ),
            article.blocks,
        )
    }

    @Test
    fun reviewPreservesUnknownEntitiesAndDecodesEditorialPunctuationOnce() = runBlocking {
        val markup = """
            <h2>&bdquo;Pilot&rdquo;</h2>
            <p>&lsquo;Director&apos;s cut&rsquo; &bull; A &middot; B</p>
            <p>&copy; Studio &reg; Brand &trade; &unknown; &amp;gt;</p>
        """.trimIndent()
        val article = AnimeApiStub().api {
            """{"review_id":19,"anime_id":4,"text_html":${JsonPrimitive(markup)}}"""
        }.getReviewArticle(4, 19)
        assertEquals(
            listOf(
                ReadingBlock.Heading("„Pilot”"),
                ReadingBlock.Paragraph("‘Director's cut’ • A · B"),
                ReadingBlock.Paragraph("© Studio ® Brand ™ &unknown; &gt;"),
            ),
            article.blocks,
        )
    }

    @Test
    fun guestOpeningAnAuthorSeesOnlyPublishedReviewsWithConsistentAnimeLinks() = runBlocking {
        val stub = AnimeApiStub()
        val api = stub.api { request ->
            when (request.url.encodedPath) {
                "/users/id17" -> """
                    {"id":17,"nickname":" Editor ","watches":{"sum":[
                        {"name":"Series","spent_time":1800},{"shortname":"Series","spent_time":350}
                    ],"history":[{"when":1700000000,"ep_count":2,"duration":2150}]}}
                """
                "/users/17/reviews" -> """
                    [
                       {"review_id":1,"user_id":17,"anime_id":8,"anime":{"anime_id":9,"title":"Wrong"}},
                       {"review_id":2,"user_id":17,"anime":{"anime_id":10,"title":"North"}},
                       {"review_id":3,"user_id":17,"anime_id":11,"type":"waiting"},
                       {"review_id":4,"user_id":18,"author":{"id":17},"anime_id":12},
                       {"review_id":5,"anime_id":13,"anime":{"title":"South"}}
                    ]
                """
                else -> error("Unexpected profile request")
            }
        }
        val profile = api.getPublicProfile(17)
        assertEquals("Editor", profile.nickname)
        assertEquals(listOf(UserWatchStat("Series", 2_150)), profile.watchByFormat)
        assertEquals(listOf(UserWatchDay(1_700_000_000, 2, 2_150)), profile.watchDays)
        val page = api.getUserReviews(profile.id)
        assertEquals(listOf(2L, 5L), page.entries.map { it.id })
        assertEquals(listOf(10L, 13L), page.entries.map { it.animeId })
        assertEquals(listOf("North", "South"), page.entries.map { it.title })
        assertNull(page.nextOffset)
        assertTrue(stub.requests.all { it.header("Authorization") == null })
        assertEquals("approved", stub.requests.last().url.queryParameter("type"))
        assertEquals("0", stub.requests.last().url.queryParameter("offset"))
    }

    @Test
    fun malformedCommentHistoryRowsDoNotHideValidEditsOrImplyAnEmptyHistory() = runBlocking {
        val api = AnimeApiStub().api { request ->
            when (request.url.encodedPath) {
                "/comments/31/history" -> """
                    {"history":[
                        {"id":"invalid","new_text":"Bad ID"},
                        {"id":31,"old_text":"Early","new_text":"<b>Final</b>","user_id":7}
                    ]}
                """
                "/comments/32/history" -> """[{"user_id":"unknown","text":"Bad author"}]"""
                else -> error("Unexpected history request")
            }
        }
        val edit = assertNotNull(api.getCommentHistory(31, "viewer")).single()
        assertEquals("Early", edit.previous?.text)
        assertEquals("Final", edit.current.text)
        assertEquals(7L, edit.current.userId)
        assertNull(api.getCommentHistory(32, "viewer"))
    }

    @Test
    fun firstBloggerPageCountsUnusableRowsWhenAdvancingTheOffset() = runBlocking {
        val stub = AnimeApiStub()
        val rows = (1..18).joinToString(",") { """{"id":$it,"nickname":"Creator $it"}""" }
        val api = stub.api { """{"bloggers":[$rows,{"id":18,"nickname":"Duplicate"},{"id":0}]}""" }
        val page = api.getBloggers(token = null)
        assertEquals((1L..18L).toList(), page.entries.map { it.id })
        assertEquals("Creator 18", page.entries.last().name)
        assertEquals(20, page.nextOffset)
        assertEquals("0", stub.requests.single().url.queryParameter("offset"))
        assertNull(stub.requests.single().header("Authorization"))
    }

    @Test
    fun newDialogMessageUsesTheSelectedRecipientAndOmitsReplyMetadata() = runBlocking {
        val stub = AnimeApiStub()
        val api = stub.api { request ->
            when ("${request.method} ${request.url.encodedPath}") {
                "GET /dialogs" -> """{"dialogs":[{"user_id":17,"last_message":"Old","last_message_deleted":true}]}"""
                "GET /dialogs/17/messages" -> """[{"id":8,"from_id":17,"deleted":true,"text":"Old"}]"""
                "POST /dialogs/17/messages" -> """{"id":9,"from_id":5,"to_id":17,"text":"New"}"""
                else -> error("Unexpected dialog request")
            }
        }
        val session = MessageSession(api, profileId = 5, token = "viewer")
        val dialog = session.getCommunityDialogs().items.single()
        assertEquals("", dialog.preview)
        val history = session.getPrivateMessages(dialog.userId)
        assertEquals("", history.items.single().rawText)
        val sent = session.sendPrivateMessage(dialog.userId, "  New  ")
        assertEquals(9L, sent.id)
        assertTrue(sent.outgoing)
        assertNull(sent.replyToId)
        assertEquals("0", stub.requests.first().url.queryParameter("offset"))
        assertEquals("0", stub.requests[1].url.queryParameter("start_from"))
        assertTrue(stub.requests.all { it.header("Authorization") == "Bearer viewer" })
        assertEquals(
            YUMMY_ANIME_API_JSON.parseToJsonElement("""{"message":"New"}"""),
            YUMMY_ANIME_API_JSON.parseToJsonElement(stub.requests.last().bodyText()),
        )
    }

    @Test
    fun aMessageAcknowledgedForAnotherConversationIsRejected() = runBlocking {
        val stub = AnimeApiStub()
        val api = stub.api { """{"id":9,"from_id":5,"to_id":18,"text":"New"}""" }
        val session = MessageSession(api, profileId = 5, token = "viewer")
        assertFailsWith<IllegalStateException> { session.sendPrivateMessage(17, "New") }
        assertEquals("/dialogs/17/messages", stub.requests.single().url.encodedPath)
    }

    @Test
    fun guestRecommendationsKeepTheFeedOrderWhenMetadataArrivesOutOfOrder() = runBlocking {
        val stub = AnimeApiStub()
        val api = stub.api { request ->
            when (request.url.encodedPath) {
                "/feed" -> """{"recommends":[{"anime_id":9,"title":"First"},{"anime_id":6,"title":"Second"}]}"""
                "/anime" -> """[{"anime_id":6,"year":2024},{"anime_id":8,"year":2021},{"anime_id":9,"year":2023}]"""
                else -> error("Unexpected recommendations request")
            }
        }
        val cards = api.getHomeRecommendations(token = null)
        assertEquals(listOf("First", "Second"), cards.map { it.title })
        assertEquals(listOf(2023, 2024), cards.map { it.year })
        assertEquals(listOf("9", "6"), stub.requests.last().url.queryParameterValues("ids"))
        assertTrue(stub.requests.all { it.header("Authorization") == null })
    }

    @Test
    fun refreshRejectsBlankCredentialsInsteadOfReplacingTheCurrentSession() = runBlocking {
        val stub = AnimeApiStub()
        val api = stub.api { """{"token":"   "}""" }
        val failure = assertFailsWith<IOException> { api.refreshToken("viewer") }
        assertEquals("Could not refresh token", failure.message)
        assertEquals("Bearer viewer", stub.requests.single().header("Authorization"))
    }

    @Test
    fun passwordUpdateRequiresAStringSessionTokenAndOmitsAnUnusedCaptcha() = runBlocking {
        val stub = AnimeApiStub()
        val api = stub.api { """{"success":true,"token":42}""" }
        val response = api.changePassword("viewer", "old-fixture", "new-fixture")
        assertTrue(response.success)
        assertNull(response.replacementToken)
        val request = stub.requests.single()
        assertEquals("PATCH", request.method)
        assertEquals("/profile/password", request.url.encodedPath)
        assertEquals(
            YUMMY_ANIME_API_JSON.parseToJsonElement(
                """{"old_password":"old-fixture","new_password":"new-fixture","need_json":true}""",
            ),
            YUMMY_ANIME_API_JSON.parseToJsonElement(request.bodyText()),
        )
    }

    @Test
    fun cancellationDuringPasswordSessionStoragePropagatesAfterASingleAcknowledgement() = runBlocking {
        val stub = AnimeApiStub()
        val api = stub.api { """{"success":true,"token":"replacement"}""" }
        val events = mutableListOf<String>()
        val requests = ClientAccountRequests(api) {
            ClientPasswordSession(
                token = "viewer",
                replace = {
                    events += "replace"
                    throw CancellationException("viewer changed")
                },
                end = { events += "end" },
            )
        }
        assertFailsWith<CancellationException> {
            requests.changePassword("old-fixture", "new-fixture", accepted = { events += "accepted" })
        }
        assertEquals(listOf("accepted", "replace"), events)
        assertEquals(1, stub.requests.size)
    }

    @Test
    fun optionalSubscriptionFailureKeepsTheOriginalVideoAvailable() = runBlocking {
        val stub = AnimeApiStub()
        val api = stub.subscriptionFailure(IOException("offline"))
        val video = api.getVideos(24, "viewer").single()
        assertEquals(49L, video.id)
        assertFalse(video.subscribed)
        assertEquals(listOf("/anime/24", "/anime/24/subscriptions"), stub.requests.map { it.url.encodedPath })
        assertTrue(stub.requests.all { it.header("Authorization") == "Bearer viewer" })
    }

    @Test
    fun optionalSubscriptionLookupPropagatesSessionFailuresAndCancellation() = runBlocking {
        val denied = AnimeApiStub().subscriptionFailure(ApiHttpException(401, "Session expired"))
        val error = assertFailsWith<ApiHttpException> { denied.getVideos(24, "viewer") }
        assertEquals(401, error.statusCode)
        val captcha = AnimeApiStub().subscriptionFailure(CaptchaRequiredException("Challenge"))
        assertFailsWith<CaptchaRequiredException> { captcha.getVideos(24, "viewer") }
        val cancelled = AnimeApiStub().subscriptionFailure(CancellationException("viewer changed"))
        assertFailsWith<CancellationException> { cancelled.getVideos(24, "viewer") }
        Unit
    }

    private fun AnimeApiStub.subscriptionFailure(failure: Exception) = api { request ->
        when (request.url.encodedPath) {
            "/anime/24" -> """
                {"anime_id":24,"user":{"list":{"is_sub":true}},
                 "videos":[{"video_id":49,"number":"3","data":{"player":"Source","dubbing":"Voice"}}]}
            """
            "/anime/24/subscriptions" -> throw failure
            else -> error("Unexpected subscription request")
        }
    }
}
