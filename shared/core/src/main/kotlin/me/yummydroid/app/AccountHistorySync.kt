package me.yummydroid.app

import me.yummydroid.app.data.SiteHistoryMode
import kotlinx.coroutines.CancellationException
import me.yummydroid.app.data.PendingPlaybackChange
import me.yummydroid.app.data.PlaybackProgress
import me.yummydroid.app.data.acknowledgedResetIds
import me.yummydroid.app.data.distinctLatestByEpisode
import me.yummydroid.app.data.markHistorySent

// Reconcile only a complete site snapshot. A saved position without write targets
// is a local overlay, never authorization to post on the viewer's behalf.
class ReconciledHistory(
    val rows: List<PlaybackProgress>,
    val acknowledgements: Map<PendingPlaybackChange, PendingPlaybackChange?> = emptyMap(),
)

class AccountHistorySync(
    private val mode: (Long) -> SiteHistoryMode,
    private val save: suspend (Long, PlaybackProgress) -> Boolean = { _, _ -> false },
    private val delete: suspend (Long, List<Long>) -> Boolean = { _, _ -> false },
) {
    // Network success does not mutate the journal. Both stores commit these exact
    // acknowledgements atomically with the complete snapshot, after guest consent.
    suspend fun prepare(
        profileId: Long,
        remote: List<PlaybackProgress>,
        cached: () -> List<PlaybackProgress>,
        changes: List<PendingPlaybackChange>,
        current: () -> Boolean,
    ): ReconciledHistory {
        val saved by lazy(LazyThreadSafetyMode.NONE, cached)
        val history = remote.withLocalPrecision { saved }
        val updates = mutableMapOf<PendingPlaybackChange, PendingPlaybackChange?>()
        val rows = reconcile(profileId, history, changes, current, updates) { saved }
        return ReconciledHistory(rows, updates)
    }

    private suspend fun reconcile(
        profileId: Long,
        history: List<PlaybackProgress>,
        changes: List<PendingPlaybackChange>,
        current: () -> Boolean,
        updates: MutableMap<PendingPlaybackChange, PendingPlaybackChange?>,
        cached: () -> List<PlaybackProgress>,
    ): List<PlaybackProgress> {
        if (changes.isEmpty() || !mode(profileId).receive) return history.historyByEpisode()
        require(changes.all { it.profileId == profileId && (it.progress == null || it.progress?.animeId == it.animeId) })
        val byAnime = history.groupBy { it.animeId }.toMutableMap()
        val savedByAnime by lazy(LazyThreadSafetyMode.NONE) { cached().groupBy { it.animeId } }
        for ((animeId, pending) in changes.groupBy { it.animeId }) {
            if (!current()) break
            val title = TitleHistory(byAnime[animeId].orEmpty(), current, updates)
            byAnime[animeId] = title.merge(pending) { savedByAnime[animeId].orEmpty() }
        }
        return byAnime.values.flatten().distinctLatestByEpisode()
    }

    private inner class TitleHistory(
        remote: List<PlaybackProgress>,
        private val current: () -> Boolean,
        private val updates: MutableMap<PendingPlaybackChange, PendingPlaybackChange?>,
    ) {
        private val entries = remote.toMutableList()
        private val local = mutableListOf<PlaybackProgress>()
        private var canSave = true

        suspend fun merge(
            pending: List<PendingPlaybackChange>,
            cached: () -> List<PlaybackProgress>,
        ): List<PlaybackProgress> {
            for (reset in pending.filter { it.progress == null }) {
                if (!current()) break
                if (!reconcileReset(reset, cached)) canSave = false
            }
            // Compare every change against the same site snapshot, never a local voice or cached rewatch.
            val snapshot = entries.toList()
            for (change in pending) {
                val progress = change.progress ?: continue
                if (!current()) break
                reconcilePosition(change, progress, snapshot)
            }
            return historyEntries(entries, local).toList()
        }

        private suspend fun reconcilePosition(
            change: PendingPlaybackChange,
            progress: PlaybackProgress,
            snapshot: List<PlaybackProgress>,
        ) {
            val matching = snapshot.filter {
                if (change.targetedVideoIds.isEmpty()) it.matchesHistoryEpisode(progress)
                else it.videoId in change.targetedVideoIds
            }
            // The site omits the voice and reports timestamps and positions in whole seconds.
            if (matching.any { it.updatedAtMs / 1000 > progress.updatedAtMs / 1000 }) {
                updates[change] = null
                return
            }
            val reflected = matching.filter {
                it.updatedAtMs / 1000 == progress.updatedAtMs / 1000 &&
                    it.positionMs / 1000 == progress.positionMs / 1000
            }
            if (reflected.isEmpty()) {
                entries.removeAll(matching.toSet())
                local += progress
            }
            val remaining = sendMissingMirrors(change, progress, reflected)
            acknowledgePosition(change, remaining, reflected.isNotEmpty())
        }

        private suspend fun sendMissingMirrors(
            change: PendingPlaybackChange,
            progress: PlaybackProgress,
            reflected: List<PlaybackProgress>,
        ): List<Long> {
            val explicit = change.targetedVideoIds.isNotEmpty()
            if (change.sent) return emptyList()
            // A response for one player does not acknowledge failed writes to its mirrors.
            return change.videoIds.filter { id ->
                if (reflected.any { it.videoId == id }) return@filter false
                if (!canSave || !current()) return@filter true
                // Manual episode edits are explicit. The send switch applies to automatic positions.
                val access = mode(change.profileId)
                val allowed = if (explicit) access.receive else access.send
                !allowed || !attempt { save(change.profileId, progress.copy(videoId = id)) }
            }
        }

        private fun acknowledgePosition(change: PendingPlaybackChange, remaining: List<Long>, reflected: Boolean) {
            if (current() && remaining.isEmpty() && reflected) {
                updates[change] = null
            } else if (current() && !change.sent && remaining != change.videoIds) {
                updates[change] = change.copy(videoIds = remaining, sent = remaining.isEmpty())
            }
        }

        private suspend fun reconcileReset(reset: PendingPlaybackChange, cached: () -> List<PlaybackProgress>): Boolean {
            val targets = reset.targetedVideoIds.toSet()
            val stale = entries.filter { it.clearedByHistoryReset(reset.changedAtMs / 1000, targets) }
            entries.removeAll(stale.toSet())
            val staleIds = stale.mapTo(mutableSetOf()) { it.videoId }
            val superseded = reset.protectRewatches(targets, staleIds, cached)
            val acknowledged = reset.acknowledgedResetIds
            val known = reset.resetTargets(targets, staleIds, superseded, acknowledged)
            val ids = known.filterNot { it in acknowledged }
            if (stale.isEmpty() && ids.isEmpty()) {
                updates[reset] = null
                return true
            }
            val success = deleteTargets(reset.profileId, ids)
            if (current()) {
                // Persist newly discovered IDs on failure too. A retry may see a different page.
                val next = reset.copy(
                    videoIds = known, sent = false, acknowledgedVideoIds = known.filter { it in acknowledged },
                    supersededVideoIds = superseded.toList(),
                )
                val replacement = if (success) next.markHistorySent() else next
                if (replacement != reset) updates[reset] = replacement
            }
            return success
        }

        private suspend fun deleteTargets(profileId: Long, ids: List<Long>): Boolean {
            if (ids.isEmpty()) return true
            if (!current() || !mode(profileId).receive) return false
            return attempt { delete(profileId, ids) }
        }

        private fun PendingPlaybackChange.protectRewatches(
            targets: Set<Long>,
            staleIds: Set<Long>,
            cached: () -> List<PlaybackProgress>,
        ): Set<Long> {
            // A later watch can be followed by an older snapshot from another mirror.
            // Its ID remains protected for this reset, independently of delete acknowledgements.
            val newerIds = entries.mapNotNullTo(mutableSetOf()) { row ->
                row.videoId.takeIf { it > 0L && (targets.isEmpty() || it in targets) }
            }
            val superseded = supersededVideoIds.toMutableSet()
            val reverted = staleIds.intersect(superseded) - newerIds
            if (reverted.isNotEmpty()) cached().filterTo(local) {
                it.videoId in reverted && it.updatedAtMs / 1000 > changedAtMs / 1000
            }
            superseded += newerIds
            return superseded
        }

        private fun PendingPlaybackChange.resetTargets(
            targets: Set<Long>,
            staleIds: Set<Long>,
            superseded: Set<Long>,
            acknowledged: Set<Long>,
        ): List<Long> = (videoIds + staleIds).filter {
            it > 0L && (it !in superseded || it in acknowledged) && (targets.isEmpty() || it in targets)
        }.distinct()
    }

    private suspend fun attempt(request: suspend () -> Boolean): Boolean = try {
        request()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        false // Retain the mutation for the next refresh.
    }
}

// The site rounds to whole seconds and may omit duration. Restore only details
// of the very same save. A real rewatch or deletion still wins unconditionally.
fun List<PlaybackProgress>.withLocalPrecision(local: () -> List<PlaybackProgress>): List<PlaybackProgress> {
    val tiedTimes = groupingBy { it.updatedAtMs }.eachCount().filterValues { it > 1 }.keys
    // Check the two extremes hidden by whole-second truncation. Preserve
    // precision even for a threshold the user may select after this sync.
    fun PlaybackProgress.needsPrecision() = durationMs <= 0L || updatedAtMs in tiedTimes ||
        watchedThresholdsDiffer(positionMs, durationMs + 999, positionMs + 999, durationMs)
    if (none { it.needsPrecision() }) return this
    val byVideo = local().filter { it.videoId > 0L }.associateBy { it.animeId to it.videoId }
    return map { entry ->
        if (!entry.needsPrecision()) return@map entry
        val saved = byVideo[entry.animeId to entry.videoId] ?: return@map entry
        entry.restorePrecision(saved, entry.updatedAtMs in tiedTimes)
    }
}

private fun PlaybackProgress.restorePrecision(saved: PlaybackProgress, tied: Boolean): PlaybackProgress {
    if (updatedAtMs != saved.updatedAtMs / 1000 * 1000 || positionMs != saved.positionMs / 1000 * 1000) return this
    val crossedThreshold = durationMs == saved.durationMs / 1000 * 1000 &&
        watchedThresholdsDiffer(positionMs, durationMs, saved.positionMs, saved.durationMs)
    val restoreProgress = saved.durationMs > 0L && (durationMs == 0L || crossedThreshold)
    val time = if (tied) saved.updatedAtMs else updatedAtMs
    return if (restoreProgress) copy(updatedAtMs = time, positionMs = saved.positionMs, durationMs = saved.durationMs)
    else copy(updatedAtMs = time)
}
