package me.yummydroid.app.ui

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CalendarMonth
import androidx.compose.runtime.Composable
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.Density
import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import me.yummydroid.app.data.CommunityDialog
import me.yummydroid.app.data.MessageSession
import me.yummydroid.app.data.PrivateMessage
import me.yummydroid.app.ui.theme.YummyDroidTheme
import okhttp3.Request

@OptIn(ExperimentalComposeUiApi::class)
class DesktopSharedUiStatesTest {
    @Test
    fun blockedPeerHasNoEditorAndCancellingAMissingQuoteKeepsTheDraft() {
        val blocked = conversation(blocked = true)
        render({ MessageComposer(blocked, compact = false, narrow = false) }) {
            assertTrue(has("Собеседник заблокирован"))
            assertTrue(none { SemanticsActions.SetText in it.config })
        }
        val chat = conversation()
        chat.editor.change("Черновик", 33)
        render({ MessageComposer(chat, compact = true, narrow = true) }) {
            assertTrue(has("Исходное сообщение недоступно"))
            assertTrue(any { it.matches("Отправить") && SemanticsProperties.Disabled in it.config })
            click("Отменить ответ")
            assertNull(chat.editor.replyId)
            assertEquals("Черновик", chat.draft)
        }
    }

    @Test
    fun deletingAnOutgoingReplyHidesBothTextsAndExposesOnlyRestore() {
        val chat = conversation()
        val message = PrivateMessage(11, "Ответ", 0, true, true, false, 42, replyToId = 9, replyText = "Цитата")
        render({ MessageBubble(chat, message, "Аня", Modifier, stackActions = false) }) {
            assertTrue(has("Ответ") && has("Цитата"))
            assertTrue(has("Изменить сообщение") && has("Удалить сообщение"))
            assertFalse(has("Пожаловаться на сообщение"))
        }
        val deleted = message.copy(deleted = true)
        render({ MessageBubble(chat, deleted, "Аня", Modifier, stackActions = true) }) {
            assertTrue(has("Сообщение удалено"))
            assertFalse(has("Ответ") || has("Цитата") || has("Ответить"))
            assertFalse(has("Изменить сообщение") || has("Удалить сообщение"))
            click("Восстановить сообщение")
        }
        val restore = MessageAction.Restore(deleted)
        assertEquals(restore, chat.action)
        render({ MessageConfirmation(chat, restore, "Аня") }) {
            assertTrue(has("Восстановить удалённое сообщение в диалоге с «Аня»?"))
            click("Отмена")
            assertNull(chat.action)
        }
    }

    @Test
    fun failedEditKeepsTheReplacementInTheEditorAndLeavesTheDraftAlone() = runBlocking {
        val chat = conversation { request ->
            assertEquals("PUT /dialogs/messages/11", "${request.method} ${request.url.encodedPath}")
            throw IOException("Offline")
        }
        chat.draft = "Черновик"
        val message = PrivateMessage(11, "Привет", 0, true, true, false, 42, rawText = "[b]Привет[/b]")
        render({ MessageBubble(chat, message, "Аня", Modifier, stackActions = false) }) {
            click("Изменить сообщение")
        }
        val edit = MessageAction.Edit(message)
        assertEquals(edit, chat.action)
        render({ MessageConfirmation(chat, edit, "Аня") }) {
            val editor = single { SemanticsActions.SetText in it.config }.config
            assertEquals(message.rawText, editor[SemanticsProperties.EditableText].text)
            assertTrue(editor[SemanticsActions.SetText].action!!.invoke(AnnotatedString("Исправлено")))
        }
        chat.confirm()
        assertEquals(edit, chat.action)
        render({ MessageConfirmation(chat, edit, "Аня") }) {
            assertTrue(has("Не удалось изменить сообщение. Попробуйте ещё раз."))
            val editor = single { SemanticsActions.SetText in it.config }.config
            assertEquals("Исправлено", editor[SemanticsProperties.EditableText].text)
            assertTrue(SemanticsProperties.Disabled !in action("Сохранить").config)
            assertFalse(has("Повторить"))
            click("Отмена")
        }
        assertNull(chat.action)
        assertEquals("Черновик", chat.draft)
    }

    @Test
    fun deleteConfirmationLimitsThePreviewAndCanBeCancelled() {
        val chat = conversation()
        val preview = "а".repeat(160)
        val message = PrivateMessage(12, preview + "хвост", 0, true, true, false, 42)
        render({ MessageBubble(chat, message, "Аня", Modifier, stackActions = true) }) {
            click("Удалить сообщение")
        }
        val delete = MessageAction.Delete(message)
        assertEquals(delete, chat.action)
        render({ MessageConfirmation(chat, delete, "Аня") }) {
            assertTrue(has("Удалить это сообщение?\n$preview"))
            assertTrue(has("Удалить"))
            click("Отмена")
        }
        assertNull(chat.action)
    }

    @Test
    fun rejectedReportOffersRetryAndAnAcceptedReportReplacesTheActionWithAReceipt() = runBlocking {
        var attempts = 0
        val chat = conversation { request ->
            assertEquals("POST /dialogs/messages/21/claim", "${request.method} ${request.url.encodedPath}")
            (++attempts > 1).toString()
        }
        val message = PrivateMessage(21, "Спам", 0, false, true, false, 7)
        render({ MessageBubble(chat, message, "Аня", Modifier, stackActions = false) }) {
            click("Пожаловаться на сообщение")
        }
        val report = MessageAction.Report(message)
        assertEquals(report, chat.action)
        render({ MessageConfirmation(chat, report, "Аня") }) {
            assertTrue(has("Отправить жалобу на это сообщение модераторам?\nСпам"))
            assertTrue(has("Отправить жалобу"))
        }
        chat.confirm()
        assertEquals(report, chat.action)
        render({ MessageConfirmation(chat, report, "Аня") }) {
            assertTrue(has("Не удалось выполнить действие. Попробуйте ещё раз."))
            assertFalse(has("Отправить жалобу"))
            assertTrue(SemanticsProperties.Disabled !in action("Повторить").config)
        }
        chat.confirm()
        assertNull(chat.action)
        assertEquals(2, attempts)
        render({ MessageBubble(chat, message, "Аня", Modifier, stackActions = false) }) {
            assertTrue(has("Жалоба отправлена"))
            assertFalse(has("Пожаловаться на сообщение"))
            assertTrue(has("Ответить"))
        }
    }

    @Test
    fun cancellingBlockOrUnblockPreservesThePeersCurrentStatus() {
        fun checkPrompt(block: Boolean, label: String, hint: String) {
            val chat = conversation(blocked = !block)
            val action = MessageAction.Block(block)
            chat.prompt(action)
            render({ MessageConfirmation(chat, action, "Аня") }) {
                assertTrue(has("$label Аня?\n$hint"))
                assertTrue(has(label))
                click("Отмена")
            }
            assertNull(chat.action)
            assertEquals(!block, chat.peer.blocked)
        }
        checkPrompt(true, "Заблокировать", "Собеседник не сможет отправлять вам сообщения в этом диалоге.")
        checkPrompt(false, "Разблокировать", "Собеседник снова сможет отправлять вам сообщения в этом диалоге.")
    }

    @Test
    fun ratingPreviewDoesNotMoveTheSelectedRadioButtonAndEndpointsRemainClickable() {
        val selections = mutableListOf<Int>()
        render({
            DetailsRatingScale(
                selected = 7, focusedRating = 2, onFocusChanged = { _, _ -> },
                onSelected = { selections.add(it) }, ratingLabel = "Оценка", focusModifier = { Modifier },
            )
        }) {
            for (value in 1..10) {
                val config = action("Оценка $value").config
                assertEquals(Role.RadioButton, config[SemanticsProperties.Role])
                assertEquals(value == 7, config[SemanticsProperties.Selected])
            }
            click("Оценка 1")
            click("Оценка 10")
            assertEquals(listOf(1, 10), selections)
        }
    }

    @Test
    fun scheduleRefreshWorksInEmptyAndInlineStatesButIsAbsentWhileLoadingOrUnavailable() {
        var requests = 0
        val refresh = { requests += 1 }
        render({ EpisodeScheduleStatus(null, false, false, "Retry", refresh) }) {
            assertFalse(has("Retry"))
        }
        render({ EpisodeScheduleStatus("Empty", false, false, "Retry", refresh) }) {
            assertTrue(has("Empty"))
            click("Retry")
        }
        render({ EpisodeScheduleStatus("History", false, true, "Retry", refresh) }) {
            assertTrue(has("History"))
            click("Retry")
        }
        render({ EpisodeScheduleStatus("Scheduled", true, false, "Retry", null) }) {
            assertTrue(has("Scheduled"))
            assertFalse(has("Retry"))
        }
        assertEquals(2, requests)
    }

    @Test
    fun episodeMessageShowsItsExplanationBelowTheTitleWithoutAnAction() {
        val detail = "Эта серия недоступна офлайн"
        render({ EpisodeListMessage(Icons.Default.CalendarMonth, "Нет серий", detail) }) {
            val title = single { it.matches("Нет серий") }
            val explanation = single { it.matches(detail) }
            assertTrue(explanation.boundsInRoot.top >= title.boundsInRoot.bottom)
            assertTrue(none { SemanticsActions.OnClick in it.config })
        }
    }

    private fun conversation(
        blocked: Boolean = false,
        reply: (Request) -> String = { throw AssertionError("Unexpected chat request: ${it.url.encodedPath}") },
    ): ChatConversation {
        val inbox = ChatInbox(MessageSession(offlineCommunityApi(reply), 42, "offline"))
        return ChatConversation(inbox, CommunityDialog(7, "Аня", "", "", false, 0, 0, blocked))
    }

    private fun render(content: @Composable () -> Unit, check: List<SemanticsNode>.() -> Unit) {
        val scene = ImageComposeScene(640, 480, Density(1f)) {
            YummyDroidTheme { ShelfTheme(content) }
        }
        try {
            repeat(4) { scene.render(it * 100_000_000L).close() }
            fun tree(node: SemanticsNode): List<SemanticsNode> = listOf(node) + node.children.flatMap(::tree)
            scene.semanticsOwners.flatMap { tree(it.rootSemanticsNode) }
                .filterNot { it.boundsInRoot.isEmpty }.check()
        } finally {
            scene.close()
        }
    }

    private fun SemanticsNode.matches(label: String) =
        label in config.getOrNull(SemanticsProperties.ContentDescription).orEmpty() ||
            config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == label }

    private fun List<SemanticsNode>.has(label: String) = any { it.matches(label) }

    private fun List<SemanticsNode>.action(label: String) =
        firstOrNull { it.matches(label) && SemanticsActions.OnClick in it.config } ?: error("Missing action $label")

    private fun List<SemanticsNode>.click(label: String) {
        val config = action(label).config
        assertTrue(SemanticsProperties.Disabled !in config)
        assertTrue(config[SemanticsActions.OnClick].action!!.invoke())
    }
}
