package me.yummydroid.app

import me.yummydroid.app.data.normalizedHistoryByTitle
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import me.yummydroid.app.data.PlaybackProgress

// Only a complete response is authoritative. A failed fetch may return null
// after arranging a platform retry. An empty list means the site was cleared.
suspend fun refreshAccountHistory(
    profileId: Long,
    refresh: GuestHistorySession.Refresh,
    active: () -> Boolean,
    fetch: suspend (current: () -> Boolean) -> List<PlaybackProgress>?,
    resolvePending: suspend (remote: List<PlaybackProgress>, current: () -> Boolean) -> ReconciledHistory,
    readGuest: suspend () -> List<PlaybackProgress>,
    saveGuest: suspend (row: PlaybackProgress, current: () -> Boolean) -> Boolean,
    commit: suspend (snapshot: ReconciledHistory, current: () -> Boolean) -> Boolean,
    publish: suspend (
        rows: List<PlaybackProgress>,
        prompt: LocalWatchHistoryMergePrompt?,
        current: () -> Boolean,
    ) -> Boolean,
): Boolean {
    val context = currentCoroutineContext()
    // Adapters recheck this guard after acquiring a lock or changing dispatchers.
    fun current(): Boolean {
        context.ensureActive()
        return refresh.isCurrent && active()
    }

    suspend fun prepareSnapshot(): ReconciledHistory? {
        if (!current()) return null
        val remote = fetch(::current)
        if (!current() || remote == null) return null
        return resolvePending(remote, ::current)
    }

    val prepared = prepareSnapshot() ?: return false
    if (!current()) return false
    val rows = refresh.reconcile(
        remote = prepared.rows,
        current = { owner -> owner == profileId && current() },
        readGuest = readGuest,
        save = { saveGuest(it, ::current) },
    )
    if (!current()) return false
    val snapshot = ReconciledHistory(
        rows.normalizedHistoryByTitle().values.flatten(),
        prepared.acknowledgements,
    )
    if (!commit(snapshot, ::current) || !current()) return false
    return publish(snapshot.rows, refresh.prompt, ::current)
}
