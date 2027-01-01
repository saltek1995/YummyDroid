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

class CommunityCollectionsTest {
    private val storage = AuthStorage(InMemoryPlaybackPreferences()).apply {
        saveSession("session", UserProfile(42, "user", ""))
    }
    private val requests = mutableListOf<Request>()
    private val detail = """{"id":7,"title":"Films","owner":{"id":42},"description":"[i]Film[/i] &amp; TV",
        "language":"uk","public":true,"likes":{"likes":8,"dislikes":2,"vote":1},
        "animes":[{"anime_id":13,"title":"A"},{"anime_id":14,"title":"B"}]}"""

    @Test
    fun collectionListOnlyUsesReportedTotalsOrNonemptyEmbeddedTitles() = runBlocking {
        val api = repository {
            """[
                {"id":1,"animes":[],"poster_previews":[{"medium":"//example.test/1.jpg"},{},{}]},
                {"id":2,"animes":[]},
                {"id":3,"animes":[],"count":0,"likes":{"likes":0}},
                {"id":4,"animes":[{"anime_id":13}],"count":21},
                {"id":5,"count":-1},
                $detail
            ]"""
        }.api
        val rows = api.getCollections()
        assertEquals(listOf(null, null, 0, 21, null, 2), rows.map { it.animeCount })
        assertNull(rows.first().likes)
        assertEquals(0L, rows[2].likes)
        assertNull(rows[2].dislikes)
        assertEquals("https://example.test/1.jpg", rows.first().posterUrl)
        assertEquals("/collection", requests.single().url.encodedPath)
    }

    @Test
    fun completedDetailsDistinguishEmptyCollectionsFromMissingEntries() = runBlocking {
        var body = """{"id":7,"owner":{"id":42},"animes":[]}"""
        val repository = repository { body }
        val empty = repository.viewCollection(7, 42)
        assertEquals(0, empty.summary.animeCount)
        assertTrue(empty.canEdit(42))
        assertFalse(empty.copy(summary = empty.summary.copy(animeCount = null)).canEdit(42))
        body = """{"id":7,"owner":{"id":42}}"""
        val missing = repository.viewCollection(7, 42)
        assertNull(missing.summary.animeCount)
        assertNull(missing.editable)
        body = detail
        val populated = repository.viewCollection(7, 42)
        assertEquals(2, populated.summary.animeCount)
        assertTrue(populated.canEdit(42))
        assertEquals(3, requests.size)
    }

    @Test
    fun hiddenRowsAdvanceTheOwnerCursorWithoutLeakingPrivateCollections() = runBlocking {
        val repository = repository { request ->
            if (request.url.queryParameter("offset") == "0") {
                """[{"id":5,"public":false,"owner":{"id":17}},$detail]"""
            } else {
                """[{"id":6,"public":true,"owner":{"id":17}}]"""
            }
        }
        val hidden = repository.getOwnerCollectionsPage(17, 42, 0, 2)
        assertTrue(hidden.value.isEmpty())
        val cursor = assertNotNull(hidden.page)
        assertEquals(AnimePageCursor(2, true), cursor)
        val visible = repository.getOwnerCollectionsPage(17, 42, cursor.nextOffset, 2)
        assertEquals(6L, visible.value.single().id)
        assertEquals(AnimePageCursor(3, false), visible.page)
        assertTrue(requests.all { it.header("Authorization") == null })
    }

    @Test
    fun incompleteOrReplacedCredentialsReadOnlyPublicRowsWithoutAnAuthorizationHeader() = runBlocking {
        val repository = repository { request ->
            if (request.url.encodedPath == "/collection") """[$detail,{"id":8,"owner":{"id":42},"public":false}]"""
            else detail
        }
        assertEquals(42L, repository.collectionViewerId(42))
        val owner = repository.viewCollection(7, 42)
        val draft = assertNotNull(owner.editable).copy(title = "New")
        requests.clear()
        for (replacement in listOf(null, "  ", "other")) {
            if (replacement == null) storage.clear()
            else storage.saveSession(replacement, UserProfile(if (replacement.isBlank()) 42 else 17, "viewer", ""))
            assertNull(repository.collectionViewerId(42))
            val page = repository.getOwnerCollectionsPage(42, 42, 0, 2)
            assertEquals(7L, page.value.single().id)
            assertEquals(AnimePageCursor(2, true), page.page)
            val guest = repository.viewCollection(7, 42)
            assertNull(guest.viewerId)
            assertNull(guest.editable)
            assertEquals(0, guest.vote)
            assertFailsWith<IllegalStateException> { repository.getMyCollections(42, 0, 24) }
            assertFailsWith<IllegalStateException> { repository.saveCollection(42, null, draft) }
            assertFailsWith<IllegalStateException> { repository.deleteCollection(42, owner) }
            assertFailsWith<IllegalStateException> { repository.voteCollection(42, owner, 1) }
        }
        assertEquals(6, requests.size)
        assertTrue(requests.all { it.method == "GET" && it.header("Authorization") == null })
    }

    @Test
    fun publicCollectionsUseTheRequestedOwnerAndNeverSendTheLocalSession() = runBlocking {
        val repository = repository {
            """[{"id":9,"public":true,"owner":{"id":17,"nickname":"Alice"}},
                {"id":10,"public":false,"owner":{"id":17}},$detail]"""
        }
        val result = repository.getUserCollections(17, 48, 24)
        assertEquals(9L, result.single().id)
        assertEquals("Alice", result.single().ownerName)
        val request = requests.single()
        assertEquals("/collection", request.url.encodedPath)
        assertEquals("17", request.url.queryParameter("owner_id"))
        assertEquals("48", request.url.queryParameter("offset"))
        assertEquals("24", request.url.queryParameter("limit"))
        assertNull(request.header("Authorization"))
        assertFailsWith<IllegalArgumentException> { repository.getUserCollections(0, 0, 24) }
        assertEquals(1, requests.size)
    }

    @Test
    fun viewingAnotherOwnersCollectionDoesNotGrantEditOrDelete() = runBlocking {
        val repository = repository { """{"id":8,"owner":{"id":17},"public":true}""" }
        val viewed = repository.viewCollection(8, 42)
        assertFalse(viewed.canEdit(42))
        assertFalse(viewed.canEdit(17))
        assertNull(viewed.editable)
        assertFailsWith<IllegalArgumentException> { repository.deleteCollection(42, viewed) }
        assertEquals(listOf("GET"), requests.map { it.method })
    }

    @Test
    fun profileFilterAndAllWriteRequestsUseTheBoundSession() = runBlocking {
        val repository = repository { request ->
            when (request.method) {
                "GET" -> if (request.url.encodedPath == "/collection") "[$detail]" else detail
                "POST" -> """{"id":7}"""
                else -> "true"
            }
        }
        val rows = repository.getMyCollections(42, 24, 24)
        assertEquals(42L, rows.single().ownerId)
        assertEquals("42", requests.first().url.queryParameter("owner_id"))
        assertEquals("24", requests.first().url.queryParameter("offset"))
        assertEquals("24", requests.first().url.queryParameter("limit"))
        val created = CollectionDraft(" Films ", language = ContentLanguage.English)
            .withEntry(CollectionEntry(13, "A")).withEntry(CollectionEntry(13, "B"))
        assertEquals(7L, repository.saveCollection(42, null, created))
        assertBody(1, """{"title":"Films","description":"","language":"en","public":false,"anime_ids":[13]}""")
        val viewed = repository.viewCollection(7, 42)
        assertTrue(viewed.canEdit(42))
        val original = assertNotNull(viewed.editable)
        assertEquals("[i]Film[/i] &amp; TV", original.description)
        assertEquals(ContentLanguage.Ukrainian, original.language)
        assertEquals(true, original.isPublic)
        val changed = original.withoutEntry(13).withEntry(CollectionEntry(20, "C"))
        assertEquals(7L, repository.saveCollection(42, viewed, changed))
        assertBody(4, """{"anime_ids":[14,20]}""")
        repository.deleteCollection(42, viewed)
        assertEquals(
            listOf(
                "GET /collection", "POST /collection", "GET /collection/7", "GET /collection/7",
                "PATCH /collection/7", "DELETE /collection/7",
            ),
            requests.map { it.method + " " + it.url.encodedPath },
        )
        assertTrue(requests.all { it.header("Authorization") == "Bearer session" })
    }

    @Test
    fun repeatingVoteRemovesItAndSwitchingUsesServerCounts() = runBlocking {
        val repository = repository { request ->
            when (request.method) {
                "GET" -> detail
                "DELETE" -> """{"likes":5,"dislikes":2}"""
                else -> """{"likes":5,"dislikes":4}"""
            }
        }
        val viewed = repository.viewCollection(7, 42)
        assertEquals(1, viewed.vote)
        val removed = repository.voteCollection(42, viewed, 1)
        assertEquals(0, removed.vote)
        assertEquals(5L, removed.summary.likes)
        val disliked = repository.voteCollection(42, removed, -1)
        assertEquals(-1, disliked.vote)
        assertEquals(4L, disliked.summary.dislikes)
        assertEquals(listOf("GET", "DELETE", "PUT"), requests.map { it.method })
        assertTrue(requests.drop(1).all { it.url.encodedPath == "/collection/7/vote" })
        assertBody(2, """{"action":-1}""")
    }

    @Test
    fun guestsAndOtherOwnersCannotEditAndSessionChangesBlockPendingWrites() = runBlocking {
        val repository = repository { detail }
        val guest = repository.viewCollection(7, null)
        assertNull(requests.first().header("Authorization"))
        assertFalse(guest.canEdit(42))
        assertFailsWith<IllegalArgumentException> { repository.deleteCollection(42, guest) }
        val viewed = repository.viewCollection(7, 42)
        val draft = assertNotNull(viewed.editable).copy(title = "Changed")
        assertFailsWith<IllegalArgumentException> { repository.saveCollection(1, viewed, draft) }
        storage.saveSession("replacement", UserProfile(1, "other", ""))
        assertFailsWith<IllegalStateException> { repository.saveCollection(42, viewed, draft) }
        assertFailsWith<IllegalStateException> { repository.deleteCollection(42, viewed) }
        assertFailsWith<IllegalStateException> { repository.voteCollection(42, viewed, -1) }
        assertEquals(listOf("GET", "GET"), requests.map { it.method })
    }

    @Test
    fun rejectedEditsAndDeletesAreNotReportedAsSuccess() = runBlocking {
        val repository = repository { if (it.method == "GET") detail else "false" }
        val viewed = repository.viewCollection(7, 42)
        val draft = assertNotNull(viewed.editable)
        assertFailsWith<IllegalArgumentException> { repository.saveCollection(42, viewed, draft) }
        assertFailsWith<IllegalArgumentException> { repository.saveCollection(42, viewed, draft.copy(title = " ")) }
        assertFailsWith<IllegalStateException> { repository.saveCollection(42, viewed, draft.copy(isPublic = false)) }
        assertFailsWith<IllegalStateException> { repository.deleteCollection(42, viewed) }
        assertEquals(listOf("GET", "GET", "PATCH", "DELETE"), requests.map { it.method })
        assertBody(2, """{"public":false}""")
    }

    @Test
    fun privateCollectionsRequireAnAuthenticatedOwnerEvenWhenTheServerReturnsThem() = runBlocking {
        val privateDetail = detail.replace("\"public\":true", "\"public\":false")
        val api = repository { if (it.url.encodedPath == "/collection") "[$privateDetail]" else privateDetail }.api
        val foreign = api.ownerCollections(42, 17, "other", PageWindow(0, 1))
        assertTrue(foreign.value.isEmpty())
        assertEquals(AnimePageCursor(1, true), foreign.page)
        assertFailsWith<IllegalStateException> { api.readCollection(7, null, "other") }
        assertTrue(requests.all { it.header("Authorization") == null })
        assertFailsWith<IllegalStateException> { api.readCollection(7, 17, "other") }
        assertFailsWith<IllegalArgumentException> { api.readCollection(7, 42, " ") }
        assertFailsWith<IllegalArgumentException> { api.ownerCollections(42, 42, null, PageWindow(0, 1)) }
        assertTrue(api.readCollection(7, 42, "owner").canEdit(42))
        assertEquals(7L, api.ownerCollections(42, 42, "owner", PageWindow(0, 1)).value.single().id)
        assertTrue(requests.takeLast(2).all { it.header("Authorization") == "Bearer owner" })
    }

    @Test
    fun directVotesUseTheOriginalViewerAndConfirmedTotals() = runBlocking {
        val api = repository { request ->
            when (request.method) {
                "GET" -> detail
                "DELETE" -> """{"likes":6,"dislikes":2}"""
                else -> """{"likes":7,"dislikes":4}"""
            }
        }.api
        val original = api.readCollection(7, 17, "other")
        assertFailsWith<IllegalArgumentException> { api.rateCollection(42, "owner", original, -1) }
        assertFailsWith<IllegalArgumentException> { api.rateCollection(17, "other", original, 0) }
        assertFailsWith<IllegalArgumentException> { api.removeCollection(17, "other", original) }
        val cleared = api.rateCollection(17, "other", original, 1)
        assertEquals(0, cleared.vote)
        assertEquals(6L, cleared.summary.likes)
        val changed = api.rateCollection(17, "other", cleared, -1)
        assertEquals(-1, changed.vote)
        assertEquals(4L, changed.summary.dislikes)
        assertEquals(listOf("GET", "DELETE", "PUT"), requests.map { it.method })
        assertTrue(requests.all { it.header("Authorization") == "Bearer other" })
        assertBody(2, """{"action":-1}""")
    }

    @Test
    fun onlyDirtyFieldsArePatchedWhenOtherFieldsChangedOnTheServer() = runBlocking {
        var current = detail.replace("\"uk\"", "\"xx\"").replace("\"public\":true,", "")
        val api = repository { if (it.method == "GET") current else "true" }.api
        val viewed = api.readCollection(7, 42, "session")
        val draft = assertNotNull(viewed.editable)
        assertEquals("[i]Film[/i] &amp; TV", draft.description)
        assertNull(draft.language)
        assertNull(draft.isPublic)
        assertEquals("xx", draft.unknownLanguage)
        current = current.replace("\"xx\"", "\"yy\"").replace("Film[/i]", "Movie[/i]").replace("13", "15")
        assertEquals(7L, api.writeCollection(42, "session", viewed, draft.copy(title = "Drama")))
        assertBody(2, """{"title":"Drama"}""")
        assertFailsWith<CollectionConflictException> {
            api.writeCollection(42, "session", viewed, draft.copy(language = ContentLanguage.English))
        }
        assertFailsWith<CollectionConflictException> {
            api.writeCollection(42, "session", viewed, draft.copy(description = "Other"))
        }
        assertEquals(1, requests.count { it.method == "PATCH" })
    }

    @Test
    fun staleMembershipCannotReplaceAConcurrentEdit() = runBlocking {
        var current = detail
        val repository = repository { current }
        val viewed = repository.viewCollection(7, 42)
        val draft = assertNotNull(viewed.editable)
        val local = draft.withEntry(CollectionEntry(20, "C"))
        current = detail.replace("14", "16").replace("Films", "Movies")
        val conflict = assertFailsWith<CollectionConflictException> { repository.saveCollection(42, viewed, local) }
        val latest = assertNotNull(conflict.latest.editable)
        assertEquals(listOf(13L, 16L), latest.entries.map { it.id })
        assertNull(local.rebase(draft, latest))
        assertEquals(local.copy(title = "Movies"), local.rebase(draft, latest, keepLocalConflicts = true))
        val description = draft.copy(description = "Draft").rebase(draft, latest)
        assertEquals(latest.copy(description = "Draft"), description)
        val converged = draft.copy(title = "Movies", description = "Draft").rebase(draft, latest)
        assertEquals(latest.copy(description = "Draft"), converged)
        assertEquals(listOf("GET", "GET"), requests.map { it.method })
    }

    @Test
    fun pagingUsesRawOffsetsAndDoesNotMakeAnIncompleteListEditable() = runBlocking {
        val first = """{"id":7,"title":"Films","owner":{"id":42},"count":3,"animes":[{"anime_id":13},{"anime_id":14}]}"""
        var next = first.replace("13", "15")
        val api = repository { if (it.url.queryParameter("offset") == "0") first else next }.api
        val viewed = api.readCollection(7, 42, "session")
        val draft = assertNotNull(viewed.editable)
        assertEquals(listOf(13L, 14L, 15L), draft.entries.map { it.id })
        next = first
        val conflict = assertFailsWith<CollectionConflictException> {
            api.writeCollection(42, "session", viewed, draft.withoutEntry(13))
        }
        assertEquals(3, conflict.latest.summary.animeCount)
        assertNull(conflict.latest.editable)
        assertEquals(listOf("0", "2", "0", "2"), requests.map { it.url.queryParameter("offset") })
        assertTrue(requests.all { it.method == "GET" })
    }

    @Test
    fun conflictingTotalsCannotConfirmTheCollectionSizeOrEnableEditing() = runBlocking {
        val repository = repository {
            if (it.url.queryParameter("offset") == "0") {
                """{"id":7,"owner":{"id":42},"count":2,"animes":[{"anime_id":13}]}"""
            } else {
                """{"id":7,"owner":{"id":42},"count":3,"animes":[{"anime_id":14}]}"""
            }
        }
        val viewed = repository.viewCollection(7, 42)
        assertEquals(listOf(13L, 14L), viewed.summary.animes.map { it.id })
        assertNull(viewed.summary.animeCount)
        assertFalse(viewed.canEdit(42))
        assertEquals(2, requests.size)
    }

    @Test
    fun repeatingAFullPageWithoutATotalIsAmbiguousAndChangingOwnersIsRejected() = runBlocking {
        val entries = (1..100).joinToString(",") { """{"anime_id":$it}""" }
        val page = """{"id":7,"owner":{"id":42},"animes":[$entries]}"""
        var next = page
        val api = repository { if (it.url.queryParameter("offset") == "0") page else next }.api
        val repeated = api.readCollection(7, 42, "session")
        assertNull(repeated.summary.animeCount)
        assertNull(repeated.editable)
        next = """{"id":7,"owner":{"id":17},"animes":[{"anime_id":101}]}"""
        assertFailsWith<IllegalStateException> { api.readCollection(7, 42, "session") }
        assertEquals(listOf("0", "100", "0", "100"), requests.map { it.url.queryParameter("offset") })
    }

    @Test
    fun replacingTheSessionDuringAReadCannotPublishPrivateDetailsOrSubmitAPatch() = runBlocking {
        var changeSession = false
        val repository = repository { request ->
            if (changeSession) storage.saveSession("replacement", UserProfile(42, "user", ""))
            if (request.url.encodedPath == "/collection") "[$detail]" else detail
        }
        val original = repository.viewCollection(7, 42)
        val changed = assertNotNull(original.editable).copy(title = "Drama")
        changeSession = true
        assertFailsWith<IllegalStateException> { repository.saveCollection(42, original, changed) }
        storage.saveSession("session", UserProfile(42, "user", ""))
        assertFailsWith<IllegalStateException> { repository.viewCollection(7, 42) }
        storage.saveSession("session", UserProfile(42, "user", ""))
        assertFailsWith<IllegalStateException> { repository.getMyCollections(42, 0, 24) }
        assertEquals(List(4) { "GET" }, requests.map { it.method })
    }

    private fun assertBody(index: Int, expected: String) {
        val buffer = Buffer()
        checkNotNull(requests[index].body).writeTo(buffer)
        assertEquals(Json.parseToJsonElement(expected), Json.parseToJsonElement(buffer.readUtf8()))
    }

    private fun repository(response: (Request) -> String): YummyAnimeRepository {
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            requests += request
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body("""{"response":${response(request)}}""".toResponseBody()).build()
        }.build()
        return YummyAnimeRepository(api = YummyAnimeApi(client), authStorage = storage)
    }
}
