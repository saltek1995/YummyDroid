package me.yummydroid.app.ui

import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.security.MessageDigest
import java.util.HexFormat
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import me.yummydroid.app.PlaybackPosition

internal typealias DesktopLocalPosition = PlaybackPosition

internal fun desktopLocalKey(file: File, bytes: Long, modified: Long): String {
    val path = file.toPath().toAbsolutePath().normalize()
    val identity = "$path\u0000$bytes\u0000$modified".encodeToByteArray()
    return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(identity))
}

internal class DesktopLocalResume(private val shelf: DesktopShelf, root: File) {
    private val directory = root.toPath()

    @Serializable
    private data class Entry(val key: String, val position: DesktopLocalPosition) {
        fun validate() {
            require(key.matches(KEY) && position.durationMs >= 0)
            require(!position.unfinished || position.positionMs <= MAX_RESUME_MS)
        }
    }

    @Serializable
    private data class Saved(val viewer: Long, val recent: List<Entry>)

    fun positions(viewer: Long): Map<String, DesktopLocalPosition> = try {
        read(file(viewer), viewer).associate { it.key to it.position }
    } catch (_: IOException) {
        emptyMap()
    }

    fun save(viewer: Long, key: String, position: DesktopLocalPosition) =
        shelf.update { saveLocked(viewer, key, position) }

    internal fun saveLocked(viewer: Long, key: String, position: DesktopLocalPosition): Map<String, DesktopLocalPosition> {
        require(viewer >= 0)
        val entry = Entry(key, position)
        entry.validate()
        val target = file(viewer)
        val recent = read(target, viewer).toMutableList()
        // An older entry still needs to move to the front to preserve eviction order.
        val index = recent.indexOfFirst { it.key == key }
        if (recent.firstOrNull() == entry || (index == -1 && !position.unfinished)) {
            return recent.associate { it.key to it.position }
        }
        if (index >= 0) recent.removeAt(index)
        if (position.unfinished) recent.add(0, entry)
        return write(target, viewer, recent)
    }

    internal fun removeLocked(viewer: Long, keys: Set<String>) {
        if (keys.isEmpty()) return
        val target = file(viewer)
        val recent = read(target, viewer).toMutableList()
        if (recent.removeAll { it.key in keys }) write(target, viewer, recent)
    }

    private fun write(target: Path, viewer: Long, recent: List<Entry>): Map<String, DesktopLocalPosition> {
        if (recent.isEmpty()) {
            Files.deleteIfExists(target)
            return emptyMap()
        }
        val bounded = recent.take(MAX_ENTRIES)
        target.writeDesktopMetadata(Json.encodeToString(Saved(viewer, bounded)), MAX_BYTES, ".local-resume-")
        return bounded.associate { it.key to it.position }
    }

    // Called by DesktopShelf.clearHistory under the same writer lock as online history.
    internal fun clearLocked(viewer: Long) {
        val target = file(viewer)
        if (hasResumeFile(target)) Files.deleteIfExists(target)
    }

    private fun file(viewer: Long): Path {
        if (viewer < 0 || !Files.isDirectory(directory, NOFOLLOW_LINKS)) {
            throw IOException("Недоступен файл позиций просмотра.")
        }
        return directory.resolve("local-resume-$viewer.json")
    }

    // The usual case needs one metadata lookup. An inaccessible file or a link is not an empty history.
    private fun hasResumeFile(target: Path): Boolean {
        if (Files.isRegularFile(target, NOFOLLOW_LINKS)) return true
        if (Files.notExists(target, NOFOLLOW_LINKS)) return false
        throw IOException("Недоступен файл позиций просмотра.")
    }

    // A failed read can be ignored for playback, but must never become an empty save.
    private fun read(target: Path, viewer: Long): List<Entry> {
        if (!hasResumeFile(target)) return emptyList()
        try {
            val bytes = requireNotNull(target.readDesktopMetadata(MAX_BYTES))
            val saved = Json.decodeFromString<Saved>(bytes.decodeToString(throwOnInvalidSequence = true))
            require(saved.viewer == viewer && saved.recent.size <= MAX_ENTRIES)
            val keys = mutableSetOf<String>()
            for (entry in saved.recent) {
                entry.validate()
                require(keys.add(entry.key) && entry.position.unfinished)
            }
            return saved.recent
        } catch (failure: IllegalArgumentException) {
            throw IOException("Не удалось прочитать позиции просмотра.", failure)
        }
    }

    private companion object {
        val KEY = Regex("[0-9a-f]{64}")
        const val MAX_ENTRIES = 256
        const val MAX_BYTES = 64 * 1024
        const val MAX_RESUME_MS = 604_800_000L // PlayerHost request limit.
    }
}
