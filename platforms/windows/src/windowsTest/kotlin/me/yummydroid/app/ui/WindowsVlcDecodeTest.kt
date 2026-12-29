package me.yummydroid.app.ui

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import me.yummydroid.app.player.VideoInput
import me.yummydroid.app.player.VideoPhase
import org.junit.Assume.assumeTrue

/** Optional native integration. Use a silent, six-second local test pattern, never a provider. */
class WindowsVlcDecodeTest {
    @Test fun rendersPausesSeeksAndEnds() {
        val path = System.getenv("YUMMYDROID_TEST_VLC_VIDEO")
        assumeTrue("Set YUMMYDROID_TEST_VLC_VIDEO for native playback", !path.isNullOrBlank())
        val clip = File(requireNotNull(path))
        require(clip.isFile)
        WindowsVlcEngine(VideoInput(clip.absolutePath, startMs = 1_000L)).use { engine ->
            runBlocking {
                suspend fun await(phase: VideoPhase, condition: () -> Boolean = { true }) {
                    withTimeout(12_000) {
                        while (engine.state.value.phase != phase || !condition()) {
                            assertFalse(engine.frames.failed, "Video output error")
                            assertFalse(engine.state.value.phase == VideoPhase.Failed, "LibVLC playback error")
                            delay(25)
                        }
                    }
                }
                engine.pause()
                await(VideoPhase.Paused) { engine.frames.displayed && engine.state.value.seekable }
                assertTrue(engine.videoAspect.isCompleted)
                assertTrue(engine.videoAspect.await() > 0.0)
                assertTrue(engine.state.value.positionMs in 950L..1_350L)
                engine.play()
                await(VideoPhase.Playing) { engine.frames.displayed && engine.state.value.seekable }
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
                engine.seekTo(duration - 2_000)
                engine.play()
                await(VideoPhase.Playing) { engine.state.value.positionMs >= duration - 2_100 }
                await(VideoPhase.Ended)
                assertTrue(engine.frames.displayed)
            }
        }
    }
}
