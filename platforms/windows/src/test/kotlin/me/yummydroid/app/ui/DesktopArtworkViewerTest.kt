package me.yummydroid.app.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.unit.Density
import java.awt.Color
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.swing.Swing
import me.yummydroid.app.ui.theme.YummyDroidTheme
import org.jetbrains.skia.EncodedImageFormat

@OptIn(ExperimentalComposeUiApi::class, InternalComposeUiApi::class)
class DesktopArtworkViewerTest {
    @Test
    fun fullSizeContentFitsBothAxesAndEscapeClosesOnlyTheViewer() = runBlocking(Dispatchers.Swing) {
        fun picture(w: Int, h: Int, color: Color) = BufferedImage(w, h, BufferedImage.TYPE_INT_RGB).apply {
            createGraphics().also { it.color = color; it.fillRect(0, 0, w, h); it.dispose() }
        }.toComposeImageBitmap()
        val pictures = mapOf("wide" to picture(200, 100, Color.BLUE), "tall" to picture(100, 200, Color.RED))
        var open by mutableStateOf(true)
        var dismissals = 0
        val scene = ImageComposeScene(800, 400, Density(1f), coroutineContext = coroutineContext) {
            CompositionLocalProvider(
                LocalDesktopPoster provides { pictures[it] },
                LocalClientInput provides ClientInput(mouse = true),
            ) {
                YummyDroidTheme {
                    if (open) DesktopTitleArtwork(listOf("wide", "tall"), 0, { open = false; dismissals++ })
                }
            }
        }
        try {
            var time = 0L
            fun settle() {
                repeat(12) {
                    scene.render(time).close()
                    time += 100_000_000L
                }
            }
            fun frame(name: String): BufferedImage {
                settle()
                val output = File("build/reports/gui-audit").apply { mkdirs() }
                return scene.render(time).use { image ->
                    checkNotNull(image.encodeToData(EncodedImageFormat.PNG)).use { png ->
                        File(output, "$name.png").writeBytes(png.bytes)
                        ImageIO.read(png.bytes.inputStream())
                    }
                }
            }
            fun press(key: Key) {
                scene.sendKeyEvent(KeyEvent(key, KeyEventType.KeyDown))
                scene.sendKeyEvent(KeyEvent(key, KeyEventType.KeyUp))
            }
            val wide = frame("viewer-wide")
            assertEquals(Color.BLUE.rgb, wide.getRGB(0, 0))
            assertEquals(Color.BLUE.rgb, wide.getRGB(799, 399))
            press(Key.DirectionRight)
            val tall = frame("viewer-tall")
            assertEquals(Color.RED.rgb, tall.getRGB(400, 0))
            assertEquals(Color.RED.rgb, tall.getRGB(400, 399))
            assertEquals(Color.BLACK.rgb, tall.getRGB(290, 200))
            assertEquals(Color.RED.rgb, tall.getRGB(310, 200))
            press(Key.Escape)
            settle()
            assertEquals(1, dismissals)
        } finally {
            scene.close()
        }
    }
}
