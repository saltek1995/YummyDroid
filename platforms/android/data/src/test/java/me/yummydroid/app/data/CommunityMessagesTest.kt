package me.yummydroid.app.data

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CommunityMessagesTest {
    private val session = AuthStorage(InMemoryPlaybackPreferences()).apply {
        saveSession("token-42", UserProfile(42, "reader", ""))
    }
    private val mine = PrivateMessage(50, "Original", 200, outgoing = true, read = false, deleted = false, senderId = 42)

    @Test
    fun dialogsUseOffsetAndHideDeletedPreviews() = runBlocking {
        val requests = mutableListOf<Request>()
        val repo = repository(requests) {
            """{"dialogs":[
                {"user_id":7,"nickname":"Seven","avatars":{"small":"//cdn.test/a.webp"},
                 "last_message":"One<br/>Two","unread_count":3,"date":100,"banned":true},
                {"user_id":8,"last_message_deleted":true,"last_message":"removed"},
                {"user_id":8,"last_message":"duplicate"}
            ]}"""
        }

        val page = repo.getCommunityDialogs(42, offset = 6, limit = 3)

        val request = requests.single()
        assertEquals("/dialogs", request.url.encodedPath)
        assertEquals("GET", request.method)
        assertEquals("6", request.url.queryParameter("offset"))
        assertEquals("3", request.url.queryParameter("limit"))
        assertEquals("Bearer token-42", request.header("Authorization"))
        assertEquals(9L, page.next)
        assertEquals(listOf(7L, 8L), page.items.map { it.userId })
        assertEquals("https://cdn.test/a.webp", page.items.first().avatarUrl)
        assertEquals("One\nTwo", page.items.first().preview)
        assertEquals(3, page.items.first().unreadCount)
        assertEquals(true, page.items.first().blocked)
        assertNull(page.items.last().blocked)
        assertTrue(page.items.last().deleted)
        assertEquals("", page.items.last().preview)
    }

    @Test
    fun historyUsesMessageIdsAndHandlesOverlappingPages() = runBlocking {
        val requests = mutableListOf<Request>()
        val repo = repository(requests) { request ->
            when (request.url.queryParameter("start_from")) {
                "0" -> """[{"id":48,"from_id":42,"text":"[ok]"},{"id":45,"from_id":7,"text":"Hey"}]"""
                "45" -> """[{"id":45,"from_id":7},{"id":3,"from_id":7,"deleted":true,"text":"removed"}]"""
                else -> """[{"id":3,"from_id":7}]"""
            }
        }

        val recent = repo.getPrivateMessages(42, 7, limit = 2)
        val older = repo.getPrivateMessages(42, 7, startFrom = requireNotNull(recent.next), limit = 2)
        val end = repo.getPrivateMessages(42, 7, startFrom = requireNotNull(older.next), limit = 2)

        assertEquals(listOf("0", "45", "3"), requests.map { it.url.queryParameter("start_from") })
        assertTrue(requests.all { it.url.encodedPath == "/dialogs/7/messages" && it.method == "GET" })
        assertTrue(requests.all { it.header("Authorization") == "Bearer token-42" })
        assertEquals(listOf(45L, 48L), recent.items.map { it.id })
        assertFalse(recent.items.first().outgoing)
        assertTrue(recent.items.last().outgoing)
        assertEquals("[ok]", recent.items.last().text)
        assertTrue(older.items.single().deleted)
        assertEquals("", older.items.single().text)
        assertTrue(end.items.isEmpty())
        assertNull(end.next)
    }

    @Test
    fun sendAndReadAreAddressedToTheSelectedPeer() = runBlocking {
        val requests = mutableListOf<Request>()
        val repo = repository(requests) { request ->
            if (request.url.encodedPath.endsWith("/read")) """{"ok":true}"""
            else """{"id":50,"from_id":42,"to_id":7,"text":"A &amp; B","date":200}"""
        }

        val sent = repo.sendPrivateMessage(42, 7, "  A & B  ")
        repo.markPrivateMessagesRead(42, 7)

        assertEquals(listOf("/dialogs/7/messages", "/dialogs/7/messages/read"), requests.map { it.url.encodedPath })
        assertTrue(requests.all { it.method == "POST" && it.header("Authorization") == "Bearer token-42" })
        val body = Buffer().also { requests.first().body!!.writeTo(it) }.readUtf8()
        assertEquals(Json.parseToJsonElement("""{"message":"A & B"}"""), Json.parseToJsonElement(body))
        assertEquals(mine.copy(text = "A & B", rawText = "A &amp; B"), sent)
    }

    @Test
    fun aReplyUsesTheOriginalMessageIdAndRendersTheReturnedQuote() = runBlocking {
        val requests = mutableListOf<Request>()
        val repo = repository(requests) {
            """{"id":51,"from_id":42,"to_id":7,"text":"Yes","answer_to_id":50,"message_to_answer":"A &amp; B"}"""
        }
        val original = mine.copy(senderId = 7, outgoing = false)
        assertFailsWith<IllegalArgumentException> { repo.sendPrivateMessage(42, 8, "Yes", original) }
        assertFailsWith<IllegalArgumentException> { repo.sendPrivateMessage(42, 7, "Yes", original.copy(deleted = true)) }
        val reply = repo.sendPrivateMessage(42, 7, "Yes", original)
        val body = Buffer().also { requests.single().body!!.writeTo(it) }.readUtf8()
        assertEquals(Json.parseToJsonElement("""{"message":"Yes","answer_msg_id":50}"""), Json.parseToJsonElement(body))
        assertEquals(50L, reply.replyToId)
        assertEquals("A & B", reply.replyText)
    }

    @Test
    fun invalidSentMessageCannotClearTheDraftOrUpdateTheInbox() = runBlocking {
        val requests = mutableListOf<Request>()
        val repo = repository(requests) {
            when (requests.size) {
                1 -> """{"id":0,"from_id":42}"""
                2 -> """{"id":51,"from_id":7}"""
                3 -> """{"id":51,"from_id":42,"to_id":9}"""
                else -> """{"id":51,"from_id":42,"deleted":true}"""
            }
        }
        repeat(4) {
            assertFailsWith<IllegalStateException> { repo.sendPrivateMessage(42, 7, "Draft") }
        }
    }

    @Test
    fun ownMessageEditsDeletionAndRestorationUseTheMessageIdAndServerResult() = runBlocking {
        val requests = mutableListOf<Request>()
        val repo = repository(requests) { request ->
            when (request.method) {
                "PUT" -> """{"id":50,"from_id":42,"text":"[b]Changed[/b]","edited":true}"""
                "DELETE" -> """{"id":50,"from_id":42,"text":"hidden","deleted":true,"deleted_by_id":42}"""
                else -> """{"id":50,"from_id":42,"text":"Restored","deleted":false}"""
            }
        }

        val edited = repo.editPrivateMessage(42, mine, "  [b]Changed[/b]  ")
        val deleted = repo.deletePrivateMessage(42, edited)
        val restored = repo.restorePrivateMessage(42, deleted)

        assertEquals("Changed", edited.text)
        assertEquals("[b]Changed[/b]", edited.rawText)
        assertEquals(mine.date, edited.date)
        assertTrue(deleted.canRestore)
        assertEquals("", deleted.text)
        assertEquals("", deleted.rawText)
        assertFalse(restored.deleted)
        assertEquals("Restored", restored.text)
        assertEquals(
            listOf("PUT /dialogs/messages/50", "DELETE /dialogs/messages/50", "POST /dialogs/messages/50/restore"),
            requests.map { "${it.method} ${it.url.encodedPath}" },
        )
        assertTrue(requests.all { it.header("Authorization") == "Bearer token-42" })
        fun body(index: Int) = Buffer().also { requests[index].body!!.writeTo(it) }.readUtf8()
        assertEquals(Json.parseToJsonElement("""{"new_text":"[b]Changed[/b]"}"""), Json.parseToJsonElement(body(0)))
        assertEquals(Json.parseToJsonElement("{}"), Json.parseToJsonElement(body(1)))
        assertEquals("", body(2))
    }

    @Test
    fun deleteAlsoHidesTheOriginalMessageWhenTheServerReturnsItsPreviousSnapshot() = runBlocking {
        val requests = mutableListOf<Request>()
        val repo = repository(requests) {
            """{"id":50,"from_id":42,"text":"Original","deleted":false,"deleted_by_id":0}"""
        }
        val deleted = repo.deletePrivateMessage(42, mine)
        assertTrue(deleted.deleted)
        assertTrue(deleted.canRestore)
        assertEquals("", deleted.text)
        assertEquals("", deleted.rawText)
    }

    @Test
    fun foreignMessagesInvalidTransitionsAndBlankEditsAreRejectedBeforeTransport() = runBlocking {
        val requests = mutableListOf<Request>()
        val repo = repository(requests) { "{}" }
        val other = mine.copy(senderId = 7, outgoing = false)
        val deleted = mine.copy(deleted = true)
        assertFailsWith<IllegalArgumentException> { repo.editPrivateMessage(42, other, "Change") }
        assertFailsWith<IllegalArgumentException> { repo.deletePrivateMessage(42, other) }
        assertFailsWith<IllegalArgumentException> { repo.restorePrivateMessage(42, other.copy(deleted = true)) }
        assertFailsWith<IllegalArgumentException> { repo.editPrivateMessage(42, mine, "   ") }
        assertFailsWith<IllegalArgumentException> { repo.editPrivateMessage(42, deleted, "Change") }
        assertFailsWith<IllegalArgumentException> { repo.deletePrivateMessage(42, deleted) }
        assertFailsWith<IllegalArgumentException> { repo.restorePrivateMessage(42, mine) }
        assertFailsWith<IllegalArgumentException> { repo.restorePrivateMessage(42, deleted.copy(deletedById = 8)) }
        assertTrue(requests.isEmpty())
    }

    @Test
    fun inconsistentMutationResponsesAreNotApplied() = runBlocking {
        val requests = mutableListOf<Request>()
        val repo = repository(requests) { request ->
            when (request.method) {
                "PUT" -> """{"id":51,"from_id":42,"text":"Wrong ID"}"""
                "DELETE" -> """{"id":50,"from_id":7,"deleted":true}"""
                else -> """{"id":50,"from_id":42,"deleted":true}"""
            }
        }
        assertFailsWith<IllegalStateException> { repo.editPrivateMessage(42, mine, "Changed") }
        assertFailsWith<IllegalStateException> { repo.deletePrivateMessage(42, mine) }
        assertFailsWith<IllegalStateException> { repo.restorePrivateMessage(42, mine.copy(deleted = true)) }
        assertEquals(3, requests.size)
    }

    @Test
    fun conversationBlockAndReportUseOnlyTheSelectedPeerAndMessage() = runBlocking {
        val requests = mutableListOf<Request>()
        val repo = repository(requests) { request ->
            if (request.method == "GET") """{"dialogs":[{"user_id":7,"banned":false,"unread_count":25}]}""" else "true"
        }
        val received = mine.copy(senderId = 7, outgoing = false)
        assertEquals(PrivateDialogStatus(blocked = false, unreadCount = 25), repo.getPrivateDialogStatus(42, 7))
        repo.setPrivateDialogBlocked(42, 7, blocked = true)
        repo.setPrivateDialogBlocked(42, 7, blocked = false)
        repo.reportPrivateMessage(42, 7, received)

        assertEquals(
            listOf("GET /dialogs", "POST /dialogs/7/ban", "DELETE /dialogs/7/ban", "POST /dialogs/messages/50/claim"),
            requests.map { "${it.method} ${it.url.encodedPath}" },
        )
        assertTrue(requests.all { it.header("Authorization") == "Bearer token-42" })
        assertEquals("7", requests.first().url.queryParameter("need_uid"))
        assertEquals("1", requests.first().url.queryParameter("limit"))
        fun body(index: Int) = Buffer().also { requests[index].body!!.writeTo(it) }.readUtf8()
        assertEquals("{}", body(1))
        assertEquals("{}", body(2))
        assertEquals("", body(3))
        assertNull(requests.last().url.queryParameter("reason"))
    }

    @Test
    fun aNewConversationDoesNotInheritAnotherPersonsStatus() = runBlocking {
        val requests = mutableListOf<Request>()
        val repo = repository(requests) { """{"dialogs":[{"user_id":99,"banned":true,"unread_count":42}]}""" }
        assertNull(repo.getPrivateDialogStatus(42, 7))
    }

    @Test
    fun unknownStatusAndRejectedSafetyActionsAreErrors() = runBlocking {
        val requests = mutableListOf<Request>()
        val repo = repository(requests) { request ->
            if (request.method == "GET") """{"dialogs":[{"user_id":99,"banned":true},{"user_id":7}]}""" else "false"
        }
        val received = mine.copy(senderId = 7, outgoing = false)
        assertFailsWith<IllegalStateException> { repo.getPrivateDialogStatus(42, 7) }
        assertFailsWith<IllegalStateException> { repo.setPrivateDialogBlocked(42, 7, blocked = true) }
        assertFailsWith<IllegalStateException> { repo.setPrivateDialogBlocked(42, 7, blocked = false) }
        assertFailsWith<IllegalStateException> { repo.reportPrivateMessage(42, 7, received) }
        assertEquals(4, requests.size)
    }

    @Test
    fun selfBlockingAndReportsOutsideTheConversationNeverReachTransport() = runBlocking {
        val requests = mutableListOf<Request>()
        val repo = repository(requests) { "true" }
        val received = mine.copy(senderId = 7, outgoing = false)
        assertFailsWith<IllegalArgumentException> { repo.getPrivateDialogStatus(42, 42) }
        assertFailsWith<IllegalArgumentException> { repo.setPrivateDialogBlocked(42, 42, true) }
        assertFailsWith<IllegalArgumentException> { repo.reportPrivateMessage(42, 7, mine) }
        assertFailsWith<IllegalArgumentException> { repo.reportPrivateMessage(42, 8, received) }
        assertFailsWith<IllegalArgumentException> { repo.reportPrivateMessage(42, 7, received.copy(deleted = true)) }
        assertTrue(requests.isEmpty())
    }

    @Test
    fun rejectedReadReceiptIsAnError() = runBlocking {
        val requests = mutableListOf<Request>()
        val repo = repository(requests) { """{"ok":false}""" }
        assertFailsWith<IllegalStateException> { repo.markPrivateMessagesRead(42, 7) }
        assertEquals(1, requests.size)
    }

    @Test
    fun historyAndReadReceiptsAreDiscardedWhenTheAccountChangesDuringTheRequest() = runBlocking {
        val requests = mutableListOf<Request>()
        val repo = repository(requests) { request ->
            session.saveSession("token-99", UserProfile(99, "other", ""))
            if (request.method == "GET") """[{"id":11,"from_id":7,"text":"Private"}]""" else """{"ok":true}"""
        }
        assertFailsWith<IllegalStateException> { repo.getPrivateMessages(42, 7) }
        session.saveSession("token-42", UserProfile(42, "reader", ""))
        assertFailsWith<IllegalStateException> { repo.markPrivateMessagesRead(42, 7) }
        assertEquals(2, requests.size)
        assertTrue(requests.all { it.header("Authorization") == "Bearer token-42" })
    }

    @Test
    fun emptyDraftsAndStaleProfileOperationsNeverReachTransport() = runBlocking {
        val requests = mutableListOf<Request>()
        val repo = repository(requests) { """{"ok":false}""" }
        assertFailsWith<IllegalArgumentException> { repo.sendPrivateMessage(42, 7, "   ") }
        session.saveSession("token-99", UserProfile(99, "other", ""))
        assertFailsWith<IllegalStateException> { repo.getCommunityDialogs(42) }
        assertFailsWith<IllegalStateException> { repo.getPrivateMessages(42, 7) }
        assertFailsWith<IllegalStateException> { repo.sendPrivateMessage(42, 7, "Hi") }
        assertFailsWith<IllegalStateException> { repo.markPrivateMessagesRead(42, 7) }
        assertFailsWith<IllegalStateException> { repo.editPrivateMessage(42, mine, "Change") }
        assertFailsWith<IllegalStateException> { repo.deletePrivateMessage(42, mine) }
        assertFailsWith<IllegalStateException> { repo.restorePrivateMessage(42, mine.copy(deleted = true)) }
        assertFailsWith<IllegalStateException> { repo.getPrivateDialogStatus(42, 7) }
        assertFailsWith<IllegalStateException> { repo.setPrivateDialogBlocked(42, 7, true) }
        assertFailsWith<IllegalStateException> {
            repo.reportPrivateMessage(42, 7, mine.copy(senderId = 7, outgoing = false))
        }
        assertTrue(requests.isEmpty())
    }

    private fun repository(requests: MutableList<Request>, respond: (Request) -> String): YummyAnimeRepository {
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            requests += request
            Response.Builder()
                .request(request)
                .protocol(Protocol.HTTP_1_1)
                .code(200)
                .message("test")
                .body("""{"response":${respond(request)}}""".toResponseBody())
                .build()
        }.build()
        return YummyAnimeRepository(api = YummyAnimeApi(client), authStorage = session)
    }
}
