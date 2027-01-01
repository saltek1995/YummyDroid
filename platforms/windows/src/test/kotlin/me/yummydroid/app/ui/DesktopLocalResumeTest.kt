package me.yummydroid.app.ui

import java.io.IOException
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeNoException
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DesktopLocalResumeTest {
    @get:Rule val folder = TemporaryFolder()
    private val shelf get() = DesktopShelf(folder.root)
    private val media get() = folder.root.resolve("private-video/secret-name.mp4")
    private val key get() = desktopLocalKey(media, 100, 123)
    private val first = DesktopLocalPosition(50, 100)
    private val next = DesktopLocalPosition(72, 0)
    private fun saved(viewer: Long) = folder.root.resolve("local-resume-$viewer.json")

    @Test
    fun normalizedIdentityTracksReplacementWithoutStoringThePath() {
        assertEquals(key, desktopLocalKey(folder.root.resolve("other/../private-video/secret-name.mp4"), 100, 123))
        assertNotEquals(key, desktopLocalKey(folder.root.resolve(media.name), 100, 123))
        assertNotEquals(key, desktopLocalKey(media, 101, 123))
        assertNotEquals(key, desktopLocalKey(media, 100, 124))
        assertFalse(media.exists())
        shelf.localResume.save(0, key, first)
        val data = saved(0).readText()
        assertTrue(key.matches(Regex("[0-9a-f]{64}")) && key in data)
        assertFalse("private-video" in data || "secret-name" in data)
        assertTrue(shelf.history(0).isEmpty())
    }

    @Test
    fun repeatedPositionAvoidsRewritingOnlyWhenAlreadyMostRecent() {
        val other = desktopLocalKey(media, 100, 124)
        shelf.localResume.save(0, key, first)
        val file = saved(0).toPath()
        val previous = java.nio.file.attribute.FileTime.fromMillis(1_600_000_000_000L)
        Files.setLastModifiedTime(file, previous)
        shelf.localResume.save(0, key, first)
        assertEquals(previous, Files.getLastModifiedTime(file))
        shelf.localResume.save(0, other, next)
        shelf.localResume.save(0, key, first)
        assertEquals(listOf(key, other), shelf.localResume.positions(0).keys.toList())
    }

    @Test
    fun updatesAndHistoryClearingStayWithTheViewerAcrossWindows() {
        val other = desktopLocalKey(media, 101, 124)
        shelf.localResume.save(0, key, first)
        shelf.localResume.save(91, key, first)
        shelf.localResume.save(91, other, first)
        shelf.localResume.save(91, key, next)
        assertEquals(mapOf(key to next, other to first), shelf.localResume.positions(91))
        assertTrue(shelf.localResume.positions(92).isEmpty())
        shelf.clearHistory(91)
        assertTrue(shelf.localResume.positions(91).isEmpty())
        assertFalse(saved(91).exists())
        assertEquals(mapOf(key to first), shelf.localResume.positions(0))
        assertFalse(folder.root.listFiles()!!.any { it.extension == "tmp" })
    }

    @Test
    fun resetOrCompletionForgetsOnlyThatFile() {
        val other = desktopLocalKey(media, 101, 124)
        shelf.localResume.save(0, other, next)
        fun checkRemoval(position: Long) {
            shelf.localResume.save(0, key, first)
            shelf.localResume.save(0, key, first.copy(positionMs = position))
            assertEquals("Position $position", mapOf(other to next), shelf.localResume.positions(0))
        }
        checkRemoval(-1)
        checkRemoval(0)
        checkRemoval(first.durationMs)
        checkRemoval(first.durationMs + 1)
        shelf.localResume.save(0, other, DesktopLocalPosition(0, 0))
        assertTrue(shelf.localResume.positions(0).isEmpty())
    }

    @Test
    fun leastRecentlyUpdatedEntryIsEvicted() {
        val keys = (0L..256).map { desktopLocalKey(media, it, 1) }
        val rows = keys.take(256).joinToString(",") {
            """{"key":"$it","position":{"positionMs":50,"durationMs":100}}"""
        }
        saved(0).writeText("""{"viewer":0,"recent":[$rows]}""")
        shelf.localResume.save(0, keys[255], next)
        shelf.localResume.save(0, keys[256], first)
        val positions = shelf.localResume.positions(0)
        assertEquals(256, positions.size)
        assertEquals(next, positions[keys[255]])
        assertEquals(first, positions[keys[256]])
        assertFalse(keys[254] in positions)
    }

    @Test
    fun invalidInputCannotEraseProgress() {
        val resume = shelf.localResume
        resume.save(0, key, first)
        assertThrows(IllegalArgumentException::class.java) { resume.save(-1, key, next) }
        assertThrows(IllegalArgumentException::class.java) { resume.save(0, media.path, next) }
        assertThrows(IllegalArgumentException::class.java) { resume.save(0, key, DesktopLocalPosition(5, -1)) }
        assertThrows(IllegalArgumentException::class.java) {
            resume.save(0, key, DesktopLocalPosition(Long.MAX_VALUE, 0))
        }
        assertEquals(mapOf(key to first), resume.positions(0))
    }

    @Test
    fun damagedOversizedOrMisplacedHistoryIsIgnoredAndPreservedUntilCleared() {
        val resume = shelf.localResume
        resume.save(0, key, first)
        val file = saved(0)
        val original = file.readText()
        for (data in listOf(
            "{", original + " ".repeat(64 * 1024),
            original.replace(key, "private-video"),
            original.replace("\"viewer\":0", "\"viewer\":91"),
            original.replace("\"positionMs\":50", "\"positionMs\":100"),
        )) {
            file.writeText(data)
            assertTrue(resume.positions(0).isEmpty())
            assertThrows(IOException::class.java) { resume.save(0, key, next) }
            assertEquals(data, file.readText())
        }
        shelf.clearHistory(0)
        resume.save(0, key, first)
        assertEquals(mapOf(key to first), resume.positions(0))
    }

    @Test
    fun unavailableStorageDoesNotBreakReadsOrPretendToSave() {
        val resume = DesktopShelf(folder.newFile("unavailable")).localResume
        assertTrue(resume.positions(0).isEmpty())
        assertThrows(IOException::class.java) { resume.save(0, key, first) }
    }

    @Test
    fun symbolicLinksCannotExposeOrOverwritePositions() {
        val resume = shelf.localResume
        resume.save(0, key, first)
        val target = folder.root.resolve("outside.json")
        Files.move(saved(0).toPath(), target.toPath())
        val original = target.readText()
        val link = saved(0).toPath()
        try {
            Files.createSymbolicLink(link, target.toPath())
        } catch (failure: IOException) {
            assumeNoException(failure) // Windows may require developer mode.
        } catch (failure: UnsupportedOperationException) {
            assumeNoException(failure)
        }
        assertTrue(resume.positions(0).isEmpty())
        assertThrows(IOException::class.java) { resume.save(0, key, next) }
        assertThrows(IOException::class.java) { shelf.clearHistory(0) }
        assertTrue(Files.isSymbolicLink(link))
        assertEquals(original, target.readText())
    }
}
