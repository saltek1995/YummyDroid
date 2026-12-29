package me.yummydroid.app.ui

import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.pointer.PointerButton
import androidx.compose.ui.input.pointer.PointerButtons
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.Density
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.swing.Swing
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import me.yummydroid.app.ui.theme.YummyDroidTheme

@OptIn(ExperimentalComposeUiApi::class, InternalComposeUiApi::class)
class DesktopDiscussionUiTest {
    @Test
    fun spoilersRequireConsentAndBackClosesOnlyTheCurrentLevel() = runBlocking(Dispatchers.Swing) {
        val api = offlineCommunityApi { request ->
            assertEquals("GET", request.method)
            when (request.url.encodedPath) {
                "/comments/anime/7" -> {
                    val replies = if (request.url.queryParameter("sort") == "old") 1 else 0
                    """{"comments":[{"id":2,"user_id":42,"name":"Ира","text":"[spoiler]Секрет[/spoiler]",
                        "children_count":$replies}]}"""
                }
                "/comments/2/children" -> """{"comments":[{"id":3,"user_id":8,"text":"Ответ"}]}"""
                "/comments/2/vote/users", "/comments/2/history" -> "[]"
                else -> throw AssertionError("Unexpected request")
            }
        }
        var author = 0L
        var closed = 0
        val scene = ImageComposeScene(960, 600, Density(1f), coroutineContext = coroutineContext) {
            YummyDroidTheme {
                DesktopCommunity(api, 7, "session", {}, { closed++ }, viewerId = 42, onUser = { author = it })
            }
        }
        var time = 0L
        fun settle() {
            repeat(4) {
                scene.render(time).close()
                time += 200_000_000L
            }
        }
        fun find(text: String, action: Boolean = false) =
            scene.semanticsOwners.flatMap { it.rootSemanticsNode.descendants() }.firstOrNull { node ->
                val labels = node.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text } +
                    node.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty()
                !node.boundsInRoot.isEmpty && text in labels && (!action ||
                    SemanticsActions.OnClick in node.config && SemanticsProperties.Disabled !in node.config)
            }
        suspend fun click(text: String) {
            withTimeout(5_000) {
                while (find(text, action = true) == null) {
                    delay(5)
                    settle()
                }
            }
            val point = checkNotNull(find(text, action = true)).boundsInWindow.center
            scene.sendPointerEvent(PointerEventType.Press, point)
            scene.sendPointerEvent(PointerEventType.Release, point)
            settle()
        }
        fun escape() {
            scene.sendKeyEvent(KeyEvent(Key.Escape, KeyEventType.KeyDown))
            scene.sendKeyEvent(KeyEvent(Key.Escape, KeyEventType.KeyUp))
            settle()
        }
        fun requireLevel(title: String) {
            val pane = scene.semanticsOwners.last().rootSemanticsNode.descendants().firstOrNull {
                it.config.getOrNull(SemanticsProperties.PaneTitle) == title
            }
            check(pane != null && SemanticsActions.Dismiss in pane.config) {
                val labels = scene.semanticsOwners.flatMap { it.rootSemanticsNode.descendants() }
                    .flatMap { it.config.getOrNull(SemanticsProperties.Text).orEmpty() }
                "Expected $title after Back, dismissals = $closed, visible labels = $labels"
            }
            assertNull(find("Закрыть"))
            assertNull(find("Назад"))
        }
        try {
            settle()
            click("Ира")
            assertEquals(42L, author)
            assertNull(find("Секрет"))
            click("Показать спойлер")
            checkNotNull(find("Секрет"))
            click("Скрыть спойлер")
            assertNull(find("Секрет"))
            assertNull(find("Открыть ветку"))
            click("Ответить")
            requireLevel("Ответ для Ира")
            checkNotNull(find("Ответ для Ира"))
            checkNotNull(find("Отмена", action = true))
            escape()
            requireLevel("Комментарии")
            checkNotNull(find("Старые", action = true))
            click("Действия с комментарием")
            for (action in listOf("Кто голосовал", "История изменений")) {
                click(action)
                requireLevel(action)
                escape()
                requireLevel("Действия с комментарием")
                assertEquals(true, checkNotNull(find(action, action = true)).config.getOrNull(SemanticsProperties.Focused))
            }
            escape()
            requireLevel("Комментарии")
            assertEquals(true, checkNotNull(find("Действия с комментарием", action = true))
                .config.getOrNull(SemanticsProperties.Focused))
            click("Удалить")
            assertNull(find("Секрет"))
            click("Отмена")
            requireLevel("Комментарии")
            click("Старые")
            click("Ответы · 1")
            requireLevel("Ветка комментариев")
            // The thread recentres as replies arrive. Wait for the final bounds before clicking its root.
            withTimeout(5_000) {
                while (find("Ответ") == null) {
                    delay(5)
                    settle()
                }
            }
            settle()
            click("Удалить")
            assertNull(find("Секрет"))
            requireLevel("Удалить комментарий?")
            checkNotNull(find("Комментарий содержит спойлер"))
            val point = checkNotNull(find("Отмена", action = true)).boundsInWindow.center
            scene.sendPointerEvent(PointerEventType.Press, point, buttons = PointerButtons(isSecondaryPressed = true),
                button = PointerButton.Secondary)
            scene.sendPointerEvent(PointerEventType.Release, point, buttons = PointerButtons(), button = PointerButton.Secondary)
            settle()
            requireLevel("Ветка комментариев")
            checkNotNull(find("Ответ"))
            escape()
            requireLevel("Комментарии")
            assertEquals(0, closed)
            escape()
            assertEquals(1, closed)
        } finally {
            scene.close()
        }
    }

    private fun SemanticsNode.descendants(): Sequence<SemanticsNode> = sequence {
        yield(this@descendants)
        for (child in children) yieldAll(child.descendants())
    }
}
