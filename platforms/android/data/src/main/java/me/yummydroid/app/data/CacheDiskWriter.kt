package me.yummydroid.app.data

import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.util.concurrent.Executors
import java.util.logging.Logger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Deferred

/** Process-owned, ordered persistence for disposable caches. Never awaited by loading UI. */
internal fun interface CacheDiskWriter {
    fun enqueue(write: () -> Unit)

    companion object {
        val Default: CacheDiskWriter = object : CacheDiskWriter {
            private val executor = Executors.newSingleThreadExecutor { runnable ->
                Thread(runnable, "yummy-cache-writer").apply { isDaemon = true }
            }

            override fun enqueue(write: () -> Unit) {
                executor.execute {
                    // A full/unavailable disk must not turn a successful network response into an error.
                    try {
                        write()
                    } catch (failure: Exception) {
                        // Paths and cache keys may identify the viewer. Keep them out of logs.
                        Logger.getLogger("YummyDroid.Cache").warning("Cache write failed (${failure.javaClass.simpleName})")
                    }
                }
            }
        }
    }
}

/** Maintenance only; ordinary cache consumers must never wait for persistence. */
internal suspend fun CacheDiskWriter.awaitIdle() {
    val completed = CompletableDeferred<Unit>()
    enqueue { completed.complete(Unit) }
    completed.await()
}

/** A queue barrier alone cannot distinguish a failed deletion from a successful one. */
internal fun CacheDiskWriter.removeAsync(remove: () -> Boolean): Deferred<Unit> {
    val result = CompletableDeferred<Unit>()
    enqueue {
        try {
            if (!remove()) throw IOException("Cannot clear cache")
            result.complete(Unit)
        } catch (failure: Exception) {
            result.completeExceptionally(failure)
            throw failure
        }
    }
    return result
}

/** Leave the root and entries managed by other writers intact. Called on the I/O dispatcher. */
fun File.clearCacheChildren(keep: Set<File> = emptySet()) {
    if (Files.isSymbolicLink(toPath())) throw IOException("Cache root is a symbolic link")
    val children = listFiles()
    if (children == null) {
        if (exists()) throw IOException("Cannot list cached files")
        return
    }
    for (child in children) {
        if (child !in keep) child.deleteCacheEntry()
    }
}

internal fun File.deleteCacheEntry() {
    // Delete ordinary files, empty directories and links without probing or following them.
    if (delete()) return
    val path = toPath()
    if (Files.isDirectory(path, NOFOLLOW_LINKS)) {
        clearCacheChildren()
        if (delete()) return
    }
    if (!Files.notExists(path, NOFOLLOW_LINKS)) throw IOException("Cannot remove cached file")
}
