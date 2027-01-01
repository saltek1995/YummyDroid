package me.yummydroid.app.ui

import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import me.yummydroid.app.data.MessageSession
import me.yummydroid.app.data.YummyAnimeApi
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody

class ChatCancellationTest {
    private val first = """{"id":11,"from_id":7,"text":"Hello","read":true}"""

    private suspend fun inbox(
        unread: Int = 0,
        onRead: (Int) -> Unit = {},
        respond: (String) -> String,
    ): ChatInbox {
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val route = "${request.method} ${request.url.encodedPath}"
            val payload = if (route == "GET /dialogs" && request.url.queryParameter("offset") == "0") {
                """{"dialogs":[{"user_id":7,"nickname":"Seven","banned":false,"unread_count":$unread}]}"""
            } else {
                respond(route)
            }
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body("""{"response":$payload}""".toResponseBody()).build()
        }.build()
        return ChatInbox(MessageSession(YummyAnimeApi(client), 42, "offline"), onRead).apply { load() }
    }

    @Test
    fun cancelledHistoryLoadReleasesProgressAndKeepsTheDraftForRetry() = runBlocking {
        var loads = 0
        val inbox = inbox { route ->
            assertEquals("GET /dialogs/7/messages", route)
            if (++loads == 1) throw CancellationException()
            "[$first]"
        }
        val chat = ChatConversation(inbox, inbox.dialogs.single())
        chat.draft = "Reply"
        assertFailsWith<CancellationException> { chat.load() }
        assertFalse(chat.busy)
        assertFalse(chat.ready)
        assertNull(chat.failedAt)
        assertTrue(chat.messages.isEmpty())
        assertFalse(chat.canSend)

        chat.load()
        assertEquals("Hello", chat.messages.single().text)
        assertEquals("Reply", chat.draft)
        assertTrue(chat.canSend)
        assertEquals(11L, chat.pages.focusId)
    }

    @Test
    fun cancelledStatusRetryKeepsSendingDisabledUntilTheCheckSucceeds() = runBlocking {
        var checks = 0
        val inbox = inbox { route ->
            when (route) {
                "GET /dialogs/7/messages" -> "[$first]"
                "GET /dialogs" -> when (++checks) {
                    1 -> throw IOException()
                    2 -> throw CancellationException()
                    else -> """{"dialogs":[{"user_id":7,"banned":false}]}"""
                }
                else -> throw AssertionError(route)
            }
        }
        val chat = ChatConversation(inbox, inbox.dialogs.single().copy(blocked = null))
        chat.load()
        chat.draft = "Reply"
        assertTrue(chat.statusFailed)
        assertFalse(chat.canSend)

        assertFailsWith<CancellationException> { chat.checkStatus() }
        assertFalse(chat.busy)
        assertTrue(chat.statusFailed)
        assertFalse(chat.canSend)
        assertEquals("Hello", chat.messages.single().text)

        chat.checkStatus()
        assertFalse(chat.statusFailed)
        assertTrue(chat.canSend)
        assertEquals("Reply", chat.draft)
    }

    @Test
    fun cancelledAndFailedPollLeaveThePreviousPreviewUntilNewMessagesArrive() = runBlocking {
        var requests = 0
        val inbox = inbox { route ->
            assertEquals("GET /dialogs/7/messages", route)
            when (++requests) {
                1 -> "[$first]"
                2 -> throw CancellationException()
                3 -> throw IOException()
                else -> """[$first,{"id":12,"from_id":7,"text":"New","read":true}]"""
            }
        }
        val chat = ChatConversation(inbox, inbox.dialogs.single())
        chat.load()
        chat.reply = chat.messages.single()
        var arrivals = 0
        suspend fun poll() = chat.poll(onNew = { arrivals++ }) { true }
        assertFailsWith<CancellationException> { poll() }
        poll()
        assertEquals(0, arrivals)
        assertEquals("Hello", inbox.dialogs.single().preview)
        assertEquals(11L, chat.messages.single().id)
        assertNull(chat.failedAt)
        assertFalse(chat.busy)

        poll()
        assertEquals(1, arrivals)
        assertEquals("New", inbox.dialogs.single().preview)
        assertEquals(listOf(11L, 12L), chat.messages.map { it.id })
        assertEquals(11L, chat.reply?.id)
    }

    @Test
    fun cancelledReceiptKeepsUnreadCountsUntilOneSuccessfulRetry() = runBlocking {
        var receipts = 0
        val counts = mutableListOf<Int>()
        val inbox = inbox(unread = 3, onRead = { counts += it }) { route ->
            when (route) {
                "GET /dialogs/7/messages" -> """[{"id":11,"from_id":7,"text":"Unread"}]"""
                "POST /dialogs/7/messages/read" -> {
                    if (++receipts == 1) throw CancellationException()
                    """{"ok":true}"""
                }
                else -> throw AssertionError(route)
            }
        }
        val chat = ChatConversation(inbox, inbox.dialogs.single())
        assertFailsWith<CancellationException> { chat.load() }
        assertEquals("Unread", chat.messages.single().text)
        assertFalse(chat.readFailed)
        assertEquals(3, inbox.dialogs.single().unreadCount)
        assertTrue(counts.isEmpty())

        chat.markRead()
        chat.markRead()
        assertEquals(2, receipts)
        assertEquals(listOf(3), counts)
        assertEquals(0, chat.peer.unreadCount)
        assertEquals(0, inbox.dialogs.single().unreadCount)
    }

    @Test
    fun cancellingAnInFlightSendDiscardsTheLateResponseAndKeepsTheQuoteForRetry() = runBlocking {
        lateinit var sending: Deferred<Boolean>
        var attempts = 0
        val inbox = inbox { route ->
            when (route) {
                "GET /dialogs/7/messages" -> "[$first]"
                "POST /dialogs/7/messages" -> {
                    if (++attempts == 1) sending.cancel()
                    """{"id":12,"from_id":42,"text":"Reply","answer_to_id":11}"""
                }
                else -> throw AssertionError(route)
            }
        }
        val chat = ChatConversation(inbox, inbox.dialogs.single())
        chat.load()
        chat.reply = chat.messages.single()
        chat.draft = "Reply"
        sending = async(start = CoroutineStart.LAZY) { chat.send() }
        assertFailsWith<CancellationException> { sending.await() }
        assertFalse(chat.writing)
        assertFalse(chat.sendFailed)
        assertTrue(chat.canSend)
        assertEquals("Reply", chat.draft)
        assertEquals(chat.messages.single(), chat.reply)
        assertEquals("Hello", inbox.dialogs.single().preview)

        assertTrue(chat.send())
        assertEquals(listOf(11L, 12L), chat.messages.map { it.id })
        assertEquals(11L, chat.messages.last().replyToId)
        assertEquals("Reply", inbox.dialogs.single().preview)
        assertEquals("", chat.draft)
        assertNull(chat.reply)
    }

    @Test
    fun cancelledEditKeepsConfirmationAndOriginalPreviewUntilRetry() = runBlocking {
        var edits = 0
        val inbox = inbox { route ->
            when (route) {
                "GET /dialogs/7/messages" -> """[{"id":11,"from_id":42,"text":"Original"}]"""
                "PUT /dialogs/messages/11" -> {
                    if (++edits == 1) throw CancellationException()
                    """{"id":11,"from_id":42,"text":"Changed"}"""
                }
                else -> throw AssertionError(route)
            }
        }
        val chat = ChatConversation(inbox, inbox.dialogs.single())
        chat.load()
        val edit = MessageAction.Edit(chat.messages.single())
        chat.prompt(edit)
        chat.editText = "Changed"
        assertFailsWith<CancellationException> { chat.confirm() }
        assertFalse(chat.writing)
        assertFalse(chat.changeFailed)
        assertEquals(edit, chat.action)
        assertTrue(chat.canConfirm)
        assertEquals("Changed", chat.editText)
        assertEquals("Original", chat.messages.single().text)
        assertEquals("Original", inbox.dialogs.single().preview)

        chat.confirm()
        assertNull(chat.action)
        assertEquals("", chat.editText)
        assertEquals("Changed", chat.messages.single().text)
        assertEquals("Changed", inbox.dialogs.single().preview)
        assertEquals(11L, chat.pages.focusId)
    }
}
