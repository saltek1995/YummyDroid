package me.yummydroid.app.ui

import java.nio.file.AccessDeniedException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING

// The caller holds the writer lock and has already closed the staged file.
// Windows can briefly deny a rename while another handle is closing. Only retry
// the atomic rename, never the state change, and never unlink the old file first.
internal fun replaceDesktopFile(staged: Path, target: Path) = retryDesktopRename {
    Files.move(staged, target, ATOMIC_MOVE, REPLACE_EXISTING)
}

internal fun retryDesktopRename(rename: () -> Unit) {
    var delayMs = 5L
    while (true) {
        try {
            rename()
            return
        } catch (failure: AccessDeniedException) {
            if (delayMs > 40L) throw failure
            try {
                Thread.sleep(delayMs)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                throw failure
            }
            delayMs *= 2
        }
    }
}
