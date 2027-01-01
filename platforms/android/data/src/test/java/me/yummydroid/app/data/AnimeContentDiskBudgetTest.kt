package me.yummydroid.app.data

import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking

class AnimeContentDiskBudgetTest {
    @Test
    fun aFailedWriteDoesNotBlockLaterCacheMaintenance() = runBlocking {
        val writer = CacheDiskWriter.Default
        val order = mutableListOf<Int>()
        writer.enqueue {
            order += 1
            throw java.io.IOException("Storage unavailable")
        }
        writer.enqueue { order += 2 }
        writer.awaitIdle()
        assertEquals(listOf(1, 2), order)
    }

    @Test
    fun independentSearchPagesEvictOldestAndKeepRecentGuestResultsAcrossRestart() = runBlocking {
        val directory = Files.createTempDirectory("search-pages").toFile()
        val restoredDirectory = Files.createTempDirectory("restored-search-pages").toFile()
        val cache = AnimeContentCacheStorage(directory)
        val other = AnimeContentCacheStorage(File(directory, "."))
        val language = ContentLanguage.Russian
        val page = CatalogPageRequest("q0", BrowseFilters(), 0, 36)
        try {
            repeat(270) { index ->
                val store = if (index % 2 == 0) cache else other
                store.saveSearch(language, null, page.copy(query = "q$index"), emptyList())
            }
            cache.awaitPersistence()

            assertEquals(256, directory.listFiles().orEmpty().size)
            directory.copyRecursively(restoredDirectory, overwrite = true)
            val restored = AnimeContentCacheStorage(restoredDirectory)
            val latest = page.copy(query = "q269")
            assertNull(restored.readSearch(language, null, page))
            assertEquals(emptyList(), restored.readSearch(language, null, latest))
            assertNull(restored.readSearch(language, 1L, latest))
            assertNull(restored.readSearch(language, null, latest.copy(offset = 36)))
            assertNull(restored.readSearch(language, null, latest.copy(includedIds = setOf(42L))))
        } finally {
            cache.awaitPersistence()
            directory.deleteRecursively()
            restoredDirectory.deleteRecursively()
        }
    }

    @Test
    fun unrelatedWritePrunesExpiredFilesButKeepsLegacyMarksAndNonCacheFiles() {
        val directory = Files.createTempDirectory("expired-content").toFile()
        val cache = AnimeContentCacheStorage(directory, CacheDiskWriter { it() })
        val marks = mapOf(10L to UserAnimeMark(UserAnimeListMark.Watched, true))
        try {
            cache.saveUserAnimeMarks(1L, marks)
            cache.saveUserAnimeMarks(2L, emptyMap())
            val expired = File(directory, "${animeContentCacheName("old-search")}.json")
            expired.writeText("""{"savedAtMs":1,"value":[]}""")
            val unrelated = File(directory, "offline.json").apply { writeText("keep") }
            directory.listFiles().orEmpty().forEach { assertTrue(it.setLastModified(1_000L)) }

            cache.saveSchedule(ContentLanguage.Russian, emptyList())

            assertFalse(expired.exists())
            assertEquals("keep", unrelated.readText())
            val copy = Files.createTempDirectory("legacy-marks").toFile()
            try {
                directory.copyRecursively(copy, overwrite = true)
                val restored = AnimeContentCacheStorage(copy)
                assertEquals(marks, restored.readUserAnimeMarks(1L))
                assertEquals(emptyMap(), restored.readUserAnimeMarks(2L))
            } finally {
                copy.deleteRecursively()
            }
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun byteLimitCountsReplacementsOnceAndOversizedResponseDoesNotFlushOtherPages() {
        val directory = Files.createTempDirectory("byte-budget").toFile()
        val budget = AnimeContentDiskBudget(directory, maxAgeMs = 100L, isPersistent = { false }, maxBytes = 10L)
        fun save(name: String, size: Int, now: Long) = File(directory, "${animeContentCacheName(name)}.json").apply {
            writeBytes(ByteArray(size))
            budget.record(this, now)
        }
        try {
            val a = save("a", 9, 1L)
            save("a", 4, 2L)
            val b = save("b", 6, 3L)
            assertTrue(a.exists())
            assertTrue(b.exists())
            assertFalse(save("large", 11, 4L).exists())
            assertTrue(a.exists())
            assertTrue(b.exists())

            val c = save("c", 2, 5L)
            assertFalse(a.exists())
            assertTrue(b.exists())
            save("d", 1, 104L)
            assertFalse(b.exists())
            assertTrue(c.exists())
        } finally {
            directory.deleteRecursively()
        }
    }
}
