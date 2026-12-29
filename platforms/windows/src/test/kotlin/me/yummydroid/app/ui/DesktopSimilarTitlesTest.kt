package me.yummydroid.app.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.CoroutineContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.swing.Swing
import kotlinx.coroutines.withTimeout
import me.yummydroid.app.data.AnimeDetails
import me.yummydroid.app.data.RelatedAnime
import me.yummydroid.app.data.YummyAnimeApi
import me.yummydroid.app.ui.theme.YummyDroidTheme
import okhttp3.Request

@OptIn(ExperimentalComposeUiApi::class, InternalComposeUiApi::class)
class DesktopSimilarTitlesTest {
    @Test
    fun keyboardScrollsToAnotherTitleAndOpensItsId() = withTitles({ request ->
        assertEquals("/anime/7/recommendations", request.url.encodedPath)
        assertEquals("true", request.url.queryParameter("from_ai"))
        assertNull(request.header("Authorization"))
        """[{"anime_id":7,"title":"Исходное аниме"},{"anime_id":0,"title":"Без номера"},
            {"anime_id":12,"title":"Первый"},{"anime_id":12,"title":"Дубль"},
            {"anime_id":13,"title":"Второй"},{"anime_id":14,"title":"Третий"},
            {"anime_id":15,"title":"Четвёртый"}]"""
    }) {
        val first = awaitText("Первый")
        assertTrue(SemanticsProperties.Heading in awaitText("Похожие").config)
        assertNull(find("Исходное аниме"))
        assertNull(find("Без номера"))
        assertNull(find("Дубль"))
        assertNull(find("Четвёртый"))
        assertTrue(first.config[SemanticsActions.RequestFocus].action!!.invoke())
        settle()
        repeat(3) { press(Key.DirectionRight) }
        assertTrue(awaitText("Четвёртый").config[SemanticsProperties.Focused])
        press(Key.Enter)
        assertEquals(15L, opened)
    }

    @Test
    fun returningOfflineRetainsSimilarRowsAndFocusButLaterSiblingsLoadTheirOwnData() {
        val reads = AtomicInteger()
        withTitles({ request ->
            reads.incrementAndGet()
            when (request.url.encodedPath) {
                "/anime/7/recommendations" -> """[{"anime_id":12,"title":"Первый"},{"anime_id":13,"title":"Второй"}]"""
                "/anime/13/recommendations" -> """[{"anime_id":21,"title":"Дочерняя подборка"}]"""
                "/anime/12/recommendations" -> """[{"anime_id":22,"title":"Другая подборка"}]"""
                else -> throw IOException("offline")
            }
        }) {
            val parent = info
            assertTrue(awaitText("Второй").config[SemanticsActions.OnClick].action!!.invoke())
            info = info.copy(id = opened)
            awaitText("Дочерняя подборка")
            info = parent
            awaitText("Второй")
            settle()
            assertTrue(awaitText("Второй").config[SemanticsProperties.Focused])
            assertEquals(2, reads.get())
            info = info.copy(id = 12)
            awaitText("Другая подборка")
            assertNull(find("Дочерняя подборка"))
            assertEquals(3, reads.get())
        }
    }

    @Test
    fun returningToTheReleaseOrderRestoresItsExpansionAndTheOpenedLink() = withTitles({ "[]" }) {
        val parent = info.copy(relatedAnime = listOf(
            RelatedAnime(7, "Первая часть", "", 2025, null, "TV", "", "", true),
            RelatedAnime(13, "Продолжение", "", 2026, null, "TV", "", "", false),
        ))
        info = parent
        assertTrue(awaitText("Порядок выхода аниме").config[SemanticsActions.OnClick].action!!.invoke())
        assertTrue(awaitText("Первая часть").config[SemanticsActions.OnClick].action!!.invoke())
        assertEquals(0L, opened)
        assertTrue(awaitText("Продолжение").config[SemanticsActions.OnClick].action!!.invoke())
        assertEquals(13L, opened)
        info = info.copy(id = opened, relatedAnime = emptyList())
        awaitText("Похожих аниме пока нет")
        assertNull(find("Продолжение"))
        info = parent
        assertTrue(awaitText("Продолжение").config[SemanticsProperties.Focused])
    }

    @Test
    fun retryAndChangingTitleOrAccountLoadIndependentResults() {
        val attempts = AtomicInteger()
        withTitles({ request ->
            when (request.url.encodedPath) {
                "/anime/7/recommendations" -> when (attempts.incrementAndGet()) {
                    1 -> throw IOException("offline")
                    2 -> "[]"
                    else -> """[{"anime_id":21,"title":"Первый ответ"}]"""
                }
                "/anime/8/recommendations" -> """[{"anime_id":25,"title":"Другой ответ"}]"""
                else -> throw AssertionError("Unexpected path")
            }
        }) {
            awaitText("Не удалось загрузить похожие аниме")
            assertTrue(awaitText("Повторить").config[SemanticsActions.OnClick].action!!.invoke())
            awaitText("Похожих аниме пока нет")
            assertNull(find("Повторить"))
            token = null
            awaitText("Первый ответ")
            info = info.copy(rating = 9.0)
            settle()
            assertEquals(3, attempts.get())
            info = info.copy(id = 8)
            awaitText("Другой ответ")
            assertNull(find("Первый ответ"))
        }
    }

    private fun withTitles(reply: (Request) -> String, test: suspend Titles.() -> Unit) = runBlocking(Dispatchers.Swing) {
        val seed = offlineCommunityApi { """{"anime_id":7,"title":"Исходное аниме"}""" }.getAnime(7)
        val titles = Titles(seed, offlineCommunityApi(reply), coroutineContext)
        try {
            titles.test()
        } finally {
            titles.scene.close()
        }
    }

    private class Titles(seed: AnimeDetails, api: YummyAnimeApi, context: CoroutineContext) {
        var info by mutableStateOf(seed)
        var token by mutableStateOf<String?>("session")
        var opened = 0L
        val scene = ImageComposeScene(440, 400, Density(1f), coroutineContext = context) {
            YummyDroidTheme {
                key(token) {
                    ClientRoot(
                        layers = rememberClientLayers(
                            me.yummydroid.app.ContentContext(), rootTestPath(info.id), info,
                        ) { seed },
                        navigation = androidx.compose.runtime.remember { CatalogNavigation() },
                        dialogs = ClientDialogs(null, null, false), answerHistory = { _, _ -> },
                        home = { _, _ -> }, catalog = { _, _, _ -> }, player = { _, _ -> }, panels = {},
                        details = { layer, _ ->
                            val info = layer.state
                            Column(Modifier.desktopDirections()) {
                                var expanded by rememberSaveable { mutableStateOf(false) }
                                val links = rememberTitleLinks { opened = it }
                                TitleSections(
                                    details = info,
                                    order = defaultDetailsSectionOrder,
                                    windowWidth = 440.dp,
                                    relatedExpanded = expanded,
                                    onRelatedExpandedChange = { expanded = it },
                                    onOpenAnime = { id, _ -> links.open(id) },
                                    relatedFocus = RelatedTitlesFocus { index, _ ->
                                        Modifier.navigationEntryFocus(links.returning == info.relatedAnime[index].id)
                                    },
                                    screenshots = {},
                                    similar = { DesktopSimilarTitles(api, info, token) { opened = it } },
                                    comments = {},
                                )
                            }
                        },
                    )
                }
            }
        }
        private var time = 0L

        fun settle() {
            repeat(5) {
                scene.render(time).close()
                time += 200_000_000L
            }
        }

        fun press(key: Key) {
            scene.sendKeyEvent(KeyEvent(key, KeyEventType.KeyDown))
            scene.sendKeyEvent(KeyEvent(key, KeyEventType.KeyUp))
            settle()
        }

        fun find(text: String): SemanticsNode? {
            fun nodes(node: SemanticsNode): List<SemanticsNode> = listOf(node) + node.children.flatMap(::nodes)
            return scene.semanticsOwners.flatMap { nodes(it.rootSemanticsNode) }.firstOrNull { node ->
                !node.boundsInRoot.isEmpty && node.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == text }
            }
        }

        suspend fun awaitText(text: String): SemanticsNode = withTimeout(5_000) {
            var node: SemanticsNode?
            do {
                settle()
                node = find(text)
                if (node == null) delay(5)
            } while (node == null)
            checkNotNull(node)
        }
    }
}
