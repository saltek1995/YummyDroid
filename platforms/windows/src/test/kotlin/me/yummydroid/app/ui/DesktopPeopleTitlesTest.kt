package me.yummydroid.app.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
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
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.swing.Swing
import kotlinx.coroutines.withTimeout
import me.yummydroid.app.data.PublicTitleLists
import me.yummydroid.app.ui.theme.YummyDroidTheme

@OptIn(ExperimentalComposeUiApi::class, InternalComposeUiApi::class)
class DesktopPeopleTitlesTest {
    private fun descendants(node: SemanticsNode): List<SemanticsNode> = listOf(node) + node.children.flatMap(::descendants)

    @Test
    fun emptyListsFocusTheirMessageAndReturnToTheProfileOnEscapeOrRightClick() = runBlocking(Dispatchers.Swing) {
        val api = offlineCommunityApi { request ->
            assertNull(request.header("Authorization"))
            assertEquals("/users/8/lists", request.url.encodedPath)
            "[]"
        }
        val library = PeopleLibrary(PublicTitleLists(api, null), onAnime = { error("Unexpected title") })
        val navigation = DesktopPeopleNavigation(null, 8)
        val profile = navigation.page
        val scene = ImageComposeScene(960, 600, Density(1f), coroutineContext = coroutineContext) {
            YummyDroidTheme {
                (navigation.page as? PeopleRoute.Lists)?.let {
                    library.Lists(it, null, navigation) { navigation.back { error("Profile dismissed") } }
                }
            }
        }
        var time = 0L
        fun render() {
            scene.render(time).close()
            time += 100_000_000L
        }
        suspend fun openLists(): SemanticsNode = withTimeout(5_000) {
            navigation.open(PeopleRoute.Lists(8))
            var message: SemanticsNode?
            do {
                render()
                val nodes = scene.semanticsOwners.flatMap { descendants(it.rootSemanticsNode) }
                assertTrue(nodes.none { "Назад" in it.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty() })
                message = nodes.find { node ->
                    node.config.getOrNull(SemanticsProperties.Focused) == true &&
                        node.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == "Списки пока пусты" }
                }
                if (message == null) delay(5)
            } while (message == null)
            checkNotNull(message)
        }
        try {
            openLists()
            scene.sendKeyEvent(KeyEvent(Key.Escape, KeyEventType.KeyDown))
            scene.sendKeyEvent(KeyEvent(Key.Escape, KeyEventType.KeyUp))
            render()
            assertEquals(profile, navigation.page)
            val point = openLists().boundsInWindow.center
            scene.sendPointerEvent(PointerEventType.Press, point, buttons = PointerButtons(isSecondaryPressed = true),
                button = PointerButton.Secondary)
            scene.sendPointerEvent(PointerEventType.Release, point, buttons = PointerButtons(), button = PointerButton.Secondary)
            render()
            assertEquals(profile, navigation.page)
        } finally {
            scene.close()
        }
    }

    @Test
    fun guestCanPageRetryAndReturnToTheSelectedPosterWithoutReloading() = runBlocking(Dispatchers.Swing) {
        val requests = AtomicInteger()
        val api = offlineCommunityApi { request ->
            assertNull(request.header("Authorization"))
            when (request.url.encodedPath) {
                "/users/8/lists" -> "[]"
                "/anime" -> when (requests.incrementAndGet()) {
                    1 -> """[{"anime_id":2,"title":"Второй"},{"anime_id":1,"title":"Первый"}]"""
                    2 -> """[{"anime_id":99,"title":"Чужой"}]"""
                    else -> """[{"anime_id":25,"title":"Последний"}]"""
                }
                else -> error("Unexpected request: ${request.url}")
            }
        }
        val lists = PeopleRoute.Lists(8)
        val page = PeopleRoute.Titles("Смотрю", (1L..25L).toList())
        val navigation = DesktopPeopleNavigation(null, 8).apply { open(lists) }
        val catalog = CatalogNavigation().apply { openUserList(8, page) }
        val entry = checkNotNull(catalog.pageFor(AppScreenKey.Home))
        var selected by mutableStateOf<Long?>(null)
        val scene = ImageComposeScene(960, 600, Density(1f), coroutineContext = coroutineContext) {
            YummyDroidTheme {
                if (selected == null) DesktopUserTitles(api, null, null, checkNotNull(catalog.userList(entry))) {
                    selected = it
                }
            }
        }
        var time = 0L
        fun render() {
            repeat(5) {
                scene.render(time).close()
                time += 100_000_000L
            }
        }
        suspend fun action(label: String, focused: Boolean = false): SemanticsNode = withTimeout(5_000) {
            var result: SemanticsNode?
            do {
                render()
                result = scene.semanticsOwners.flatMap { descendants(it.rootSemanticsNode) }.find { node ->
                    !node.boundsInRoot.isEmpty && SemanticsActions.OnClick in node.config &&
                        (!focused || node.config.getOrNull(SemanticsProperties.Focused) == true) && (
                        node.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == label } ||
                            label in node.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty()
                        )
                }
                if (result == null) delay(5)
            } while (result == null)
            checkNotNull(result)
        }
        suspend fun click(label: String) = assertTrue(action(label).config[SemanticsActions.OnClick].action!!.invoke())
        try {
            val first = action("Первый").boundsInRoot
            val second = action("Второй").boundsInRoot
            assertTrue(scene.semanticsOwners.single().rootSemanticsNode.let(::descendants)
                .none { SemanticsProperties.PaneTitle in it.config })
            assertEquals(first.top, second.top)
            assertTrue(first.right < second.left)
            assertEquals(first.width * 1.5f, first.height, 1f)
            assertEquals(1, requests.get())
            click("Показать ещё")
            action("Повторить")
            assertEquals(first, action("Первый").boundsInRoot)
            click("Повторить")
            click("Последний")
            assertEquals(25L, selected)
            render()
            selected = null
            action("Последний", focused = true)
            assertEquals(3, requests.get())
            assertTrue(scene.semanticsOwners.single().rootSemanticsNode.let(::descendants).none {
                "Назад" in it.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty()
            })
            catalog.close(entry) { error("Unexpected menu") }
            assertTrue(catalog.stack.isEmpty())
            assertEquals(lists, navigation.page)
        } finally {
            scene.close()
        }
    }

    @Test
    fun changingSessionDropsSavedPageAndFocus() {
        val api = offlineCommunityApi { error("No request expected") }
        val page = PeopleRoute.Titles("Смотрю", listOf(1L))
        val previous = page.grid(PublicTitleLists(api, "first"))
        previous.lastOpenedAnime = 1L
        val guest = page.grid(PublicTitleLists(api, null))
        assertNotSame(previous.feed, guest.feed)
        assertNotSame(previous.scroll, guest.scroll)
        assertNull(guest.lastOpenedAnime)
    }
}
