package me.yummydroid.app

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import me.yummydroid.app.data.PlaybackProgress
import me.yummydroid.app.data.PlaybackProgressStorage

/** The history tab and account refresh can fetch the same stale snapshot concurrently. */
internal class PendingHistorySync(
    private val storage: PlaybackProgressStorage,
    save: suspend (Long, PlaybackProgress) -> Boolean,
    delete: suspend (Long, List<Long>) -> Boolean,
    private val delivery: ClientProgressDelivery = ClientProgressDelivery(),
) {
    private val lock = Mutex()
    private val resolver = AccountHistorySync(storage::historyMode, save, delete)

    suspend fun prepare(
        profileId: Long,
        remote: List<PlaybackProgress>,
        revision: Long,
        active: () -> Boolean,
    ): ReconciledHistory = lock.withLock {
        val viewer = storage.viewer
        if (viewer.profileId != profileId) return@withLock ReconciledHistory(remote)
        // Both the history tab and the account refresh can race a player or CAPTCHA retry.
        delivery.awaitRecorded()
        if (viewer !== storage.viewer || !active() || storage.readHistoryRevision() != revision) {
            return@withLock ReconciledHistory(remote)
        }
        val (changes, cached) = withContext(Dispatchers.IO) {
            storage.pendingChanges(profileId) to storage.readForProfile(profileId)
        }
        resolver.prepare(profileId, remote, { cached }, changes) {
            viewer === storage.viewer && active() && storage.readHistoryRevision() == revision
        }
    }

    suspend fun commit(
        profileId: Long,
        snapshot: ReconciledHistory,
        revision: Long,
        active: () -> Boolean,
    ): Long? = withContext(Dispatchers.IO) {
        storage.commitAccountHistory(profileId, revision, snapshot.rows, snapshot.acknowledgements, active)
    }

    suspend fun reconcile(
        profileId: Long,
        remote: List<PlaybackProgress>,
        revision: Long,
        committed: (Long) -> Unit = {},
        active: () -> Boolean,
    ): List<PlaybackProgress> {
        val snapshot = prepare(profileId, remote, revision, active)
        commit(profileId, snapshot, revision, active)?.let(committed)
        return snapshot.rows
    }
}
