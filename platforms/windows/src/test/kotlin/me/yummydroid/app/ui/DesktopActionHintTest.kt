package me.yummydroid.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.key.*
import androidx.compose.ui.input.pointer.*
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import kotlin.test.*
import kotlinx.coroutines.*
import kotlinx.coroutines.swing.Swing
import org.jetbrains.skia.Bitmap

@OptIn(ExperimentalComposeUiApi::class, androidx.compose.ui.InternalComposeUiApi::class)
class DesktopActionHintTest {
    @Test
    fun hoverAndKeyboardShowAHintWithoutTakingFocusOrChangingTheButton() = runBlocking(Dispatchers.Swing) {
        val focus = FocusRequester()
        var clicks = 0
        val scene = ImageComposeScene(280, 160, Density(1f), coroutineContext = coroutineContext) {
            ClientInputProvider {
                Box(Modifier.fillMaxSize().background(Color.Black).observeNavigationInput()) {
                    PlaybackIcon(Icons.Default.PlayArrow, "Start playback",
                        modifier = Modifier.size(48.dp).focusRequester(focus)) { clicks++ }
                }
            }
        }
        var time = 0L
        suspend fun hintShown(): Boolean {
            repeat(6) { yield(); scene.render(time).close(); time += 16_000_000L }
            return scene.render(time).use { image ->
                Bitmap.makeFromImage(image).use { pixels ->
                    (54 until 100).any { y -> pixels.getColor(38, y) != Color.Black.toArgb() }
                }
            }
        }
        fun key(key: Key) {
            scene.sendKeyEvent(KeyEvent(key, KeyEventType.KeyDown))
            scene.sendKeyEvent(KeyEvent(key, KeyEventType.KeyUp))
        }
        try {
            scene.render(0).close()
            focus.requestFocus()
            assertFalse(hintShown())
            scene.sendPointerEvent(PointerEventType.Move, Offset(24f, 20f))
            assertFalse(hintShown(), "A passing pointer should not flash a hint")
            delay(460)
            assertTrue(hintShown(), "No hint below the hovered player button")
            scene.sendPointerEvent(PointerEventType.Move, Offset(200f, 130f))
            assertFalse(hintShown(), "The pointer has left the button")
            key(Key.DirectionRight)
            hintShown()
            delay(460)
            assertTrue(hintShown(), "The keyboard target should have a hint")
            key(Key.Enter)
            hintShown()
            assertEquals(1, clicks)
        } finally {
            scene.close()
        }
    }
}
