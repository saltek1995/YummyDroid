package me.yummydroid.app.ui

import java.nio.file.AccessDeniedException
import java.nio.file.AtomicMoveNotSupportedException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Test

class DesktopAtomicFileTest {
    @Test
    fun retriesOnlyTheDeniedRenameUntilItSucceeds() {
        var attempts = 0
        retryDesktopRename {
            if (++attempts < 3) throw AccessDeniedException("staged")
        }
        assertEquals(3, attempts)
    }

    @Test
    fun persistentDenialSurfacesAndUnsupportedMovesAreNeverRetried() {
        var attempts = 0
        val denied = AccessDeniedException("staged")
        val actual = assertThrows(AccessDeniedException::class.java) {
            retryDesktopRename {
                attempts++
                throw denied
            }
        }
        assertSame(denied, actual)
        assertEquals(5, attempts)
        attempts = 0
        assertThrows(AtomicMoveNotSupportedException::class.java) {
            retryDesktopRename {
                attempts++
                throw AtomicMoveNotSupportedException("staged", "target", "unsupported")
            }
        }
        assertEquals(1, attempts)
    }
}
