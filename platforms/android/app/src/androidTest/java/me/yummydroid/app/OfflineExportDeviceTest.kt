package me.yummydroid.app

import android.media.MediaExtractor
import android.media.MediaFormat
import android.os.ParcelFileDescriptor
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.io.RandomAccessFile
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class OfflineExportDeviceTest {
    @get:Rule val folder = TemporaryFolder(InstrumentationRegistry.getInstrumentation().targetContext.cacheDir)

    @Test
    fun mp4CopiesAllOriginalBytesAndReportsVerifiedCompletion() = runBlocking {
        val source = fixture()
        val target = folder.newFile("copy.mp4")
        val progress = export(source, target)
        assertEquals(0, progress.first())
        assertEquals(100, progress.last())
        assertTrue(progress.zipWithNext().all { (before, after) -> after > before })
        assertArrayEquals(source.readBytes(), target.readBytes())
    }

    @Test
    fun localRemuxPreservesVideoAndAudioSamples() = runBlocking {
        val source = fixture()
        // A QuickTime major brand routes the same local AVC/AAC fixture through the muxer.
        RandomAccessFile(source, "rw").use { file ->
            file.seek(8)
            file.writeBytes("qt  ")
        }
        val target = folder.newFile("remux.mp4")
        assertEquals(100, export(source, target).last())
        val original = sampleCounts(source)
        assertEquals(setOf("video/avc", "audio/mp4a-latm"), original.keys)
        assertEquals(original, sampleCounts(target))
        assertTrue(target.inputStream().use { it.channel.isOfflineMp4() })
    }

    @Test
    fun nonemptyDestinationIsNeverOverwritten() = runBlocking {
        val source = fixture()
        val target = folder.newFile("existing.mp4").apply { writeText("existing") }
        val failure = runCatching { export(source, target) }.exceptionOrNull()
        assertEquals(ExportProblem.Destination, (failure as? ExportFailure)?.problem)
        assertEquals("existing", target.readText())
    }

    private fun fixture(): File = folder.newFile("input.mp4").also { source ->
        InstrumentationRegistry.getInstrumentation().context.assets.open("media/realtime-buffer/av-180s.mp4").use { input ->
            source.outputStream().use { input.copyTo(it) }
        }
    }

    private suspend fun export(source: File, target: File): List<Int> {
        val results = mutableListOf<Int>()
        val descriptor = ParcelFileDescriptor.open(target, ParcelFileDescriptor.MODE_READ_WRITE)
        ParcelFileDescriptor.AutoCloseOutputStream(descriptor).use { stream ->
            writeOfflineMp4(source, source.length(), stream) { results += it }
        }
        return results
    }

    private fun sampleCounts(file: File): Map<String, Int> {
        val extractor = MediaExtractor()
        return try {
            extractor.setDataSource(file.absolutePath)
            val mimeTypes = List(extractor.trackCount) {
                extractor.selectTrack(it)
                extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME).orEmpty()
            }
            val counts = IntArray(mimeTypes.size)
            while (extractor.sampleTrackIndex >= 0) {
                counts[extractor.sampleTrackIndex]++
                if (!extractor.advance()) break
            }
            mimeTypes.indices.associate { mimeTypes[it] to counts[it] }
        } finally {
            extractor.release()
        }
    }
}
