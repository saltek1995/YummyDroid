package me.yummydroid.app.ui

import java.io.IOException
import java.nio.file.AccessDeniedException
import java.nio.file.AtomicMoveNotSupportedException
import me.yummydroid.app.data.retryWindowsRename
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DesktopAtomicFileTest {
    @get:Rule val folder = TemporaryFolder()

    @Test
    fun metadataLimitIsInBytesAndFailedWritesPreserveThePreviousVersion() {
        val target = folder.newFile().toPath()
        assertArrayEquals(byteArrayOf(), target.readDesktopMetadata(4))
        target.writeDesktopMetadata("да", 4, ".test-")
        assertNull(target.readDesktopMetadata(3))
        assertThrows(IllegalArgumentException::class.java) {
            target.writeDesktopMetadata("нет", 4, ".test-")
        }
        assertArrayEquals("да".encodeToByteArray(), target.readDesktopMetadata(4))
        assertEquals(1, folder.root.listFiles()!!.size)
    }

    @Test
    fun failedReplacementRemovesStagedBytesAndKeepsTheDestinationIntact() {
        val directory = folder.newFolder("occupied")
        val previous = directory.resolve("saved").apply { writeText("old") }
        assertThrows(IOException::class.java) {
            directory.toPath().writeDesktopMetadata("new", 4, ".test-")
        }
        assertEquals("old", previous.readText())
        assertEquals(listOf(directory), folder.root.listFiles()!!.toList())
    }

    @Test
    fun interruptedRenameStopsAfterTheFirstDenialAndPreservesInterruptStatus() {
        val denied = AccessDeniedException("staged")
        var attempts = 0
        try {
            val failure = assertThrows(AccessDeniedException::class.java) {
                retryWindowsRename {
                    attempts++
                    Thread.currentThread().interrupt()
                    throw denied
                }
            }
            assertSame(denied, failure)
            assertEquals(1, attempts)
            assertTrue(Thread.currentThread().isInterrupted)
        } finally {
            Thread.interrupted()
        }
    }

    @Test
    fun retriesOnlyTheDeniedRenameUntilItSucceeds() {
        var attempts = 0
        retryWindowsRename {
            if (++attempts < 3) throw AccessDeniedException("staged")
        }
        assertEquals(3, attempts)
    }

    @Test
    fun persistentDenialSurfacesAndUnsupportedMovesAreNeverRetried() {
        var attempts = 0
        val denied = AccessDeniedException("staged")
        val actual = assertThrows(AccessDeniedException::class.java) {
            retryWindowsRename {
                attempts++
                throw denied
            }
        }
        assertSame(denied, actual)
        assertEquals(5, attempts)
        attempts = 0
        assertThrows(AtomicMoveNotSupportedException::class.java) {
            retryWindowsRename {
                attempts++
                throw AtomicMoveNotSupportedException("staged", "target", "unsupported")
            }
        }
        assertEquals(1, attempts)
    }
}
