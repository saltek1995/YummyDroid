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
import androidx.compose.ui.unit.Density
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.swing.Swing
import kotlinx.coroutines.yield
import me.yummydroid.app.ui.theme.YummyDroidTheme

@OptIn(ExperimentalComposeUiApi::class, InternalComposeUiApi::class)
class DesktopSearchDialogTest {
    @Test
    fun minimumWindowScrollsFromActionsThroughAllRecentQueriesAndBack() = runBlocking(Dispatchers.Swing) {
        val history = (1..6).map { "Запрос $it" }
        var dismissals = 0
        val scene = ImageComposeScene(360, 260, Density(1f, 1.8f), coroutineContext = coroutineContext) {
            YummyDroidTheme {
                DesktopSearch(
                    query = "Аниме", searchHistory = history,
                    onApply = { error("Unexpected submission") }, onDismiss = { dismissals++ },
                )
            }
        }
        try {
            var time = 0L
            suspend fun settle() {
                repeat(24) {
                    yield()
                    time += 32_000_000L
                    scene.render(time).close()
                }
            }
            suspend fun press(key: Key) {
                scene.sendKeyEvent(KeyEvent(key, KeyEventType.KeyDown))
                scene.sendKeyEvent(KeyEvent(key, KeyEventType.KeyUp))
                settle()
            }
            fun nodes() = scene.semanticsOwners.flatMap { it.rootSemanticsNode.descendants() }
            fun action(label: String) = nodes().single { node ->
                SemanticsActions.OnClick in node.config &&
                    node.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == label }
            }
            fun assertInView(node: SemanticsNode) {
                assertTrue(node.size.height >= 48)
                assertEquals(node.size.height.toFloat(), node.boundsInRoot.height, 1f)
            }

            settle()
            val viewport = nodes().single { SemanticsProperties.VerticalScrollAxisRange in it.config }
            val scroll = viewport.config[SemanticsProperties.VerticalScrollAxisRange]
            assertTrue(scroll.maxValue() > 0f)
            assertEquals(action("Отмена").size.width.toFloat(), action("Найти").size.width.toFloat(), 1f)
            assertTrue(action(history.first()).config[SemanticsActions.RequestFocus].action!!.invoke())
            settle()
            repeat(history.lastIndex) { press(Key.DirectionDown) }
            val last = action(history.last())
            assertEquals(true, last.config.getOrNull(SemanticsProperties.Focused))
            assertInView(last)
            assertTrue(scroll.value() > 0f)
            press(Key.DirectionRight)
            val remove = nodes().single { it.config.getOrNull(SemanticsProperties.Focused) == true }
            assertTrue(remove.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty()
                .any { history.last() in it })
            assertInView(remove)
            press(Key.DirectionLeft)
            repeat(history.size) { press(Key.DirectionUp) }
            val button = listOf(action("Отмена"), action("Найти")).single {
                it.config.getOrNull(SemanticsProperties.Focused) == true
            }
            assertInView(button)
            press(Key.Escape)
            assertEquals(1, dismissals)
        } finally {
            scene.close()
        }
    }

    private fun SemanticsNode.descendants(): List<SemanticsNode> = listOf(this) + children.flatMap { it.descendants() }
}
