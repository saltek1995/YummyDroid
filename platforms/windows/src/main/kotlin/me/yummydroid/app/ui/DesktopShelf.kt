package me.yummydroid.app.ui

import me.yummydroid.app.data.recordForHistory
import me.yummydroid.app.data.withStorageFilePublicationLock
import me.yummydroid.app.data.sameProgressEpisodeAs
import me.yummydroid.app.data.editEpisodeHistory
import me.yummydroid.app.data.EpisodeHistoryEdit
import me.yummydroid.app.data.normalizedForHistory
import me.yummydroid.app.data.normalizedHistoryByTitle
import me.yummydroid.app.data.progressSyncKey
import me.yummydroid.app.data.withPendingHistory
import me.yummydroid.app.data.SiteHistoryMode
import java.io.File
import java.io.IOException
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.StandardOpenOption.CREATE
import java.nio.file.StandardOpenOption.WRITE
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import me.yummydroid.app.ReconciledHistory
import me.yummydroid.app.LibraryGridPosition
import me.yummydroid.app.LibrarySelection
import me.yummydroid.app.data.PendingPlaybackChange
import me.yummydroid.app.data.historyReset
import me.yummydroid.app.data.sameSlot
import me.yummydroid.app.selectHistoryProgress
import me.yummydroid.app.data.Anime
import me.yummydroid.app.data.PlaybackProgress
import me.yummydroid.app.data.decodeAppJsonOrNull
import me.yummydroid.app.data.readJsonOrNull
import me.yummydroid.app.data.toAnimeSummary
import me.yummydroid.app.data.writeJson
import me.yummydroid.app.matchesHistoryEpisode
import me.yummydroid.app.mergeWatchHistory
import me.yummydroid.app.startedThroughAfter
import me.yummydroid.app.startedEpisodeNumber
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

@Serializable
internal data class DesktopProgress(
    val anime: Anime,
    val videoId: Long,
    val episode: String,
    val voice: String,
    val positionMs: Long,
    val durationMs: Long,
    val updatedAt: Long,
    // Older files only contain the resume position. Persist extra state only for rewatches.
    val startedThrough: Int? = null,
    // Preserve the local fallback without bringing a watch back after a site deletion.
    val reflectedOnSite: Boolean = false,
)

internal fun DesktopProgress.asProgress() = PlaybackProgress(
    anime.id, videoId, anime.title, anime.posterUrl, voice, episode, positionMs, durationMs, updatedAt,
)

private fun PlaybackProgress.shelfEntry(known: Anime?, reflected: Boolean): DesktopProgress {
    val anime = known?.copy(
        title = animeTitle.ifBlank { known.title }, posterUrl = posterUrl.ifBlank { known.posterUrl },
    ) ?: toAnimeSummary()
    return DesktopProgress(
        anime, videoId, episode, groupKey, positionMs, durationMs, updatedAtMs, reflectedOnSite = reflected,
    )
}

internal fun List<DesktopProgress>.recordEpisode(entry: DesktopProgress): List<DesktopProgress> {
    val progress = entry.asProgress()
    val sameEpisode = { row: DesktopProgress ->
        row.anime.id == progress.animeId && row.asProgress().sameProgressEpisodeAs(progress)
    }
    if (any { sameEpisode(it) && it.updatedAt > entry.updatedAt }) return this
    return listOf(entry) + filterNot(sameEpisode)
}

internal fun DesktopProgress.withEarlierHistory(earlier: DesktopProgress?, started: Int? = null): DesktopProgress {
    val current = episode.startedEpisodeNumber() ?: 0
    val highest = asProgress().startedThroughAfter(
        earlier?.asProgress(), maxOf(started ?: 0, startedThrough ?: 0, earlier?.startedThrough ?: 0),
    )
    val next = highest.takeIf { it > current }
    return if (next == startedThrough) this else copy(startedThrough = next)
}

internal fun mergedDesktopHistory(
    local: List<DesktopProgress>,
    remote: List<PlaybackProgress>,
): List<DesktopProgress> = desktopHistorySnapshot(local, remote).titles

internal class DesktopHistorySnapshot(
    val titles: List<DesktopProgress>,
    val episodes: Map<Long, List<PlaybackProgress>>,
)

internal fun desktopHistorySnapshot(
    local: List<DesktopProgress>,
    remote: List<PlaybackProgress>,
    complete: Boolean = false,
): DesktopHistorySnapshot {
    // Keep the first snapshot on ties, including metadata only stored by the shelf.
    val saved = buildMap {
        for (entry in local) putIfAbsent(entry.asProgress(), entry)
    }
    val known = local.associateBy { it.anime.id }
    val rows = if (complete) {
        checkNotNull(selectHistoryProgress(saved.keys.toList(), remote, remoteFailed = false, canUseRemote = true))
    } else saved.keys + remote
    val history = mergeWatchHistory(rows)
    val titles = history.latest.map { row ->
        val previous = known[row.animeId]
        val entry = saved[row] ?: DesktopProgress(
            previous?.anime ?: row.toAnimeSummary(), row.videoId, row.episode,
            row.groupKey.ifBlank {
                previous?.takeIf {
                    if (row.videoId > 0) row.videoId == it.videoId else row.matchesHistoryEpisode(it.asProgress())
                }?.voice.orEmpty()
            },
            row.positionMs, row.durationMs, row.updatedAtMs,
        )
        entry.withEarlierHistory(previous.takeUnless { complete }, history.startedThrough[row.animeId])
    }
    return DesktopHistorySnapshot(titles, rows.groupBy { it.animeId })
}

@Serializable
internal data class ShelfHistory(
    val rows: List<DesktopProgress>,
    val pending: List<PendingPlaybackChange> = emptyList(),
) {
    // Keep the original file intact for concurrent-write checks and exact journal acknowledgements.
    fun effectiveRows(viewer: Long, animeId: Long? = null): List<DesktopProgress> {
        val saved = buildMap {
            for (entry in rows) {
                if (animeId != null && entry.anime.id != animeId) continue
                putIfAbsent(entry.asProgress().normalizedForHistory(), entry)
            }
        }
        val known = saved.values.associateBy { it.anime.id }
        val visible = saved.keys.withPendingHistory(viewer.takeUnless { it == 0L }, pending, animeId)
        return visible.map { row ->
            val original = saved[row]
            when {
                original == null -> row.shelfEntry(known[row.animeId]?.anime, reflected = false)
                original.positionMs == row.positionMs && original.durationMs == row.durationMs -> original
                else -> original.copy(positionMs = row.positionMs, durationMs = row.durationMs)
            }
        }
    }

    // Older files predate the journal. Keep their local watches without inventing consent.
    fun changes(viewer: Long, visible: List<DesktopProgress>): List<PendingPlaybackChange> {
        val known = pending.mapNotNullTo(hashSetOf()) { it.progress?.progressSyncKey() }
        return pending + visible.filterNot { it.reflectedOnSite || it.asProgress().progressSyncKey() in known }
            .map { SiteHistoryMode.Receive.position(viewer, it.asProgress(), emptyList()) }
    }
}

internal class DesktopShelf(
    private val root: File = desktopPlatform.shelfDirectory,
) {
    val voteDirectory = File(root, "community-votes")
    val editDirectory = File(root, "account-edits")
    val offlineLibrary = DesktopOfflineLibrary(File(root, "library_sections"))
    val socialDirectory = File(root, "community-offline")
    val accounts = DesktopAccountVault(this, root)
    val localResume = DesktopLocalResume(this, root)
    private fun historyFile(viewer: Long) = File(root, "history-$viewer.json")
    private fun syncFile(viewer: Long) = File(root, "sync-$viewer.json")

    // Compatibility with the original single-session format. Account changes go through accounts.update.
    fun token(): String? = runCatching {
        val saved = accounts.read()
        saved.legacy ?: saved.entries.firstOrNull { it.id == saved.activeId }?.token
    }.getOrNull()

    fun saveToken(value: String?) = accounts.saveLegacy(value)

    // A single atomic file replacement commits the visible positions and their write intents.
    // Legacy files are a plain list of positions, and are upgraded only on mutation.
    internal fun readHistory(viewer: Long): ShelfHistory {
        val file = historyFile(viewer)
        // An open Windows file handle can prevent the acknowledgement from replacing this file.
        val raw = withStorageFilePublicationLock {
            if (Files.notExists(file.toPath())) return ShelfHistory(emptyList())
            file.readText()
        }
        val snapshot = if (raw.trimStart().startsWith("[")) {
            raw.decodeAppJsonOrNull<List<DesktopProgress>>()?.let { ShelfHistory(it) }
        } else raw.decodeAppJsonOrNull<ShelfHistory>()
        if (snapshot == null || snapshot.pending.any {
                viewer <= 0 || it.profileId != viewer || it.animeId <= 0 ||
                    (it.progress != null && it.progress?.animeId != it.animeId)
            }) throw IOException("Не удалось прочитать сохранённые данные.")
        return snapshot
    }

    fun history(viewer: Long) = mergedDesktopHistory(episodeRows(viewer), emptyList())

    fun episodeRows(viewer: Long): List<DesktopProgress> = try {
        readHistory(viewer).effectiveRows(viewer)
    } catch (_: IOException) { emptyList() }

    fun pending(viewer: Long): List<PendingPlaybackChange> = readHistory(viewer).pending

    fun save(viewer: Long, progress: DesktopProgress) { update { saveLocked(viewer, progress) } }

    data class HistoryWrite(val entry: DesktopProgress, val change: PendingPlaybackChange?)
    data class LocalWrite(
        val positions: Map<String, DesktopLocalPosition>?,
        val historySaved: Boolean,
        val recorded: HistoryWrite?,
    )

    // Retain a file position even if a damaged history file cannot be updated, and vice versa.
    fun saveLocal(
        viewer: Long, key: String, position: DesktopLocalPosition, entry: DesktopProgress?,
        mode: SiteHistoryMode = SiteHistoryMode.Disabled, mirrors: List<Long> = emptyList(),
    ) = update {
        val positions = try { localResume.saveLocked(viewer, key, position) } catch (_: IOException) { null }
        try {
            LocalWrite(positions, true, entry?.let { saveLocked(viewer, it, mode, mirrors) })
        } catch (_: IOException) { LocalWrite(positions, false, null) }
    }

    fun saveOnline(
        viewer: Long, progress: DesktopProgress, mode: SiteHistoryMode, mirrors: List<Long>,
    ) = update { saveLocked(viewer, progress, mode, mirrors) }

    private fun saveLocked(
        viewer: Long, progress: DesktopProgress, mode: SiteHistoryMode = SiteHistoryMode.Disabled,
        mirrors: List<Long> = emptyList(),
    ): HistoryWrite? {
        val snapshot = readHistory(viewer)
        val candidate = progress.copy(
            anime = progress.anime.snapshot(), episode = progress.episode.displayText(), voice = progress.voice.displayText(),
        )
        val sample = candidate.asProgress()
        val previous = snapshot.pending.firstOrNull { it.progress?.sameProgressEpisodeAs(sample) == true }
        val recorded = sample.recordForHistory(
            viewer, mode, mirrors,
            snapshot.rows.filter { it.anime.id == sample.animeId }.map { it.asProgress() }, previous,
        ) ?: return null
        val entry = candidate.copy(positionMs = recorded.progress.positionMs, durationMs = recorded.progress.durationMs)
        val change = recorded.change?.takeUnless { entry.reflectedOnSite }
        val pending = if (change == null) snapshot.pending else snapshot.pending.filterNot { it.sameSlot(change) } + change
        historyFile(viewer).writeJson(ShelfHistory(snapshot.rows.recordEpisode(entry), pending))
        return HistoryWrite(entry, change)
    }

    fun commitAccountHistory(
        viewer: Long,
        expected: ShelfHistory,
        snapshot: ReconciledHistory,
        current: () -> Boolean,
    ): List<DesktopProgress>? = update {
        // Another window may have recorded, reset or cleared a title while the network was busy.
        if (viewer <= 0L || !current() || !historyMode(viewer).receive || readHistory(viewer) != expected) {
            return@update null
        }
        val changes = snapshot.acknowledgements
        if (changes.any { (before, after) ->
                before.profileId != viewer || after != null && !before.sameSlot(after)
            }) return@update null
        val pending = expected.pending.mapNotNull { if (it in changes) changes[it] else it }
        val known = expected.rows.associateBy { it.anime.id }
        val local = buildSet {
            for (row in expected.rows) if (!row.reflectedOnSite) add(row.asProgress().normalizedForHistory())
            for (change in pending) change.progress?.let { add(it.normalizedForHistory()) }
            for ((before, after) in changes) if (after == null) before.progress?.let { remove(it.normalizedForHistory()) }
        }
        val entries = snapshot.rows.normalizedHistoryByTitle().values.flatten().map { row ->
            row.shelfEntry(known[row.animeId]?.anime, reflected = row !in local)
        }
        if (!current()) return@update null
        val next = ShelfHistory(entries, pending)
        if (expected != next) historyFile(viewer).writeJson(next)
        next.effectiveRows(viewer)
    }

    fun markSent(change: PendingPlaybackChange): Boolean = update {
        val before = readHistory(change.profileId)
        if (change.sent || change !in before.pending) return@update false
        val pending = before.pending.map { if (it == change) it.copy(sent = true) else it }
        historyFile(change.profileId).writeJson(before.copy(pending = pending))
        true
    }

    fun clearHistory(viewer: Long) = update {
        localResume.clearLocked(viewer)
        Files.deleteIfExists(historyFile(viewer).toPath())
        Unit
    }

    fun setEpisodesWatched(
        viewer: Long,
        anime: Anime,
        current: List<PlaybackProgress>,
        targets: Map<PlaybackProgress, List<Long>>,
        watched: Boolean,
    ): EpisodeHistoryEdit? = update {
        if (viewer <= 0L || !historyMode(viewer).receive || targets.keys.firstOrNull()?.animeId != anime.id) {
            return@update null
        }
        val snapshot = readHistory(viewer)
        val (local, others) = snapshot.rows.partition { it.anime.id == anime.id }
        val (pending, remaining) = snapshot.pending.partition { it.animeId == anime.id }
        val saved = local.associateBy { it.asProgress() }
        // Confirmed positions absent from a newer site snapshot may have been deleted on another device.
        val overlays = saved.filterValues { !it.reflectedOnSite }.keys
        val edit = editEpisodeHistory(
            viewer, (current + overlays).withPendingHistory(viewer, pending, anime.id),
            pending, targets, watched, System.currentTimeMillis(),
        ) ?: return@update null
        val rows = edit.history.map { row ->
            saved[row]?.copy(startedThrough = null) ?: DesktopProgress(
                anime.snapshot(), row.videoId, row.episode, row.groupKey, row.positionMs, row.durationMs, row.updatedAtMs,
                reflectedOnSite = row !in targets,
            )
        }
        historyFile(viewer).writeJson(ShelfHistory(others + rows, remaining + edit.pending))
        edit
    }

    fun resetTitleProgress(
        viewer: Long, animeId: Long, recordingKeys: Set<String>, videoIds: List<Long>, send: Boolean,
    ): PendingPlaybackChange? = update {
        require(viewer >= 0 && animeId > 0)
        val before = readHistory(viewer)
        val (removed, retained) = before.rows.partition { it.anime.id == animeId }
        val reset = if (send && viewer > 0) {
            historyReset(viewer, animeId, videoIds + removed.map { it.videoId }, before.pending)
        } else null
        val changes = before.pending.filterNot { it.animeId == animeId } + listOfNotNull(reset)
        localResume.removeLocked(viewer, recordingKeys)
        val after = ShelfHistory(retained, changes)
        if (after != before) historyFile(viewer).writeJson(after)
        reset
    }

    fun librarySelection(viewer: Long): LibrarySelection {
        if (viewer <= 0L) return LibrarySelection()
        return File(root, "library-$viewer.json").readJsonOrNull<LibrarySelection>()
            ?.restored() ?: LibrarySelection()
    }

    fun saveLibrarySelection(viewer: Long, selection: LibrarySelection) {
        require(viewer > 0L)
        update { File(root, "library-$viewer.json").writeJson(selection) }
    }

    private fun libraryGridFile(viewer: Long) = File(root, "library-positions-$viewer.json")

    fun libraryPositions(viewer: Long): Map<String, LibraryGridPosition> {
        if (viewer <= 0L) return emptyMap()
        return libraryGridFile(viewer).readJsonOrNull<Map<String, LibraryGridPosition>>()
            .orEmpty().filterValues { it.valid }
    }

    fun saveLibraryPosition(viewer: Long, key: String, position: LibraryGridPosition) {
        if (viewer <= 0L || !position.valid) return
        update {
            val saved = libraryPositions(viewer)
            if (saved[key] != position) libraryGridFile(viewer).writeJson(saved + (key to position))
        }
    }

    fun historyMode(viewer: Long): SiteHistoryMode {
        if (viewer <= 0L) return SiteHistoryMode.Disabled
        val file = syncFile(viewer)
        val preference = if (Files.notExists(file.toPath())) null else file.readJsonOrNull<Boolean>() ?: false
        return SiteHistoryMode.restore(viewer, preference)
    }

    fun syncEnabled(viewer: Long) = historyMode(viewer).send

    fun siteHistoryEnabled(viewer: Long) = historyMode(viewer).receive

    fun setHistoryMode(viewer: Long, mode: SiteHistoryMode) {
        require(viewer > 0L)
        val value = mode.preference
        if (value == null) update { Files.deleteIfExists(syncFile(viewer).toPath()) }
        else setSyncEnabled(viewer, value)
    }

    fun setSyncEnabled(viewer: Long, enabled: Boolean) {
        if (viewer <= 0) return
        update { syncFile(viewer).writeJson(enabled) }
    }

    internal fun <T> update(action: () -> T): T = synchronized(writer) {
        Files.createDirectories(root.toPath())
        FileChannel.open(File(root, ".lock").toPath(), CREATE, WRITE).use { channel ->
            val lock = channel.tryLock() ?: throw IOException("Хранилище занято другим экземпляром YummyDroid.")
            lock.use { action() }
        }
    }

    private companion object {
        val writer = Any()
        val imageExtensions = setOf("jpg", "jpeg", "png", "webp", "avif", "gif")

        fun String.displayText() = takeUnless { "://" in it || it.trimStart().startsWith("//") }.orEmpty()

        fun Anime.snapshot(): Anime {
            val poster = posterUrl.toHttpUrlOrNull()?.takeIf {
                it.isHttps && it.username.isEmpty() && it.password.isEmpty() &&
                    it.encodedPath.substringAfterLast('.').lowercase() in imageExtensions
            }
            return copy(
                title = title.displayText(),
                description = "",
                animeUrl = "",
                posterUrl = poster?.newBuilder()?.query(null)?.fragment(null)?.build()?.toString().orEmpty(),
                status = status.displayText(),
                type = type.displayText(),
                genres = genres.map { it.displayText() }.filter(String::isNotEmpty),
                blockedIn = blockedIn.map { it.displayText() }.filter(String::isNotEmpty),
            )
        }
    }
}
