package me.yummydroid.app.ui

import java.nio.channels.Channels
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.nio.file.StandardOpenOption.READ
import java.nio.file.StandardOpenOption.WRITE
import me.yummydroid.app.data.retryWindowsRename

// Inspect the open handle, not the name. A concurrent rename must not mix two
// versions, and an oversized file must be rejected before allocating its payload.
internal fun Path.readDesktopMetadata(limit: Int): ByteArray? {
    require(limit in 1 until Int.MAX_VALUE)
    FileChannel.open(this, READ, NOFOLLOW_LINKS).use { channel ->
        val size = channel.size()
        if (size > limit) return null
        val bytes = Channels.newInputStream(channel).readNBytes(size.toInt() + 1)
        return bytes.takeIf { it.size.toLong() == size }
    }
}

// Caller validates the destination and holds its writer lock.
internal fun Path.writeDesktopMetadata(text: String, limit: Int, prefix: String) {
    val bytes = text.encodeToByteArray(throwOnInvalidSequence = true)
    require(bytes.size <= limit)
    val temporary = Files.createTempFile(parent, prefix, ".tmp")
    try {
        Files.write(temporary, bytes, WRITE, NOFOLLOW_LINKS)
        replaceDesktopFile(temporary, this)
    } catch (failure: Throwable) {
        runCatching { Files.deleteIfExists(temporary) }.onFailure(failure::addSuppressed)
        throw failure
    }
}

// The caller holds the writer lock and has already closed the staged file.
// Windows can briefly deny a rename while another handle is closing. Only retry
// the atomic rename, never the state change, and never unlink the old file first.
internal fun replaceDesktopFile(staged: Path, target: Path) = retryWindowsRename {
    Files.move(staged, target, ATOMIC_MOVE, REPLACE_EXISTING)
}
