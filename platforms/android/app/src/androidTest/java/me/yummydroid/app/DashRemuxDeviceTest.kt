package me.yummydroid.app

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import me.yummydroid.app.data.remuxDash
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DashRemuxDeviceTest {
    @get:Rule val folder = TemporaryFolder(InstrumentationRegistry.getInstrumentation().targetContext.cacheDir)

    // Two seconds of locally generated color frames. The AAC fixture is the repository's synthetic sine wave.
    // ffmpeg -f lavfi -i color=c=0xFFBD78:s=640x360:r=25:d=2 -an -c:v libx264 -preset ultrafast
    //   -g 25 -bf 0 -pix_fmt yuv420p -movflags +empty_moov+default_base_moof+frag_keyframe -map_metadata -1 dash-video.mp4
    @Test
    fun fragmentedPictureAndSoundPreserveAllSamplesInOneMp4() = runBlocking {
        val picture = materialize("video.part", "dash-video.mp4")
        val audio = materialize("audio.part", "provider-hls/init.mp4", "provider-hls/segment000.m4s")
        val output = folder.newFile("result.mp4")
        val expected = sampleCounts(picture) + sampleCounts(audio)
        assertEquals(setOf("video/avc", "audio/mp4a-latm"), expected.keys)
        assertEquals(50, expected["video/avc"])
        assertTrue(expected.getValue("audio/mp4a-latm") > 0)

        remuxDash(picture, audio, output, height = 360, durationUs = 2_000_000L) { false }

        assertEquals(expected, sampleCounts(output))
    }

    @Test
    fun rejectsIncorrectResolutionOrMissingAudioWithoutReplacingInputs() {
        val picture = materialize("video.part", "dash-video.mp4")
        val audio = materialize("audio.part", "provider-hls/init.mp4", "provider-hls/segment000.m4s")
        val original = sampleCounts(picture)
        val output = folder.newFile("output.mp4")
        assertThrows(IOException::class.java) {
            runBlocking { remuxDash(picture, audio, output, 720, null) { false } }
        }
        assertThrows(IOException::class.java) {
            runBlocking { remuxDash(picture, null, output, 360, null) { false } }
        }
        assertThrows(IllegalArgumentException::class.java) {
            runBlocking { remuxDash(picture, audio, picture, 360, null) { false } }
        }
        assertEquals(0L, output.length())
        assertEquals(original, sampleCounts(picture))
    }

    @Test
    fun interruptedRemuxPreservesCancellationAndAllowsRetry() {
        val picture = materialize("video.part", "dash-video.mp4")
        val audio = materialize("audio.part", "provider-hls/init.mp4", "provider-hls/segment000.m4s")
        val output = folder.newFile("result.mp4")
        var polls = 0
        assertThrows(IllegalStateException::class.java) {
            runBlocking { remuxDash(picture, audio, output, 360, null) { ++polls >= 10 } }
        }
        polls = 0
        val cancellation = CancellationException("viewer left")
        val actual = assertThrows(CancellationException::class.java) {
            runBlocking {
                remuxDash(picture, audio, output, 360, null) {
                    if (++polls >= 10) throw cancellation
                    false
                }
            }
        }
        assertEquals(cancellation.message, actual.message)
        runBlocking { remuxDash(picture, audio, output, 360, null) { false } }
        assertEquals(sampleCounts(picture) + sampleCounts(audio), sampleCounts(output))
    }

    @Test
    fun unexpectedFailureDuringRemuxRetainsTheOriginalCause() {
        val picture = materialize("video.part", "dash-video.mp4")
        val audio = materialize("audio.part", "provider-hls/init.mp4", "provider-hls/segment000.m4s")
        val output = folder.newFile("result.mp4")
        val failure = IllegalStateException("download state unavailable")
        var polls = 0

        val reported = assertThrows(IOException::class.java) {
            runBlocking {
                remuxDash(picture, audio, output, 360, null) {
                    if (++polls == 10) throw failure
                    false
                }
            }
        }
        assertEquals(failure, reported.cause)
    }

    private fun materialize(name: String, vararg parts: String) = folder.newFile(name).also { file ->
        val assets = InstrumentationRegistry.getInstrumentation().context.assets
        file.outputStream().use { output ->
            parts.forEach { path -> assets.open("media/$path").use { it.copyTo(output) } }
        }
    }
}
