package me.yummydroid.app.ui

import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.input.pointer.PointerButton
import androidx.compose.ui.input.pointer.PointerButtons
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.Density
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import me.yummydroid.app.data.CommunityDialog
import me.yummydroid.app.data.MessageSession
import me.yummydroid.app.data.YummyAnimeApi
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer

class DesktopMessagesTest {
    private val peer = CommunityDialog(7, "Seven", "", "", false, 0, 0, blocked = false)

    private fun inbox(viewer: Long = 42, onRead: () -> Unit = {}, response: (Request) -> String) =
        ChatInbox(MessageSession(api(viewer, response), viewer, "token-$viewer"), { onRead() })

    private fun api(viewer: Long, response: (Request) -> String): YummyAnimeApi {
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            assertEquals("Bearer token-$viewer", request.header("Authorization"))
            val body = response(request)
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body("""{"response":$body}""".toResponseBody()).build()
        }.build()
        return YummyAnimeApi(client)
    }

    @Test
    @OptIn(ExperimentalComposeUiApi::class)
    fun rightClickCancelsReplyThenReturnsToInboxBeforeDismissing() = runBlocking {
        val api = api(42) { request ->
            when (request.url.encodedPath) {
                "/dialogs" -> """{"dialogs":[{"user_id":7,"nickname":"Seven","banned":false}]}"""
                "/dialogs/7/messages" -> """[{"id":11,"from_id":7,"text":"Hello","read":true}]"""
                else -> throw AssertionError(request.url.encodedPath)
            }
        }
        var dismissed = false
        val chat = ClientAccountPage.Chat()
        val navigation = ClientAccountNavigation().apply { show(chat) }
        val scene = ImageComposeScene(960, 540, Density(1f)) {
            DesktopChatPage(api, "token-42", 42, chat, navigation, visible = true, onRead = {}) { dismissed = true }
        }
        try {
            var time = 0L
            fun nodes(node: SemanticsNode): List<SemanticsNode> = listOf(node) + node.children.flatMap(::nodes)
            suspend fun click(label: String, back: Boolean = false) {
                withTimeout(5_000) {
                    while (true) {
                        repeat(4) { scene.render(time).close(); time += 250_000_000L }
                        val node = scene.semanticsOwners.flatMap { nodes(it.rootSemanticsNode) }.firstOrNull {
                            !it.boundsInRoot.isEmpty && (label in it.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty() ||
                                it.config.getOrNull(SemanticsProperties.Text).orEmpty().any { text -> text.text == label })
                        }
                        if (node == null) {
                            delay(5)
                            continue
                        }
                        val point = node.boundsInWindow.center
                        if (back) {
                            scene.sendPointerEvent(PointerEventType.Press, point, buttons = PointerButtons(isSecondaryPressed = true),
                                button = PointerButton.Secondary)
                            scene.sendPointerEvent(PointerEventType.Release, point, buttons = PointerButtons(), button = PointerButton.Secondary)
                        } else {
                            scene.sendPointerEvent(PointerEventType.Press, point)
                            scene.sendPointerEvent(PointerEventType.Release, point)
                        }
                        break
                    }
                }
            }
            click("Seven")
            click("Ответить")
            assertEquals(7L, chat.currentPeer)
            click("Отменить ответ", back = true)
            click("Ответить", back = true)
            assertFalse(dismissed)
            click("Новый диалог", back = true)
            assertNull(chat.currentPeer)
            assertTrue(dismissed)
        } finally {
            scene.close()
        }
    }

    @Test
    fun inboxAndHistoryUseSeparateCursorsAndReadOnlyOnceAcrossOverlappingPages() = runBlocking {
        var receipts = 0
        var attempts = 0
        val inbox = inbox { request ->
            when (request.url.encodedPath) {
                "/dialogs" -> when (request.url.queryParameter("offset")) {
                    "0" -> (1..20).joinToString(prefix = """{"dialogs":[""", postfix = "]}") {
                        """{"user_id":$it,"banned":false,"unread_count":25}"""
                    }
                    "20" -> {
                        if (++attempts == 1) throw IOException()
                        """{"dialogs":[{"user_id":20},{"user_id":21}]}"""
                    }
                    else -> throw AssertionError("Unexpected inbox offset")
                }
                "/dialogs/7/messages" -> when (request.url.queryParameter("start_from")) {
                    "0" -> (39 downTo 20).joinToString(prefix = "[", postfix = "]") { """{"id":$it,"from_id":7,"text":"Hi"}""" }
                    "20" -> """[{"id":20,"from_id":7},{"id":19,"from_id":7}]"""
                    else -> throw AssertionError("Unexpected history cursor")
                }
                "/dialogs/7/messages/read" -> {
                    assertEquals("POST", request.method)
                    receipts++
                    """{"ok":true}"""
                }
                else -> throw AssertionError(request.url.encodedPath)
            }
        }
        inbox.load()
        inbox.load(requireNotNull(inbox.next))
        assertEquals(20L, inbox.failedAt)
        inbox.load(requireNotNull(inbox.failedAt))
        assertEquals(21, inbox.dialogs.size)
        assertNull(inbox.next)
        val chat = ChatConversation(inbox, inbox.dialogs.single { it.userId == 7L })
        chat.load()
        assertEquals(0, inbox.dialogs.single { it.userId == 7L }.unreadCount)
        assertEquals(20L, chat.next)
        chat.load(requireNotNull(chat.next))
        chat.poll { true }
        assertEquals((19L..39L).toList(), chat.messages.map { it.id })
        assertNull(chat.next)
        assertEquals(1, receipts)
    }

    @Test
    fun pollUpdatesSelectedReplyWithoutReopeningExhaustedHistoryOrScrollingOnEdit() = runBlocking {
        var latest = 0
        var scrolls = 0
        val chat = ChatConversation(inbox { request ->
            when (request.url.queryParameter("start_from")) {
                "0" -> {
                    latest++
                    (39 downTo 20).joinToString(prefix = "[", postfix = "]") {
                        """{"id":$it,"from_id":7,"text":"$it version $latest","read":true}"""
                    }
                }
                "20" -> "[]"
                else -> throw AssertionError(request.url)
            }
        }, peer)
        chat.load()
        chat.reply = chat.messages.first()
        chat.load(requireNotNull(chat.next))
        assertNull(chat.next)
        chat.poll(onNew = { scrolls++ }) { true }
        assertEquals("20 version 2", chat.reply?.text)
        assertNull(chat.next)
        assertEquals(0, scrolls)
    }

    @Test
    fun selectedReplySurvivesAGapAndReattachesWhenTheOlderPageReturns() = runBlocking {
        var fetches = 0
        val chat = ChatConversation(inbox { request ->
            when (request.url.queryParameter("start_from")) {
                "0" -> if (++fetches == 1) {
                    """[{"id":11,"from_id":7,"text":"Original","read":true}]"""
                } else {
                    (40 downTo 21).joinToString(prefix = "[", postfix = "]") {
                        """{"id":$it,"from_id":7,"read":true}"""
                    }
                }
                "21" -> """[{"id":11,"from_id":7,"text":"Edited","read":true}]"""
                else -> throw AssertionError(request.url)
            }
        }, peer)
        chat.load()
        chat.reply = chat.messages.single()
        chat.draft = "Answer"
        chat.poll { true }
        assertEquals("Original", chat.reply?.text)
        assertTrue(chat.canSend)
        chat.load(requireNotNull(chat.next))
        assertEquals("Edited", chat.reply?.text)
        assertEquals("Answer", chat.draft)
    }

    @Test
    fun draftsStayWithTheirPeerUntilTheInboxSessionEnds() {
        val session = inbox { error("No request expected") }
        val first = ChatConversation(session, peer)
        first.draft = "For Seven"
        assertEquals("", ChatConversation(session, peer.copy(userId = 8)).draft)
        assertEquals("For Seven", ChatConversation(session, peer).draft)
        val reopened = inbox { error("No request expected") }
        assertEquals("", ChatConversation(reopened, peer).draft)
    }

    @Test
    fun delayedConfirmationKeepsAnIdenticalDraftAfterRetypingOrReselectingTheReply() = runBlocking {
        val started = List(2) { CompletableDeferred<Unit>() }
        val release = List(2) { CountDownLatch(1) }
        var sends = 0
        val chat = ChatConversation(inbox { request ->
            when (request.method) {
                "GET" -> """[{"id":11,"from_id":7,"text":"Question","read":true}]"""
                "POST" -> {
                    val index = sends++
                    started[index].complete(Unit)
                    check(release[index].await(5, TimeUnit.SECONDS))
                    """{"id":${12 + index},"from_id":42,"to_id":7,"text":"Answer"}"""
                }
                else -> throw AssertionError(request.method)
            }
        }, peer)
        chat.load()
        val question = chat.messages.single()
        chat.reply = question
        chat.draft = "Answer"
        repeat(2) { index ->
            val sending = launch { assertTrue(chat.send()) }
            try {
                withTimeout(5_000) { started[index].await() }
                assertFalse(chat.send())
                if (index == 0) {
                    chat.draft = ""
                    chat.draft = "Answer"
                } else {
                    chat.reply = null
                    chat.reply = question
                }
            } finally {
                release[index].countDown()
            }
            sending.join()
            assertEquals("Answer", chat.draft)
            assertEquals(question, chat.reply)
            assertTrue(chat.canSend)
        }
        assertEquals(2, sends)
    }

    @Test
    fun failedReplyKeepsDraftAndConfirmedMutationsUpdateTheSameInboxPreview() = runBlocking {
        var attempts = 0
        val inbox = inbox { request ->
            when ("${request.method} ${request.url.encodedPath}") {
                "GET /dialogs/7/messages" -> """[{"id":11,"from_id":7,"text":"Hello","read":true}]"""
                "POST /dialogs/7/messages" -> {
                    val body = Buffer().also { request.body!!.writeTo(it) }.readUtf8()
                    assertEquals(Json.parseToJsonElement("""{"message":"Hi","answer_msg_id":11}"""), Json.parseToJsonElement(body))
                    if (++attempts == 1) """{"id":12,"from_id":42,"to_id":8}"""
                    else """{"id":12,"from_id":42,"to_id":7,"text":"Hi","answer_to_id":11}"""
                }
                "PUT /dialogs/messages/12" -> """{"id":12,"from_id":42,"text":"Updated"}"""
                "DELETE /dialogs/messages/12" -> """{"id":12,"from_id":42,"text":"Secret"}"""
                "POST /dialogs/messages/12/restore" -> """{"id":12,"from_id":42,"text":"Restored"}"""
                else -> throw AssertionError(request.url.encodedPath)
            }
        }
        val chat = ChatConversation(inbox, peer)
        chat.load()
        chat.draft = "  Hi  "
        chat.reply = chat.messages.single()
        assertFalse(chat.send())
        assertTrue(chat.sendFailed)
        assertEquals("  Hi  ", chat.draft)
        assertEquals(11L, chat.reply?.id)
        assertTrue(chat.send())
        assertNull(chat.reply)
        assertEquals("", chat.draft)
        assertEquals("Hi", inbox.dialogs.single().preview)
        chat.prompt(MessageAction.Edit(chat.messages.last()))
        assertEquals("Hi", chat.editText)
        chat.editText = " "
        assertFalse(chat.canConfirm)
        chat.confirm()
        assertTrue(chat.action is MessageAction.Edit)
        chat.editText = "Updated"
        assertTrue(chat.canConfirm)
        chat.confirm()
        assertFalse(chat.canConfirm)
        assertEquals("Updated", inbox.dialogs.single().preview)
        chat.reply = chat.messages.last()
        chat.prompt(MessageAction.Delete(chat.messages.last()))
        chat.confirm()
        assertNull(chat.reply)
        assertTrue(chat.messages.last().canRestore)
        assertEquals("", inbox.dialogs.single().preview)
        chat.prompt(MessageAction.Restore(chat.messages.last()))
        chat.confirm()
        assertEquals("Restored", inbox.dialogs.single().preview)
        assertEquals(2, chat.messages.size)
    }

    @Test
    fun directChatCanUnblockAndReportAndRetriesRejectedReceipt() = runBlocking {
        var receipts = 0
        var notifications = 0
        val inbox = inbox(onRead = { notifications++ }) { request ->
            when ("${request.method} ${request.url.encodedPath}") {
                "GET /dialogs" -> {
                    assertEquals("7", request.url.queryParameter("need_uid"))
                    """{"dialogs":[{"user_id":7,"banned":true,"unread_count":1}]}"""
                }
                "GET /dialogs/7/messages" -> """[{"id":21,"from_id":7,"text":"Hello"}]"""
                "POST /dialogs/7/messages/read" -> """{"ok":${++receipts > 1}}"""
                "DELETE /dialogs/7/ban", "POST /dialogs/messages/21/claim" -> "true"
                else -> throw AssertionError(request.url.encodedPath)
            }
        }
        val chat = ChatConversation(inbox, peer.copy(blocked = null))
        chat.load()
        chat.draft = "Hi"
        assertFalse(chat.canSend)
        assertTrue(chat.readFailed)
        assertEquals(0, notifications)
        chat.prompt(MessageAction.Block(false))
        chat.confirm()
        assertTrue(chat.canSend)
        chat.poll { true }
        assertFalse(chat.readFailed)
        assertEquals(1, notifications)
        chat.prompt(MessageAction.Report(chat.messages.single()))
        chat.confirm()
        assertEquals(setOf(21L), chat.reported)
    }

    @Test
    fun unavailableBlockStatusAllowsReadingButPreventsSendingUntilRetried() = runBlocking {
        var checks = 0
        val inbox = inbox { request ->
            when (request.url.encodedPath) {
                "/dialogs" -> if (++checks == 1) throw IOException() else """{"dialogs":[]}"""
                "/dialogs/7/messages" -> """[{"id":11,"from_id":7,"text":"Hello","read":true}]"""
                else -> throw AssertionError(request.url.encodedPath)
            }
        }
        val chat = ChatConversation(inbox, peer.copy(blocked = null))
        chat.load()
        chat.draft = "Hi"
        assertEquals("Hello", chat.messages.single().text)
        assertTrue(chat.statusFailed)
        assertFalse(chat.canSend)
        chat.load()
        assertFalse(chat.statusFailed)
        assertTrue(chat.canSend)
    }

    @Test
    fun hiddenConversationDefersItsReadReceiptUntilVisible() = runBlocking {
        var visible = false
        var receipts = 0
        val api = api(42) { request ->
            when (request.url.encodedPath) {
                "/dialogs/7/messages" -> """[{"id":11,"from_id":7,"text":"Hello"}]"""
                "/dialogs/7/messages/read" -> {
                    receipts++
                    """{"ok":true}"""
                }
                else -> throw AssertionError(request.url.encodedPath)
            }
        }
        val inbox = ChatInbox(MessageSession(api, 42, "token-42"), isVisible = { visible })
        val chat = ChatConversation(inbox, peer)
        chat.load()
        assertEquals(0, receipts)
        visible = true
        chat.markRead()
        chat.markRead()
        assertEquals(1, receipts)
    }

    @Test
    fun backgroundRefreshCannotRevertAConfirmedEdit() = runBlocking {
        var fetches = 0
        val started = CompletableDeferred<Unit>()
        val release = CountDownLatch(1)
        val chat = ChatConversation(inbox { request ->
            when (request.method) {
                "GET" -> {
                    if (++fetches == 2) {
                        started.complete(Unit)
                        check(release.await(5, TimeUnit.SECONDS))
                    }
                    """[{"id":11,"from_id":42,"text":"Original"}]"""
                }
                "PUT" -> """{"id":11,"from_id":42,"text":"Changed"}"""
                else -> throw AssertionError(request.method)
            }
        }, peer)
        chat.load()
        val poll = launch { chat.poll { true } }
        try {
            withTimeout(5_000) { started.await() }
            chat.prompt(MessageAction.Edit(chat.messages.single()))
            chat.editText = "Changed"
            chat.confirm()
        } finally {
            release.countDown()
        }
        poll.join()
        assertEquals("Changed", chat.messages.single().text)
    }

    @Test
    fun cancellationLeavesNoErrorOrContentAndSessionsDoNotSharePrivateState() = runBlocking {
        val first = ChatConversation(inbox { throw CancellationException() }, peer)
        first.draft = "Private draft"
        assertFailsWith<CancellationException> { first.load() }
        assertFalse(first.busy)
        assertNull(first.failedAt)
        val second = ChatConversation(inbox(99) { """[{"id":32,"from_id":99,"text":"Other"}]""" }, peer)
        second.load()
        assertTrue(second.messages.single().outgoing)
        assertEquals("", second.draft)
        assertTrue(first.messages.isEmpty())
        assertEquals("Private draft", first.draft)
    }
}
