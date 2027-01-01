package me.yummydroid.app.data

import java.io.File
import java.io.IOException
import java.nio.file.Files
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
enum class SocialDraftKind { Message, AnimeComment, Discussion, Reply }

@Serializable
data class SocialDraftKey(
    val profileId: Long,
    val kind: SocialDraftKind,
    val objectId: Long,
    val threadId: Long = 0,
    val recipientId: Long = 0,
    val target: String = "",
)

@Serializable
private data class StoredSocialDraft(val key: SocialDraftKey, val draft: SocialDraft)

/** Unsent text is private to the editor's account and destination. Nothing here sends it. */
class SocialDraftStorage(
    private val directory: File,
    private val encrypt: (String) -> String,
    private val decrypt: (String) -> String,
) {
    suspend fun read(key: SocialDraftKey): SocialDraft? = withDrafts(key) { _, drafts -> drafts[key] }

    suspend fun save(key: SocialDraftKey, draft: SocialDraft?) {
        update(key) { draft?.takeIf { it.text.isNotEmpty() } }
    }

    suspend fun clearSubmitted(key: SocialDraftKey, submitted: SocialDraft): Boolean = update(key) { current ->
        current?.takeUnless { it.matchesSubmission(submitted) }
    }

    private suspend fun update(key: SocialDraftKey, change: (SocialDraft?) -> SocialDraft?): Boolean =
        withDrafts(key) { file, drafts ->
            val previous = drafts[key]
            val next = change(previous)
            if (previous == next) return@withDrafts false
            if (next == null) {
                drafts.remove(key)
            } else {
                if (!next.valid()) throw IOException("Invalid or oversized draft")
                if (previous == null && drafts.size >= MAX_DRAFTS) throw IOException("Too many drafts")
                drafts[key] = next
            }
            if (drafts.isEmpty()) {
                Files.delete(file.toPath())
            } else {
                val records = drafts.map { (key, draft) -> StoredSocialDraft(key, draft) }
                val encoded = encrypt(records.encodeAppJson())
                // Both protectors return Base64, so each character is one byte on disk.
                if (encoded.length > MAX_BYTES) throw IOException("Draft storage limit exceeded")
                file.writeTextAtomically(encoded)
            }
            true
        }

    private suspend fun <T> withDrafts(
        key: SocialDraftKey,
        action: (File, MutableMap<SocialDraftKey, SocialDraft>) -> T,
    ): T = withContext(Dispatchers.IO) {
        require(key.valid())
        lock.withLock {
            val file = File(directory, "${key.profileId}.drafts")
            action(file, load(file, key.profileId))
        }
    }

    private fun load(file: File, profileId: Long): MutableMap<SocialDraftKey, SocialDraft> {
        val drafts = mutableMapOf<SocialDraftKey, SocialDraft>()
        if (Files.notExists(file.toPath())) return drafts
        if (file.length() !in 1L..MAX_BYTES) throw IOException("Invalid draft file size")
        val entries = decodeRecords(decrypt(file.readText()))
        for ((key, draft) in entries) {
            if (key.profileId != profileId || !key.valid() || !draft.valid()) {
                throw IOException("Invalid draft record")
            }
            if (drafts.put(key, draft) != null) throw IOException("Invalid draft record")
        }
        return drafts
    }

    private fun decodeRecords(decrypted: String): List<StoredSocialDraft> {
        val entries = try {
            Json.decodeFromString<List<StoredSocialDraft>>(decrypted)
        } catch (_: IllegalArgumentException) {
            // Decoder exceptions may contain the user's text.
            throw IOException("Invalid draft file")
        }
        if (entries.size !in 1..MAX_DRAFTS) throw IOException("Invalid draft count")
        return entries
    }

    private fun SocialDraftKey.valid(): Boolean {
        if (profileId <= 0 || objectId <= 0) return false
        val root = threadId == 0L && recipientId == 0L
        return when (kind) {
            SocialDraftKind.Message, SocialDraftKind.AnimeComment -> root && target.isEmpty()
            SocialDraftKind.Discussion -> root && (target == CommentTarget.Post.name || target == CommentTarget.Review.name)
            SocialDraftKind.Reply -> threadId > 0 && recipientId > 0 && CommentTarget.entries.any { it.name == target }
        }
    }

    private fun SocialDraft.valid(): Boolean {
        val reply = replyId
        return text.length in 1..MAX_TEXT && (reply == null || reply > 0) && Charsets.UTF_8.newEncoder().canEncode(text)
    }

    private companion object {
        val lock = Mutex()
        const val MAX_DRAFTS = 128
        const val MAX_TEXT = 65_536
        const val MAX_BYTES = 4L * 1024 * 1024
    }
}
