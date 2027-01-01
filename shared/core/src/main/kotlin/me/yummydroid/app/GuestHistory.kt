package me.yummydroid.app

import me.yummydroid.app.data.PlaybackProgress
import me.yummydroid.app.data.progressSyncKey

data class LocalWatchHistoryMergePrompt(
    val profileId: Long,
    val entryCount: Int,
    val entries: List<PlaybackProgress>,
)

// A confirmation belongs to a single committed session, even when the new
// credentials identify the same viewer. Failed authentication never commits.
class GuestHistorySession {
    private var generation = Any()
    private var transfer: GuestHistoryTransfer? = null

    fun commit(previous: Long?, owner: Long?, origin: ViewerActivation) {
        clear()
        if (origin == ViewerActivation.Interactive && previous == null && owner != null && owner > 0) {
            transfer = GuestHistoryTransfer(owner)
        }
    }

    fun clear() {
        generation = Any()
        transfer = null
    }

    fun refresh() = Refresh(this, generation, transfer, null)

    fun answer(offer: LocalWatchHistoryMergePrompt, accept: Boolean, canSend: Boolean): Refresh? {
        val active = transfer ?: return null
        val consent = active.answer(offer, accept && canSend) ?: return null
        return Refresh(this, generation, active, consent)
    }

    class Refresh internal constructor(
        private val session: GuestHistorySession,
        private val generation: Any,
        private val transfer: GuestHistoryTransfer?,
        private val approval: GuestHistoryTransfer.Approval?,
    ) {
        val isCurrent: Boolean get() = session.generation === generation
        val prompt: LocalWatchHistoryMergePrompt? get() = if (isCurrent) transfer?.prompt else null

        suspend fun reconcile(
            remote: List<PlaybackProgress>,
            current: (Long) -> Boolean,
            readGuest: suspend () -> List<PlaybackProgress>,
            save: suspend (PlaybackProgress) -> Boolean,
        ): List<PlaybackProgress> {
            if (!isCurrent) return remote
            return transfer?.reconcile(
                remote, approval, { owner -> isCurrent && current(owner) }, readGuest, save,
            ) ?: remote
        }
    }
}

internal class GuestHistoryTransfer(private val profileId: Long) {
    var prompt: LocalWatchHistoryMergePrompt? = null
        private set
    private var finished = false

    // Only the refresh launched by the confirmation dialog receives this object.
    // If loading fails or is cancelled, a later refresh has no permission to send.
    class Approval internal constructor(
        private val owner: GuestHistoryTransfer,
        private var entries: Set<PlaybackProgress>?,
    ) {
        @Synchronized
        internal fun consume(request: GuestHistoryTransfer): Set<PlaybackProgress>? {
            if (owner !== request) return null
            return entries.also { entries = null }
        }
    }

    fun answer(offer: LocalWatchHistoryMergePrompt, accept: Boolean): Approval? {
        if (offer !== prompt || finished) return null
        prompt = null
        finished = true
        return if (accept) Approval(this, offer.entries.toSet()) else null
    }

    // Only call after a complete fetch. Answering the prompt schedules another
    // fetch; no row can be submitted from the snapshot that produced the prompt.
    suspend fun reconcile(
        remote: List<PlaybackProgress>,
        approval: Approval?,
        current: (Long) -> Boolean,
        readGuest: suspend () -> List<PlaybackProgress>,
        save: suspend (PlaybackProgress) -> Boolean,
    ): List<PlaybackProgress> {
        if (prompt != null || !current(profileId)) return remote
        val consent = if (approval != null) approval.consume(this) ?: return remote else null
        if (consent == null && finished) return remote
        val guest = readGuest()
        if (!current(profileId)) return remote
        val rows = approvedRows(guest, remote, consent) ?: return remote
        return remote + sendApproved(rows, current, save)
    }

    private suspend fun sendApproved(
        rows: List<PlaybackProgress>,
        current: (Long) -> Boolean,
        save: suspend (PlaybackProgress) -> Boolean,
    ): List<PlaybackProgress> {
        val accepted = mutableListOf<PlaybackProgress>()
        for (row in rows) {
            if (!current(profileId) || !save(row)) break
            accepted += row
        }
        return accepted
    }

    private fun approvedRows(
        guest: List<PlaybackProgress>,
        remote: List<PlaybackProgress>,
        consent: Set<PlaybackProgress>?,
    ): List<PlaybackProgress>? {
        // Another refresh may have finished or published a prompt while reading the guest snapshot.
        if ((consent == null && finished) || prompt != null) return null
        val rows = eligible(guest, remote).filter { consent == null || it in consent }
        if (rows.isEmpty()) finished = true
        else if (consent == null) prompt = LocalWatchHistoryMergePrompt(profileId, rows.size, rows)
        else return rows
        return null
    }

    private fun eligible(guest: List<PlaybackProgress>, remote: List<PlaybackProgress>): List<PlaybackProgress> {
        val latest = remote.groupBy { it.animeId }.mapValues { (_, rows) -> rows.maxOf { it.updatedAtMs } }
        val byVideo = remote.filter { it.videoId > 0 }.groupBy { it.videoId }
        // The API records timestamps and positions in whole seconds.
        return supplementalLocalHistoryEntries(guest, remote)
            .filter { local ->
                val last = latest[local.animeId]
                (last == null || local.updatedAtMs / 1000 > last / 1000) &&
                    byVideo[local.videoId].orEmpty().none { it.positionMs / 1000 >= local.positionMs / 1000 }
            }
            .sortedByDescending { it.updatedAtMs }
            .distinctBy { it.videoId }
            .asReversed()
    }
}

fun supplementalLocalHistoryEntries(
    localHistory: List<PlaybackProgress>,
    remoteHistory: List<PlaybackProgress>,
): List<PlaybackProgress> {
    val remoteByEpisode = remoteHistory.bestProgressBy(PlaybackProgress::progressSyncKey)
    val remoteByAnime = remoteHistory.bestProgressBy { it.animeId }
    return localHistory.filter { local ->
        local.animeId > 0L && local.videoId > 0L &&
            local.canSupplementEpisode(remoteByEpisode[local.progressSyncKey()]) &&
            local.canAdvanceAnime(remoteByAnime[local.animeId])
    }
}

private fun <K> List<PlaybackProgress>.bestProgressBy(
    key: (PlaybackProgress) -> K,
): Map<K, PlaybackProgress> {
    return groupingBy(key).reduce { _, best, entry ->
        if (progressAdvanceComparator.compare(entry, best) > 0) entry else best
    }
}

private val progressAdvanceComparator = compareBy<PlaybackProgress>(
    { progress -> if (progress.episodeNumberOrNull() != null) 1 else 0 },
    { progress -> progress.episodeNumberOrNull() ?: Double.NEGATIVE_INFINITY },
    { progress -> progress.positionMs },
    { progress -> progress.updatedAtMs },
)

private fun PlaybackProgress.canSupplementEpisode(remote: PlaybackProgress?): Boolean {
    if (remote == null) return true
    return positionMs > remote.positionMs ||
        (positionMs == remote.positionMs && updatedAtMs > remote.updatedAtMs)
}

private fun PlaybackProgress.canAdvanceAnime(remote: PlaybackProgress?): Boolean {
    if (remote == null) return true
    val localEpisode = episodeNumberOrNull()
    val remoteEpisode = remote.episodeNumberOrNull()
    return when {
        localEpisode != null && remoteEpisode != null && localEpisode != remoteEpisode -> {
            localEpisode > remoteEpisode
        }
        progressSyncKey() == remote.progressSyncKey() || localEpisode != null && localEpisode == remoteEpisode -> {
            canSupplementEpisode(remote)
        }
        else -> false
    }
}

private fun PlaybackProgress.episodeNumberOrNull(): Double? = episode.trim().toDoubleOrNull()
