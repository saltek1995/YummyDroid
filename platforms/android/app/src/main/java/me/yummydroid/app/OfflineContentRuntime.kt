package me.yummydroid.app

import android.app.Application
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.yummydroid.app.data.HistoryAnimeCacheStorage
import me.yummydroid.app.data.downloadEpisodeKey
import me.yummydroid.app.data.downloadPlanVoiceKey
import me.yummydroid.app.data.downloadSourceKey
import me.yummydroid.app.data.matchingEpisodeKey
import me.yummydroid.app.data.PlaybackProgressStorage
import me.yummydroid.app.data.PreferredQuality
import me.yummydroid.app.data.VideoVariant
import me.yummydroid.app.data.withOfflineDownloads
import me.yummydroid.app.data.supportsDownload
import me.yummydroid.app.data.YummyAnimeRepository

internal class OfflineContentRuntime(
    private val application: Application,
    private val scope: CoroutineScope,
    private val repository: YummyAnimeRepository,
    private val playbackProgressStorage: PlaybackProgressStorage,
    private val historyAnimeCacheStorage: HistoryAnimeCacheStorage,
    private val cacheMaintenanceOperations: SerialStateOperationCoordinator,
    private val detailsLoadOperations: LatestStateOperationCoordinator,
    private val playbackProgressOperations: ClientProgressDelivery,
    private val playbackHistoryOperations: LatestStateOperationCoordinator,
    private val browseContentCoordinator: BrowseContentCoordinator,
    private val currentState: () -> YummyDroidUiState,
    private val updateState: ((YummyDroidUiState) -> YummyDroidUiState) -> Unit,
    private val clearDetailsRouteCache: () -> Unit,
    private val refresh: () -> Unit,
    private val showNotice: (String) -> Unit,
    private val stringResource: (Int) -> String,
) {
    private var downloadQueueJob: Job? = null

    private fun currentQueue(): DownloadCenterController? =
        DownloadCenter.controller.takeIf { !it.retired && it.profileId == currentState().auth.profile?.id }

    fun downloadVideoForOffline(video: VideoVariant, preferredQuality: PreferredQuality = PreferredQuality.Auto) {
        if (currentState().offlineTitleMode) {
            updateState {
                it.copy(
                    offlineDownload = OfflineDownloadUiState(
                        videoId = video.id,
                        isRunning = false,
                        message = stringResource(R.string.ui_download_unavailable_offline),
                    ),
                )
            }
            return
        }
        if (!video.supportsDownload()) return
        val queue = currentQueue() ?: return
        enqueueUserDownload(queue, currentState().route, video.id) {
            DownloadServiceStarter.enqueueVideo(
                context = application,
                target = DownloadTaskIdentity(
                    animeId = video.animeId,
                    videoId = video.id,
                    groupKey = video.groupKey,
                    preferredQualityName = preferredQuality.name,
                    episodeKey = video.downloadEpisodeKey,
                    voiceKey = video.downloadPlanVoiceKey,
                    playerId = video.playerId,
                    sourceKey = video.downloadSourceKey,
                ),
                queue = queue,
            )
        }
    }

    suspend fun resolveAvailableDownloadQualities(
        video: VideoVariant,
        videos: List<VideoVariant>,
        allEpisodes: Boolean,
    ): List<PreferredQuality> {
        if (currentState().offlineTitleMode) return emptyList()
        return repository.resolveAvailableDownloadQualities(video, videos, allEpisodes)
    }

    suspend fun resolveSampledDownloadQualities(
        selectedVoiceKeys: Set<String>,
        videos: List<VideoVariant>,
    ): Map<String, List<PreferredQuality>> {
        if (currentState().offlineTitleMode) return emptyMap()
        return repository.resolveSampledDownloadQualities(selectedVoiceKeys, videos)
    }

    fun downloadAllVideosForOffline(plan: DownloadPlan) {
        val state = currentState()
        if (state.offlineTitleMode) {
            updateState {
                it.copy(
                    offlineDownload = OfflineDownloadUiState(
                        isRunning = false,
                        message = stringResource(R.string.ui_download_unavailable_offline),
                    ),
                )
            }
            return
        }
        if (plan.items.isEmpty() || plan.id.isBlank()) return
        val queue = currentQueue() ?: return
        cacheMaintenanceOperations.launch(scope) {
            if (queue.retired) return@launch
            enqueueUserDownload(queue, state.route, null) {
                val planId = withContext(Dispatchers.IO) { DownloadPlanStorage(application, queue.profileId).save(plan) }
                if (queue.retired) return@launch
                DownloadServiceStarter.enqueuePlan(application, planId, plan.animeId, queue)
            }
        }
    }

    private inline fun enqueueUserDownload(
        queue: DownloadCenterController,
        origin: AppRoute,
        videoId: Long?,
        enqueue: () -> Unit,
    ) {
        try {
            enqueue()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            AppLog.w("YummyDroidDownloads", "Could not enqueue download", failure)
            if (!queue.retired) showNotice(stringResource(R.string.ui_download_start_failed))
            return
        }
        // A plan may finish saving after the user has already left the detail screen.
        if (queue.retired || currentState().route != origin) return
        updateState { it.withStartedDownload(videoId, stringResource(R.string.ui_added)) }
        browseContentCoordinator.ensureLoaded(BrowseSection.Downloads)
    }

    fun deleteOfflineVideo(animeId: Long, videoId: Long, playbackUrl: String? = null) {
        deleteOfflineContent(animeId, videoId, playbackUrl)
    }

    fun deleteOfflineAnime(animeId: Long) {
        deleteOfflineContent(animeId, null, null)
    }

    private fun deleteOfflineContent(animeId: Long, videoId: Long?, playbackUrl: String?) {
        val queue = currentQueue() ?: return
        cacheMaintenanceOperations.launch(scope) {
            try {
                val target = if (videoId == null) {
                    DownloadRemoval(animeId)
                } else {
                    val videos = repository.offlineAnime().firstOrNull { it.anime.id == animeId }?.videos.orEmpty()
                    val episodeKey = videos.firstOrNull { it.id == videoId }?.matchingEpisodeKey
                    val videoIds = videos.filter { episodeKey != null && it.matchingEpisodeKey == episodeKey }
                        .mapTo(mutableSetOf(videoId)) { it.id }
                    DownloadRemoval(animeId, videoIds, setOfNotNull(episodeKey))
                }
                DownloadService.withCacheMaintenance(queue, target) {
                    val removedPlans = withContext(Dispatchers.IO) { DownloadPlanStorage(application, queue.profileId).removeTargets(target) }
                    queue.cancelTargets(target, removedPlans)
                    if (videoId == null) repository.deleteOfflineAnime(animeId)
                    else repository.deleteOfflineVideo(animeId, videoId, playbackUrl)
                }
                refreshAppContentCacheSize()
            } catch (throwable: Throwable) {
                if (throwable is CancellationException) throw throwable
                showNotice(throwable.userMessage())
            }
        }
    }

    fun refreshAppContentCacheSize() {
        cacheMaintenanceOperations.launch(scope) {
            val sizeBytes = withContext(Dispatchers.IO) {
                calculateAppContentCacheSize(application)
            }
            updateState { it.copy(appContentCacheSizeBytes = sizeBytes) }
        }
    }

    fun clearAppContentCache() {
        val queue = currentQueue() ?: return
        detailsLoadOperations.cancel()
        playbackProgressOperations.cancelAll()
        playbackHistoryOperations.cancel()
        cacheMaintenanceOperations.launch(scope) {
            try {
                DownloadService.withCacheMaintenance(queue) {
                    UpdateDownloadService.withCacheMaintenance(application) clearCache@{
                        repository.clearAppContentCache(playbackProgressStorage)
                        val sizeBytes = withContext(Dispatchers.IO) {
                            DownloadPlanStorage(application, queue.profileId).clear()
                            historyAnimeCacheStorage.clear()
                            application.clearRuntimeCacheDirectories()
                            calculateAppContentCacheSize(application)
                        }
                        if (queue.retired) return@clearCache
                        clearDetailsRouteCache()
                        browseContentCoordinator.clearCaches()
                        updateState {
                            it.copy(
                                playbackProgress = null,
                                playbackHistory = emptyList(),
                                historyAnime = if (it.homeSection == BrowseSection.History) {
                                    LoadState.Loading
                                } else {
                                    LoadState.Ready(emptyList())
                                },
                                offlineEntries = LoadState.Ready(emptyList()),
                                downloadQueue = queue.state.value,
                                offlineDownload = OfflineDownloadUiState(message = stringResource(R.string.ui_cache_cleared)),
                                appContentCacheSizeBytes = sizeBytes,
                            )
                        }
                        refresh()
                    }
                }
            } catch (throwable: Throwable) {
                if (throwable is CancellationException) throw throwable
                showNotice(throwable.userMessage())
            }
        }
    }

    fun clearDownloadHistory() {
        DownloadCenter.clearHistory()
    }

    fun cancelDownload(taskId: Long) {
        DownloadCenter.requestCancel(taskId)
    }

    fun pauseDownload(taskId: Long) {
        DownloadCenter.requestPause(taskId)
    }

    fun resumeDownload(taskId: Long) {
        DownloadCenter.resumeTask(application, taskId)
    }

    fun observeDownloadQueue() {
        downloadQueueJob?.cancel()
        downloadQueueJob = scope.launch {
            launch {
                repository.offlineContentChanges.collect {
                    browseContentCoordinator.loadOfflineEntries()
                }
            }
            DownloadCenter.state.collect { snapshot ->
                val active = snapshot.activeTasks.firstOrNull()
                val latest = snapshot.tasks.firstOrNull()
                updateState { state ->
                    if (state.auth.profile?.id != snapshot.profileId || DownloadCenter.state.value !== snapshot) {
                        return@updateState state
                    }
                    state.copy(
                        downloadQueue = snapshot,
                        offlineDownload = when {
                            active != null -> state.offlineDownload.copy(
                                videoId = active.videoId,
                                isRunning = true,
                                progress = active.progress,
                                message = active.message.ifBlank { stringResource(R.string.ui_loading) },
                            )
                            latest != null -> state.offlineDownload.copy(
                                videoId = latest.videoId,
                                isRunning = false,
                                progress = latest.progress,
                                message = latest.message.ifBlank { stringResource(latest.state.titleRes) },
                            )
                            else -> state.offlineDownload.copy(isRunning = false)
                        },
                    )
                }

            }
        }
    }
}

internal fun YummyDroidUiState.withStartedDownload(videoId: Long?, message: String): YummyDroidUiState =
    withBrowseSection(BrowseSection.Downloads).copy(
        offlineDownload = OfflineDownloadUiState(
            videoId = videoId,
            isRunning = true,
            message = message,
            startNonce = offlineDownload.startNonce + 1,
        ),
    )

// Reconcile every new video list (including restored routes) with the latest local snapshot.
internal fun YummyDroidUiState.withCurrentOfflineVideos(previous: YummyDroidUiState): YummyDroidUiState {
    if (videos === previous.videos && offlineEntries === previous.offlineEntries) return this
    val entries = offlineEntries.readyDataOrNull() ?: return this
    val currentVideos = videos.readyDataOrNull() ?: return this
    val animeId = details.readyDataOrNull()?.id ?: return this
    val entry = entries.firstOrNull { it.anime.id == animeId }
    if (savedTitleId == animeId) {
        return copy(videos = LoadState.Ready(entry?.downloadedVariants.orEmpty()))
    }
    return copy(videos = LoadState.Ready(currentVideos.withOfflineDownloads(entry?.videos.orEmpty())))
}

internal fun YummyDroidUiState.withOfflineDetailsState(previous: YummyDroidUiState? = null): YummyDroidUiState {
    if (!offlineTitleMode) return this
    // Queue progress can change many times without affecting any episode or selection.
    val group = if (previous?.offlineTitleMode == true && videos === previous.videos &&
        selectedVideoGroup == previous.selectedVideoGroup
    ) {
        selectedVideoGroup
    } else {
        val variants = videos.readyListOrEmpty()
        selectedVideoGroup?.takeIf { key -> variants.any { it.isOfflineAvailable && it.groupKey == key } }
            ?: selectInitialVideoGroup(variants, offlineMode = true)
    }
    if (group == selectedVideoGroup && detailsExtras is LoadState.Ready &&
        animeMark is LoadState.Ready && !playbackHistoryLoading
    ) return this
    return copy(
        selectedVideoGroup = group,
        detailsExtras = LoadState.Ready(detailsExtras.readyDataOrNull() ?: AnimeDetailsExtras()),
        animeMark = LoadState.Ready(animeMark.readyDataOrNull()),
        playbackHistoryLoading = false,
    )
}
