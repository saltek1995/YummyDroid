package me.yummydroid.app

import android.app.Application
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.yummydroid.app.data.HistoryAnimeCacheStorage
import me.yummydroid.app.data.matchingEpisodeKey
import me.yummydroid.app.data.PlaybackProgressStorage
import me.yummydroid.app.data.PreferredQuality
import me.yummydroid.app.data.VideoVariant
import me.yummydroid.app.data.withOfflineDownloads
import me.yummydroid.app.data.YummyAnimeRepository

internal class OfflineContentRuntime(
    private val application: Application,
    private val scope: CoroutineScope,
    private val repository: YummyAnimeRepository,
    private val playbackProgressStorage: PlaybackProgressStorage,
    private val historyAnimeCacheStorage: HistoryAnimeCacheStorage,
    private val cacheMaintenanceOperations: SerialStateOperationCoordinator,
    private val detailsLoadOperations: LatestStateOperationCoordinator,
    private val playbackProgressOperations: KeyedLatestStateOperationCoordinator<Long>,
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


    fun downloadVideoForOffline(video: VideoVariant, preferredQuality: PreferredQuality = PreferredQuality.Auto) {
        if (currentState().forcedOfflineMode) {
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
        enqueueUserDownload(currentState().route, video.id) {
            DownloadService.enqueueVideo(
                context = application,
                animeId = video.animeId,
                videoId = video.id,
                groupKey = video.groupKey,
                quality = preferredQuality,
            )
        }
    }

    suspend fun resolveAvailableDownloadQualities(
        video: VideoVariant,
        videos: List<VideoVariant>,
        allEpisodes: Boolean,
    ): List<PreferredQuality> {
        if (currentState().forcedOfflineMode) return emptyList()
        return repository.resolveAvailableDownloadQualities(video, videos, allEpisodes)
    }

    suspend fun resolveSampledDownloadQualities(
        selectedVoiceKeys: Set<String>,
        videos: List<VideoVariant>,
    ): Map<String, List<PreferredQuality>> {
        if (currentState().forcedOfflineMode) return emptyMap()
        return repository.resolveSampledDownloadQualities(selectedVoiceKeys, videos)
    }

    fun downloadAllVideosForOffline(plan: DownloadPlan) {
        val state = currentState()
        if (state.forcedOfflineMode) {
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
        cacheMaintenanceOperations.launch(scope) {
            enqueueUserDownload(state.route, null) {
                val planId = withContext(Dispatchers.IO) { DownloadPlanStorage(application).save(plan) }
                DownloadService.enqueuePlan(application, planId, plan.animeId)
            }
        }
    }

    private inline fun enqueueUserDownload(origin: AppRoute, videoId: Long?, enqueue: () -> Unit) {
        try {
            enqueue()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            AppLog.w("YummyDroidDownloads", "Could not enqueue download", failure)
            showNotice(stringResource(R.string.ui_download_start_failed))
            return
        }
        // A plan may finish saving after the user has already left the detail screen.
        if (currentState().route != origin) return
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
                DownloadService.withCacheMaintenance(target) {
                    val removedPlans = withContext(Dispatchers.IO) { DownloadPlanStorage(application).removeTargets(target) }
                    DownloadCenter.cancelTargets(target, removedPlans)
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
        detailsLoadOperations.cancel()
        playbackProgressOperations.cancelAll()
        playbackHistoryOperations.cancel()
        cacheMaintenanceOperations.launch(scope) {
            try {
                DownloadService.withCacheMaintenance {
                    UpdateDownloadService.withCacheMaintenance(application) {
                        repository.clearAppContentCache(playbackProgressStorage)
                        val sizeBytes = withContext(Dispatchers.IO) {
                            DownloadPlanStorage(application).clear()
                            historyAnimeCacheStorage.clear()
                            application.clearRuntimeCacheDirectories()
                            calculateAppContentCacheSize(application)
                        }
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
                                downloadQueue = DownloadQueueSnapshot(),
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
    val localVideos = entries.firstOrNull { it.anime.id == animeId }?.videos.orEmpty()
    return copy(videos = LoadState.Ready(currentVideos.withOfflineDownloads(localVideos)))
}

internal fun YummyDroidUiState.withOfflineDetailsState(previous: YummyDroidUiState? = null): YummyDroidUiState {
    if (!forcedOfflineMode) return this
    // Queue progress can change many times without affecting any episode or selection.
    val group = if (previous?.forcedOfflineMode == true && videos === previous.videos &&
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
