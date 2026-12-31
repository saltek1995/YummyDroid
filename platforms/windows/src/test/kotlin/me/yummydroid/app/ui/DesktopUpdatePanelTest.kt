package me.yummydroid.app.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.swing.Swing
import kotlinx.coroutines.yield
import me.yummydroid.app.data.AppUpdateInfo
import org.junit.Rule
import org.junit.rules.TemporaryFolder

@OptIn(ExperimentalComposeUiApi::class, InternalComposeUiApi::class)
class DesktopUpdatePanelTest {
    @get:Rule val folder = TemporaryFolder()
    private val release = AppUpdateInfo(
        version = "v2.0.4", title = "YummyDroid 2.0.4", body = "", pageUrl = "", publishedAt = "",
        apkUrl = "https://fixture.invalid/YummyDroid-Windows-x64.zip", apkSize = 512,
    )

    @Test
    fun minimumWindowShowsBothActionsAndCloseDismissesTheOffer() = withOffer {
        assertCentered(360, 260)
        click("Закрыть")
        assertNull(state.updates.prompt)
        assertNull(panel())
    }

    @Test
    fun toolbarDoesNotReclaimFocusFromTheUpdateActions() = withOffer {
        focus("Поиск")
        focus("Закрыть")
        press(Key.Tab)
        assertFocused("Скачать и обновить")
        press(Key.Escape)
        assertNull(state.updates.prompt)
        assertNull(panel())
    }

    @Test
    fun maximizeAndSearchRemainInteractiveUntilEscapeDismissesTheOffer() = withOffer {
        click("Развернуть")
        assertCentered(960, 600)
        click("Поиск")
        assertEquals(DesktopPanel.Search, state.panel)
        assertEquals(release, state.updates.prompt)
        assertNull(panel())
        escape()
        assertNull(state.panel)
        assertCentered(960, 600)
        escape()
        assertNull(state.updates.prompt)
        assertNull(panel())
    }

    private fun withOffer(test: suspend Window.() -> Unit) = runBlocking(Dispatchers.Swing) {
        val state = DesktopState(
            this, DesktopCatalog(offlineCommunityApi { "[]" }) { true }, DesktopShelf(folder.newFolder()),
            DesktopPlayback(), DesktopDownloads(this, folder.newFolder()),
            updates = DesktopUpdates(this, version = "2.0.3", online = { true }) { release },
        )
        state.start()
        checkNotNull(state.updates.checkOnStartup(true)).join()
        val maximized = mutableStateOf(false)
        val frame = DesktopFrame(maximize = { maximized.value = true })
        val scene = ImageComposeScene(960, 600, Density(1f), coroutineContext = coroutineContext) {
            Box(Modifier.fillMaxSize()) {
                Box(if (maximized.value) Modifier.fillMaxSize() else Modifier.size(360.dp, 260.dp)) {
                    DesktopContent(state, frame)
                }
            }
        }
        try {
            val window = Window(state, scene)
            window.settle()
            window.test()
        } finally {
            scene.close()
        }
    }

    private class Window(val state: DesktopState, val scene: ImageComposeScene) {
        private var time = 0L

        suspend fun settle() {
            repeat(8) {
                yield()
                time += 100_000_000L
                scene.render(time).close()
            }
        }

        private fun SemanticsNode.descendants(): List<SemanticsNode> = listOf(this) + children.flatMap { it.descendants() }
        private fun nodes() = scene.semanticsOwners.first().rootSemanticsNode.descendants()
        fun panel() = nodes().singleOrNull { it.config.getOrNull(SemanticsProperties.PaneTitle) == "Обновления" }
        private fun button(label: String) = nodes().single { node ->
            SemanticsActions.OnClick in node.config && !node.boundsInWindow.isEmpty &&
                (label in node.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty() ||
                    node.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == label })
        }

        private fun action(label: String) = button(label).boundsInWindow

        suspend fun focus(label: String) {
            assertTrue(button(label).config[SemanticsActions.RequestFocus].action!!.invoke())
            settle()
            assertFocused(label)
        }

        fun assertFocused(label: String) = assertTrue(button(label).config[SemanticsProperties.Focused], label)

        suspend fun click(label: String) {
            val point = action(label).center
            scene.sendPointerEvent(PointerEventType.Press, point)
            scene.sendPointerEvent(PointerEventType.Release, point)
            settle()
        }

        suspend fun escape() = press(Key.Escape)

        suspend fun press(key: Key) {
            scene.sendKeyEvent(KeyEvent(key, KeyEventType.KeyDown))
            scene.sendKeyEvent(KeyEvent(key, KeyEventType.KeyUp))
            settle()
        }

        fun assertCentered(width: Int, height: Int) {
            assertNull(state.dialogs.top)
            val bounds = checkNotNull(panel()).boundsInWindow
            assertEquals(width / 2f, bounds.center.x, 1f)
            assertEquals(height / 2f, bounds.center.y, 1f)
            val close = action("Закрыть")
            val download = action("Скачать и обновить")
            if (width >= 480) assertEquals(close.width, download.width, 1f)
            assertTrue(download.width >= close.width - 1f)
            assertTrue(close.right < download.left)
            assertEquals(close.center.y, download.center.y, 1f)
            assertEquals(bounds.center.x, (close.left + download.right) / 2f, 1f)
            assertTrue(close.width + download.width > bounds.width * .85f)
        }
    }
}
