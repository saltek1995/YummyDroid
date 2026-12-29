package me.yummydroid.app.ui

import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.swing.Swing
import me.yummydroid.app.data.ContentLanguage
import me.yummydroid.app.ui.theme.YummyDroidTheme

@OptIn(ExperimentalComposeUiApi::class, InternalComposeUiApi::class)
class DesktopReadingImageTest {
    @Test
    fun localIllustrationAndViewerRetryIndependentlyAndChangingUrlClosesTheViewer() = runBlocking(Dispatchers.Swing) {
        val requests = mutableListOf<String>()
        val picture = ImageBitmap(20, 10)
        val local: (String) -> ImageBitmap? = { url ->
            requests += url
            // Fail the first inline decode and the first full-size decode.
            if (requests.size == 1 || requests.size == 3) null else picture
        }
        var url by mutableStateOf("first")
        val scene = ImageComposeScene(800, 450, Density(1f), coroutineContext = coroutineContext) {
            CompositionLocalProvider(
                LocalDesktopPoster provides local,
                LocalUiLanguage provides ContentLanguage.English,
                LocalClientInput provides ClientInput(mouse = true),
            ) {
                YummyDroidTheme {
                    ReadingImage(url, "Panel 1".takeIf { url == "first" }, Modifier.size(400.dp, 225.dp))
                }
            }
        }
        var time = 0L
        fun settle() {
            repeat(8) {
                scene.render(time).close()
                time += 100_000_000L
            }
        }
        fun nodes() = scene.semanticsOwners.last().rootSemanticsNode.descendants().filterNot { it.boundsInRoot.isEmpty }
        fun viewer() = nodes().any { it.config.getOrNull(SemanticsProperties.PaneTitle) == "Panel 1" }
        fun action(label: String) = nodes().single { node ->
            SemanticsActions.OnClick in node.config && (
                label in node.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty() ||
                    node.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == label }
                )
        }
        fun click(label: String) {
            assertTrue(action(label).config[SemanticsActions.OnClick].action!!.invoke())
            settle()
        }
        try {
            settle()
            assertTrue(nodes().any { node ->
                node.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == "Could not load the image" }
            })
            assertEquals(1, nodes().count { SemanticsActions.OnClick in it.config })
            click("Retry")
            assertEquals(false, viewer())
            assertTrue(action("Panel 1").config[SemanticsActions.RequestFocus].action!!.invoke())
            click("Panel 1")
            assertTrue(viewer())
            click("Retry")
            assertTrue(viewer())
            scene.sendKeyEvent(KeyEvent(Key.Escape, KeyEventType.KeyDown))
            scene.sendKeyEvent(KeyEvent(Key.Escape, KeyEventType.KeyUp))
            settle()
            assertEquals(false, viewer())
            assertEquals(listOf("first", "first", "first", "first"), requests)
            click("Panel 1")
            assertTrue(viewer())
            url = "second"
            settle()
            assertEquals(false, viewer())
            action("Illustration")
            assertEquals(listOf("first", "first", "first", "first", "first", "second"), requests)
        } finally {
            scene.close()
        }
    }

    private fun SemanticsNode.descendants(): Sequence<SemanticsNode> = sequence {
        yield(this@descendants)
        for (child in children) yieldAll(child.descendants())
    }
}
