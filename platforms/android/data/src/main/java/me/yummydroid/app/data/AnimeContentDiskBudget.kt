package me.yummydroid.app.data

import java.io.File

/**
 * Owned by the ordered cache writer. Index the previous process's files once, then account for
 * replacements and deletes incrementally. Serving a request still uses its own shorter TTL.
 */
internal class AnimeContentDiskBudget(
    private val directory: File,
    private val maxAgeMs: Long,
    private val isPersistent: (File) -> Boolean,
    private val maxEntries: Int = 256,
    private val maxBytes: Long = 32L * 1024 * 1024,
) {
    private data class Entry(val file: File, val timeMs: Long, val bytes: Long, val restored: Boolean)

    private val entries = linkedMapOf<File, Entry>()
    private var bytes = 0L
    private var indexed = false

    fun reset() {
        entries.clear()
        bytes = 0L
        indexed = false
    }

    fun remove(file: File) {
        entries.remove(file)?.let { bytes -= it.bytes }
    }

    fun record(file: File, nowMs: Long = System.currentTimeMillis()) {
        if (!indexed) {
            val files = directory.listFiles() ?: return
            files.asSequence()
                .filter { it != file && cacheFileName.matches(it.name) && it.isFile }
                .map { Entry(it, it.lastModified(), it.length(), restored = true) }
                .sortedBy { it.timeMs }
                .forEach { add(it, nowMs) }
            indexed = true
        }
        remove(file)
        add(Entry(file, nowMs, file.length(), restored = false), nowMs)
    }

    private fun add(entry: Entry, nowMs: Long) {
        if (entry.bytes > maxBytes || nowMs - entry.timeMs > maxAgeMs) {
            evict(entry)
            return
        }
        entries[entry.file] = entry
        bytes += entry.bytes
        trimToBudget(nowMs)
    }

    private fun trimToBudget(nowMs: Long) {
        val iterator = entries.values.iterator()
        while (iterator.hasNext()) {
            val oldest = iterator.next()
            if (withinBudget() && nowMs - oldest.timeMs <= maxAgeMs) break
            iterator.remove()
            bytes -= oldest.bytes
            evict(oldest)
        }
    }

    private fun withinBudget() = entries.size <= maxEntries && bytes <= maxBytes

    private fun evict(entry: Entry) {
        if (!entry.restored || !isPersistent(entry.file)) entry.file.delete()
    }

    private companion object {
        val cacheFileName = Regex("[0-9a-f]{64}\\.json")
    }
}
