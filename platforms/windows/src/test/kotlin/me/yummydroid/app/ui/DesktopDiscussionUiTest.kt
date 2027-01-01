package me.yummydroid.app.ui

import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.Density
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.swing.Swing
import kotlinx.coroutines.runBlocking
import me.yummydroid.app.ui.theme.YummyDroidTheme

@OptIn(ExperimentalComposeUiApi::class, InternalComposeUiApi::class)
class DesktopDiscussionUiTest {
    @Test
    fun spoilersRequireConsentAndBackClosesOnlyTheCurrentLevel() = runBlocking(Dispatchers.Swing) {
        val api = discussionApi()
        var author = 0L
        var closed = 0
        val scene = ImageComposeScene(960, 600, Density(1f), coroutineContext = coroutineContext) {
            YummyDroidTheme {
                DesktopCommunity(api, 7, "session", {}, { closed++ }, viewerId = 42, onUser = { author = it })
            }
        }
        val comments = DesktopCommentScene(scene)
        fun requireLevel(title: String) {
            val pane = scene.semanticsOwners.last().rootSemanticsNode.testSubtree().firstOrNull {
                it.config.getOrNull(SemanticsProperties.PaneTitle) == title
            }
            check(pane != null && SemanticsActions.Dismiss in pane.config) {
                val labels = scene.testNodes()
                    .flatMap { it.config.getOrNull(SemanticsProperties.Text).orEmpty() }
                "Expected $title after Back, dismissals = $closed, visible labels = $labels"
            }
            assertNull(comments.find("Закрыть"))
            assertNull(comments.find("Назад"))
        }

        try {
            with(comments) {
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
                checkActionFocus(::requireLevel)
                click("Удалить")
                assertNull(find("Секрет"))
                click("Отмена")
                requireLevel("Комментарии")
                click("Старые")
                click("Ответы · 1")
                requireLevel("Ветка комментариев")
                // The thread recentres as replies arrive. Wait for the final bounds before clicking its root.
                await("Ответ")
                settle()
                click("Удалить")
                assertNull(find("Секрет"))
                requireLevel("Удалить комментарий?")
                checkNotNull(find("Комментарий содержит спойлер"))
                val point = checkNotNull(find("Отмена", action = true)).boundsInWindow.center
                scene.rightClickAt(point)
                settle()
                requireLevel("Ветка комментариев")
                checkNotNull(find("Ответ"))
                escape()
                requireLevel("Комментарии")
                assertEquals(0, closed)
                escape()
                assertEquals(1, closed)
            }
        } finally {
            scene.close()
        }
    }

    private suspend fun DesktopCommentScene.checkActionFocus(requireLevel: (String) -> Unit) {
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
    }

    private fun discussionApi() = offlineCommunityApi { request ->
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
}
