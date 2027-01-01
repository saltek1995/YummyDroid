package me.yummydroid.app.ui

import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.unit.Density
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.swing.Swing
import me.yummydroid.app.data.DEFAULT_SITE_BASE_URL
import me.yummydroid.app.ui.theme.YummyDroidTheme

@OptIn(ExperimentalComposeUiApi::class, InternalComposeUiApi::class)
class DesktopReportInteractionTest {
    @Test
    fun rejectedReportOffersTheCorrectTitleAndBackRestoresTheMenuThenTheComment() {
        var claims = 0
        val urls = mutableListOf<String>()
        interact(viewer = 42, onReport = { claims++ }, openUrl = {
            urls.add(it)
            error("No browser")
        }) {
            click("Действия с комментарием")
            click("Пожаловаться на комментарий")
            await("Отправить модераторам жалобу на комментарий пользователя Ира?")
            click("Отмена")
            assertEquals(0, claims)
            click("Пожаловаться на комментарий")
            click("Отправить жалобу")
            await("Открыть аниме на сайте", action = true)
            assertEquals(1, claims)
            assertTrue(urls.isEmpty())
            assertNull(find("Отправить жалобу"))
            click("Открыть аниме на сайте")
            await("Не удалось открыть сайт")
            assertEquals(listOf("${DEFAULT_SITE_BASE_URL}catalog/item/31"), urls)
            escape()
            assertFocused("Пожаловаться на комментарий")
            escape()
            assertFocused("Действия с комментарием")
            assertEquals(1, claims)
        }
    }

    @Test
    fun guestCanInspectVotesWithoutBeingOfferedHistoryOrReporting() {
        interact(viewer = null) {
            click("Действия с комментарием")
            await("Кто голосовал", action = true)
            assertNull(find("История изменений"))
            assertNull(find("Пожаловаться на комментарий"))
            escape()
            assertFocused("Действия с комментарием")
        }
    }

    private fun discussion(viewer: Long?, onReport: () -> Unit): AnimeDiscussionState {
        val api = offlineCommunityApi { request ->
            when ("${request.method} ${request.url.encodedPath}") {
                "GET /comments/anime/31" -> """{"comments":[{"id":4,"user_id":8,"name":"Ира","text":"Текст"}]}"""
                "PUT /comments/4/claim" -> {
                    onReport()
                    "false"
                }
                else -> throw AssertionError(request.url.encodedPath)
            }
        }
        return AnimeDiscussionState(api, 31, viewer?.let { "session" }, viewer)
    }

    private fun DesktopCommentScene.assertFocused(label: String) {
        settle()
        assertTrue(checkNotNull(find(label, action = true)).config[SemanticsProperties.Focused], label)
    }

    private fun interact(
        viewer: Long?,
        onReport: () -> Unit = { error("Unexpected report") },
        openUrl: (String) -> Unit = { error("Unexpected link") },
        check: suspend DesktopCommentScene.() -> Unit,
    ) =
        runBlocking(Dispatchers.Swing) {
            val discussion = discussion(viewer, onReport)
            val scene = ImageComposeScene(960, 600, Density(1f), coroutineContext = coroutineContext) {
                YummyDroidTheme {
                    CommentScreen(
                        discussion, rememberCommentSession(), {}, { error("Unexpected dismissal") },
                        voteState = { comment, _ -> comment }, openUrl = openUrl,
                    )
                }
            }
            try {
                with(DesktopCommentScene(scene)) {
                    settle()
                    check()
                }
            } finally {
                scene.close()
            }
        }
}
