package me.yummydroid.app.data

import java.io.File
import java.io.IOException
import kotlin.math.abs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable

/** Only display fields from published comments. Exclude source markup, avatars and viewer-specific votes. */
@Serializable
data class SavedComment(
    val author: String,
    val text: String,
    val createdAtSeconds: Long,
    val spoiler: Boolean,
    val deleted: Boolean,
)

@Serializable
data class SavedCommentThread(
    val animeId: Long,
    val animeTitle: String,
    val rootId: Long,
    val savedAtMillis: Long,
    val comments: List<SavedComment>,
    val truncated: Boolean,
)

@Serializable
private data class StoredThread(val scope: String, val generation: Long, val thread: SavedCommentThread)

data class CommentThreadSnapshot(
    val animeId: Long,
    val animeTitle: String,
    val root: AnimeComment,
    val replies: List<AnimeComment>,
)

class CommentSnapshotStorage(
    private val cache: File,
    preferences: File,
    profileId: Long?,
    private val now: () -> Long = System::currentTimeMillis,
) {
    // Pruning may delete old JSON files. Keep the cache separate from other local data.
    constructor(directory: File, profileId: Long?) : this(
        File(directory, "comment_threads"), File(directory, "comment_preferences"), profileId,
    )

    init {
        require(profileId == null || profileId > 0)
    }

    private val scope = if (profileId == null) "guest" else "profile_$profileId"
    private val setting = File(preferences, scope)

    // A clear invalidates saves that began before the clear, even in a different dialog.
    suspend fun recordingGeneration(): Long? = onDisk { generation().takeIf { it > 0 } }

    suspend fun setEnabled(enabled: Boolean): Long? = onDisk {
        val old = generation()
        if (enabled && old > 0) return@onDisk old
        val next = nextGeneration(old)
        // Only opt in once old copies are gone. Opt out before cleanup so a failure cannot leave capture active.
        if (enabled) {
            deleteScope()
            setting.writeTextAtomically(next.toString())
            next
        } else {
            setting.writeTextAtomically((-next).toString())
            deleteScope()
            null
        }
    }

    suspend fun clear() = onDisk {
        val old = generation()
        if (old > 0) setting.writeTextAtomically(nextGeneration(old).toString())
        deleteScope()
    }

    suspend fun save(generation: Long, snapshot: CommentThreadSnapshot): Boolean = onDisk {
        if (generation <= 0 || generation != this.generation() || snapshot.animeId <= 0 || snapshot.root.id <= 0) {
            return@onDisk false
        }
        val timestamp = now()
        val thread = snapshot.boundedThread(timestamp)
        val encoded = StoredThread(scope, generation, thread).encodeAppJson()
        if (encoded.toByteArray().size > MAX_FILE_BYTES || thread.comments.isEmpty()) return@onDisk false
        val file = threadFile(thread.animeId, thread.rootId)
        file.writeTextAtomically(encoded)
        file.setLastModified(timestamp)
        prune(timestamp)
        true
    }

    private fun CommentThreadSnapshot.boundedThread(timestamp: Long): SavedCommentThread {
        val rows = (sequenceOf(root) + replies.asSequence()).filter { it.id > 0 }
            .distinctBy { it.id }.take(MAX_COMMENTS).toList()
        var truncated = rows.size < replies.size + 1
        val comments = mutableListOf<SavedComment>()
        var remaining = MAX_FILE_BYTES - 2048
        for (comment in rows) {
            val saved = comment.forStorage()
            if (!comment.deleted && comment.text.length > MAX_TEXT) truncated = true
            remaining -= saved.encodeAppJson().toByteArray().size + 1
            if (remaining < 0) {
                truncated = true
                break
            }
            comments += saved
        }
        return SavedCommentThread(animeId, animeTitle.bounded(200), root.id, timestamp, comments, truncated)
    }

    private fun AnimeComment.forStorage(): SavedComment = SavedComment(
        author = if (deleted) "" else userName.bounded(128).ifBlank { if (userId > 0) "ID $userId" else "" },
        text = if (deleted) "" else text.bounded(MAX_TEXT),
        createdAtSeconds = createdAtSeconds,
        spoiler = !deleted && spoiler,
        deleted = deleted,
    )

    suspend fun list(animeId: Long? = null): List<SavedCommentThread> = onDisk {
        val active = generation().takeIf { it > 0 } ?: return@onDisk emptyList()
        val timestamp = now()
        prune(timestamp)
        files().filter { it.name.startsWith("$scope-") }.mapNotNull { file ->
            file.readActiveThread(active, timestamp)?.takeIf { animeId == null || animeId == it.animeId }
        }.sortedByDescending { it.savedAtMillis }
    }

    private fun File.readActiveThread(active: Long, timestamp: Long): SavedCommentThread? {
        val stored = if (length() <= MAX_FILE_BYTES) readJsonOrNull<StoredThread>() else null
        val thread = stored?.takeIf { it.generation == active && it.scope == scope }?.thread
        if (thread != null && thread.validFor(this, timestamp)) return thread
        delete()
        return null
    }

    private fun SavedCommentThread.validFor(file: File, timestamp: Long): Boolean =
        animeId > 0 && rootId > 0 && threadFile(animeId, rootId) == file &&
            comments.size in 1..MAX_COMMENTS && savedAtMillis in (timestamp - TTL_MS)..timestamp

    private fun threadFile(animeId: Long, id: Long): File = File(cache, "$scope-$animeId-$id.json")

    private fun String.bounded(limit: Int): String =
        if (length <= limit) this else take(if (this[limit - 1].isHighSurrogate()) limit - 1 else limit)

    private fun files() = cache.listFiles().orEmpty().filter { it.isFile && it.extension == "json" }

    private fun generation(): Long = if (setting.isFile) setting.readText().toLongOrNull() ?: 0 else 0

    private fun nextGeneration(old: Long): Long = maxOf(1L, now(), abs(old) + 1)

    private fun deleteScope() {
        val entries = cache.listFiles()
        if (entries == null) {
            if (cache.exists()) throw IOException("Could not list offline discussions")
            return
        }
        for (file in entries) {
            if (file.name.removePrefix(".").startsWith("$scope-") && !file.delete() && file.exists()) {
                throw IOException("Could not clear offline discussions")
            }
        }
    }

    private fun prune(timestamp: Long) {
        // A killed process may leave a temporary file before the atomic rename.
        cache.listFiles().orEmpty().filter { it.isFile && it.extension == "tmp" }.forEach { it.delete() }
        val counts = mutableMapOf<String, Int>()
        var total = 0
        for (file in files().sortedByDescending { it.lastModified() }) {
            val owner = file.name.substringBefore('-')
            val count = counts[owner] ?: 0
            if (file.length() !in 1L..MAX_FILE_BYTES.toLong() || file.lastModified() < timestamp - TTL_MS ||
                total >= MAX_TOTAL || count >= MAX_PER_PROFILE
            ) {
                file.delete()
            } else {
                counts[owner] = count + 1
                total++
            }
        }
    }

    private suspend fun <T> onDisk(action: () -> T): T = withContext(Dispatchers.IO) {
        synchronized(lock) { action() }
    }

    private companion object {
        val lock = Any()
        const val MAX_PER_PROFILE = 20
        const val MAX_TOTAL = 80
        const val MAX_COMMENTS = 101
        const val MAX_TEXT = 4096
        const val MAX_FILE_BYTES = 96 * 1024
        const val TTL_MS = 7L * 24 * 60 * 60 * 1000
    }
}
