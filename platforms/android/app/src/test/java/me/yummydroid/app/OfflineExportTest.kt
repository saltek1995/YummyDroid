package me.yummydroid.app

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.IOException
import java.io.OutputStream
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking

class OfflineExportTest {
    @Test
    fun android7RemuxCopiesOnlyTheFinalFileAndUsesItsActualSize() = runBlocking {
        val cache = Files.createTempDirectory("export-cache").toFile()
        try {
            val output = ByteArrayOutputStream()
            val bytes = ByteArray(640 * 1024) { it.toByte() }
            val progress = mutableListOf<Long>()
            val sourceSize = bytes.size + 701L
            val written = remuxViaCache(cache, sourceSize, output, { progress += it }) { file, report ->
                assertEquals(cache, file.parentFile)
                file.writeBytes(bytes)
                report(bytes.size.toLong())
                assertEquals(0, output.size())
            }
            assertEquals(bytes.size.toLong(), written)
            assertContentEquals(bytes, output.toByteArray())
            assertEquals(sourceSize, progress.last())
            assertTrue(progress.zipWithNext().all { (before, after) -> after > before })
            assertTrue(cache.listFiles()!!.isEmpty())
        } finally {
            cache.deleteRecursively()
        }
    }

    @Test
    fun android7RemuxRemovesTemporaryFilesOnFailureOrCancellation() = runBlocking {
        val cache = Files.createTempDirectory("export-cache").toFile()
        try {
            val output = ByteArrayOutputStream()
            assertFailsWith<IOException> {
                remuxViaCache(cache, 42L, output, {}) { file, _ ->
                    file.writeText("unfinished")
                    throw IOException("Muxer failed")
                }
            }
            val failure = assertFailsWith<ExportFailure> {
                remuxViaCache(cache, 42L, output, {}) { _, _ -> }
            }
            assertEquals(ExportProblem.Unsupported, failure.problem)
            val fullDestination = object : OutputStream() {
                override fun write(value: Int) = throw IOException("Full disk")
            }
            assertFailsWith<IOException> {
                remuxViaCache(cache, 42L, fullDestination, {}) { file, _ -> file.writeText("finished") }
            }
            val job = launch {
                remuxViaCache(cache, 42L, output, {}) { file, _ ->
                    file.writeText("unfinished")
                    cancel()
                }
            }
            job.join()
            assertTrue(job.isCancelled)
            assertEquals(0, output.size())
            assertTrue(cache.listFiles()!!.isEmpty())
        } finally {
            cache.deleteRecursively()
        }
    }

    @Test
    fun directCopyRequiresTheRegisteredNumberOfBytes() = runBlocking {
        val bytes = ByteArray(640 * 1024) { it.toByte() }
        val buffer = ByteArrayOutputStream()
        val positions = mutableListOf<Long>()
        copyOfflineVideo(bytes.inputStream(), buffer, bytes.size.toLong()) { positions += it }
        assertContentEquals(bytes, buffer.toByteArray())
        assertEquals(bytes.size.toLong(), positions.last())
        assertTrue(positions.zipWithNext().all { (before, after) -> after > before })
        for (size in listOf(bytes.size + 1L, bytes.size - 1L)) {
            val failure = assertFailsWith<ExportFailure> {
                copyOfflineVideo(bytes.inputStream(), ByteArrayOutputStream(), size) {}
            }
            assertEquals(ExportProblem.Source, failure.problem)
        }
    }

    @Test
    fun cancellationStopsTheCopyBeforeAnotherChunkIsWritten() = runBlocking {
        val size = 1024 * 1024
        val buffer = ByteArrayOutputStream()
        val job = launch {
            copyOfflineVideo(ByteArrayInputStream(ByteArray(size)), buffer, size.toLong()) { cancel() }
        }
        job.join()
        assertTrue(job.isCancelled)
        assertTrue(buffer.size() in 1 until size)
    }

    @Test
    fun mp4DetectionChecksBoxLengthsAndRejectsTruncation() = runBlocking {
        val source = Files.createTempFile("export-header", ".mp4").toFile()
        try {
            source.writeBytes(ByteArray(16))
            assertFalse(source.inputStream().use { it.channel.isOfflineMp4() })
            DataOutputStream(source.outputStream()).use {
                it.writeInt(16)
                it.writeBytes("ftypisom")
                it.writeInt(0)
                it.writeInt(12)
                it.writeBytes("moov")
                it.writeInt(0)
                it.writeInt(1)
                it.writeBytes("mdat")
                it.writeLong(20)
                it.writeInt(0)
            }
            assertTrue(source.inputStream().use { it.channel.isOfflineMp4() })
            source.writeBytes(source.readBytes().dropLast(1).toByteArray())
            val failure = assertFailsWith<ExportFailure> {
                source.inputStream().use { it.channel.isOfflineMp4() }
            }
            assertEquals(ExportProblem.Source, failure.problem)
        } finally {
            source.delete()
        }
    }
}
