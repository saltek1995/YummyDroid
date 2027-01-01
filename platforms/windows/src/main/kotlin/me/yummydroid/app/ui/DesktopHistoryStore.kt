package me.yummydroid.app.ui

import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.attribute.BasicFileAttributes
import java.util.UUID
import kotlinx.serialization.Serializable
import me.yummydroid.app.data.PendingPlaybackChange
import me.yummydroid.app.data.PlaybackProgress
import me.yummydroid.app.data.decodeAppJsonOrNull
import me.yummydroid.app.data.markHistorySent
import me.yummydroid.app.data.sameProgressEpisodeAs
import me.yummydroid.app.data.sameSlot
import me.yummydroid.app.data.withStorageFilePublicationLock
import me.yummydroid.app.data.writeJson

// Writers and readers hold the same DesktopShelf lock. A new complete snapshot
// retires its previous checkpoint atomically by changing the generation.
internal class DesktopHistoryStore(root: File, private val viewer: Long) {
    private val base = File(root, "history-$viewer.json")

    @Serializable
    private data class Snapshot(
        val generation: String,
        val rows: List<DesktopProgress>,
        val pending: List<PendingPlaybackChange>,
    )

    @Serializable
    private data class Checkpoint(
        val baseStamp: String,
        val entry: DesktopProgress,
        val change: PendingPlaybackChange?,
    )

    private fun invalid(): Nothing = throw IOException("Не удалось прочитать сохранённые данные.")

    // Only our canonical versioned snapshots have a companion. The prefix lets
    // repeated checkpoints avoid decoding thousands of unrelated rows.
    private fun companionFile(): File? {
        if (Files.notExists(base.toPath())) return null
        val prefix = base.inputStream().use { it.readNBytes(64).toString(Charsets.UTF_8) }
        val generation = header.find(prefix)?.groupValues?.get(1) ?: return null
        return File(base.parentFile, "history-$viewer-$generation.position")
    }

    private fun PendingPlaybackChange.validOwner() = viewer > 0 && profileId == viewer &&
        animeId > 0 && (progress == null || progress?.animeId == animeId)

    private fun baseStamp(): String {
        val attributes = Files.readAttributes(base.toPath(), BasicFileAttributes::class.java)
        return with(attributes) { "${fileKey()}/${creationTime()}/${lastModifiedTime()}/${size()}" }
    }

    private fun checkpoint(file: File?): Checkpoint? {
        if (file == null || Files.notExists(file.toPath())) return null
        val saved = file.readText().decodeAppJsonOrNull<Checkpoint>() ?: invalid()
        if (saved.entry.anime.id <= 0) invalid()
        saved.change?.let { if (!it.validOwner() || it.progress != saved.entry.asProgress()) invalid() }
        val stamp = baseStamp()
        if (saved.baseStamp == stamp) return saved
        // A restored or externally edited snapshot needs full validation before
        // accepting another position or acknowledging a site update.
        readBase()
        return saved.copy(baseStamp = stamp)
    }

    private fun readBase(): ShelfHistory {
        if (Files.notExists(base.toPath())) return ShelfHistory(emptyList())
        val raw = withStorageFilePublicationLock { base.readText() }
        val snapshot = if (raw.trimStart().startsWith("[")) {
            raw.decodeAppJsonOrNull<List<DesktopProgress>>()?.let { ShelfHistory(it) }
        } else raw.decodeAppJsonOrNull<ShelfHistory>()
        if (snapshot == null || snapshot.pending.any { !it.validOwner() }) invalid()
        return snapshot
    }

    fun read(): ShelfHistory {
        val history = readBase()
        val latest = checkpoint(companionFile()) ?: return history
        return history.record(latest.entry, latest.change)
    }

    fun replace(history: ShelfHistory) {
        val previous = companionFile()
        if (history.rows.size > CHECKPOINT_THRESHOLD) {
            base.writeJson(Snapshot(UUID.randomUUID().toString(), history.rows, history.pending))
        } else {
            base.writeJson(history)
        }
        // Publication already committed. A leftover checkpoint is unreachable.
        previous?.delete()
    }

    fun clear() {
        val previous = companionFile()
        Files.deleteIfExists(base.toPath())
        previous?.delete()
    }

    fun record(
        sample: PlaybackProgress,
        prepare: (ShelfHistory) -> DesktopShelf.HistoryWrite?,
    ): DesktopShelf.HistoryWrite? {
        val file = companionFile()
        val latest = checkpoint(file)
        val sameEpisode = latest?.entry?.asProgress()?.sameProgressEpisodeAs(sample) == true
        val current = when {
            latest == null -> readBase()
            sameEpisode -> ShelfHistory(listOf(latest.entry), listOfNotNull(latest.change))
            else -> readBase().record(latest.entry, latest.change)
        }
        val next = prepare(current) ?: return null
        val canReplaceCheckpoint = latest == null || sameEpisode
        val hasRequiredJournalEntry = viewer == 0L || next.change != null
        if (file != null && canReplaceCheckpoint && hasRequiredJournalEntry) {
            file.writeJson(Checkpoint(latest?.baseStamp ?: baseStamp(), next.entry, next.change))
        } else {
            // A different episode, bulk edit or unusual non-journalled account
            // write folds the previous checkpoint into the complete snapshot.
            val complete = if (sameEpisode) read() else current
            replace(complete.record(next.entry, next.change))
        }
        return next
    }

    fun markSent(change: PendingPlaybackChange): Boolean {
        if (change.sent) return false
        val file = companionFile()
        val latest = checkpoint(file)
        if (file != null && latest?.change == change) {
            file.writeJson(latest.copy(change = change.markHistorySent()))
            return true
        }
        val before = read()
        if (change !in before.pending) return false
        replace(before.copy(pending = before.pending.map { if (it == change) it.markHistorySent() else it }))
        return true
    }

    private fun ShelfHistory.record(entry: DesktopProgress, change: PendingPlaybackChange?) =
        ShelfHistory(rows.recordEpisode(entry), if (change == null) pending else pending.filterNot { it.sameSlot(change) } + change)

    private companion object {
        const val CHECKPOINT_THRESHOLD = 256
        val header = Regex("""^\{"generation":"([0-9a-f-]{36})","rows":\[""")
    }
}
