package me.yummydroid.app.data

import java.io.File
import java.io.IOException
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class OfflineCleanupFailureTest {
    private val directory = Files.createTempDirectory("offline-cleanup").toFile()
    private val index = File(directory, OFFLINE_ANIME_INDEX_FILE_NAME)

    @AfterTest fun removeFixture() {
        directory.deleteRecursively()
    }

    @Test fun unreadableDirectoryCannotBeMistakenForAnEmptyCache() {
        val original = saveIndex()
        val episode = File(directory, "episode.mp4").apply { writeText("saved") }
        val root = object : File(directory.path) {
            override fun listFiles(): Array<File>? = null
        }
        assertTrue(root.isDirectory)

        assertFailsWith<IOException> { OfflineAnimeStorage(root).clearOfflineCache() }

        assertContentEquals(original, index.readBytes())
        assertEquals("saved", episode.readText())
    }

    @Test fun partialCleanupKeepsTheIndexAndNotifiesOtherReadersBeforeRetry() {
        val original = saveIndex()
        val removed = File(directory, "first.mp4").apply { writeText("first") }
        val blocked = object : File(directory, "second.mp4") {
            var locked = true
            override fun delete(): Boolean = !locked && super.delete()
        }
        blocked.writeText("second")
        val root = object : File(directory.path) {
            // Visit the index first and force a successful deletion before the failure.
            override fun listFiles(): Array<File> = listOf(index, removed, blocked).filter { it.exists() }.toTypedArray()
        }
        val writer = OfflineAnimeStorage(root)
        val reader = OfflineAnimeStorage(directory)
        val before = reader.changes.value

        assertFailsWith<IOException> { writer.clearOfflineCache() }

        assertFalse(removed.exists())
        assertEquals("second", blocked.readText())
        assertContentEquals(original, index.readBytes())
        assertEquals(before + 1, reader.changes.value)

        blocked.locked = false
        writer.clearOfflineCache()
        assertFalse(blocked.exists())
        assertEquals(emptyMap(), index.readJsonOrNull<Map<Long, OfflineAnimeEntry>>())
        assertEquals(before + 2, reader.changes.value)
    }

    @Test fun ordinaryFilesAreRemovedWithoutSeparateMetadataQueries() {
        val file = File(directory, "expired").apply { writeText("old") }
        val entry = object : File(file.path) {
            override fun isDirectory(): Boolean = error("Unexpected directory check")
            override fun exists(): Boolean = error("Unexpected existence check")
        }
        val root = object : File(directory.path) {
            override fun listFiles(): Array<File> = arrayOf(entry)
        }

        root.clearCacheChildren()

        assertFalse(file.exists())
    }

    @Test fun absentRootRequiresNoPayloadCleanup() {
        val missing = File(directory, "never-created")
        missing.clearOfflineContent(OFFLINE_ANIME_INDEX_FILE_NAME)
        assertFalse(missing.exists())
    }

    @Test fun payloadThatDisappearsDuringDeletionDoesNotBlockTheIndexCommit() {
        saveIndex()
        val gone = object : File(directory, "vanishing.mp4") {
            override fun delete(): Boolean {
                check(super.delete())
                return false
            }
        }
        gone.writeText("episode")
        val root = object : File(directory.path) {
            override fun listFiles(): Array<File> = arrayOf(index, gone)
        }

        OfflineAnimeStorage(root).clearOfflineCache()

        assertFalse(gone.exists())
        assertEquals(emptyMap(), index.readJsonOrNull<Map<Long, OfflineAnimeEntry>>())
    }

    private fun saveIndex(): ByteArray {
        val anime = cacheAnimeSummary(1)
        val entry = OfflineAnimeEntry(anime, anime.offlineDetails(), emptyList(), updatedAtMs = 1)
        index.writeJson(mapOf(anime.id to entry))
        return index.readBytes()
    }
}
