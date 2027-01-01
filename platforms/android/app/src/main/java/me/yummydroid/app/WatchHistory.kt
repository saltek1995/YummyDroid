package me.yummydroid.app

import me.yummydroid.app.data.SiteHistoryMode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import me.yummydroid.app.data.Anime
import me.yummydroid.app.data.PendingPlaybackChange
import me.yummydroid.app.data.PlaybackProgress
import me.yummydroid.app.data.PlaybackProgressStorage
import me.yummydroid.app.data.PlaybackSelection
import me.yummydroid.app.data.distinctLatestByEpisode
import me.yummydroid.app.data.toAnimeSummary

// WatchHistoryRuntime
internal sealed interface WatchHistoryResolution {
    data class Ready(
        val anime: List<Anime>,
        val progress: Map<Long, PlaybackProgress> = emptyMap(),
        val startedThrough: Map<Long, Int> = emptyMap(),
    ) : WatchHistoryResolution

    data class Failed(val cause: Throwable) : WatchHistoryResolution
}

internal class WatchHistoryCoordinator(
    readProgress: () -> List<PlaybackProgress>,
    saveProgressIfNewer: (PlaybackProgress) -> Unit,
    replaceProgressHistory: (List<PlaybackProgress>) -> Unit = { history ->
        history.forEach(saveProgressIfNewer)
    },
    readHistoryRevision: () -> Long = { 0L },
    replaceHistoryIfRevision: (List<PlaybackProgress>, Long) -> Long? = { history, _ ->
        replaceProgressHistory(history)
        readHistoryRevision()
    },
    replaceAnimeProgressHistory: (Long, List<PlaybackProgress>) -> Unit = { _, history ->
        history.forEach(saveProgressIfNewer)
    },
    replaceAnimeHistoryIfRevision: (Long, List<PlaybackProgress>, Long) -> Long? = { animeId, history, _ ->
        replaceAnimeProgressHistory(animeId, history)
        readHistoryRevision()
    },
    readCachedAnime: (Collection<Long>) -> Map<Long, Anime>,
    saveCachedAnime: (Anime) -> Unit,
    fetchHistoryPage: suspend (limit: Int, offset: Int) -> List<PlaybackProgress>,
    fetchAnimeSummary: suspend (animeId: Long) -> Anime,
    ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    monotonicClockMs: () -> Long = System::currentTimeMillis,
    refreshIntervalMs: Long = BROWSE_REMOTE_REFRESH_INTERVAL_MS,
    private val pendingSync: PendingHistorySync? = null,
) {
    val refreshState = WatchHistoryRefreshState(monotonicClockMs, refreshIntervalMs)
    private val progressSync = WatchHistoryProgressSync(
        readProgress = readProgress,
        saveProgressIfNewer = saveProgressIfNewer,
        replaceProgressHistory = replaceProgressHistory,
        readHistoryRevision = readHistoryRevision,
        replaceHistoryIfRevision = replaceHistoryIfRevision,
        replaceAnimeProgressHistory = replaceAnimeProgressHistory,
        replaceAnimeHistoryIfRevision = replaceAnimeHistoryIfRevision,
        fetchHistoryPage = fetchHistoryPage,
        ioDispatcher = ioDispatcher,
    )
    private val animeResolver = WatchHistoryAnimeResolver(
        readCachedAnime = readCachedAnime,
        saveCachedAnime = saveCachedAnime,
        fetchAnimeSummary = fetchAnimeSummary,
        ioDispatcher = ioDispatcher,
    )

    suspend fun load(
        plan: WatchHistoryRefreshPlan,
        canUseRemote: () -> Boolean,
        onCachedSnapshot: (List<Anime>) -> Unit,
        shouldRetryRemoteFailure: (Throwable) -> Boolean,
        onPlaybackHistoryUpdated: () -> Unit = {},
        profileId: Long? = null,
        startRemote: () -> Boolean = canUseRemote,
    ): WatchHistoryResolution? {
        publishLocalHistory(plan, onCachedSnapshot)
        val historyRevision = readHistoryRevision()
        val remoteEnabled = startRemote()
        val remoteResult = if (remoteEnabled) {
            fetchRemoteHistory()
        } else {
            Result.success(emptyList())
        }
        val remoteFailure = remoteResult.exceptionOrNull()
        if (remoteFailure != null && shouldRetryRemoteFailure(remoteFailure)) return null

        val hasRemoteSnapshot = remoteEnabled && remoteResult.isSuccess
        if (!hasRemoteSnapshot || profileId == null || pendingSync == null) {
            return reconcileRemoteHistory(remoteResult, remoteEnabled, historyRevision, onPlaybackHistoryUpdated)
        }
        return pendingSync.reconcileViewerHistory(
            profileId, remoteResult.getOrThrow(), historyRevision, canUseRemote, onPlaybackHistoryUpdated,
        )
    }

    private suspend fun publishLocalHistory(plan: WatchHistoryRefreshPlan, onCachedSnapshot: (List<Anime>) -> Unit) {
        val localHistorySnapshot = readLatestLocalProgress()
        if (plan.showCachedSnapshot && localHistorySnapshot.isNotEmpty()) {
            onCachedSnapshot(readCachedAnimeSummaries(localHistorySnapshot))
        }
    }

    private suspend fun PendingHistorySync.reconcileViewerHistory(
        profileId: Long,
        remote: List<PlaybackProgress>,
        historyRevision: Long,
        canUseRemote: () -> Boolean,
        onPlaybackHistoryUpdated: () -> Unit,
    ): WatchHistoryResolution? {
        var committed: Long? = null
        if (!canUseRemote()) return null
        val entries = reconcile(profileId, remote, historyRevision, { committed = it }, canUseRemote)
        if (!canUseRemote()) return null
        if (committed == null) return resolveCurrentLocalHistory(onPlaybackHistoryUpdated)
        return reconcileRemoteHistory(Result.success(entries), true, historyRevision, onPlaybackHistoryUpdated, committed)
    }

    suspend fun reconcilePending(
        profileId: Long,
        entries: List<PlaybackProgress>,
        revision: Long,
        active: () -> Boolean,
    ): ReconciledHistory = pendingSync?.prepare(profileId, entries, revision, active) ?: ReconciledHistory(entries)

    suspend fun commitAccountHistory(
        profileId: Long,
        snapshot: ReconciledHistory,
        revision: Long,
        active: () -> Boolean,
    ): Long? = when {
        pendingSync != null -> pendingSync.commit(profileId, snapshot, revision, active)
        active() -> storeRemoteHistory(snapshot.rows, revision)
        else -> null
    }

    suspend fun readLatestLocalProgress(): List<PlaybackProgress> {
        return progressSync.readLatestLocalProgress()
    }

    suspend fun readCachedAnimeSummaries(history: List<PlaybackProgress>): List<Anime> {
        return animeResolver.readCachedAnimeSummaries(history)
    }

    suspend fun fetchRemoteHistory(): Result<List<PlaybackProgress>> {
        return progressSync.fetchRemoteHistory()
    }

    suspend fun reconcileRemoteHistory(
        remoteResult: Result<List<PlaybackProgress>>,
        canUseRemote: Boolean,
        expectedRevision: Long = readHistoryRevision(),
        onPlaybackHistoryUpdated: () -> Unit = {},
        committedRevision: Long? = null,
    ): WatchHistoryResolution {
        val remoteHistory = remoteResult.getOrDefault(emptyList())
        val reconciledRevision = committedRevision ?: if (canUseRemote && remoteResult.isSuccess) {
            storeRemoteHistory(remoteHistory, expectedRevision) ?: return resolveCurrentLocalHistory(onPlaybackHistoryUpdated)
        } else {
            expectedRevision
        }
        val localHistory = progressSync.readAllLocalProgress()
        onPlaybackHistoryUpdated()
        val selectedEntries = selectHistoryProgress(
            localHistory = localHistory,
            remoteHistory = remoteHistory,
            remoteFailed = remoteResult.isFailure,
            canUseRemote = canUseRemote,
        ) ?: return WatchHistoryResolution.Failed(
            remoteResult.exceptionOrNull() ?: IllegalStateException("Watch history is unavailable"),
        )
        val history = mergeWatchHistory(selectedEntries)
        val animes = resolveAnimeSummaries(history.latest)
        if (readHistoryRevision() != reconciledRevision) return resolveCurrentLocalHistory(onPlaybackHistoryUpdated)
        return WatchHistoryResolution.Ready(animes, history.progress, history.startedThrough)
    }

    private suspend fun resolveCurrentLocalHistory(onPlaybackHistoryUpdated: () -> Unit): WatchHistoryResolution.Ready {
        while (true) {
            val revision = readHistoryRevision()
            onPlaybackHistoryUpdated()
            val local = mergeWatchHistory(progressSync.readAllLocalProgress())
            val animes = resolveAnimeSummaries(local.latest)
            if (readHistoryRevision() == revision) return WatchHistoryResolution.Ready(
                animes, local.progress, local.startedThrough,
            )
        }
    }

    fun readHistoryRevision(): Long = progressSync.readHistoryRevision()

    suspend fun storeRemoteHistory(
        history: List<PlaybackProgress>,
        expectedRevision: Long = readHistoryRevision(),
    ): Long? = progressSync.storeRemoteHistory(history, expectedRevision)

    suspend fun storeRemoteAnimeHistory(
        animeId: Long,
        history: List<PlaybackProgress>,
        expectedRevision: Long = readHistoryRevision(),
    ): Long? = progressSync.storeRemoteAnimeHistory(animeId, history, expectedRevision)

    suspend fun resolveAnimeSummaries(history: List<PlaybackProgress>): List<Anime> {
        return animeResolver.resolveAnimeSummaries(history)
    }
}

// WatchHistoryAnimeResolver
internal class WatchHistoryAnimeResolver(
    private val readCachedAnime: (Collection<Long>) -> Map<Long, Anime>,
    private val saveCachedAnime: (Anime) -> Unit,
    private val fetchAnimeSummary: suspend (animeId: Long) -> Anime,
    private val ioDispatcher: CoroutineDispatcher,
) {
    suspend fun readCachedAnimeSummaries(history: List<PlaybackProgress>): List<Anime> {
        val cachedById = withContext(ioDispatcher) {
            readCachedAnime(history.map { it.animeId })
        }
        return history.toAnimeSummaries(cachedById)
    }

    suspend fun resolveAnimeSummaries(history: List<PlaybackProgress>): List<Anime> {
        val cachedById = withContext(ioDispatcher) {
            readCachedAnime(history.map { it.animeId }).toMutableMap()
        }
        val resolved = history.map { progress ->
            cachedById[progress.animeId] ?: runCatching {
                fetchAnimeSummary(progress.animeId)
            }.onSuccess { anime ->
                if (anime.id > 0L) {
                    withContext(ioDispatcher) { saveCachedAnime(anime) }
                    cachedById[anime.id] = anime
                }
            }.getOrElse { failure ->
                if (failure is CancellationException) throw failure
                progress.toAnimeSummary()
            }
        }
        return resolved.distinctBy { it.id }
    }
}

internal fun List<PlaybackProgress>.toAnimeSummaries(cachedById: Map<Long, Anime>): List<Anime> {
    return map { progress -> cachedById[progress.animeId] ?: progress.toAnimeSummary() }
        .distinctBy { it.id }
}

// WatchHistoryProgressSync
internal class WatchHistoryProgressSync(
    private val readProgress: () -> List<PlaybackProgress>,
    private val saveProgressIfNewer: (PlaybackProgress) -> Unit,
    private val replaceProgressHistory: (List<PlaybackProgress>) -> Unit = { history ->
        history.forEach(saveProgressIfNewer)
    },
    val readHistoryRevision: () -> Long = { 0L },
    private val replaceHistoryIfRevision: (List<PlaybackProgress>, Long) -> Long? = { history, _ ->
        replaceProgressHistory(history)
        readHistoryRevision()
    },
    private val replaceAnimeProgressHistory: (Long, List<PlaybackProgress>) -> Unit = { _, history ->
        history.forEach(saveProgressIfNewer)
    },
    private val replaceAnimeHistoryIfRevision: (Long, List<PlaybackProgress>, Long) -> Long? = { animeId, history, _ ->
        replaceAnimeProgressHistory(animeId, history)
        readHistoryRevision()
    },
    private val fetchHistoryPage: suspend (limit: Int, offset: Int) -> List<PlaybackProgress>,
    private val ioDispatcher: CoroutineDispatcher,
) {
    suspend fun readLatestLocalProgress(): List<PlaybackProgress> = withContext(ioDispatcher) {
        readProgress().latestHistoryByAnime()
    }

    suspend fun readAllLocalProgress(): List<PlaybackProgress> = withContext(ioDispatcher) {
        readProgress()
    }

    suspend fun fetchRemoteHistory(): Result<List<PlaybackProgress>> = runCatching {
        collectWatchHistoryPages(preserveVideoIds = true, fetchPage = fetchHistoryPage)
    }.onFailure { throwable ->
        if (throwable is CancellationException) throw throwable
    }

    suspend fun storeRemoteHistory(
        history: List<PlaybackProgress>,
        expectedRevision: Long = readHistoryRevision(),
    ): Long? = withContext(ioDispatcher) {
        replaceHistoryIfRevision(history, expectedRevision)
    }

    suspend fun storeRemoteAnimeHistory(
        animeId: Long,
        history: List<PlaybackProgress>,
        expectedRevision: Long = readHistoryRevision(),
    ): Long? = withContext(ioDispatcher) {
        replaceAnimeHistoryIfRevision(animeId, history, expectedRevision)
    }

}

internal class ProfilePlaybackHistoryCache {
    private var profileId: Long? = null
    private val historyByAnime = mutableMapOf<Long, List<PlaybackProgress>>()

    fun historyForAnime(profileId: Long?, animeId: Long): List<PlaybackProgress> {
        if (profileId == null || this.profileId != profileId) return emptyList()
        return historyByAnime[animeId].orEmpty()
    }

    fun replace(profileId: Long, history: List<PlaybackProgress>) {
        this.profileId = profileId
        historyByAnime.clear()
        historyByAnime.putAll(history.distinctLatestByEpisode().groupBy { it.animeId })
    }

    fun replaceAnime(profileId: Long, animeId: Long, history: List<PlaybackProgress>) {
        if (this.profileId != profileId) {
            this.profileId = profileId
            historyByAnime.clear()
        }
        historyByAnime[animeId] = history.filter { it.animeId == animeId }.distinctLatestByEpisode()
    }

    fun removeAnime(animeId: Long) {
        historyByAnime.remove(animeId)
    }

    fun clear() {
        profileId = null
        historyByAnime.clear()
    }
}

// PlaybackHistoryStateRuntime
internal class PlaybackHistoryStateRuntime(
    private val scope: CoroutineScope,
    private val uiState: MutableStateFlow<YummyDroidUiState>,
    private val playbackProgressStorage: PlaybackProgressStorage,
    private val watchHistoryCoordinator: WatchHistoryCoordinator,
    private val playbackProgressOperations: ClientProgressDelivery,
    private val playbackHistoryOperations: LatestStateOperationCoordinator,
    private val profilePlaybackHistoryCache: ProfilePlaybackHistoryCache,
    private val saveProgressToSite: suspend (Long, PlaybackProgress) -> Boolean,
    private val requestCaptchaRetry: (Throwable, suspend () -> Unit) -> Boolean,
    private val isActiveProfile: (Long) -> Boolean,
    private val onUploadFailure: () -> Unit = {},
) {
    private var notifiedViewer: PlaybackProgressStorage.Viewer? = null
    val historySession = GuestHistorySession()
    private val deviceHistory = ClientHistoryClear(
        scope, playbackProgressOperations, watchHistoryCoordinator.refreshState, playbackHistoryOperations, historySession,
    )

    fun historyMode(profileId: Long?) = playbackProgressStorage.historyMode(profileId)

    private fun persistHistoryMode(expected: ContentContext, mode: SiteHistoryMode): Boolean {
        val viewer = playbackProgressStorage.viewer
        val state = uiState.value
        if (state.contentContext() != expected || viewer.profileId != expected.profileId || expected.profileId == null) return false
        return state.historyMode != mode && playbackProgressStorage.setHistoryMode(viewer, mode)
    }

    fun setHistoryMode(expected: ContentContext, mode: SiteHistoryMode) {
        if (!persistHistoryMode(expected, mode)) return
        notifiedViewer = null
        playbackProgressOperations.cancelAll()
        watchHistoryCoordinator.refreshState.cancel(playbackHistoryOperations)
        if (!mode.receive) historySession.clear()
        uiState.update { current ->
            if (current.contentContext() != expected) current
            else current.copy(
                historyMode = mode, playbackHistoryLoading = false,
                localWatchHistoryMergePrompt = current.localWatchHistoryMergePrompt.takeIf { mode.receive },
            )
        }
        if (uiState.value.contentContext() == expected) syncPlaybackHistoryFromSite()
    }

    fun clearHistory(expected: ContentContext, cancelEdits: () -> Unit = {}, onFailure: () -> Unit = {}) {
        val viewer = playbackProgressStorage.viewer
        deviceHistory.clear(
            expected,
            current = {
                uiState.value.contentContext().takeIf { it.profileId == playbackProgressStorage.viewer.profileId }
            },
            cancelEdits = cancelEdits,
            eraseLocal = { playbackProgressStorage.clearIfCurrent(viewer) },
            onFailure = {
                uiState.update { it.copy(playbackHistoryLoading = false) }
                onFailure()
            },
        ) { cleared ->
            profilePlaybackHistoryCache.clear()
            ContinueWidgetHistory.synced(cleared.profileId, cleared.history.latest)
            uiState.update { state ->
                if (state.contentContext() != expected) state else state.copy(
                    playbackProgress = null, playbackHistory = cleared.history.latest, playbackHistoryLoading = false,
                    historyAnime = cleared.titles, historyProgress = cleared.history.progress,
                    historyStartedThrough = cleared.history.startedThrough, historyBrowseResult = null,
                    localWatchHistoryMergePrompt = cleared.guestOffer, shelfResume = null,
                    historyBrowseRevision = state.historyBrowseRevision + 1,
                )
            }
        }
    }

    fun switchProfile(profileId: Long?, restoreCachedSession: Boolean = false) {
        val previous = playbackProgressStorage.viewer
        playbackProgressStorage.switchProfile(profileId, restoreCachedSession)
        if (playbackProgressStorage.viewer === previous) return
        playbackProgressOperations.cancelAll()
        watchHistoryCoordinator.refreshState.cancel(playbackHistoryOperations)
        clearProfileState()
    }

    fun clearProfileState() {
        historySession.clear()
        profilePlaybackHistoryCache.clear()
    }

    fun syncPlaybackHistoryFromSite(
        refresh: GuestHistorySession.Refresh = historySession.refresh(),
        onManualRefresh: ((Boolean) -> Unit)? = null,
    ) {
        if (onManualRefresh != null && uiState.value.forcedOfflineMode) return
        val profileId = uiState.value.auth.profile?.id ?: return
        val viewer = playbackProgressStorage.viewer
        if (viewer.profileId != profileId) return
        val request = PlaybackHistorySyncRequest(viewer, refresh, onManualRefresh)
        watchHistoryCoordinator.refreshState.request(
            scope, playbackHistoryOperations,
            mode = if (onManualRefresh != null) HistoryRefreshMode.Manual else HistoryRefreshMode.Replace,
            ready = uiState.value.historyAnime is LoadState.Ready,
            current = { request.isCurrent(profileId) },
            canReceive = { uiState.value.canReceiveSiteHistory },
            onStart = { publishPlaybackHistoryLoading(profileId) },
        ) { visit -> refreshProfileHistory(profileId, request, visit) }
    }

    private suspend fun refreshProfileHistory(
        profileId: Long,
        request: PlaybackHistorySyncRequest,
        visit: HistoryRefreshVisit,
    ) {
        try {
            if (!publishCachedPlaybackHistory(profileId, visit.lease)) return
            if (visit.startRemote()) ProfileHistorySync(profileId, request, visit.lease).run()
        } catch (cancelled: CancellationException) {
            // A cancelled transport can leave its owner alive. A replacement owns its own indicator.
            uiState.update { state ->
                if (visit.lease.isCurrent) state.copy(playbackHistoryLoading = false) else state
            }
            throw cancelled
        }
    }

    private fun PlaybackHistorySyncRequest.isCurrent(profileId: Long) =
        playbackProgressStorage.viewer === viewer && uiState.value.auth.profile?.id == profileId && refresh.isCurrent

    private suspend fun publishCachedPlaybackHistory(profileId: Long, lease: StateOperationLease): Boolean {
        // Read only persisted progress and summaries here; missing metadata must not delay
        // the first frame with a request to the site. Network refresh runs after publication.
        while (lease.isCurrent && uiState.value.auth.profile?.id == profileId) {
            val revision = playbackProgressStorage.readHistoryRevision()
            val entries = withContext(Dispatchers.IO) { playbackProgressStorage.readForProfile(profileId) }
            val history = mergeWatchHistory(entries)
            val animes = watchHistoryCoordinator.readCachedAnimeSummaries(history.latest)
            publishCachedPlaybackSnapshot(profileId, lease, revision, entries, history, animes)?.let { return it }
        }
        return false
    }

    private fun publishCachedPlaybackSnapshot(
        profileId: Long,
        lease: StateOperationLease,
        revision: Long,
        entries: List<PlaybackProgress>,
        history: WatchHistorySnapshot,
        animes: List<Anime>,
    ): Boolean? {
        var accepted = false
        val revisionAccepted = playbackProgressStorage.withHistoryRevision(revision) {
            if (lease.isCurrent && uiState.value.auth.profile?.id == profileId) {
                profilePlaybackHistoryCache.replace(profileId, entries)
                uiState.update { state ->
                    if (lease.isCurrent && state.auth.profile?.id == profileId) {
                        accepted = true
                        state.copy(
                            historyAnime = LoadState.Ready(animes),
                            historyProgress = history.progress,
                            historyStartedThrough = history.startedThrough,
                            playbackHistoryLoading = state.canReceiveSiteHistory,
                        )
                    } else state
                }
            }
        }
        return if (revisionAccepted) accepted else null
    }

    fun answerGuestHistory(offer: LocalWatchHistoryMergePrompt, accept: Boolean) {
        if (uiState.value.localWatchHistoryMergePrompt !== offer) return
        val refresh = historySession.answer(offer, accept, isActiveProfile(offer.profileId) && uiState.value.canReceiveSiteHistory)
        uiState.update { if (it.localWatchHistoryMergePrompt === offer) it.copy(localWatchHistoryMergePrompt = null) else it }
        if (refresh != null) syncPlaybackHistoryFromSite(refresh = refresh)
    }

    private inner class ProfileHistorySync(
        private val profileId: Long,
        private val request: PlaybackHistorySyncRequest,
        private val lease: StateOperationLease,
    ) {
        private var historyRevision = playbackProgressStorage.readHistoryRevision()
        private var retryScheduled = false

        private fun sameViewer() = lease.acceptsProfile(profileId) && playbackProgressStorage.viewer === request.viewer
        private fun currentRequest() = sameViewer() && request.refresh.isCurrent

        suspend fun run() {
            val refreshed = refreshAccountHistory(
                profileId = profileId,
                refresh = request.refresh,
                active = {
                    sameViewer() && uiState.value.canReceiveSiteHistory &&
                        playbackProgressStorage.readHistoryRevision() == historyRevision
                },
                fetch = { fetch() },
                resolvePending = { rows, current ->
                    watchHistoryCoordinator.reconcilePending(profileId, rows, historyRevision, current)
                },
                readGuest = { withContext(Dispatchers.IO) { playbackProgressStorage.readForProfile(null) } },
                saveGuest = ::saveGuest,
                commit = ::commit,
                publish = ::publish,
            )
            if (retryScheduled || !currentRequest()) return
            if (!refreshed) refreshPlaybackHistoryFromLocalFallback(profileId, lease)
            if (request.onManualRefresh == null || !currentRequest()) return
            // Retry an active History search even if the returned list itself did not change.
            uiState.update { it.copy(historyBrowseRevision = it.historyBrowseRevision + 1L) }
            request.onManualRefresh.invoke(refreshed)
        }

        private suspend fun fetch(): List<PlaybackProgress>? =
            watchHistoryCoordinator.fetchRemoteHistory().onFailure { failure ->
                if (currentRequest()) retryScheduled = requestRemoteHistoryRetry(failure, profileId, request)
            }.getOrNull()

        private suspend fun saveGuest(progress: PlaybackProgress, current: () -> Boolean): Boolean = try {
            current() && saveProgressToSite(profileId, progress)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            if (current()) requestRemoteHistoryRetry(failure, profileId, request)
            false
        }

        private suspend fun commit(snapshot: ReconciledHistory, current: () -> Boolean): Boolean {
            historyRevision = watchHistoryCoordinator.commitAccountHistory(profileId, snapshot, historyRevision, current)
                ?: return false
            return true
        }

        private suspend fun publish(
            entries: List<PlaybackProgress>,
            prompt: LocalWatchHistoryMergePrompt?,
            current: () -> Boolean,
        ): Boolean {
            uiState.update { state ->
                if (state.auth.profile?.id != profileId || !current()) state
                else state.copy(localWatchHistoryMergePrompt = prompt)
            }
            return current() && publishAuthoritativePlaybackHistory(historyRevision, profileId, lease, entries)
        }
    }

    private fun requestRemoteHistoryRetry(
        throwable: Throwable,
        profileId: Long,
        request: PlaybackHistorySyncRequest,
    ): Boolean {
        return requestCaptchaRetry(throwable) {
            if (request.refresh.isCurrent && playbackProgressStorage.viewer === request.viewer && isActiveProfile(profileId)) {
                syncPlaybackHistoryFromSite(
                    onManualRefresh = request.onManualRefresh,
                )
            }
        }
    }

    private suspend fun publishAuthoritativePlaybackHistory(
        revision: Long,
        profileId: Long,
        lease: StateOperationLease,
        entries: List<PlaybackProgress>,
    ): Boolean {
        val history = mergeWatchHistory(entries)
        playbackProgressStorage.withHistoryRevision(revision) {
            if (lease.acceptsProfile(profileId)) {
                profilePlaybackHistoryCache.replace(profileId, entries)
                updateCurrentAnimePlaybackHistory(profileId, lease, entries)
                watchHistoryCoordinator.refreshState.markRemoteSynchronized()
                ContinueWidgetHistory.synced(profileId, history.latest)
            }
        }
        val animes = watchHistoryCoordinator.resolveAnimeSummaries(history.latest)
        return playbackProgressStorage.withHistoryRevision(revision) {
            updateHistoryAnime(profileId, lease, animes, history)
        }
    }

    private fun updateCurrentAnimePlaybackHistory(
        profileId: Long,
        lease: StateOperationLease,
        entries: List<PlaybackProgress>,
    ) {
        val currentAnimeId = uiState.value.details.readyDataOrNull()?.id ?: return
        val history = entries
            .filter { progress -> progress.animeId == currentAnimeId }
            .distinctLatestByEpisode()
        val progress = history.maxByOrNull { progress -> progress.updatedAtMs }
        updateCurrentPlaybackHistory(profileId, lease, currentAnimeId, progress, history)
    }

    private suspend fun refreshPlaybackHistoryFromLocalFallback(
        profileId: Long,
        lease: StateOperationLease,
    ) {
        while (lease.acceptsProfile(profileId)) {
            val revision = playbackProgressStorage.readHistoryRevision()
            val entries = withContext(Dispatchers.IO) { playbackProgressStorage.readForProfile(profileId) }
            if (!playbackProgressStorage.withHistoryRevision(revision) {
                    if (lease.acceptsProfile(profileId)) {
                        profilePlaybackHistoryCache.replace(profileId, entries)
                        updateCurrentAnimePlaybackHistory(profileId, lease, entries)
                    }
                }) continue
            val history = mergeWatchHistory(entries)
            val animes = watchHistoryCoordinator.resolveAnimeSummaries(history.latest)
            if (playbackProgressStorage.withHistoryRevision(revision) {
                    updateHistoryAnime(profileId, lease, animes, history)
                }) return
        }
    }

    private fun updateCurrentPlaybackHistory(
        profileId: Long,
        lease: StateOperationLease,
        animeId: Long,
        progress: PlaybackProgress?,
        history: List<PlaybackProgress>,
    ) {
        uiState.update { state ->
            if (!lease.isCurrent || !isActiveProfile(profileId)) return@update state
            if (state.details.readyDataOrNull()?.id != animeId) return@update state
            state.withRefreshedPlaybackHistory(
                animeId = animeId,
                progress = progress,
                history = history,
                selection = playbackProgressStorage.readSelection(animeId),
                groupAtRefreshStart = state.selectedVideoGroup,
            )
        }
    }

    private fun updateHistoryAnime(
        profileId: Long,
        lease: StateOperationLease,
        animes: List<Anime>,
        history: WatchHistorySnapshot,
    ) {
        if (!lease.isCurrent || !isActiveProfile(profileId)) return
        uiState.update {
            it.copy(
                historyAnime = LoadState.Ready(animes),
                historyProgress = history.progress,
                historyStartedThrough = history.startedThrough,
                playbackHistoryLoading = false,
            )
        }
    }

    private fun publishPlaybackHistoryLoading(profileId: Long) {
        uiState.update { state ->
            if (state.auth.profile?.id == profileId) {
                state.copy(playbackHistoryLoading = state.canReceiveSiteHistory)
            } else {
                state
            }
        }
    }

    suspend fun uploadPlaybackProgressToSite(
        change: PendingPlaybackChange,
        viewer: PlaybackProgressStorage.Viewer,
        sessionRevision: Long,
        lease: StateOperationLease,
        storedHistory: List<PlaybackProgress>? = null,
    ) {
        val sample = change.progress ?: return
        val profileId = change.profileId
        fun current(owner: Long) = canUploadProgress(owner, viewer, sessionRevision, lease)

        val result = try {
            sendPendingPosition(
                change, ::current,
                pending = { playbackProgressStorage.pendingForPosition(profileId, sample) },
                send = { saveProgressToSite(profileId, it) },
                markSent = { playbackProgressStorage.updatePending(it, it.copy(sent = true)) },
            )
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            if (!current(profileId) || playbackProgressStorage.pendingPosition(profileId, sample) != change) return
            val waitingForCaptcha = requestCaptchaRetry(failure) {
                if (current(profileId)) playbackProgressOperations.retry(sample, scope) { retry ->
                    uploadPlaybackProgressToSite(change, viewer, sessionRevision, retry)
                }
            }
            if (waitingForCaptcha) return
            PositionDelivery.Failed
        }
        when (result) {
            PositionDelivery.Skipped -> return
            PositionDelivery.Failed -> {
                if (!current(profileId) || notifiedViewer === viewer) return
                if (playbackProgressStorage.pendingPosition(profileId, sample) != change) return
                notifiedViewer = viewer
                AppLog.w("YummyDroidHistory", "Failed to save anime watch progress on site")
                onUploadFailure()
            }
            PositionDelivery.Sent -> {
                if (current(profileId)) notifiedViewer = null
                cacheSentHistory(profileId, sample.animeId, storedHistory, ::current)
            }
        }
    }

    private suspend fun cacheSentHistory(
        profileId: Long,
        animeId: Long,
        storedHistory: List<PlaybackProgress>?,
        current: (Long) -> Boolean,
    ) {
        val history = storedHistory ?: withContext(Dispatchers.IO) { playbackProgressStorage.readAnimeHistory(animeId) }
        if (current(profileId)) profilePlaybackHistoryCache.replaceAnime(profileId, animeId, history)
    }

    private fun canUploadProgress(
        owner: Long,
        viewer: PlaybackProgressStorage.Viewer,
        sessionRevision: Long,
        lease: StateOperationLease,
    ): Boolean {
        val state = uiState.value
        return viewer === playbackProgressStorage.viewer && viewer.profileId == owner && lease.acceptsProfile(owner) &&
            state.contentSessionRevision == sessionRevision && state.canSendSiteProgress && playbackProgressStorage.historyMode(owner).send
    }

    private fun StateOperationLease.acceptsProfile(profileId: Long): Boolean {
        return isCurrent && isActiveProfile(profileId)
    }

    private data class PlaybackHistorySyncRequest(
        val viewer: PlaybackProgressStorage.Viewer,
        val refresh: GuestHistorySession.Refresh,
        val onManualRefresh: ((Boolean) -> Unit)?,
    )


}

internal fun YummyDroidUiState.withRefreshedPlaybackHistory(
    animeId: Long,
    progress: PlaybackProgress?,
    history: List<PlaybackProgress>,
    selection: PlaybackSelection?,
    groupAtRefreshStart: String?,
    retainMissingProgress: Boolean = false,
): YummyDroidUiState {
    if (!shouldPublishPlaybackProgressToUi(route)) return this
    val isCurrentDetails = (route as? AppRoute.Details)?.animeId == animeId ||
        details.readyDataOrNull()?.id == animeId
    if (!isCurrentDetails) return this
    val progressGroupKey = progress?.groupKey
        ?.takeIf { groupKey -> videos.readyListOrEmpty().any { it.groupKey == groupKey } }
    return copy(
        selectedVideoGroup = resolveSelectedPlaybackGroup(
            videos = videos.readyListOrEmpty(),
            playbackSelection = selection,
            progressGroupKey = progressGroupKey,
            currentGroupKey = selectedVideoGroup,
            groupAtRefreshStart = groupAtRefreshStart,
            offlineMode = forcedOfflineMode,
        ),
        playbackProgress = if (retainMissingProgress) progress ?: playbackProgress else progress,
        playbackHistory = if (retainMissingProgress) history.ifEmpty { playbackHistory } else history,
        playbackHistoryLoading = false,
    )
}
