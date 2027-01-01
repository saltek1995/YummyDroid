package me.yummydroid.app.ui

import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull

@OptIn(ExperimentalComposeUiApi::class, InternalComposeUiApi::class)
internal class DesktopCommentScene(private val scene: ImageComposeScene) {
    private var time = 0L

    fun settle() {
        repeat(4) {
            scene.render(time).close()
            time += 200_000_000L
        }
    }

    private fun visibleNodes() = scene.testNodes().filterNot { it.boundsInRoot.isEmpty }

    fun field() = visibleNodes().single { SemanticsActions.SetText in it.config }.config

    fun find(text: String, action: Boolean = false) = visibleNodes().firstOrNull { node ->
        node.hasTestLabel(text) && (!action ||
            SemanticsActions.OnClick in node.config && SemanticsProperties.Disabled !in node.config)
    }

    suspend fun await(text: String, action: Boolean = false) {
        withTimeoutOrNull(5_000) {
            while (find(text, action) == null) {
                delay(5)
                settle()
            }
        } ?: error("Missing comment control or text: $text")
    }

    suspend fun click(text: String) {
        await(text, action = true)
        val point = checkNotNull(find(text, action = true)).boundsInWindow.center
        scene.sendPointerEvent(PointerEventType.Press, point)
        scene.sendPointerEvent(PointerEventType.Release, point)
        settle()
    }

    fun escape() {
        scene.sendTestKey(Key.Escape)
        settle()
    }
}
