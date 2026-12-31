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
            val entries = byAnime[animeId].orEmpty().toMutableList()
            val local = mutableListOf<PlaybackProgress>()
            var canSave = true
            for (reset in pending.filter { it.progress == null }) {
                if (!current()) break
                val complete = reconcileReset(reset, entries, current, updates) { staleIds ->
                    // The cached rewatch is local evidence only. It cannot confirm a pending upload.
                    savedByAnime[animeId].orEmpty().filterTo(local) {
                        it.videoId in staleIds && it.updatedAtMs / 1000 > reset.changedAtMs / 1000
                    }
                }
                if (!complete) canSave = false
            }
            // The site omits the voice and reports timestamps and positions in whole seconds.
            // Compare against the site snapshot, never against a different local voice.
            val snapshot = entries.toList()
            for (change in pending) {
                val progress = change.progress ?: continue
                if (!current()) break
                val matching = snapshot.filter {
                    if (change.targetedVideoIds.isEmpty()) it.matchesHistoryEpisode(progress)
                    else it.videoId in change.targetedVideoIds
                }
                if (matching.any { it.updatedAtMs / 1000 > progress.updatedAtMs / 1000 }) {
                    updates[change] = null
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
                // Manual episode edits are explicit. The send switch applies to automatic positions.
                val explicit = change.targetedVideoIds.isNotEmpty()
                val remaining = if (change.sent) emptyList() else change.videoIds.filter { id ->
                    reflected.none { it.videoId == id } &&
                        (!canSave || !current() || !(if (explicit) mode(profileId).receive else mode(profileId).send) ||
                            !attempt { save(profileId, progress.copy(videoId = id)) })
                }
                if (current() && remaining.isEmpty() && reflected.isNotEmpty()) {
                    updates[change] = null
                } else if (current() && !change.sent && remaining != change.videoIds) {
                    updates[change] = change.copy(videoIds = remaining, sent = remaining.isEmpty())
                }
            }
            byAnime[animeId] = historyEntries(entries, local).toList()
        }
        return byAnime.values.flatten().distinctLatestByEpisode()
    }

    private suspend fun reconcileReset(
        reset: PendingPlaybackChange,
        entries: MutableList<PlaybackProgress>,
        current: () -> Boolean,
        updates: MutableMap<PendingPlaybackChange, PendingPlaybackChange?>,
        retainRewatches: (Set<Long>) -> Unit,
    ): Boolean {
        val targets = reset.targetedVideoIds.toSet()
        val stale = entries.filter { it.clearedByHistoryReset(reset.changedAtMs / 1000, targets) }
        entries.removeAll(stale.toSet())
        // A later watch can be followed by an older snapshot from another mirror.
        // Its ID remains protected for this reset, independently of delete acknowledgements.
        val newerIds = entries.mapNotNullTo(mutableSetOf()) { row ->
            row.videoId.takeIf { it > 0L && (targets.isEmpty() || it in targets) }
        }
        val superseded = reset.supersededVideoIds.toMutableSet()
        val staleIds = stale.mapTo(mutableSetOf()) { it.videoId }
        val reverted = staleIds.intersect(superseded) - newerIds
        if (reverted.isNotEmpty()) retainRewatches(reverted)
        superseded += newerIds
        val acknowledged = reset.acknowledgedResetIds
        val known = (reset.videoIds + staleIds).filter {
            it > 0L && (it !in superseded || it in acknowledged) && (targets.isEmpty() || it in targets)
        }.distinct()
        val ids = known.filterNot { it in acknowledged }
        if (stale.isEmpty() && ids.isEmpty()) {
            updates[reset] = null
            return true
        }
        val success = ids.isEmpty() ||
            (current() && mode(reset.profileId).receive && attempt { delete(reset.profileId, ids) })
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
        if (entry.updatedAtMs != saved.updatedAtMs / 1000 * 1000 ||
            entry.positionMs != saved.positionMs / 1000 * 1000
        ) return@map entry
        val crossedThreshold = entry.durationMs == saved.durationMs / 1000 * 1000 &&
            watchedThresholdsDiffer(entry.positionMs, entry.durationMs, saved.positionMs, saved.durationMs)
        val restoreProgress = saved.durationMs > 0L && (entry.durationMs == 0L || crossedThreshold)
        entry.copy(
            updatedAtMs = if (entry.updatedAtMs in tiedTimes) saved.updatedAtMs else entry.updatedAtMs,
            positionMs = if (restoreProgress) saved.positionMs else entry.positionMs,
            durationMs = if (restoreProgress) saved.durationMs else entry.durationMs,
        )
    }
}
