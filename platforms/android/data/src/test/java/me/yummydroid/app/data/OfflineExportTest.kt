package me.yummydroid.app.data

import java.io.File
import java.io.RandomAccessFile
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class OfflineExportTest {
    private val root = Files.createTempDirectory("offline-export").toFile()
    private val video = VideoVariant(
        id = 5, animeId = 12, player = "Local", dubbing = "Voice", episode = "1", url = "",
        index = 1, durationSeconds = null, views = 0,
    )

    @AfterTest
    fun cleanup() {
        root.deleteRecursively()
    }

    @Test
    fun onlyAStillRegisteredLocalFileWithAnUnchangedSizeCanBeExported() {
        val source = video.offlineTargetFile(root, "mp4", "720p")
        source.writeBytes(byteArrayOf(0, 0, 0, 16) + "ftypisom".encodeToByteArray() + ByteArray(64))
        val download = OfflineVideoFile(source.toURI().toString(), bytes = source.length())
        assertTrue(download.canExportOfflineVideo())
        assertNull(download.completedExportSource(root, 12))
        OfflineDownloadRegistry(root).upsert(video, download)
        assertEquals(source.canonicalFile, download.completedExportSource(root, 12))
        assertNull(download.completedExportSource(root, 1))
        source.appendBytes(byteArrayOf(1))
        assertNull(download.completedExportSource(root, 12))
        assertTrue(source.isFile)
    }

    @Test
    fun neverResolvesManifestsPartialFilesOrNonLocalLocations() {
        for (url in listOf(
            "https://example.test/episode.mp4", "content://media/1.mp4", "file://host/episode.mp4",
            "file:///episode.mpd", "file:///episode.m3u8", "file:///episode.mp4.part", "file:///episode.ts.state",
        )) {
            assertFalse(OfflineVideoFile(url, bytes = MIN_COMPLETED_VIDEO_BYTES).canExportOfflineVideo(), url)
        }
        assertFalse(OfflineVideoFile("file:///episode.mp4", bytes = 0).canExportOfflineVideo())
    }

    @Test
    fun truncationAndPartialNamesCannotBecomeCompletedRecordings() {
        val source = video.offlineTargetFile(root, "mp4", "720p")
        val registry = OfflineDownloadRegistry(root)
        source.writeBytes(ByteArray(64))
        registry.upsert(video, OfflineVideoFile(source.toURI().toString(), bytes = source.length()))
        source.writeBytes(ByteArray(32))
        assertTrue(registry.completedFilesBySlot(video.animeId).isEmpty())
        assertTrue(source.isFile)

        // Distinct episodes keep all four invalid records in the same index until validation.
        fun registerCandidate(episode: Int, extension: String): File {
            val item = video.copy(id = video.id + episode, episode = episode.toString(), index = episode)
            val file = item.offlineTargetFile(root, extension, "720p").apply { writeBytes(ByteArray(64)) }
            registry.upsert(item, OfflineVideoFile(file.toURI().toString(), bytes = file.length()))
            return file
        }

        val manifests = listOf(registerCandidate(2, "mpd"), registerCandidate(3, "m3u8"))
        val partials = listOf(registerCandidate(4, "part"), registerCandidate(5, "state"))
        assertTrue(registry.completedFilesBySlot(video.animeId).isEmpty())
        assertTrue((manifests + partials).all(File::isFile))
        source.writeBytes(byteArrayOf())
        assertFalse(source.isCompletedOfflineDownloadFile())
    }

    @Test
    fun registeredFileOutsideTheSelectedTitleDirectoryIsRejected() {
        val other = File(root, "120/episode.ts").apply { parentFile!!.mkdirs() }
        RandomAccessFile(other, "rw").use { it.setLength(MIN_COMPLETED_VIDEO_BYTES) }
        val download = OfflineVideoFile(other.toURI().toString(), bytes = other.length())
        OfflineDownloadRegistry(root).upsert(video, download)
        assertNull(download.completedExportSource(root, 12))
    }
}
