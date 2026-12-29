package me.yummydroid.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import javax.imageio.ImageIO
import kotlin.math.abs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.swing.Swing
import org.jetbrains.skia.EncodedImageFormat
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalComposeUiApi::class)
class DesktopBackdropTest {
    @Test fun cachedGradientsFollowArtworkThemeAndResizes() = runBlocking(Dispatchers.Swing) {
        var viewport by mutableStateOf(DpSize(160.dp, 80.dp))
        var photo by mutableStateOf(Color(0xff70bcf8))
        var bg by mutableStateOf(Color(0xff101116))
        val scene = ImageComposeScene(320, 80, Density(1f), coroutineContext = coroutineContext) {
            val horizontal = Brush.horizontalGradient(listOf(bg.copy(alpha = 0.96f), bg.copy(alpha = 0.18f)))
            val vertical = Brush.verticalGradient(listOf(Color.Transparent, bg))
            val scrim = desktopBackdropScrim(viewport)
            Row {
                val base = Modifier.size(viewport).background(photo)
                Box(base.background(horizontal).background(vertical))
                Box(base.then(scrim(horizontal, vertical)))
            }
        }
        var time = 0L
        fun verify(): Int {
            val png = scene.render(time).use {
                checkNotNull(it.encodeToData(EncodedImageFormat.PNG)).use { data -> ImageIO.read(data.bytes.inputStream()) }
            }
            time += 16_000_000L
            val width = viewport.width.value.toInt()
            val height = viewport.height.value.toInt()
            var maxDelta = 0
            var totalDelta = 0L
            for (y in 0 until height) {
                for (x in 0 until width) {
                    val direct = png.getRGB(x, y)
                    val cached = png.getRGB(x + width, y)
                    // The intermediate bitmap rounds each colour channel to eight bits.
                    for (shift in 0..24 step 8) {
                        val delta = abs(((direct ushr shift) and 255) - ((cached ushr shift) and 255))
                        maxDelta = maxOf(maxDelta, delta)
                        totalDelta += delta
                    }
                }
            }
            val meanDelta = totalDelta.toDouble() / (width * height * 3)
            val summary = "Peak channel difference $maxDelta, average $meanDelta"
            assertTrue(summary, maxDelta <= 3 && meanDelta < 1.0)
            return png.getRGB(2 * width - 2, 1)
        }
        try {
            val before = verify()
            photo = Color(0xffd16418)
            val loaded = verify()
            assertNotEquals(before, loaded)
            bg = Color(0xfff7f8ff)
            assertNotEquals(loaded, verify())
            viewport = DpSize(97.dp, 64.dp)
            verify()
            viewport = DpSize(97.dp, 48.dp)
            verify()
            delay(160)
            verify()
            Unit
        } finally {
            scene.close()
        }
    }
}
