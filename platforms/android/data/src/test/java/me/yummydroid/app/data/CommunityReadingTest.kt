package me.yummydroid.app.data

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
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

class CommunityReadingTest {
    @Test
    fun guestNewsUsesTheCurrentLanguageAndNeverGrantsEditingRights() = runBlocking {
        val api = api { request ->
            assertEquals("uk", request.header("Lang"))
            when (request.url.encodedPath) {
                "/posts" -> {
                    assertEquals("0", request.url.queryParameter("skip"))
                    assertEquals("new", request.url.queryParameter("sort"))
                    """[{"id":7,"title":"A &amp; B","user":{"id":33}}]"""
                }
                "/posts/7", "/posts/8" -> """{"id":7,"user":{"id":33},"content":"<p>Text</p>",
                    "animes":[{"anime_id":5,"title":"Show"},{"anime_id":5}]}"""
                else -> error("Unexpected URL ${request.url}")
            }
        }
        api.updateContentLanguage(ContentLanguage.Ukrainian)
        val entry = api.getNewsPage().entries.single()
        assertEquals("A & B", entry.title)
        val article = api.getNewsArticle(entry.id)
        assertEquals("Text", article.text)
        assertEquals(33L, article.authorId)
        assertNull(article.ownedPost)
        assertEquals(listOf(ReadingAnime(5, "Show")), article.linkedAnime)
        assertFailsWith<IllegalStateException> { api.getNewsArticle(8) }
        assertFailsWith<IllegalArgumentException> { api.getNewsArticle(0) }
        Unit
    }

    @Test
    fun signedInNewsRequestIncludesTheReadersVoteWithoutGrantingEditAccess() = runBlocking {
        val api = api(session()) { request ->
            assertEquals("GET", request.method)
            assertEquals("/posts/7", request.url.encodedPath)
            """{"id":7,"user":{"id":33},"commentable":false,"likes":{"likes":4,"dislikes":2,"vote":-1}}"""
        }
        val article = api.getNewsArticle(7, token = "reader-token")
        assertEquals(ReadingVotes(4, 2, -1), article.votes)
        assertFalse(article.commentable)
        assertNull(article.ownedPost)
    }

    @Test
    fun postReadRejectsAnOwnerSessionThatChangedDuringTheRequest() = runBlocking {
        val auth = session()
        val repository = repository(auth) {
            auth.saveSession("replacement", UserProfile(99, "Other", ""))
            """{"id":7,"user":{"id":33},"content":"Body"}"""
        }
        assertFailsWith<IllegalStateException> { repository.getReadingArticle(null, 7, 33) }
        Unit
    }

    @Test
    fun postPageUsesSkipAndReadsFullContentSeparately() = runBlocking {
        val repository = repository { request ->
            when (request.url.encodedPath) {
                "/posts" -> {
                    assertEquals("30", request.url.queryParameter("skip"))
                    assertNull(request.url.queryParameter("offset"))
                    assertEquals("10", request.url.queryParameter("limit"))
                    assertEquals("new", request.url.queryParameter("sort"))
                    """[{"id":42,"title":"TV &amp; film","content_preview":"<p>Preview</p>",
                        "created_at":123,"user":{"nickname":"Writer","id":9},"category":{"title":"Articles"},
                        "preview_image":"//example.test/cover.webp"}]"""
                }
                "/posts/42" -> """{"id":42,"content_preview":"Preview","content":"<h2>Title</h2><p>More <b>here</b>.</p>"}"""
                else -> error("Unexpected URL ${request.url}")
            }
        }
        val page = repository.getReadingPage(null, 30)
        assertNull(page.nextOffset)
        assertEquals(
            ReadingSummary(42, "TV & film", "Writer", 123, "Preview", "Articles", "https://example.test/cover.webp", authorId = 9),
            page.entries.single(),
        )
        assertEquals("Title\nMore here.", repository.getReadingArticle(null, 42).text)
    }

    @Test
    fun reviewPageUsesOffsetAndReadsNestedAuthorAndRating() = runBlocking {
        val repository = repository { request ->
            when (request.url.encodedPath) {
                "/anime/13/reviews" -> {
                    assertEquals("20", request.url.queryParameter("offset"))
                    assertNull(request.url.queryParameter("skip"))
                    """{"reviews":[
                        {"review_id":7,"author":{"id":10,"nickname":"Reviewer"},"nickname":"legacy","user_id":11,
                         "create_date":555,"rating":{"average":8.5},"text_preview":"Review [part 1]"},
                        {"review_id":8,"nickname":"Legacy","rating":null,"user_id":15}
                    ],"can_add":false}"""
                }
                "/reviews/7" -> """{"review_id":7,"text_preview":"Short","text_html":"<div>Full<br />text</div>"}"""
                else -> error("Unexpected URL ${request.url}")
            }
        }
        val page = repository.getReadingPage(13, 20)
        assertEquals(ReadingSummary(7, "", "Reviewer", 555, "Review [part 1]", rating = 8.5, authorId = 10, reviewStatus = ReviewStatus.Approved), page.entries.first())
        assertEquals("Legacy", page.entries.last().author)
        assertEquals(15L, page.entries.last().authorId)
        assertNull(page.nextOffset)
        assertEquals("Full\ntext", repository.getReadingArticle(13, 7).text)
    }

    @Test
    fun tokenOnlyReviewReaderKeepsServerOffsetsAndVotesWithoutAuthorPrivileges() = runBlocking {
        val api = api(session()) { request ->
            assertEquals("GET", request.method)
            when (request.url.encodedPath) {
                "/anime/13/reviews" -> {
                    assertEquals("10", request.url.queryParameter("offset"))
                    assertEquals("10", request.url.queryParameter("limit"))
                    assertEquals("new", request.url.queryParameter("sort"))
                    val hidden = (4..10).joinToString { """{"review_id":$it,"type":"waiting","user_id":33}""" }
                    """{"reviews":[
                        {"review_id":1,"anime_id":13,"author":{"id":33,"nickname":"Reader"},
                        "rating":{"average":8.5},"text_preview":"<p>Preview</p>"},
                        {"review_id":1,"anime_id":13},{"review_id":3,"anime_id":14},$hidden
                    ],"can_add":true}"""
                }
                "/reviews/1" -> """{"review_id":1,"anime_id":13,"user_id":33,"text_html":"Full<br>text",
                    "check_comment":"Private","likes":{"likes":4,"dislikes":2,"vote":-1}}"""
                "/reviews/4" -> """{"review_id":4,"anime_id":13,"user_id":33,"type":"waiting"}"""
                else -> error("Unexpected URL ${request.url}")
            }
        }
        val page = api.getAnimeReviewPage(13, offset = 10, token = "reader-token")
        val entry = page.entries.single()
        assertEquals(1L, entry.id)
        assertEquals("Reader", entry.author)
        assertEquals(8.5, entry.rating)
        assertEquals("Preview", entry.preview)
        assertEquals(20, page.nextOffset)
        assertFalse(page.canAdd)
        val article = api.getReviewArticle(13, entry.id, "reader-token")
        assertEquals("Full\ntext", article.text)
        assertEquals(ReadingVotes(4, 2, -1), article.votes)
        assertNull(article.ownedReview)
        assertTrue(article.moderationNote.isEmpty())
        assertFailsWith<IllegalStateException> { api.getReviewArticle(13, 4, "reader-token") }
        Unit
    }

    @Test
    fun guestReviewReaderRejectsHiddenAndMismatchedDetails() = runBlocking {
        val api = api { request ->
            when (request.url.encodedPath) {
                "/anime/13/reviews" -> """{"reviews":[{"review_id":1},{"review_id":2,"type":"declined"}]}"""
                "/reviews/1" -> """{"review_id":1,"text_html":"Public"}"""
                "/reviews/2" -> """{"review_id":2,"type":"declined"}"""
                "/reviews/3" -> """{"review_id":3,"anime_id":14}"""
                "/reviews/4" -> """{"review_id":5}"""
                else -> error("Unexpected URL ${request.url}")
            }
        }
        val entry = api.getAnimeReviewPage(13, token = " ").entries.single()
        assertEquals("Public", api.getReviewArticle(13, entry.id).text)
        for (id in 2L..4L) assertFailsWith<IllegalStateException> { api.getReviewArticle(13, id) }
        assertFailsWith<IllegalArgumentException> { api.getAnimeReviewPage(0) }
        assertFailsWith<IllegalArgumentException> { api.getAnimeReviewPage(13, -1) }
        assertFailsWith<IllegalArgumentException> { api.getReviewArticle(13, 0) }
        Unit
    }

    @Test
    fun unpublishedTitleReviewsRequireConsistentOwnershipAndAnUnchangedSession() = runBlocking {
        val auth = session()
        val repository = repository(auth) { request ->
            when (request.url.encodedPath) {
                "/anime/13/reviews" -> {
                    if (request.url.queryParameter("offset") == "10") {
                        auth.saveSession("replacement", UserProfile(99, "Other", ""))
                    }
                    """{"reviews":[{"review_id":1,"type":"waiting","user_id":33},
                        {"review_id":2,"type":"declined","author":{"id":33},"user_id":44}]}"""
                }
                "/reviews/1" -> """{"review_id":1,"type":"waiting","user_id":33,"check_comment":"Private"}"""
                "/reviews/2" -> """{"review_id":2,"type":"declined","author":{"id":33},"user_id":44}"""
                else -> error("Unexpected URL ${request.url}")
            }
        }
        assertEquals(1L, repository.getAnimeReviewPage(13, 33).entries.single().id)
        assertEquals("Private", repository.getReadingArticle(13, 1, 33).moderationNote)
        assertFailsWith<IllegalStateException> { repository.getReadingArticle(13, 2, 33) }
        assertFailsWith<IllegalStateException> { repository.getAnimeReviewPage(13, 33, offset = 10) }
        Unit
    }

    @Test
    fun advancesByRawRowCountAndRespectsPostSkipCeiling() = runBlocking {
        val repository = repository {
            (0..9).joinToString(prefix = "[", postfix = "]") { id -> """{"id":${id.coerceAtLeast(1)}}""" }
        }
        val page = repository.getReadingPage(null, 990)
        assertEquals(9, page.entries.size)
        assertEquals(1_000, page.nextOffset)
        assertNull(repository.getReadingPage(null, 1_000).nextOffset)
        assertFailsWith<IllegalArgumentException> { repository.getReadingPage(null, 1_010) }
        Unit
    }

    @Test
    fun handlesEmptyReviewsAndMissingText() = runBlocking {
        val repository = repository { request ->
            if (request.url.encodedPath == "/reviews/4") """{"review_id":4,"text_html":null}"""
            else """{"reviews":[]}"""
        }
        val page = repository.getReadingPage(1)
        assertTrue(page.entries.isEmpty())
        assertNull(page.nextOffset)
        assertEquals("", repository.getReadingArticle(1, 4).text)
    }

    @Test
    fun rendersListsAndEscapedTextWithoutEmbeddedMarkupOrScripts() = runBlocking {
        val repository = repository {
            """{"id":1,"content":"<style>foo</style><p>A&nbsp;&amp; B</p><script>hidden</script><!--skip-->
                <ul><li>&lt;3 &#x1F4FA;</li><li>Don&#39;t</li></ul><p>&amp;lt; [2025]</p>"}""".replace("\n", "")
        }
        assertEquals("A & B\n• <3 📺\n• Don't\n&lt; [2025]", repository.getReadingArticle(null, 1).text)
    }

    @Test
    fun newsKeepsHeadingsParagraphsAndBulletsAcrossHtmlAndBbcode() = runBlocking {
        val api = api {
            """{"id":7,"user":{"nickname":"[Команда] &amp; Ко"},"content":"<div><h2>Премьера &laquo;Лето&raquo;</h2>
                <p>Текст <a href='https://outside.test/' title='a > b'>ссылки</a> [i]и[/i] [url=/film]фильма[/url].<br/>Следом.</p>
                <ul><li><p>Первый &#128250;</p></li><li>Второй&nbsp;&mdash; [2026]</li></ul></div>
                [h3]Итоги[/h3][list][*] [b]А[/b][*][color=red]Б[/color][/list]
                [quote=Автор]&ldquo;Да&rdquo; &amp;lt; &#x1F4FA;[/quote]"}""".replace("\n", "")
        }
        val article = api.getNewsArticle(7)
        assertEquals("[Команда] & Ко", article.author)
        assertEquals(
            listOf(
                ReadingBlock.Heading("Премьера «Лето»"),
                ReadingBlock.Paragraph("Текст ссылки и фильма.\nСледом."),
                ReadingBlock.Paragraph("• Первый 📺"),
                ReadingBlock.Paragraph("• Второй — [2026]"),
                ReadingBlock.Heading("Итоги"),
                ReadingBlock.Paragraph("• А"),
                ReadingBlock.Paragraph("• Б"),
                ReadingBlock.Paragraph("“Да” &lt; 📺"),
            ),
            article.blocks,
        )
        assertEquals("Премьера «Лето»\nТекст ссылки и фильма.\nСледом.\n• Первый 📺\n• Второй — [2026]\nИтоги\n• А\n• Б\n“Да” &lt; 📺", article.text)
    }

    @Test
    fun inlineImagesUseOnlyHttpsSiteOrStaticHostsAndNeverIncludeHiddenContent() = runBlocking {
        val api = api {
            """{"id":7,"content":"<p>Начало</p><img src='//static.yani.tv/images/a.webp?w=640&amp;h=360' alt='А &amp; Б' onerror='run()'>
                <script>private <img src='/script.webp'></script><style>.hidden{}</style>
                <template><div>hidden</div></template><div hidden><div>secret</div><img src='/hidden.webp'></div>
                <span style='display: none'>hidden</span><span aria-hidden='true'>icon</span>
                <iframe src='https://outside.test'>unknown</iframe>[video]unsafe[/video]
                <img src='javascript:alert(1)'><img src='data:image/png;base64,abc'><img src='file:///device.png'>
                <img src='https://static.yani.tv.outside.test/a.png'><img src='//user:password@static.yani.tv/a.png'>
                <img src='//static.yani.tv:8080/a.png'><img src='http://static.yani.tv/a.png'>
                [img]https://outside.test/file.png[/img][img]/images/frame.jpg[/img]
                <p>Конец</p><script>hidden to end"}""".replace("\n", "")
        }
        val article = api.getNewsArticle(7)
        assertEquals("Начало\nКонец", article.text)
        assertEquals(
            listOf(
                ReadingBlock.Paragraph("Начало"),
                ReadingBlock.Image("https://static.yani.tv/images/a.webp?w=640&h=360", "А & Б"),
                ReadingBlock.Image("https://ru.yummyani.me/images/frame.jpg"),
                ReadingBlock.Paragraph("Конец"),
            ),
            article.blocks,
        )
    }

    @Test
    fun reviewsKeepDetailOnlyScoreAuthorAndAnimeAndRejectMismatchedTitle() = runBlocking {
        val api = api { request ->
            when (request.url.encodedPath) {
                "/reviews" -> """[{"review_id":7,"anime":{"anime_id":13,"title":"Первый [ТВ-2]"},
                    "text_preview":"[b]Текст[/b] [часть 1]","rating":{"average":0}}]"""
                "/anime/13/reviews" -> """{"reviews":[{"review_id":7,"anime_id":13,"anime":{"title":"Первый [ТВ-2]"}}]}"""
                "/reviews/7" -> """{"review_id":7,"anime_id":13,"anime":{"title":"Первый [ТВ-2] &amp; Второй"},
                    "author":{"id":17,"nickname":"Ира &amp; Коля"},"rating":{"average":8.5},
                    "text_html":"<div><h2>Кратко</h2><p>Обзор [b]сериала[/b].</p></div>"}"""
                "/reviews/8" -> """{"review_id":8,"anime_id":13,"anime":{"anime_id":99,"title":"Другой"}}"""
                else -> error("Unexpected URL " + request.url)
            }
        }
        val summary = api.getAllReviews().entries.single()
        assertEquals("Первый [ТВ-2]", summary.title)
        assertEquals(13L, summary.animeId)
        assertEquals(0.0, summary.rating)
        assertEquals("Текст [часть 1]", summary.preview)
        assertEquals("Первый [ТВ-2]", api.getAnimeReviewPage(13).entries.single().title)
        val article = api.getReviewArticle(13, 7)
        assertEquals("Ира & Коля", article.author)
        assertEquals(8.5, article.rating)
        assertEquals(ReadingAnime(13, "Первый [ТВ-2] & Второй"), article.linkedAnime.single())
        assertEquals(ReadingBlock.Heading("Кратко"), article.blocks.first())
        assertEquals("Кратко\nОбзор сериала.", article.text)
        assertFailsWith<IllegalStateException> { api.getReviewArticle(13, 8) }
        Unit
    }

    @Test
    fun changingAScoreAloneKeepsBbcodeAndImagesOnTheServer() = runBlocking {
        val repository = repository(session()) { request ->
            when (request.method) {
                "GET" -> """{"review_id":7,"anime_id":13,"author":{"id":33},"rating":{"average":7},
                    "text_html":"[b]Начало[/b][img]/images/a.png[/img]Конец"}"""
                "PATCH" -> {
                    assertEquals("""{"rating":{"average":9}}""", request.bodyText())
                    """{"review_id":7}"""
                }
                else -> error("Unexpected request")
            }
        }
        val article = repository.getReadingArticle(13, 7, 33)
        val review = assertNotNull(article.ownedReview)
        assertTrue(review.formatted)
        assertEquals("Начало\nКонец", review.original.text)
        repository.editReview(33, review, review.original.copy(score = 9))
    }

    @Test
    fun signedInDetailsShowCurrentVoteAndValidAuthorIds() = runBlocking {
        val repository = repository(session()) { request ->
            when (request.url.encodedPath) {
                "/posts/1" -> """{"id":1,"user":{"id":6},"likes":{"likes":4,"dislikes":2,"vote":1}}"""
                "/reviews/2" -> """{"review_id":2,"author":{"id":-5},"likes":{"likes":8,"dislikes":1,"vote":-1}}"""
                else -> error("Unexpected URL ${request.url}")
            }
        }
        val post = repository.getReadingArticle(null, 1, 33)
        assertEquals(6L, post.authorId)
        assertEquals(ReadingVotes(4, 2, 1), post.votes)
        val review = repository.getReadingArticle(3, 2, 33)
        assertNull(review.authorId)
        assertEquals(ReadingVotes(8, 1, -1), review.votes)
    }

    @Test
    fun votesOnPostsAndReviewsAndClearsUsingDelete() = runBlocking {
        val requests = mutableListOf<String>()
        val repository = repository(session()) { request ->
            val path = request.url.encodedPath
            val body = Buffer().also { request.body?.writeTo(it) }.readUtf8()
            requests += "${request.method} $path $body".trim()
            when (path) {
                "/posts/42/vote" -> """{"likes":5,"dislikes":2}"""
                "/reviews/7/vote" -> """{"likes":11,"dislikes":1,"success":true}"""
                else -> error("Unexpected URL ${request.url}")
            }
        }
        assertEquals(ReadingVotes(5, 2, 1), repository.voteReading(33, null, 42, 1))
        assertEquals(ReadingVotes(5, 2, 0), repository.voteReading(33, null, 42, 0))
        assertEquals(ReadingVotes(11, 1, -1), repository.voteReading(33, 13, 7, -1))
        assertEquals(ReadingVotes(11, 1, 0), repository.voteReading(33, 13, 7, 0))
        assertEquals(
            listOf(
                """PUT /posts/42/vote {"action":1}""",
                "DELETE /posts/42/vote",
                """PUT /reviews/7/vote {"action":-1}""",
                "DELETE /reviews/7/vote",
            ),
            requests,
        )
    }

    @Test
    fun neverSubmitsForAnotherProfileOrAcceptsUnconfirmedVotes() = runBlocking {
        val auth = session()
        var requests = 0
        val repository = repository(auth) {
            requests++
            when (requests) {
                1 -> """{"likes":1,"dislikes":0,"success":false}"""
                2 -> """{"likes":1,"dislikes":0}"""
                else -> {
                    auth.saveSession("replacement", UserProfile(99, "Other", ""))
                    """{"likes":1,"dislikes":0,"success":true}"""
                }
            }
        }
        assertFailsWith<IllegalStateException> { repository.voteReading(99, null, 42, 1) }
        assertFailsWith<IllegalStateException> { repository.getReadingArticle(13, 7, 99) }
        assertFailsWith<IllegalArgumentException> { repository.voteReading(33, null, 42, 5) }
        assertEquals(0, requests)
        repeat(3) { assertFailsWith<IllegalStateException> { repository.voteReading(33, 13, 7, 1) } }
        assertEquals(3, requests)
    }

    @Test
    fun publicReviewsUseTheApprovedUserFeedAndShowAnimeTitles() = runBlocking {
        val repository = repository { request ->
            assertEquals("/users/19/reviews", request.url.encodedPath)
            assertEquals("approved", request.url.queryParameter("type"))
            assertEquals("10", request.url.queryParameter("offset"))
            assertNull(request.url.queryParameter("sort"))
            """[
                {"review_id":7,"author":{"id":19},"anime_id":13,"anime":{"title":"First &amp; Last"},"type":"approved"},
                {"review_id":8,"user_id":19,"anime_id":13,"type":"waiting"},
                {"review_id":9,"user_id":20,"anime_id":13,"type":"approved"}
            ]"""
        }
        val page = repository.getUserReviews(19, 10)
        assertFalse(page.canAdd)
        assertEquals("First & Last", page.entries.single().title)
        assertEquals(13L, page.entries.single().animeId)
        assertEquals(7L, page.entries.single().id)
    }

    @Test
    fun signedInReviewerCanSubmitOnlyValidDraftsWithTheDocumentedFields() = runBlocking {
        var submissions = 0
        val repository = repository(session()) { request ->
            when ("${request.method} ${request.url.encodedPath}") {
                "GET /anime/13/reviews" -> """{"reviews":[],"can_add":true}"""
                "POST /reviews" -> {
                    submissions++
                    assertEquals(
                        Json.parseToJsonElement("""{"anime_id":13,"text":"Thoughts","rating":{"average":0},"commentable":false}"""),
                        Json.parseToJsonElement(request.bodyText()),
                    )
                    """{"review_id":77}"""
                }
                else -> error("Unexpected request ${request.url}")
            }
        }
        assertTrue(repository.getAnimeReviewPage(13, 33).canAdd)
        val draft = ReviewDraft(" Thoughts ", 0, false)
        assertFailsWith<IllegalStateException> { repository.createReview(42, 13, draft) }
        assertFailsWith<IllegalArgumentException> { repository.createReview(33, 13, draft.copy(text = " ")) }
        for (invalid in listOf(null, -1, 11)) {
            assertFailsWith<IllegalArgumentException> { repository.createReview(33, 13, draft.copy(score = invalid)) }
        }
        assertEquals(77L, repository.createReview(33, 13, draft))
        assertEquals(1, submissions)
    }

    @Test
    fun onlyVerifiedOwnersCanChangeReviewsAndChangingScorePreservesRichText() = runBlocking {
        val patches = mutableListOf<String>()
        var deletions = 0
        val repository = repository(session()) { request ->
            when ("${request.method} ${request.url.encodedPath}") {
                "GET /reviews/7" -> """{"review_id":7,"anime_id":13,"author":{"id":33},
                    "text_html":"<p>Text <b>here</b></p>","commentable":false,"rating":{"average":8}}"""
                "GET /reviews/8" -> """{"review_id":8,"anime_id":13,"author":{"id":21}}"""
                "GET /reviews/9" -> """{"review_id":9,"anime_id":13,"author":{"id":33},"user_id":21}"""
                "PATCH /reviews/7" -> {
                    patches += request.bodyText()
                    """{"review_id":7}"""
                }
                "DELETE /reviews/7" -> {
                    deletions++
                    "true"
                }
                else -> error("Unexpected request ${request.url}")
            }
        }
        assertNull(repository.getReadingArticle(13, 8, 33).ownedReview)
        assertNull(repository.getReadingArticle(13, 9, 33).ownedReview)
        val owned = assertNotNull(repository.getReadingArticle(13, 7, 33).ownedReview)
        assertEquals(ReviewDraft("Text here", 8, false), owned.original)
        assertTrue(owned.formatted)
        assertFailsWith<IllegalArgumentException> { repository.editReview(33, owned, owned.original) }
        assertFailsWith<IllegalArgumentException> { repository.deleteReview(21, owned) }
        assertFailsWith<IllegalArgumentException> { repository.editReview(21, owned, ReviewDraft("Other", 2)) }
        repository.editReview(33, owned, owned.original.copy(score = 10))
        repository.editReview(33, owned, owned.original.copy(text = "Updated"))
        repository.editReview(33, owned, owned.original.copy(commentable = true))
        repository.deleteReview(33, owned)
        assertEquals(listOf("""{"rating":{"average":10}}""", """{"text":"Updated"}""", """{"commentable":true}"""), patches)
        assertEquals(1, deletions)
    }

    @Test
    fun failuresAndAccountSwitchCannotConfirmReviewChanges() = runBlocking {
        val auth = session()
        var deletes = 0
        val repository = repository(auth) { request ->
            when (request.method) {
                "GET" -> """{"review_id":7,"anime_id":13,"author":{"id":33},"text_html":"Old"}"""
                "POST" -> """{"review_id":0}"""
                "PATCH" -> """{"review_id":8}"""
                "DELETE" -> if (++deletes == 1) "false" else {
                    auth.saveSession("other", UserProfile(55, "Other", ""))
                    "true"
                }
                else -> error("Unexpected request ${request.url}")
            }
        }
        val owned = assertNotNull(repository.getReadingArticle(13, 7, 33).ownedReview)
        val draft = ReviewDraft("New", 10)
        assertFailsWith<IllegalStateException> { repository.createReview(33, 13, draft) }
        assertFailsWith<IllegalStateException> { repository.editReview(33, owned, draft) }
        repeat(2) { assertFailsWith<IllegalStateException> { repository.deleteReview(33, owned) } }
        assertFailsWith<IllegalStateException> { repository.editReview(33, owned, draft) }
        assertEquals(2, deletes)
    }

    @Test
    fun postFiltersUseSkipAndOnlyShowTheRequestedAuthor() = runBlocking {
        val repository = repository { request ->
            when (request.url.encodedPath) {
                "/posts/categories" -> """[
                    {"id":2,"title":"News &amp; updates","uri":"site_news"},
                    {"id":2,"title":"Duplicate","uri":"articles"},
                    {"id":3,"title":"Bad","uri":"unknown"},
                    {"id":5,"title":"Future","uri":"anime_news"}
                ]"""
                "/posts" -> {
                    assertEquals("20", request.url.queryParameter("skip"))
                    assertEquals("best", request.url.queryParameter("sort"))
                    assertEquals("18", request.url.queryParameter("anime_id"))
                    assertEquals("33", request.url.queryParameter("user_id"))
                    assertEquals("site_news", request.url.queryParameter("category"))
                    assertNull(request.url.queryParameter("status"))
                    """[{"id":7,"title":"[News] A &amp; B","user":{"id":33}},{"id":8,"user":{"id":12}}]"""
                }
                else -> error("Unexpected request ${request.url}")
            }
        }
        assertEquals(PostCategory(2, "News & updates", "site_news"), repository.getPostCategories().single())
        val page = repository.getNewsPage(20, 18, 33, ReadingOrder.Best, "site_news")
        assertEquals("[News] A & B", page.entries.single().title)
        assertFailsWith<IllegalArgumentException> { repository.getNewsPage(category = "unknown") }
        assertFailsWith<IllegalArgumentException> { repository.getNewsPage(ownerId = 0) }
        Unit
    }

    @Test
    fun reviewOrderAndStatusAreScopedToTheRightFeed() = runBlocking {
        val public = repository { request ->
            when (request.url.encodedPath) {
                "/reviews" -> {
                    assertEquals("top", request.url.queryParameter("sort"))
                    assertEquals("10", request.url.queryParameter("offset"))
                    """[{"review_id":7,"anime_id":13,"anime":{"title":"First"}},
                        {"review_id":8,"anime_id":13,"type":"waiting"}]"""
                }
                "/anime/13/reviews" -> {
                    assertEquals("old", request.url.queryParameter("sort"))
                    """{"reviews":[{"review_id":5,"anime_id":12},{"review_id":6,"type":"declined"}]}"""
                }
                else -> error("Unexpected request ${request.url}")
            }
        }
        assertEquals("First", public.getAllReviews(10, ReadingOrder.Best).entries.single().title)
        assertTrue(public.getAnimeReviewPage(13, null, order = ReadingOrder.Oldest).entries.isEmpty())
        assertFailsWith<IllegalStateException> { public.getUserReviews(33, status = ReviewStatus.Waiting) }
        val auth = session()
        val personal = repository(auth) { request ->
            assertEquals("/users/33/reviews", request.url.encodedPath)
            assertNull(request.url.queryParameter("sort"))
            when (request.url.queryParameter("type")) {
                "declined" -> """[
                    {"review_id":1,"anime_id":9,"author":{"id":33},"type":"declined"},
                    {"review_id":2,"anime_id":9,"author":{"id":22},"type":"declined"},
                    {"review_id":3,"anime_id":9,"type":"declined"},
                    {"review_id":4,"anime_id":9,"author":{"id":33},"type":"approved"}
                ]"""
                "waiting" -> {
                    auth.saveSession("replacement", UserProfile(99, "Other", ""))
                    "[]"
                }
                else -> error("Unexpected status")
            }
        }
        assertFailsWith<IllegalStateException> { personal.getUserReviews(99, status = ReviewStatus.Declined) }
        assertEquals(1L, personal.getUserReviews(33, status = ReviewStatus.Declined).entries.single().id)
        assertFailsWith<IllegalStateException> { personal.getUserReviews(33, status = ReviewStatus.Waiting) }
        Unit
    }

    @Test
    fun postChangesVerifyTheOwnerAndPreserveUntouchedMarkupAndAnime() = runBlocking {
        val writes = mutableListOf<String>()
        val repository = repository(session()) { request ->
            when ("${request.method} ${request.url.encodedPath}") {
                "GET /posts/7" -> """{"id":7,"title":"Old title","category":{"id":2},"user":{"id":33},
                    "content":"<p>Text <b>here</b></p>","animes":[{"anime_id":8,"title":"First"},
                    {"anime_id":8,"title":"Duplicate"},{"anime_id":0}]}"""
                "GET /posts/9" -> """{"id":9,"user":{"id":34}}"""
                "POST /posts" -> {
                    writes += request.bodyText()
                    """{"post_id":19}"""
                }
                "PATCH /posts/7" -> {
                    writes += request.bodyText()
                    "true"
                }
                "DELETE /posts/7" -> "true"
                else -> error("Unexpected request ${request.url}")
            }
        }
        val article = repository.getReadingArticle(null, 7, 33)
        val owned = assertNotNull(article.ownedPost)
        assertTrue(owned.formatted)
        assertEquals(listOf(ReadingAnime(8, "First")), article.linkedAnime)
        assertEquals(PostDraft("Old title", "Text here", 2, article.linkedAnime), owned.original)
        assertNull(repository.getReadingArticle(null, 9, 33).ownedPost)
        val draft = owned.original.copy(title = " New title ", text = "A & B\n<not markup>")
        assertFailsWith<IllegalArgumentException> { repository.savePost(21, draft, owned) }
        assertFailsWith<IllegalArgumentException> { repository.deletePost(21, owned) }
        assertFailsWith<IllegalArgumentException> { repository.savePost(33, owned.original, owned) }
        assertFailsWith<IllegalArgumentException> { repository.savePost(33, draft.copy(categoryId = 5)) }
        assertFailsWith<IllegalArgumentException> { repository.savePost(33, draft.copy(text = " ")) }
        assertFailsWith<IllegalArgumentException> { repository.savePost(33, draft.copy(anime = draft.anime + draft.anime)) }
        assertEquals(19L, repository.savePost(33, draft))
        assertEquals(7L, repository.savePost(33, owned.original.copy(title = draft.title), owned))
        repository.savePost(33, owned.original.copy(anime = emptyList()), owned)
        repository.deletePost(33, owned)
        assertEquals(3, writes.size)
        assertEquals(
            Json.parseToJsonElement("""{"title":"New title","text":"A &amp; B<br>&lt;not markup&gt;","category":2,"anime_ids":[8]}"""),
            Json.parseToJsonElement(writes[0]),
        )
        assertEquals("""{"title":"New title"}""", writes[1])
        assertEquals("""{"anime_ids":[]}""", writes[2])
    }

    @Test
    fun neverConfirmsRejectedPostWritesOrWritesFromAnExpiredSession() = runBlocking {
        val auth = session()
        val repository = repository(auth) { request ->
            when (request.method) {
                "GET" -> """{"id":7,"user":{"id":33},"title":"Old","content":"Body","category":{"id":1}}"""
                "POST" -> """{"post_id":0}"""
                "PATCH" -> "false"
                "DELETE" -> {
                    auth.saveSession("replacement", UserProfile(99, "Other", ""))
                    "true"
                }
                else -> error("Unexpected request ${request.url}")
            }
        }
        val post = assertNotNull(repository.getReadingArticle(null, 7, 33).ownedPost)
        val draft = post.original.copy(text = "After")
        assertFailsWith<IllegalStateException> { repository.savePost(33, draft) }
        assertFailsWith<IllegalStateException> { repository.savePost(33, draft, post) }
        assertFailsWith<IllegalStateException> { repository.deletePost(33, post) }
        assertFailsWith<IllegalStateException> { repository.savePost(33, draft, post) }
        Unit
    }

    @Test
    fun reviewDetailOnlyShowsFeedbackForTheVerifiedAuthor() = runBlocking {
        val repository = repository(session()) { request ->
            val id = request.url.pathSegments.last()
            val author = if (id == "7") 33 else 44
            """{"review_id":$id,"author":{"id":$author},"commentable":false,"anime_id":18,
                "anime":{"anime_id":18,"title":"Featured"},"check_comment":"<p>Check this</p>"}"""
        }
        val article = repository.getReadingArticle(18, 7, 33)
        assertEquals("Check this", article.moderationNote)
        assertFalse(article.commentable)
        assertEquals(ReadingAnime(18, "Featured"), article.linkedAnime.single())
        assertTrue(repository.getReadingArticle(18, 8, 33).moderationNote.isEmpty())
    }

    private fun Request.bodyText() = Buffer().also { body!!.writeTo(it) }.readUtf8()

    private fun session() = AuthStorage(InMemoryPlaybackPreferences()).apply {
        saveSession("reader-token", UserProfile(33, "Reader", ""))
    }

    private fun repository(auth: AuthStorage? = null, response: (Request) -> String) =
        YummyAnimeRepository(api = api(auth, response), authStorage = auth)

    private fun api(auth: AuthStorage? = null, response: (Request) -> String): YummyAnimeApi {
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            if (auth == null) {
                assertEquals("GET", request.method)
                assertNull(request.header("Authorization"))
            } else {
                assertEquals("Bearer reader-token", request.header("Authorization"))
            }
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body("""{"response":${response(request)}}""".toResponseBody()).build()
        }.build()
        return YummyAnimeApi(client)
    }
}
