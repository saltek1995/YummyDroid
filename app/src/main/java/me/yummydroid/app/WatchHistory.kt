package me.yummydroid.app

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import me.yummydroid.app.data.Anime
import me.yummydroid.app.data.PlaybackProgress
import me.yummydroid.app.data.PlaybackProgressStorage
import me.yummydroid.app.data.PlaybackSelection
import me.yummydroid.app.data.distinctLatestByEpisode
import me.yummydroid.app.data.progressSyncKey
import me.yummydroid.app.data.toAnimeSummary

// WatchHistoryRuntime
internal sealed interface WatchHistoryResolution {
    data class Ready(val anime: List<Anime>, val progress: Map<Long, PlaybackProgress> = emptyMap()) : WatchHistoryResolution

    data class Failed(val cause: Throwable) : WatchHistoryResolution
}

internal data class WatchHistoryRefreshPlan(
    val showCachedSnapshot: Boolean,
)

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
    uploadProgress: suspend (PlaybackProgress) -> Boolean,
    fetchAnimeSummary: suspend (animeId: Long) -> Anime,
    ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    monotonicClockMs: () -> Long = System::currentTimeMillis,
    refreshIntervalMs: Long = BROWSE_REMOTE_REFRESH_INTERVAL_MS,
    private val pendingSync: PendingHistorySync? = null,
) {
    private val refreshState = WatchHistoryRefreshState(monotonicClockMs, refreshIntervalMs)
    private val progressSync = WatchHistoryProgressSync(
        readProgress = readProgress,
        saveProgressIfNewer = saveProgressIfNewer,
        replaceProgressHistory = replaceProgressHistory,
        readHistoryRevision = readHistoryRevision,
        replaceHistoryIfRevision = replaceHistoryIfRevision,
        replaceAnimeProgressHistory = replaceAnimeProgressHistory,
        replaceAnimeHistoryIfRevision = replaceAnimeHistoryIfRevision,
        fetchHistoryPage = fetchHistoryPage,
        uploadProgress = uploadProgress,
        ioDispatcher = ioDispatcher,
    )
    private val animeResolver = WatchHistoryAnimeResolver(
        readCachedAnime = readCachedAnime,
        saveCachedAnime = saveCachedAnime,
        fetchAnimeSummary = fetchAnimeSummary,
        ioDispatcher = ioDispatcher,
    )

    fun beginRefresh(
        force: Boolean,
        hasReadyHistory: Boolean,
        canUseRemote: Boolean,
        loadActive: Boolean,
    ): WatchHistoryRefreshPlan? {
        return refreshState.beginRefresh(force, hasReadyHistory, canUseRemote, loadActive)
    }

    fun resetRefreshState() = refreshState.reset()

    fun markRemoteSynchronized() = refreshState.markRemoteSynchronized()

    suspend fun load(
        plan: WatchHistoryRefreshPlan,
        canUseRemote: () -> Boolean,
        onCachedSnapshot: (List<Anime>) -> Unit,
        shouldRetryRemoteFailure: (Throwable) -> Boolean,
        onPlaybackHistoryUpdated: () -> Unit = {},
        profileId: Long? = null,
    ): WatchHistoryResolution? {
        val localHistorySnapshot = readLatestLocalProgress()
        if (plan.showCachedSnapshot && localHistorySnapshot.isNotEmpty()) {
            onCachedSnapshot(readCachedAnimeSummaries(localHistorySnapshot))
        }

        val historyRevision = readHistoryRevision()
        val remoteEnabled = canUseRemote()
        val remoteResult = if (remoteEnabled) {
            refreshState.markRemoteCheckStarted()
            fetchRemoteHistory()
        } else {
            Result.success(emptyList())
        }
        val remoteFailure = remoteResult.exceptionOrNull()
        if (remoteFailure != null && shouldRetryRemoteFailure(remoteFailure)) return null

        val result = if (remoteEnabled && profileId != null && remoteResult.isSuccess) {
            reconcileActiveProfile(profileId, remoteResult.getOrThrow(), historyRevision, canUseRemote) ?: return null
        } else remoteResult
        return reconcileRemoteHistory(result, remoteEnabled, historyRevision, onPlaybackHistoryUpdated)
    }

    private suspend fun reconcileActiveProfile(
        profileId: Long,
        remote: List<PlaybackProgress>,
        revision: Long,
        canUseRemote: () -> Boolean,
    ): Result<List<PlaybackProgress>>? {
        if (!canUseRemote()) return null
        val entries = reconcilePending(profileId, remote, revision, canUseRemote)
        if (!canUseRemote()) return null
        return Result.success(entries)
    }

    suspend fun reconcilePending(
        profileId: Long,
        entries: List<PlaybackProgress>,
        revision: Long,
        active: () -> Boolean,
    ): List<PlaybackProgress> = pendingSync?.reconcile(profileId, entries, revision, active) ?: entries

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
    ): WatchHistoryResolution {
        val remoteHistory = remoteResult.getOrDefault(emptyList())
        val reconciledRevision = if (canUseRemote && remoteResult.isSuccess) {
            storeRemoteHistory(remoteHistory, expectedRevision) ?: return resolveCurrentLocalHistory(onPlaybackHistoryUpdated)
        } else {
            expectedRevision
        }
        val localHistory = progressSync.readAllLocalProgress()
        onPlaybackHistoryUpdated()
        val selectedHistory = selectHistoryProgress(
            localHistory = localHistory.latestHistoryByAnime(),
            remoteHistory = remoteHistory.latestHistoryByAnime(),
            remoteFailed = remoteResult.isFailure,
            canUseRemote = canUseRemote,
        ) ?: return WatchHistoryResolution.Failed(
            remoteResult.exceptionOrNull() ?: IllegalStateException("Watch history is unavailable"),
        )
        val animes = resolveAnimeSummaries(selectedHistory)
        if (readHistoryRevision() != reconciledRevision) return resolveCurrentLocalHistory(onPlaybackHistoryUpdated)
        return WatchHistoryResolution.Ready(animes, selectedHistory.associateBy { it.animeId })
    }

    private suspend fun resolveCurrentLocalHistory(onPlaybackHistoryUpdated: () -> Unit): WatchHistoryResolution.Ready {
        while (true) {
            val revision = readHistoryRevision()
            onPlaybackHistoryUpdated()
            val local = readLatestLocalProgress()
            val animes = resolveAnimeSummaries(local)
            if (readHistoryRevision() == revision) return WatchHistoryResolution.Ready(animes, local.associateBy { it.animeId })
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

    suspend fun uploadSupplementalLocalProgress(
        localHistory: List<PlaybackProgress>,
        remoteHistory: List<PlaybackProgress>,
    ): Boolean {
        return progressSync.uploadSupplementalLocalProgress(localHistory, remoteHistory)
    }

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

// WatchHistoryPolicy
internal fun watchHistoryRefreshPlan(
    force: Boolean,
    hasReadyHistory: Boolean,
    canUseRemote: Boolean,
    loadActive: Boolean,
    cacheInitialized: Boolean,
    remoteRefreshDue: Boolean,
): WatchHistoryRefreshPlan? {
    if (loadActive && !force) return null
    if (force) return WatchHistoryRefreshPlan(showCachedSnapshot = true)

    val cachedSnapshotMissing = !cacheInitialized || !hasReadyHistory
    if (cachedSnapshotMissing) return WatchHistoryRefreshPlan(showCachedSnapshot = true)
    if (canUseRemote && remoteRefreshDue) return WatchHistoryRefreshPlan(showCachedSnapshot = false)
    return null
}

// A strictly positive delta qualifies only when the title and finale are confirmed.
internal val PlaybackProgress.finaleThresholdDeltaMs: Double
    get() = positionMs - durationMs * 0.95

internal fun List<PlaybackProgress>.latestHistoryByAnime(): List<PlaybackProgress> {
    return groupingBy { it.animeId }
        .reduce { _, latest, entry -> if (entry.updatedAtMs > latest.updatedAtMs) entry else latest }
        .values
        .sortedByDescending { it.updatedAtMs }
}

internal fun supplementalLocalHistoryEntries(
    localHistory: List<PlaybackProgress>,
    remoteHistory: List<PlaybackProgress>,
): List<PlaybackProgress> {
    val remoteByEpisode = remoteHistory.bestProgressBy(PlaybackProgress::progressSyncKey)
    val remoteByAnime = remoteHistory.bestProgressBy { it.animeId }
    return localHistory.filter { local ->
        local.videoId > 0L &&
            local.canSupplementEpisode(remoteByEpisode[local.progressSyncKey()]) &&
            local.canAdvanceAnime(remoteByAnime[local.animeId])
    }
}

internal fun watchHistorySyncAllowsLocalMergePrompt(
    allowLocalHistoryMergePrompt: Boolean,
    mergeLocalHistory: Boolean,
): Boolean = allowLocalHistoryMergePrompt && !mergeLocalHistory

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

internal fun selectHistoryProgress(
    localHistory: List<PlaybackProgress>,
    remoteHistory: List<PlaybackProgress>,
    remoteFailed: Boolean,
    canUseRemote: Boolean,
): List<PlaybackProgress>? {
    return when {
        canUseRemote && !remoteFailed -> remoteHistory
        localHistory.isNotEmpty() -> localHistory
        remoteHistory.isNotEmpty() -> remoteHistory
        remoteFailed && canUseRemote -> null
        else -> emptyList()
    }
}

internal suspend fun collectWatchHistoryPages(
    pageSize: Int = WATCH_HISTORY_PAGE_SIZE,
    maxOffset: Int = WATCH_HISTORY_MAX_OFFSET,
    fetchPage: suspend (limit: Int, offset: Int) -> List<PlaybackProgress>,
): List<PlaybackProgress> {
    val history = mutableListOf<PlaybackProgress>()
    val seenKeys = mutableSetOf<String>()
    var offset = 0
    var pagesWithoutNewEntries = 0
    while (offset <= maxOffset) {
        val pageEntries = fetchPage(pageSize, offset)
        if (pageEntries.isEmpty()) return history

        val uniqueEntries = pageEntries.filter { seenKeys.add(it.progressSyncKey()) }
        if (uniqueEntries.isNotEmpty()) {
            history += uniqueEntries
            pagesWithoutNewEntries = 0
        } else {
            pagesWithoutNewEntries += 1
            if (pagesWithoutNewEntries >= MAX_HISTORY_PAGES_WITHOUT_NEW_ENTRIES) return history
        }
        offset += pageSize
    }
    return history
}

internal fun List<PlaybackProgress>.toAnimeSummaries(cachedById: Map<Long, Anime>): List<Anime> {
    return map { progress -> cachedById[progress.animeId] ?: progress.toAnimeSummary() }
        .distinctBy { it.id }
}

private const val WATCH_HISTORY_PAGE_SIZE = 100
private const val MAX_HISTORY_PAGES_WITHOUT_NEW_ENTRIES = 2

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
    private val uploadProgress: suspend (PlaybackProgress) -> Boolean,
    private val ioDispatcher: CoroutineDispatcher,
) {
    suspend fun readLatestLocalProgress(): List<PlaybackProgress> = withContext(ioDispatcher) {
        readProgress().latestHistoryByAnime()
    }

    suspend fun readAllLocalProgress(): List<PlaybackProgress> = withContext(ioDispatcher) {
        readProgress()
    }

    suspend fun fetchRemoteHistory(): Result<List<PlaybackProgress>> = runCatching {
        collectWatchHistoryPages(fetchPage = fetchHistoryPage)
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

    suspend fun uploadSupplementalLocalProgress(
        localHistory: List<PlaybackProgress>,
        remoteHistory: List<PlaybackProgress>,
    ): Boolean {
        var success = true
        supplementalLocalHistoryEntries(localHistory, remoteHistory).forEach { progress ->
            val uploaded = runCatching { uploadProgress(progress) }
                .onFailure { throwable ->
                    if (throwable is CancellationException) throw throwable
                }
                .getOrDefault(false)
            if (!uploaded) success = false
        }
        return success
    }
}

// WatchHistoryRefreshState
internal class WatchHistoryRefreshState(
    private val monotonicClockMs: () -> Long,
    private val refreshIntervalMs: Long,
) {
    private var cacheInitialized = false
    private var lastRemoteCheckAtMs = 0L

    fun beginRefresh(
        force: Boolean,
        hasReadyHistory: Boolean,
        canUseRemote: Boolean,
        loadActive: Boolean,
    ): WatchHistoryRefreshPlan? {
        val plan = watchHistoryRefreshPlan(
            force = force,
            hasReadyHistory = hasReadyHistory,
            canUseRemote = canUseRemote,
            loadActive = loadActive,
            cacheInitialized = cacheInitialized,
            remoteRefreshDue = canUseRemote && remoteRefreshDue(),
        ) ?: return null
        cacheInitialized = true
        return plan
    }

    fun reset() {
        cacheInitialized = false
        lastRemoteCheckAtMs = 0L
    }

    fun markRemoteCheckStarted() {
        lastRemoteCheckAtMs = monotonicClockMs()
    }

    fun markRemoteSynchronized() {
        cacheInitialized = true
        markRemoteCheckStarted()
    }

    private fun remoteRefreshDue(): Boolean {
        return lastRemoteCheckAtMs == 0L ||
            monotonicClockMs() - lastRemoteCheckAtMs >= refreshIntervalMs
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
    private val playbackProgressOperations: KeyedLatestStateOperationCoordinator<Long>,
    private val playbackHistoryOperations: LatestStateOperationCoordinator,
    private val profilePlaybackHistoryCache: ProfilePlaybackHistoryCache,
    private val saveProgressToSite: suspend (Long, PlaybackProgress) -> Boolean,
    private val requestCaptchaRetry: (Throwable, suspend () -> Unit) -> Boolean,
    private val isActiveProfile: (Long) -> Boolean,
) {
    private val localHistoryMergeHandledProfileIds = mutableSetOf<Long>()

    fun clearProfileState() {
        localHistoryMergeHandledProfileIds.clear()
        profilePlaybackHistoryCache.clear()
    }

    fun syncPlaybackHistoryFromSite(
        mergeLocalHistory: Boolean = false,
        mergeCandidates: List<PlaybackProgress>? = null,
        allowLocalHistoryMergePrompt: Boolean = false,
    ) {
        val profileId = uiState.value.auth.profile?.id ?: return
        publishPlaybackHistoryLoading(profileId)
        val request = PlaybackHistorySyncRequest(
            mergeLocalHistory = mergeLocalHistory,
            mergeCandidates = mergeCandidates,
            allowLocalHistoryMergePrompt = allowLocalHistoryMergePrompt,
        )
        playbackHistoryOperations.launchLatest(scope) { lease ->
            if (!publishCachedPlaybackHistory(profileId, lease)) return@launchLatest
            if (uiState.value.forcedOfflineMode) return@launchLatest
            syncPlaybackHistoryForProfile(profileId, request, lease)
        }
    }

    private suspend fun publishCachedPlaybackHistory(profileId: Long, lease: StateOperationLease): Boolean {
        // Read only persisted progress and summaries here; missing metadata must not delay
        // the first frame with a request to the site. Network refresh runs after publication.
        while (lease.isCurrent && uiState.value.auth.profile?.id == profileId) {
            val revision = playbackProgressStorage.readHistoryRevision()
            val entries = withContext(Dispatchers.IO) { playbackProgressStorage.readForProfile(profileId) }
            val animes = watchHistoryCoordinator.readCachedAnimeSummaries(entries.latestHistoryByAnime())
            publishCachedPlaybackSnapshot(profileId, lease, revision, entries, animes)?.let { return it }
        }
        return false
    }

    private fun publishCachedPlaybackSnapshot(
        profileId: Long,
        lease: StateOperationLease,
        revision: Long,
        entries: List<PlaybackProgress>,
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
                            historyProgress = entries.latestHistoryByAnime().associateBy { it.animeId },
                            playbackHistoryLoading = !state.forcedOfflineMode,
                        )
                    } else state
                }
            }
        }
        return if (revisionAccepted) accepted else null
    }

    fun confirmLocalWatchHistoryMerge() {
        val prompt = uiState.value.localWatchHistoryMergePrompt ?: return
        if (!isActiveProfile(prompt.profileId)) {
            uiState.update { it.copy(localWatchHistoryMergePrompt = null) }
            return
        }
        uiState.update { state ->
            if (state.localWatchHistoryMergePrompt?.profileId == prompt.profileId) {
                state.copy(localWatchHistoryMergePrompt = null)
            } else {
                state
            }
        }
        syncPlaybackHistoryFromSite(mergeLocalHistory = true, mergeCandidates = prompt.entries)
    }

    fun dismissLocalWatchHistoryMerge() {
        val prompt = uiState.value.localWatchHistoryMergePrompt ?: return
        localHistoryMergeHandledProfileIds += prompt.profileId
        uiState.update { state ->
            if (state.localWatchHistoryMergePrompt?.profileId == prompt.profileId) {
                state.copy(localWatchHistoryMergePrompt = null)
            } else {
                state
            }
        }
    }

    fun syncPlaybackProgressToSite(progress: PlaybackProgress) {
        syncPlaybackProgressToSite(listOf(progress))
    }

    fun syncPlaybackProgressToSite(progressEntries: List<PlaybackProgress>) {
        if (uiState.value.forcedOfflineMode) return
        val profileId = uiState.value.auth.profile?.id ?: return
        val animeId = progressEntries.firstOrNull()?.animeId ?: return
        if (animeId <= 0L || progressEntries.none { it.videoId > 0L }) return
        playbackProgressOperations.launchLatest(animeId, scope) { lease ->
            uploadPlaybackProgressToSite(progressEntries, profileId, lease)
        }
    }

    private suspend fun syncPlaybackHistoryForProfile(
        profileId: Long,
        request: PlaybackHistorySyncRequest,
        lease: StateOperationLease,
    ) {
        val historyRevision = playbackProgressStorage.readHistoryRevision()
        val localEntries = localHistoryEntries(request)
        val remoteHistoryResult = watchHistoryCoordinator.fetchRemoteHistory()
        if (!lease.acceptsProfile(profileId)) return
        if (handleRemoteHistoryFailure(remoteHistoryResult, profileId, request, lease)) return
        if (playbackProgressStorage.readHistoryRevision() != historyRevision) {
            refreshPlaybackHistoryFromLocalFallback(profileId, lease)
            return
        }

        syncFetchedPlaybackHistory(profileId, request, lease, historyRevision, localEntries, remoteHistoryResult.getOrThrow())
    }

    private suspend fun syncFetchedPlaybackHistory(
        profileId: Long,
        request: PlaybackHistorySyncRequest,
        lease: StateOperationLease,
        historyRevision: Long,
        localEntries: List<PlaybackProgress>,
        fetchedEntries: List<PlaybackProgress>,
    ) {
        val remoteEntries = watchHistoryCoordinator.reconcilePending(
            profileId, fetchedEntries, historyRevision,
        ) { lease.acceptsProfile(profileId) }
        if (!lease.acceptsProfile(profileId)) return
        if (playbackProgressStorage.readHistoryRevision() != historyRevision) {
            refreshPlaybackHistoryFromLocalFallback(profileId, lease)
            return
        }
        val supplementalEntries = supplementalLocalHistoryEntries(localEntries, remoteEntries)
        requestLocalWatchHistoryMergeIfAllowed(request, profileId, supplementalEntries)
        val uploadSucceeded = uploadSupplementalHistoryIfNeeded(
            mergeLocalHistory = request.mergeLocalHistory,
            supplementalEntries = supplementalEntries,
            profileId = profileId,
            lease = lease,
        )
        if (!lease.acceptsProfile(profileId)) return
        if (request.mergeLocalHistory && uploadSucceeded) {
            localHistoryMergeHandledProfileIds += profileId
        }

        publishAuthoritativePlaybackHistory(
            expectedRevision = historyRevision,
            profileId = profileId,
            lease = lease,
            entries = authoritativePlaybackHistory(
                remoteEntries = remoteEntries,
                supplementalEntries = supplementalEntries,
                mergeLocalHistory = request.mergeLocalHistory,
                uploadSucceeded = uploadSucceeded,
            ),
        )
    }

    private suspend fun localHistoryEntries(request: PlaybackHistorySyncRequest): List<PlaybackProgress> {
        request.mergeCandidates?.let { return it }
        if (!request.allowLocalHistoryMergePrompt && !request.mergeLocalHistory) return emptyList()
        return withContext(Dispatchers.IO) {
            val owned = playbackProgressStorage.pendingChanges().mapNotNullTo(mutableSetOf()) { it.progress }
            playbackProgressStorage.readAll().filterNot { it in owned }
        }
    }

    private suspend fun handleRemoteHistoryFailure(
        result: Result<List<PlaybackProgress>>,
        profileId: Long,
        request: PlaybackHistorySyncRequest,
        lease: StateOperationLease,
    ): Boolean {
        val throwable = result.exceptionOrNull() ?: return false
        if (requestCaptchaRetry(throwable) {
            syncPlaybackHistoryFromSite(
                mergeLocalHistory = request.mergeLocalHistory,
                mergeCandidates = request.mergeCandidates,
                allowLocalHistoryMergePrompt = request.allowLocalHistoryMergePrompt,
            )
        }) {
            return true
        }
        refreshPlaybackHistoryFromLocalFallback(profileId, lease)
        return true
    }

    private suspend fun uploadSupplementalHistoryIfNeeded(
        mergeLocalHistory: Boolean,
        supplementalEntries: List<PlaybackProgress>,
        profileId: Long,
        lease: StateOperationLease,
    ): Boolean {
        if (!mergeLocalHistory || supplementalEntries.isEmpty()) return true
        return uploadPlaybackProgressToSite(
            progressEntries = supplementalEntries,
            profileId = profileId,
            lease = lease,
        )
    }

    private fun requestLocalWatchHistoryMergeIfAllowed(
        request: PlaybackHistorySyncRequest,
        profileId: Long,
        supplementalEntries: List<PlaybackProgress>,
    ) {
        if (watchHistorySyncAllowsLocalMergePrompt(request.allowLocalHistoryMergePrompt, request.mergeLocalHistory)) {
            requestLocalWatchHistoryMerge(profileId, supplementalEntries)
        }
    }

    private fun authoritativePlaybackHistory(
        remoteEntries: List<PlaybackProgress>,
        supplementalEntries: List<PlaybackProgress>,
        mergeLocalHistory: Boolean,
        uploadSucceeded: Boolean,
    ): List<PlaybackProgress> {
        return if (mergeLocalHistory && uploadSucceeded) {
            (remoteEntries + supplementalEntries).distinctLatestByEpisode()
        } else {
            remoteEntries.distinctLatestByEpisode()
        }
    }

    private suspend fun publishAuthoritativePlaybackHistory(
        expectedRevision: Long,
        profileId: Long,
        lease: StateOperationLease,
        entries: List<PlaybackProgress>,
    ) {
        val revision = watchHistoryCoordinator.storeRemoteHistory(entries, expectedRevision)
        if (revision == null) {
            refreshPlaybackHistoryFromLocalFallback(profileId, lease)
            return
        }
        playbackProgressStorage.withHistoryRevision(revision) {
            if (lease.acceptsProfile(profileId)) {
                profilePlaybackHistoryCache.replace(profileId, entries)
                updateCurrentAnimePlaybackHistory(profileId, lease, entries)
                watchHistoryCoordinator.markRemoteSynchronized()
            }
        }
        val history = entries.latestHistoryByAnime()
        val animes = watchHistoryCoordinator.resolveAnimeSummaries(history)
        if (!playbackProgressStorage.withHistoryRevision(revision) {
                updateHistoryAnime(profileId, lease, animes, entries)
            }) {
            refreshPlaybackHistoryFromLocalFallback(profileId, lease)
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
            val animes = watchHistoryCoordinator.resolveAnimeSummaries(entries.latestHistoryByAnime())
            if (playbackProgressStorage.withHistoryRevision(revision) {
                    updateHistoryAnime(profileId, lease, animes, entries)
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
        entries: List<PlaybackProgress>,
    ) {
        if (!lease.isCurrent || !isActiveProfile(profileId)) return
        uiState.update {
            it.copy(
                historyAnime = LoadState.Ready(animes),
                historyProgress = entries.latestHistoryByAnime().associateBy { it.animeId },
                playbackHistoryLoading = false,
            )
        }
    }

    private fun publishPlaybackHistoryLoading(profileId: Long) {
        uiState.update { state ->
            if (state.auth.profile?.id == profileId) {
                state.copy(playbackHistoryLoading = !state.forcedOfflineMode)
            } else {
                state
            }
        }
    }

    private fun requestLocalWatchHistoryMerge(
        profileId: Long,
        entries: List<PlaybackProgress>,
    ) {
        if (profileId in localHistoryMergeHandledProfileIds) return
        uiState.update { state ->
            val prompt = state.localWatchHistoryMergePrompt
            when {
                state.auth.profile?.id != profileId || state.forcedOfflineMode -> state
                entries.isEmpty() && prompt?.profileId == profileId -> {
                    state.copy(localWatchHistoryMergePrompt = null)
                }
                entries.isEmpty() -> state
                prompt?.profileId == profileId && prompt.entries == entries -> state
                else -> {
                    state.copy(
                        localWatchHistoryMergePrompt = LocalWatchHistoryMergePrompt(
                            profileId = profileId,
                            entryCount = entries.size,
                            entries = entries,
                        ),
                    )
                }
            }
        }
    }

    suspend fun uploadPlaybackProgressToSite(
        progressEntries: List<PlaybackProgress>,
        profileId: Long,
        lease: StateOperationLease,
    ): Boolean {
        val validEntries = progressEntries
            .filter { it.videoId > 0L }
            .distinctBy { it.videoId }
        if (validEntries.isEmpty()) return true
        for (progress in validEntries) {
            if (!lease.acceptsProfile(profileId)) return false
            if (!uploadPlaybackProgressEntry(progress, progressEntries, profileId, lease)) return false
        }
        return true
    }

    private suspend fun uploadPlaybackProgressEntry(
        progress: PlaybackProgress,
        progressEntries: List<PlaybackProgress>,
        profileId: Long,
        lease: StateOperationLease,
    ): Boolean {
        val result = runCatching { saveProgressToSite(profileId, progress) }
        val failure = result.exceptionOrNull()
        if (failure == null && result.getOrDefault(false)) return true
        if (failure is CancellationException) throw failure
        if (lease.acceptsProfile(profileId)) {
            handlePlaybackProgressUploadFailure(failure, progressEntries, profileId)
        }
        return false
    }

    private fun handlePlaybackProgressUploadFailure(
        failure: Throwable?,
        progressEntries: List<PlaybackProgress>,
        profileId: Long,
    ) {
        if (failure != null) {
            requestCaptchaRetry(failure) {
                if (isActiveProfile(profileId)) syncPlaybackProgressToSite(progressEntries)
            }
        } else {
            AppLog.w("YummyDroidHistory", "Failed to save anime watch progress on site")
        }
    }

    private fun StateOperationLease.acceptsProfile(profileId: Long): Boolean {
        return isCurrent && isActiveProfile(profileId)
    }

    private data class PlaybackHistorySyncRequest(
        val mergeLocalHistory: Boolean,
        val mergeCandidates: List<PlaybackProgress>?,
        val allowLocalHistoryMergePrompt: Boolean,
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
