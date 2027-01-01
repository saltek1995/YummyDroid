package me.yummydroid.app

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.yummydroid.app.data.UserAnimeMark

typealias LibraryIndexUpdate = (profileId: Long, session: Long) -> (Map<Long, UserAnimeMark>) -> Unit

data class CardMarksViewer(
    val profileId: Long?,
    val revision: Long,
    val offline: Boolean = false,
    val loading: Boolean = false,
) {
    internal val account get() = profileId to revision
}

data class CardMarksSnapshot(
    val marks: Map<Long, UserAnimeMark> = emptyMap(),
    val ready: Boolean = false,
    val complete: Boolean = false,
)

/** One index per viewer session. Only membership is held here, never titles or images. */
class ClientCardMarks(
    private val viewer: () -> CardMarksViewer,
    private val onSnapshot: (CardMarksSnapshot) -> Unit,
    private val fetchMarks: suspend (Long) -> Map<Long, UserAnimeMark>,
    private val onLoadFailure: (Throwable) -> Unit = {},
    private val readCachedMarks: suspend (Long) -> Map<Long, UserAnimeMark>? = { null },
    private val saveCachedMarks: ((Long, Map<Long, UserAnimeMark>) -> Unit)? = null,
    private val onIndexAccepted: (Long, Map<Long, UserAnimeMark>, Set<Long>) -> Unit = { _, _, _ -> },
) {
    private var account: Pair<Long?, Long>? = null
    private var loading = Mutex()
    private var sequence = 0L
    private var indexRevision = 0L
    private val lastChange = mutableMapOf<Long, Long>()
    private var loaded = false
    private var cacheRestored = false
    private var snapshotReady = false
    private var baselineComplete = false
    private var baseline: Map<Long, UserAnimeMark> = emptyMap()
    // Empty marks are tombstones: a removed mark must not reappear from an older bulk response.
    private val overrides = mutableMapOf<Long, UserAnimeMark>()
    private val confirmedOverrides = mutableMapOf<Long, UserAnimeMark>()
    private data class Snapshot(val key: Pair<Long?, Long>, val marks: Map<Long, UserAnimeMark>)
    private val pendingWrites = Channel<Snapshot>(Channel.CONFLATED)
    private var persistedMarks: Map<Long, UserAnimeMark>? = null

    fun bindViewer() {
        val key = viewer().account
        if (account != key) {
            account = key
            // A previous viewer's hung request cannot block this session.
            loading = Mutex()
            indexRevision = ++sequence
            lastChange.clear()
            loaded = false
            cacheRestored = false
            snapshotReady = false
            baselineComplete = false
            baseline = emptyMap()
            pendingWrites.tryReceive()
            persistedMarks = null
            overrides.clear()
            confirmedOverrides.clear()
            publish(key)
        }
    }

    suspend fun observe(changes: Flow<CardMarksViewer>) = coroutineScope {
        if (saveCachedMarks != null) launch { writeCachedMarks() }
        changes.distinctUntilChanged().collectLatest { synchronize() }
    }

    suspend fun synchronize(refresh: Boolean = false) {
        bindViewer()
        val key = checkNotNull(account)
        val revision = indexRevision
        loading.withLock {
            if (isCurrent(key) && revision == indexRevision) load(key, refresh)
        }
    }

    private suspend fun load(key: Pair<Long?, Long>, refresh: Boolean) {
        val revision = indexRevision
        val profileId = key.first
        if (profileId == null) {
            snapshotReady = !viewer().loading
            publish(key)
            return
        }
        if (!cacheRestored && !restoreCache(profileId, key, revision)) return
        if (viewer().offline) {
            snapshotReady = true
            publish(key)
            return
        }
        if ((loaded && !refresh) || viewer().loading) return
        refreshIndex(profileId, key, revision, refresh)
    }

    private suspend fun restoreCache(profileId: Long, key: Pair<Long?, Long>, revision: Long): Boolean {
        val cached = try {
            readCachedMarks(profileId)
        } catch (failure: Throwable) {
            if (failure is CancellationException) throw failure
            onLoadFailure(failure)
            null
        }
        currentCoroutineContext().ensureActive()
        if (!isCurrent(key) || revision != indexRevision) return false
        baseline = cached.orEmpty()
        persistedMarks = cached
        baselineComplete = cached != null
        cacheRestored = true
        snapshotReady = cached != null
        publish(key)
        return true
    }

    private suspend fun refreshIndex(profileId: Long, key: Pair<Long?, Long>, revision: Long, refresh: Boolean) {
        // Initial load (including retries) fills unknown entries. Keep single-title responses
        // obtained while the account index was unavailable until a subsequent refresh.
        val applyIndex = indexReceiver(profileId, key.second, initial = !baselineComplete && !refresh)
        try {
            val marks = fetchMarks(profileId)
            currentCoroutineContext().ensureActive()
            applyIndex(marks)
        } catch (failure: Throwable) {
            if (failure is CancellationException) throw failure
            if (isCurrent(key) && revision == indexRevision) {
                snapshotReady = true
                publish(key)
                onLoadFailure(failure)
            }
        }
    }

    /** Capture ordering before I/O, including when a library page supplies the full index. */
    fun beginIndex(profileId: Long, revision: Long) = indexReceiver(profileId, revision, initial = false)

    private fun indexReceiver(
        profileId: Long, revision: Long, initial: Boolean,
    ): (Map<Long, UserAnimeMark>) -> Unit {
        val key = profileId to revision
        if (viewer().account != key) return {}
        bindViewer()
        val started = ++sequence
        return apply@{ marks ->
            if (!isCurrent(key) || started <= indexRevision) return@apply
            indexRevision = started
            if (!initial) discardOlderOverrides(started)
            baseline = marks
            baselineComplete = true
            cacheRestored = true
            loaded = true
            snapshotReady = true
            publish(key, persist = true)
            if (!initial && isCurrent(key)) onIndexAccepted(profileId, marks, lastChange.keys.toSet())
        }
    }

    // A newer site snapshot may include changes from a different device. Keep only
    // concurrent reads/edits and unconfirmed optimistic changes above that snapshot.
    private fun discardOlderOverrides(started: Long) {
        val changes = lastChange.iterator()
        while (changes.hasNext()) {
            val (id, changed) = changes.next()
            if (changed > started || overrides[id] != confirmedOverrides[id]) continue
            overrides.remove(id)
            confirmedOverrides.remove(id)
            changes.remove()
        }
    }

    fun recordMark(
        profileId: Long,
        animeId: Long,
        mark: LoadState<UserAnimeMark?>,
        confirmed: LoadState<UserAnimeMark?> = mark,
    ) {
        if (viewer().profileId != profileId || animeId <= 0) return
        bindViewer()
        val key = checkNotNull(account)
        if (confirmed is LoadState.Ready) confirmedOverrides[animeId] = confirmed.data ?: UserAnimeMark()
        when (mark) {
            is LoadState.Ready -> overrides[animeId] = mark.data ?: UserAnimeMark()
            is LoadState.Error, LoadState.Loading -> {
                // A cancelled first edit can revert to an unknown value before the first read.
                if (mark === LoadState.Loading && overrides[animeId] == confirmedOverrides[animeId]) return
                val previous = confirmedOverrides[animeId]
                if (previous != null) overrides[animeId] = previous else overrides.remove(animeId)
            }
        }
        lastChange[animeId] = ++sequence
        publish(key, persist = confirmed is LoadState.Ready)
    }

    private fun isCurrent(key: Pair<Long?, Long>) = account == key && viewer().account == key

    private fun mergedMarks(changes: Map<Long, UserAnimeMark>): Map<Long, UserAnimeMark> =
        if (changes.isEmpty()) baseline else buildMap(baseline.size + changes.size) {
            putAll(baseline)
            for ((id, mark) in changes) {
                if (mark.list == null && !mark.isFavorite) remove(id) else put(id, mark)
            }
        }

    private fun publish(key: Pair<Long?, Long>, persist: Boolean = false) {
        if (!isCurrent(key)) return
        val marks = mergedMarks(overrides)
        onSnapshot(CardMarksSnapshot(marks, snapshotReady, baselineComplete))
        if (!persist || saveCachedMarks == null || key.first == null) return
        if (!cacheRestored || !baselineComplete) return
        val confirmed = if (confirmedOverrides == overrides) marks else mergedMarks(confirmedOverrides)
        pendingWrites.trySend(Snapshot(key, confirmed))
    }

    // One consumer survives refresh cancellations. Compare snapshots here, after the previous write,
    // so reverting a mark while its write is in flight still persists the reversal.
    suspend fun writeCachedMarks() {
        val save = saveCachedMarks ?: return
        for (snapshot in pendingWrites) {
            val profileId = snapshot.key.first ?: continue
            if (!isCurrent(snapshot.key) || snapshot.marks == persistedMarks) continue
            persistSnapshot(profileId, snapshot, save)
        }
    }

    private suspend fun persistSnapshot(
        profileId: Long,
        snapshot: Snapshot,
        save: (Long, Map<Long, UserAnimeMark>) -> Unit,
    ) {
        val (key, marks) = snapshot
        try {
            val saved = withContext(Dispatchers.IO) {
                if (viewer().account != key) return@withContext false
                save(profileId, marks)
                true
            }
            if (saved && isCurrent(key)) persistedMarks = marks
        } catch (failure: Throwable) {
            if (failure is CancellationException) throw failure
            if (isCurrent(key)) {
                persistedMarks = null
                onLoadFailure(failure)
            }
        }
    }
}
