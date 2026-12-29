package me.yummydroid.app.ui

import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.Density
import java.io.File
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import me.yummydroid.app.data.YummyAnimeApi
import me.yummydroid.app.formatNotificationTimestamp
import me.yummydroid.app.ui.theme.YummyDroidTheme
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.jetbrains.skia.EncodedImageFormat

@OptIn(ExperimentalComposeUiApi::class)
class DesktopChatLayoutTest {
    @Test
    fun emptyInboxKeepsBalancedInsetsAndContentSizedActions() {
        for (width in listOf(320, 960)) chat(width, 420, initialUserId = null, empty = true) {
            find("У вас пока нет диалогов")
            val pane = await { SemanticsProperties.PaneTitle in it.config }.boundsInWindow
            val create = find("Новый диалог").boundsInWindow
            val refresh = find("Обновить").boundsInWindow
            val empty = find("У вас пока нет диалогов").boundsInWindow
            capture("inbox-$width")
            assertTrue(create.height >= 48 && create.width in 96f..200f, "Create: $create")
            assertEquals(create.left - pane.left, create.top - pane.top, 1f)
            assertTrue(create.right < refresh.left && refresh.right <= pane.right)
            assertTrue(empty.top > create.bottom && empty.bottom < pane.bottom)
            click("Новый диалог")
            editor()
            press(Key.Escape)
            find("У вас пока нет диалогов")
        }
    }

    @Test
    fun newConversationSearchesAutomaticallyAndEnterDoesNotDuplicateTheRequest() {
        val queries = CopyOnWriteArrayList<String>()
        chat(960, 540, initialUserId = null, onSearch = { queries += it }) {
            click("Новый диалог")
            type("Али")
            find("Алиса")
            type("Мир")
            press(Key.Enter)
            press(Key.Enter)
            find("Мира")
            click("Мира")
            find("Напишите первое сообщение")
            type("Черновик")
            press(Key.Escape)
            click("Новый диалог")
            click("Мира")
            find("Напишите первое сообщение")
            assertEquals("Черновик", editor().config[SemanticsProperties.EditableText].text)
            assertEquals(listOf("Али", "Мир"), queries.toList())
        }
    }

    @Test
    fun shortMessageAndActionsShareARowWithoutShrinkingTargets() = chat(960, 540) {
        val reply = find("Ответить")
        val report = find("Пожаловаться на сообщение")
        val body = find("Привет").boundsInWindow
        val date = find(formatNotificationTimestamp(1_700_000_000)).boundsInWindow
        assertTrue(date.bottom <= body.top)
        for (button in listOf(reply, report)) {
            val bounds = button.boundsInWindow
            assertTrue(bounds.width >= 48 && bounds.height >= 48)
            assertTrue(bounds.left >= body.right && body.center.y in bounds.top..bounds.bottom)
        }
        assertTrue(reply.config[SemanticsActions.OnClick].action!!.invoke())
        find("Отменить ответ")
        // The reply row can be measured a frame before the field receives the key focus.
        editor(requireFocus = true)
        assertTrue(editor().config[SemanticsProperties.Focused])
    }

    @Test
    fun concurrentErrorsAndLargeTextLeaveTheDraftEditableInAShortWindow() = chat(380, 320, fontScale = 1.4f, fail = true) {
        find("Повторить")
        val draft = AnnotatedString("Первая строка\nВторая строка\nТретья строка")
        assertTrue(editor().config[SemanticsActions.SetText].action!!.invoke(draft))
        val send = find("Отправить")
        assertTrue(SemanticsProperties.Disabled in send.config)
        assertTrue(send.boundsInWindow.height >= 48 && send.boundsInWindow.width >= 48)
        val field = editor()
        assertEquals(draft.text, field.config[SemanticsProperties.EditableText].text)
        assertTrue(field.boundsInWindow.height >= 48 && field.boundsInWindow.right <= send.boundsInWindow.left)
    }

    private fun chat(
        width: Int,
        height: Int,
        fontScale: Float = 1f,
        fail: Boolean = false,
        empty: Boolean = false,
        initialUserId: Long? = 7,
        onSearch: (String) -> Unit = { error("Unexpected search") },
        check: suspend ChatScene.() -> Unit,
    ) = runBlocking {
        val api = YummyAnimeApi(OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val body = when (request.url.encodedPath) {
                "/users" -> {
                    val nickname = checkNotNull(request.url.queryParameter("nickname"))
                    onSearch(nickname)
                    if (nickname == "Али") """{"items":[{"id":8,"nickname":"Алиса"}]}"""
                    else """{"items":[{"id":9,"nickname":"Мира"}]}"""
                }
                "/dialogs/9/messages" -> "[]"
                "/users/id7" -> """{"id":7,"nickname":"Мика"}"""
                "/dialogs" -> when {
                    fail -> throw IOException()
                    empty -> """{"dialogs":[]}"""
                    else -> """{"dialogs":[{"user_id":7,"banned":false}]}"""
                }
                "/dialogs/7/messages" -> if (fail) throw IOException() else
                    """[{"id":11,"from_id":7,"text":"Привет","read":true,"date":1700000000}]"""
                else -> error("Unexpected request ${request.url.encodedPath}")
            }
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body("""{"response":$body}""".toResponseBody()).build()
        }.build())
        val chat = ClientAccountPage.Chat(initialUserId)
        val navigation = ClientAccountNavigation().apply { show(chat) }
        val scene = ImageComposeScene(width, height, Density(1f, fontScale)) {
            YummyDroidTheme {
                ShelfTheme { DesktopChatPage(api, "offline", 42, chat, navigation, visible = true, onRead = {}) {} }
            }
        }
        try {
            ChatScene(scene).check()
        } finally {
            scene.close()
        }
    }

    private class ChatScene(val scene: ImageComposeScene) {
        private var time = 0L

        suspend fun editor(requireFocus: Boolean = false) = await {
            SemanticsActions.SetText in it.config &&
                (!requireFocus || it.config.getOrNull(SemanticsProperties.Focused) == true)
        }

        suspend fun click(label: String) {
            assertTrue(find(label).config[SemanticsActions.OnClick].action!!.invoke())
        }

        suspend fun type(text: String) {
            assertTrue(editor().config[SemanticsActions.SetText].action!!.invoke(AnnotatedString(text)))
            editor()
        }

        @OptIn(InternalComposeUiApi::class)
        fun press(key: Key) {
            scene.sendKeyEvent(KeyEvent(key, KeyEventType.KeyDown))
            scene.sendKeyEvent(KeyEvent(key, KeyEventType.KeyUp))
        }

        suspend fun find(label: String) = await {
            label in it.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty() ||
                it.config.getOrNull(SemanticsProperties.Text).orEmpty().any { text -> text.text == label }
        }

        fun capture(label: String) {
            val output = File("build/reports/gui-audit").apply { mkdirs() }
            scene.render(time).use { image ->
                checkNotNull(image.encodeToData(EncodedImageFormat.PNG)).use { png ->
                    File(output, "$label.png").writeBytes(png.bytes)
                }
            }
            time += 16_000_000L
        }

        suspend fun await(matches: (SemanticsNode) -> Boolean): SemanticsNode = withTimeout(5_000) {
            fun nodes(node: SemanticsNode): List<SemanticsNode> = listOf(node) + node.children.flatMap(::nodes)
            var match: SemanticsNode?
            do {
                repeat(3) { scene.render(time).close(); time += 200_000_000L }
                match = scene.semanticsOwners.flatMap { nodes(it.rootSemanticsNode) }
                    .firstOrNull { !it.boundsInRoot.isEmpty && matches(it) }
                if (match == null) delay(5)
            } while (match == null)
            match
        }
    }
}
