package me.yummydroid.app.ui

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.Density
import java.io.File
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.delay
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.swing.Swing
import kotlinx.coroutines.withTimeout
import me.yummydroid.app.player.VideoInput
import me.yummydroid.app.player.VideoPhase
import org.junit.Assume.assumeTrue
import org.jetbrains.skia.EncodedImageFormat

/** Optional native integration. Use a silent local test pattern at least six seconds long. */
class WindowsVlcDecodeTest {
    @Test fun pausedAtZeroPresentsAPictureWithoutStartingTheClock() {
        val path = System.getenv("YUMMYDROID_TEST_VLC_VIDEO")
        assumeTrue("Set YUMMYDROID_TEST_VLC_VIDEO for native playback", !path.isNullOrBlank())
        WindowsVlcEngine(VideoInput(requireNotNull(path))).use { engine ->
            runBlocking {
                engine.pause()
                withTimeout(5_000) {
                    while (engine.state.value.phase != VideoPhase.Paused || !engine.frames.displayed) delay(25)
                }
                delay(400)
                assertEquals(VideoPhase.Paused, engine.state.value.phase)
                assertTrue(engine.state.value.positionMs < 100)
                assertEquals(100, engine.state.value.volume)
            }
        }
    }

    @OptIn(ExperimentalComposeUiApi::class)
    @Test fun playingFromStartAndResumeDrawsThePatternBeforeAnySeek() {
        val path = System.getenv("YUMMYDROID_TEST_VLC_VIDEO")
        assumeTrue("Set YUMMYDROID_TEST_VLC_VIDEO for native playback", !path.isNullOrBlank())
        runBlocking(Dispatchers.Swing) {
            for (position in listOf(0L, 1_250L)) {
                WindowsVlcEngine(VideoInput(requireNotNull(path), startMs = position)).use { engine ->
                    val scene = ImageComposeScene(160, 90, Density(1f), coroutineContext = coroutineContext) {
                        WindowsVlcSurface(engine, Modifier.fillMaxSize().graphicsLayer {})
                    }
                    try {
                        scene.render(0L).close()
                        engine.play()
                        withTimeout(8_000) {
                            while (engine.state.value.phase != VideoPhase.Playing || !engine.frames.displayed) {
                                assertFalse(engine.state.value.phase == VideoPhase.Failed)
                                delay(25)
                            }
                            var time = 0L
                            do {
                                delay(16)
                                time += 16_000_000L
                                val pixels = scene.render(time).use { image ->
                                    checkNotNull(image.encodeToData(EncodedImageFormat.PNG)).use {
                                        ImageIO.read(it.bytes.inputStream())
                                    }
                                }
                                val visible = (0 until 90 step 5).any { y ->
                                    (0 until 160 step 5).any { x -> pixels.getRGB(x, y) and 0xffffff != 0 }
                                }
                            } while (!visible)
                        }
                    } finally {
                        scene.close()
                    }
                }
            }
        }
    }

    @Test fun rendersPausesSeeksAndEnds() {
        val path = System.getenv("YUMMYDROID_TEST_VLC_VIDEO")
        assumeTrue("Set YUMMYDROID_TEST_VLC_VIDEO for native playback", !path.isNullOrBlank())
        val clip = File(requireNotNull(path))
        require(clip.isFile)
        WindowsVlcEngine(VideoInput(clip.absolutePath, startMs = 1_000L)).use { engine ->
            runBlocking {
                suspend fun await(phase: VideoPhase, condition: () -> Boolean = { true }) {
                    val reached = kotlinx.coroutines.withTimeoutOrNull(12_000) {
                        while (engine.state.value.phase != phase || !condition()) {
                            assertFalse(engine.frames.failed, "Video output error")
                            assertFalse(engine.state.value.phase == VideoPhase.Failed, "LibVLC playback error")
                            delay(25)
                        }
                        true
                    }
                    assertTrue(reached == true, "Waiting for $phase. Got ${engine.state.value}, displayed=${engine.frames.displayed}")
                }
                engine.pause()
                await(VideoPhase.Paused) { engine.frames.displayed && engine.state.value.seekable }
                assertTrue(engine.videoAspect.isCompleted)
                assertTrue(engine.videoAspect.await() > 0.0)
                assertTrue(engine.state.value.positionMs in 950L..1_350L)
                engine.play()
                await(VideoPhase.Playing) { engine.frames.displayed && engine.state.value.seekable }
                for (volume in listOf(35, 0, 80)) {
                    engine.setVolume(volume)
                    await(VideoPhase.Playing) { engine.state.value.volume == volume }
                    delay(250)
                    assertEquals(volume, engine.state.value.volume)
                }
                val subtitle = "1\n00:00:00,000 --> 00:00:05,000\nTest caption\n\n".encodeToByteArray()
                val id = engine.attachSubtitle(subtitle, "srt")
                assertTrue(id >= 0)
                await(VideoPhase.Playing) { engine.state.value.subtitleTracks.any { it.id == id } }
                engine.setSubtitleDelay(-250)
                engine.setSubtitle(-1)
                await(VideoPhase.Playing) { engine.state.value.subtitleId == -1 }
                assertEquals(id, engine.attachSubtitle(subtitle, "srt"))
                assertEquals(id, engine.state.value.subtitleId)
                engine.setSubtitleDelay(0)
                engine.pause()
                await(VideoPhase.Paused)
                val duration = engine.state.value.durationMs
                assertTrue(duration >= 5_000)
                val beforeSeek = engine.frames.presentedFrames
                engine.seekTo(duration - 2_000)
                engine.play()
                await(VideoPhase.Playing) {
                    engine.state.value.positionMs >= duration - 2_100 && engine.frames.presentedFrames > beforeSeek + 1
                }
                await(VideoPhase.Ended)
                assertTrue(engine.frames.displayed)
            }
        }
    }
}
