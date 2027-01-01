package me.yummydroid.app

import android.os.ParcelFileDescriptor
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class OfflineExportLocalTest {
    @get:Rule val folder = TemporaryFolder(InstrumentationRegistry.getInstrumentation().targetContext.cacheDir)

    @Test
    fun missingEmptyAndChangedSourcesFailBeforeProgress() {
        val missing = File(folder.root, "missing.mp4")
        assertRejected(missing, ExportProblem.Source, expectedBytes = 1L)
        assertRejected(folder.newFile(), ExportProblem.Source)
        val video = picture()
        assertRejected(video, ExportProblem.Source, expectedBytes = video.length() + 1L)
    }

    @Test
    fun aTruncatedFinalBoxIsRejectedBeforeCopyingEvenWithReadableFirstFrames() {
        val video = picture()
        video.writeBytes(video.readBytes().dropLast(1).toByteArray())
        assertRejected(video, ExportProblem.Source, expectedProgress = listOf(0))
    }

    @Test
    fun anAudioOnlyMovieAndUnrecognizedBytesAreUnsupported() {
        val audio = folder.newFile()
        audio.writeBytes(asset("provider-hls/init.mp4") + asset("provider-hls/segment000.m4s"))
        assertEquals(setOf("audio/mp4a-latm"), sampleCounts(audio).keys)
        assertRejected(audio, ExportProblem.Unsupported, expectedProgress = listOf(0))
        val invalid = folder.newFile().apply { writeText("This is not a media container.") }
        assertRejected(invalid, ExportProblem.Unsupported, expectedProgress = listOf(0))
    }

    @Test
    fun cancellingAfterCopyStartsNeverReportsCompletionAndAllowsFreshExport() = runBlocking {
        val source = picture()
        val original = source.readBytes()
        val partial = folder.newFile()
        val progress = mutableListOf<Int>()
        val export = launch {
            write(source, partial) { percent ->
                progress += percent
                if (percent > 0) cancel()
            }
        }
        export.join()
        assertTrue(export.isCancelled)
        assertTrue(progress.last() in 1..99)
        assertTrue(partial.length() > 0L)
        assertArrayEquals(original, source.readBytes())

        val retry = folder.newFile()
        write(source, retry) { progress += it }
        assertEquals(100, progress.last())
        assertArrayEquals(original, retry.readBytes())
    }

    private fun assertRejected(
        source: File,
        problem: ExportProblem,
        expectedBytes: Long = source.length(),
        expectedProgress: List<Int> = emptyList(),
    ) {
        val target = folder.newFile()
        val progress = mutableListOf<Int>()
        val failure = assertThrows(ExportFailure::class.java) {
            runBlocking { write(source, target, expectedBytes) { progress += it } }
        }
        assertEquals(problem, failure.problem)
        assertEquals(expectedProgress, progress)
        assertEquals(0L, target.length())
    }

    private suspend fun write(
        source: File,
        target: File,
        expectedBytes: Long = source.length(),
        report: (Int) -> Unit,
    ) {
        val descriptor = ParcelFileDescriptor.open(target, ParcelFileDescriptor.MODE_READ_WRITE)
        ParcelFileDescriptor.AutoCloseOutputStream(descriptor).use { output ->
            writeOfflineMp4(source, expectedBytes, output, folder.root, report)
        }
    }

    private fun picture() = folder.newFile().apply { writeBytes(asset("dash-video.mp4")) }

    private fun asset(path: String) =
        InstrumentationRegistry.getInstrumentation().context.assets.open("media/$path").use { it.readBytes() }
}
