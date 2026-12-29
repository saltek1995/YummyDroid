package me.yummydroid.app.ui

import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardOpenOption.WRITE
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
    private data class Entry(val key: String, val position: DesktopLocalPosition)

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
        require(viewer >= 0 && key.matches(KEY) && position.durationMs >= 0)
        require(!position.unfinished || position.positionMs <= MAX_RESUME_MS)
        val target = file(viewer)
        val recent = read(target, viewer).toMutableList()
        if (!recent.removeAll { it.key == key } && !position.unfinished) {
            return recent.associate { it.key to it.position }
        }
        if (position.unfinished) recent.add(0, Entry(key, position))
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
        val temporary = Files.createTempFile(directory, ".local-resume-", ".tmp")
        try {
            val data = Json.encodeToString(Saved(viewer, bounded))
            Files.writeString(temporary, data, WRITE, NOFOLLOW_LINKS)
            replaceDesktopFile(temporary, target)
        } finally {
            Files.deleteIfExists(temporary)
        }
        return bounded.associate { it.key to it.position }
    }

    // Called by DesktopShelf.clearHistory under the same writer lock as online history.
    internal fun clearLocked(viewer: Long) {
        Files.deleteIfExists(file(viewer))
    }

    private fun file(viewer: Long): Path {
        val target = directory.resolve("local-resume-$viewer.json")
        if (viewer < 0 || !Files.isDirectory(directory, NOFOLLOW_LINKS) ||
            (!Files.notExists(target, NOFOLLOW_LINKS) && !Files.isRegularFile(target, NOFOLLOW_LINKS))
        ) throw IOException("Недоступен файл позиций просмотра.")
        return target
    }

    // A failed read can be ignored for playback, but must never become an empty save.
    private fun read(target: Path, viewer: Long): List<Entry> {
        if (Files.notExists(target, NOFOLLOW_LINKS)) return emptyList()
        val bytes = Files.newInputStream(target, NOFOLLOW_LINKS).use { it.readNBytes(MAX_BYTES + 1) }
        try {
            require(bytes.size <= MAX_BYTES)
            val saved = Json.decodeFromString<Saved>(bytes.decodeToString(throwOnInvalidSequence = true))
            require(saved.viewer == viewer && saved.recent.size <= MAX_ENTRIES)
            val keys = mutableSetOf<String>()
            for ((key, position) in saved.recent) {
                require(key.matches(KEY) && keys.add(key))
                require(position.durationMs >= 0L && position.unfinished && position.positionMs <= MAX_RESUME_MS)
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
