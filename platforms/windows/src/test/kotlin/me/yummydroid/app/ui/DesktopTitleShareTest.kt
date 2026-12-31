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
class DesktopTitleShareTest {
    @Test
    fun largeTextScrollsToTheLinkWithoutMovingTheCodeOrHidingClipboardErrors() = runBlocking(Dispatchers.Swing) {
        val url = "https://ru.yummyani.me/catalog/item/3"
        val attempts = mutableListOf<String>()
        val scene = ImageComposeScene(360, 260, Density(1f, 1.8f), coroutineContext = coroutineContext) {
            YummyDroidTheme {
                DesktopTitleShare(3, "Тихий город ".repeat(8), onDismiss = { error("Unexpected dismissal") }) {
                    attempts += it
                    if (attempts.size == 1) error("Clipboard busy")
                }
            }
        }
        try {
            var time = 0L
            suspend fun settle() {
                repeat(12) {
                    yield()
                    time += 50_000_000L
                    scene.render(time).close()
                }
            }
            suspend fun press(key: Key) {
                scene.sendKeyEvent(KeyEvent(key, KeyEventType.KeyDown))
                scene.sendKeyEvent(KeyEvent(key, KeyEventType.KeyUp))
                settle()
            }
            fun nodes() = scene.semanticsOwners.flatMap { it.rootSemanticsNode.descendants() }
            fun text(label: String) = nodes().first { node ->
                node.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == label }
            }
            fun copy() = text("Скопировать ссылку")
            fun code() = nodes().single {
                "QR-код со ссылкой на аниме" in it.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty()
            }.boundsInWindow

            settle()
            val qr = code()
            assertTrue(qr.width > 0f)
            assertEquals(qr.width, qr.height, 1f)
            assertEquals(copy().size.height.toFloat(), copy().boundsInWindow.height, 1f)
            val scroll = nodes().single { SemanticsProperties.VerticalScrollAxisRange in it.config }
                .config[SemanticsProperties.VerticalScrollAxisRange]
            assertTrue(scroll.maxValue() > 0f)
            press(Key.DirectionUp)
            repeat(12) { if (scroll.value() < scroll.maxValue()) press(Key.PageDown) }
            assertEquals(scroll.maxValue(), scroll.value(), 1f)
            assertTrue(!text(url).boundsInWindow.isEmpty)
            assertEquals(qr, code())
            press(Key.DirectionDown)
            assertEquals(true, copy().config.getOrNull(SemanticsProperties.Focused))
            assertTrue(copy().config[SemanticsActions.OnClick].action!!.invoke())
            settle()
            assertTrue(!text("Буфер обмена недоступен. Попробуйте ещё раз.").boundsInWindow.isEmpty)
            assertTrue(copy().config[SemanticsActions.OnClick].action!!.invoke())
            settle()
            assertTrue(!text("Ссылка скопирована").boundsInWindow.isEmpty)
            assertEquals(listOf(url, url), attempts)
        } finally {
            scene.close()
        }
    }

    private fun SemanticsNode.descendants(): List<SemanticsNode> = listOf(this) + children.flatMap { it.descendants() }
}
