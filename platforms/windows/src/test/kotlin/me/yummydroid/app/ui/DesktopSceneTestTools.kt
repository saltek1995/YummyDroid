@file:OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class, androidx.compose.ui.InternalComposeUiApi::class)

package me.yummydroid.app.ui

import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.pointer.PointerButton
import androidx.compose.ui.input.pointer.PointerButtons
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import java.io.File
import kotlinx.coroutines.yield
import org.jetbrains.skia.EncodedImageFormat

internal fun SemanticsNode.testSubtree(): Sequence<SemanticsNode> = sequence {
    yield(this@testSubtree)
    for (child in children) yieldAll(child.testSubtree())
}

internal fun ImageComposeScene.testNodes(): List<SemanticsNode> =
    semanticsOwners.flatMap { it.rootSemanticsNode.testSubtree() }

internal fun SemanticsNode.hasTestLabel(label: String): Boolean =
    config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == label } ||
        label in config.getOrNull(SemanticsProperties.ContentDescription).orEmpty()

internal fun ImageComposeScene.sendTestKey(key: Key) {
    sendKeyEvent(KeyEvent(key, KeyEventType.KeyDown))
    sendKeyEvent(KeyEvent(key, KeyEventType.KeyUp))
}

internal fun ImageComposeScene.rightClickAt(point: Offset) {
    sendPointerEvent(PointerEventType.Press, point, buttons = PointerButtons(isSecondaryPressed = true),
        button = PointerButton.Secondary)
    sendPointerEvent(PointerEventType.Release, point, buttons = PointerButtons(), button = PointerButton.Secondary)
}

internal fun ImageComposeScene.saveAuditImage(time: Long, filename: String) {
    val directory = File("build/reports/gui-audit").apply { mkdirs() }
    render(time).use { image ->
        checkNotNull(image.encodeToData(EncodedImageFormat.PNG)).use { png ->
            directory.resolve(filename).writeBytes(png.bytes)
        }
    }
}

internal class DesktopDialogFrames(
    private val scene: ImageComposeScene,
    private val frames: Int,
    private val intervalNanos: Long,
) {
    private var time = 0L

    suspend fun settle() {
        repeat(frames) {
            yield()
            time += intervalNanos
            scene.render(time).close()
        }
    }

    suspend fun press(key: Key) {
        scene.sendTestKey(key)
        settle()
    }
}
