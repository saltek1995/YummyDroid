package me.yummydroid.app

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import me.yummydroid.app.data.PendingPlaybackChange
import me.yummydroid.app.data.PlaybackProgress
import me.yummydroid.app.data.PlaybackProgressStorage
import me.yummydroid.app.data.distinctLatestByEpisode

/** The history tab and account refresh can fetch the same stale snapshot concurrently. */
internal class PendingHistorySync(
    private val storage: PlaybackProgressStorage,
    private val save: suspend (Long, PlaybackProgress) -> Boolean,
    private val delete: suspend (Long, List<Long>) -> Boolean,
) {
    private val lock = Mutex()

    suspend fun reconcile(
        profileId: Long,
        remote: List<PlaybackProgress>,
        revision: Long,
        active: () -> Boolean,
    ): List<PlaybackProgress> = lock.withLock {
        val (changes, history) = withContext(Dispatchers.IO) {
            val pending = storage.pendingChanges(profileId)
            // Repeat on later refreshes too, after the pending write has been acknowledged.
            pending to remote.withLocalPrecision(profileId)
        }
        if (changes.isEmpty()) return@withLock history
        fun current() = active() && storage.readHistoryRevision() == revision
        val byAnime = history.groupBy { it.animeId }.toMutableMap()
        for ((animeId, pending) in changes.groupBy { it.animeId }) {
            if (!current()) break
            val entries = byAnime[animeId].orEmpty().toMutableList()
            val reset = pending.firstOrNull { it.progress == null }
            val canSave = reset == null || reconcileReset(reset, entries, ::current)
            // The site omits the voice and reports timestamps and positions in whole seconds.
            // Compare against the site snapshot, never against a different local voice.
            val snapshot = entries.toList()
            val local = mutableListOf<PlaybackProgress>()
            for (change in pending) {
                val progress = change.progress ?: continue
                if (!current()) break
                val matching = snapshot.filter { it.matchesProgress(progress) }
                if (matching.any { it.updatedAtMs / 1000 > progress.updatedAtMs / 1000 }) {
                    storage.updatePending(change)
                    continue
                }
                val reflected = matching.filter {
                    it.updatedAtMs / 1000 == progress.updatedAtMs / 1000 &&
                        it.positionMs / 1000 == progress.positionMs / 1000
                }
                if (reflected.isEmpty()) {
                    entries.removeAll(matching.toSet())
                    local += progress
                }
                // A response for one player does not acknowledge failed writes to its mirrors.
                val remaining = if (change.sent) emptyList() else change.videoIds.filter { id ->
                    reflected.none { it.videoId == id } &&
                        (!canSave || !current() || !attempt { save(profileId, progress.copy(videoId = id)) })
                }
                if (current() && remaining.isEmpty() && reflected.isNotEmpty()) {
                    storage.updatePending(change)
                } else if (current() && !change.sent && remaining != change.videoIds) {
                    storage.updatePending(change, change.copy(videoIds = remaining, sent = remaining.isEmpty()))
                }
            }
            byAnime[animeId] = entries + local
        }
        byAnime.values.flatten().distinctLatestByEpisode()
    }

    private suspend fun reconcileReset(
        reset: PendingPlaybackChange,
        entries: MutableList<PlaybackProgress>,
        current: () -> Boolean,
    ): Boolean {
        val stale = entries.filter { it.updatedAtMs / 1000 <= reset.changedAtMs / 1000 }
        entries.removeAll(stale.toSet())
        if (stale.isEmpty() && (reset.sent || reset.videoIds.isEmpty())) {
            storage.updatePending(reset)
            return true
        }
        if (reset.sent) return true
        val newerIds = entries.mapTo(mutableSetOf()) { it.videoId }
        val ids = (reset.videoIds + stale.map { it.videoId }).filter { it > 0 && it !in newerIds }.distinct()
        val success = ids.isEmpty() || attempt { delete(reset.profileId, ids) }
        if (current() && success) storage.updatePending(reset, reset.copy(sent = true))
        return success
    }

    // The site rounds to whole seconds and may omit duration. Restore only details
    // of the very same save. A real rewatch or deletion still wins unconditionally.
    private fun List<PlaybackProgress>.withLocalPrecision(profileId: Long): List<PlaybackProgress> {
        val tiedTimes = groupingBy { it.updatedAtMs }.eachCount().filterValues { it > 1 }.keys
        fun PlaybackProgress.needsPrecision() = durationMs <= 0L || updatedAtMs in tiedTimes ||
            kotlin.math.abs(finaleThresholdDeltaMs) < 1_000
        if (none { it.needsPrecision() }) return this
        val byVideo = storage.readForProfile(profileId).filter { it.videoId > 0L }.associateBy { it.animeId to it.videoId }
        return map { entry ->
            if (!entry.needsPrecision()) return@map entry
            val saved = byVideo[entry.animeId to entry.videoId] ?: return@map entry
            if (entry.updatedAtMs != saved.updatedAtMs / 1000 * 1000 ||
                entry.positionMs != saved.positionMs / 1000 * 1000
            ) return@map entry
            // Truncating both fields to seconds can move the same save across 95% in either direction.
            val crossedThreshold = entry.durationMs == saved.durationMs / 1000 * 1000 &&
                (entry.finaleThresholdDeltaMs > 0) != (saved.finaleThresholdDeltaMs > 0)
            val restoreProgress = saved.durationMs > 0L && (entry.durationMs == 0L || crossedThreshold)
            entry.copy(
                updatedAtMs = if (entry.updatedAtMs in tiedTimes) saved.updatedAtMs else entry.updatedAtMs,
                positionMs = if (restoreProgress) saved.positionMs else entry.positionMs,
                durationMs = if (restoreProgress) saved.durationMs else entry.durationMs,
            )
        }
    }

    private suspend fun attempt(request: suspend () -> Boolean): Boolean = try {
        request()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        false // Retain the mutation for the next refresh.
    }

    private fun PlaybackProgress.matchesProgress(other: PlaybackProgress): Boolean {
        if (videoId > 0 && videoId == other.videoId) return true
        val number = episode.trim().replace(',', '.').toDoubleOrNull()
        return if (number != null) number == other.episode.trim().replace(',', '.').toDoubleOrNull()
        else episode.isNotBlank() && episode.trim() == other.episode.trim()
    }
}
