package me.yummydroid.app.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.Density
import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.swing.Swing
import me.yummydroid.app.data.SocialDraft
import me.yummydroid.app.data.SocialDraftKey
import me.yummydroid.app.data.SocialDraftKind
import me.yummydroid.app.data.YummyAnimeApi
import me.yummydroid.app.ui.theme.YummyDroidTheme
import okhttp3.Request
import okio.Buffer
import org.junit.Rule
import org.junit.rules.TemporaryFolder

@OptIn(ExperimentalComposeUiApi::class, InternalComposeUiApi::class)
class DesktopInlineCommentsTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test
    fun inlineListRetriesSortsKeepsDraftAcrossFullDiscussionAndPostsOnceConfirmed() = runBlocking(Dispatchers.Swing) {
        val requests = InlineRequests()
        val key = SocialDraftKey(42, SocialDraftKind.AnimeComment, 7)
        val stored = mutableMapOf(key to SocialDraft("Restored draft"))
        val drafts = SocialDrafts(
            read = { stored[it] },
            save = { target, value -> if (value == null) stored.remove(target) else stored[target] = value },
            clear = { target, sent -> stored.remove(target, sent) },
            scope = this,
        )
        val copies = DesktopSocialCopies(temporary.root, null) { 7L to "Сериал" }
        val screen = InlineScreen()
        val scene = ImageComposeScene(900, 850, Density(1f), coroutineContext = coroutineContext) {
            screen.Content(requests.api, copies, drafts)
        }
        try {
            with(DesktopCommentScene(scene)) {
                checkGuestRetry { screen.discussionOpen = it }
                screen.signedIn = true
                editRestoredDraft()
                screen.child = true
                settle()
                assertNull(find("Комментарии"))
                screen.child = false
                settle()
                await("До правки")
                assertEquals(1, requests.popularReads)
                assertEquals("Финал", field()[SemanticsProperties.EditableText].text)
                screen.discussionOpen = true
                settle()
                screen.discussionOpen = false
                settle()
                await("После правки")
                assertNull(find("До правки"))
                assertEquals("Финал", field()[SemanticsProperties.EditableText].text)
                submitWithRetry()
                drafts.flushAndAwait()
                assertNull(stored[key])
                assertEquals(2, requests.writes)
                assertEquals(2, requests.popularReads)
                assertEquals(4, requests.guestReads)
            }
        } finally {
            scene.close()
        }
    }

    private suspend fun DesktopCommentScene.checkGuestRetry(showDiscussion: (Boolean) -> Unit) {
        settle()
        await("Комментарии")
        await("Войдите в аккаунт, чтобы оставить комментарий")
        assertNull(find("Отправить"))
        await("Повторить")
        assertNull(find("Сохранённые обсуждения"))
        click("Повторить")
        await("Первая серия")
        await("Комментарий удалён")
        assertNull(find("Удалённый текст"))
        await("За пределами превью")
        assertNull(find("Секрет"))
        await("Спойлер скрыт")
        assertNull(find("Все комментарии"))

        // A full discussion opened from title materials may have changed these rows.
        showDiscussion(true)
        settle()
        showDiscussion(false)
        settle()
        await("Повторить")
        await("Первая серия")
        assertNull(find("Секрет"))
        assertNull(find("Пока нет комментариев"))
        click("Повторить")
        await("Вторая серия")
        assertNull(find("Первая серия"))
        assertNull(find("Повторить"))
    }

    private suspend fun DesktopCommentScene.editRestoredDraft() {
        settle()
        await("Пока нет комментариев")
        assertEquals("Restored draft", field()[SemanticsProperties.EditableText].text)
        click("Популярные")
        await("До правки")
        assertTrue(checkNotNull(field()[SemanticsActions.SetText].action)(AnnotatedString("Финал")))
        settle()
        click("Отметить как спойлер")
    }

    private suspend fun DesktopCommentScene.submitWithRetry() {
        click("Отправить")
        await("Не удалось отправить комментарий")
        assertEquals("Финал", field()[SemanticsProperties.EditableText].text)
        click("Отправить")
        await("Комментарий отправлен")
        await("Лена")
        assertEquals("", field()[SemanticsProperties.EditableText].text)
    }

    private class InlineScreen {
        var signedIn by mutableStateOf(false)
        var discussionOpen by mutableStateOf(false)
        var child by mutableStateOf(false)

        @Composable
        fun Content(api: YummyAnimeApi, copies: DesktopSocialCopies, drafts: SocialDrafts) {
            YummyDroidTheme {
                CompositionLocalProvider(
                    LocalSocialCopies provides copies.takeUnless { signedIn },
                    LocalSocialDrafts provides drafts,
                    LocalDesktopPoster provides { _: String -> null },
                ) {
                    ClientRoot(
                        layers = rememberClientLayers(
                            me.yummydroid.app.ContentContext(), rootTestPath(if (child) 8 else 7), Unit,
                        ) {},
                        navigation = androidx.compose.runtime.remember { CatalogNavigation() },
                        dialogs = ClientDialogs(null, null, false), answerHistory = { _, _ -> },
                        home = { _, _ -> }, catalog = { _, _, _ -> }, player = { _, _ -> }, panels = {},
                        details = { layer, _ ->
                            if (layer.key == AppScreenKey.Details(7)) {
                                DesktopInlineComments(
                                    api, 7, 0, if (signedIn) "session" else null,
                                    if (signedIn) 42 else null, discussionOpen,
                                )
                            }
                        },
                    )
                }
            }
        }
    }

    private class InlineRequests {
        var guestReads = 0
        var popularReads = 0
        var writes = 0
        val api = offlineCommunityApi { request ->
            assertEquals("/comments/anime/7", request.url.encodedPath)
            if (request.header("Authorization") == null) guestResponse(request) else memberResponse(request)
        }

        private fun guestResponse(request: Request): String {
            assertEquals("GET", request.method)
            assertEquals("0", request.url.queryParameter("skip"))
            return when (++guestReads) {
                1, 3 -> throw IOException("offline")
                2 -> """{"comments":[{"id":1,"name":"Ира","text":"Первая серия"},
                    {"id":2,"text":"[spoiler]Секрет[/spoiler]"},{"id":3,"deleted_at":1,"text":"Удалённый текст"},
                    {"id":4,"text":"За пределами превью"}]}"""
                else -> """{"comments":[{"id":7,"text":"Вторая серия"}]}"""
            }
        }

        private fun memberResponse(request: Request): String {
            assertEquals("Bearer session", request.header("Authorization"))
            return when {
                request.method == "POST" -> {
                    val payload = Buffer().also { checkNotNull(request.body).writeTo(it) }.readUtf8()
                    assertEquals("""{"text":"[spoiler]Финал[/spoiler]"}""", payload)
                    if (++writes == 1) throw IOException("offline")
                    "true" // A confirmed post can omit the created row. The next GET must supply it.
                }
                request.url.queryParameter("sort") == "nice" -> {
                    val text = if (++popularReads == 1) "До правки" else "После правки"
                    """{"comments":[{"id":5,"text":"$text"}]}"""
                }
                else -> {
                    assertEquals("new", request.url.queryParameter("sort"))
                    if (writes == 0) """{"comments":[]}"""
                    else """{"comments":[{"id":6,"name":"Лена","text":"[spoiler]Финал[/spoiler]"}]}"""
                }
            }
        }
    }
}
