package me.yummydroid.app

import android.media.MediaExtractor
import android.media.MediaFormat
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import kotlinx.coroutines.runBlocking
import me.yummydroid.app.data.remuxDash
import org.junit.Assert.assertEquals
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
        val expected = samples(picture) + samples(audio)
        assertEquals(setOf("video/avc", "audio/mp4a-latm"), expected.keys)
        assertEquals(50, expected["video/avc"])
        assertTrue(expected.getValue("audio/mp4a-latm") > 0)

        remuxDash(picture, audio, output, height = 360, durationUs = 2_000_000L) { false }

        assertEquals(expected, samples(output))
    }

    private fun materialize(name: String, vararg parts: String) = folder.newFile(name).also { file ->
        val assets = InstrumentationRegistry.getInstrumentation().context.assets
        file.outputStream().use { output ->
            parts.forEach { path -> assets.open("media/$path").use { it.copyTo(output) } }
        }
    }

    private fun samples(file: File): Map<String, Int> {
        val extractor = MediaExtractor()
        return try {
            extractor.setDataSource(file.absolutePath)
            val types = List(extractor.trackCount) { index ->
                extractor.selectTrack(index)
                extractor.getTrackFormat(index).getString(MediaFormat.KEY_MIME).orEmpty()
            }
            val counts = IntArray(types.size)
            while (extractor.sampleTrackIndex >= 0) {
                counts[extractor.sampleTrackIndex]++
                if (!extractor.advance()) break
            }
            types.indices.associate { types[it] to counts[it] }
        } finally {
            extractor.release()
        }
    }
}
