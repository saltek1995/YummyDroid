package me.yummydroid.app

import android.app.Application
import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.SystemClock
import androidx.annotation.StringRes
import java.net.UnknownHostException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.yummydroid.app.data.AnimeRatingStateStorage
import me.yummydroid.app.data.AppSettings
import me.yummydroid.app.data.AppSettingsStorage
import me.yummydroid.app.data.AuthStorage
import me.yummydroid.app.data.BrowseFilters
import me.yummydroid.app.data.FilterOption
import me.yummydroid.app.data.GitHubUpdateChecker
import me.yummydroid.app.data.HistoryAnimeCacheStorage
import me.yummydroid.app.data.PlaybackProgress
import me.yummydroid.app.data.PlaybackProgressStorage
import me.yummydroid.app.data.PlaybackSelection
import me.yummydroid.app.data.PreferredQuality
import me.yummydroid.app.data.SearchHistoryStorage
import me.yummydroid.app.data.SiteDomainResolver
import me.yummydroid.app.data.SiteNotification
import me.yummydroid.app.data.UserAnimeListMark
import me.yummydroid.app.data.VideoSubscription
import me.yummydroid.app.data.VideoVariant
import me.yummydroid.app.data.YummyAnimeRepository
import me.yummydroid.app.data.isNewerThanVersion
import me.yummydroid.app.data.normalized
import me.yummydroid.app.data.toAnimeSummary

internal class YummyDroidRuntime(
    private val application: Application,
    private val scope: CoroutineScope,
) {
    private val appForeground = MutableStateFlow(false)

    fun setAppForeground(foreground: Boolean) {
        appForeground.value = foreground
    }

    private val settingsStorage = AppSettingsStorage(application)
    private val playbackProgressStorage = PlaybackProgressStorage(application)
    private val historyAnimeCacheStorage = HistoryAnimeCacheStorage(application)
    private val searchHistoryStorage = SearchHistoryStorage(application)
    private val initialSettings = settingsStorage.read()
    private val authStorage = AuthStorage(application)
    private val siteDomainResolver = SiteDomainResolver(candidates = initialSettings.siteDomains)
    val lastVerifiedSite get() = siteDomainResolver.lastVerifiedSite
    private val repository = YummyAnimeRepository(
        context = application,
        siteDomainResolver = siteDomainResolver,
        authStorage = authStorage,
    )
    private val profileNotificationCoordinator = createProfileNotificationCoordinator(
        application = application,
        authStorage = authStorage,
        repository = repository,
    )
    private val animeRatingCoordinator = createAnimeRatingCoordinator(
        application = application,
        repository = repository,
    )
    private val videoSubscriptionCoordinator = createVideoSubscriptionCoordinator(
        repository = repository,
    )
    private val animeDetailsLoadCoordinator = createAnimeDetailsLoadCoordinator(
        repository = repository,
        animeRatingCoordinator = animeRatingCoordinator,
        historyAnimeCacheStorage = historyAnimeCacheStorage,
        playbackProgressStorage = playbackProgressStorage,
    )
    private val animeDetailsExtrasCoordinator = createAnimeDetailsExtrasCoordinator(
        repository = repository,
        animeRatingCoordinator = animeRatingCoordinator,
    )
    private val watchHistoryCoordinator = createWatchHistoryCoordinator(
        playbackProgressStorage = playbackProgressStorage,
        historyAnimeCacheStorage = historyAnimeCacheStorage,
        repository = repository,
    )
    private val playbackProgressOperations = KeyedLatestStateOperationCoordinator<Long>()
    private val playbackHistoryOperations = LatestStateOperationCoordinator()
    private val initiallyOffline = !repository.isNetworkAvailable()
    private val _uiState = MutableStateFlow(
        YummyDroidUiState(
            settings = initialSettings,
            filters = initialSettings.savedBrowseFilters,
            forcedOfflineMode = initiallyOffline,
            homeSection = if (initiallyOffline) BrowseSection.Downloads else BrowseSection.Catalog,
        ),
    )
    val uiState: StateFlow<YummyDroidUiState> = _uiState
    private val currentUiState: () -> YummyDroidUiState = { _uiState.value }
    private val updateUiState: ((YummyDroidUiState) -> YummyDroidUiState) -> Unit = { transform ->
        _uiState.update { previous ->
            transform(previous).withContentContextTransition(previous)
                .withCurrentOfflineVideos(previous).withOfflineDetailsState(previous)
        }
    }
    private val profilePlaybackHistoryCache = ProfilePlaybackHistoryCache()
    private val playerNoticeRuntime = PlayerNoticeRuntime(
        updateState = updateUiState,
        sourceFallbackMessage = { selectedLabel, reason, fallbackLabel ->
            uiString(R.string.ui_source_fallback_notice, selectedLabel, reason, fallbackLabel)
        },
        voiceFallbackMessage = { previousVoice, fallbackEpisode, fallbackVoice ->
            uiString(R.string.ui_voice_fallback_toast, previousVoice, fallbackEpisode, fallbackVoice)
        },
        playbackPlayerErrorMessage = { uiString(R.string.ui_playback_player_error) },
        playbackBufferingTimeoutMessage = { uiString(R.string.ui_playback_buffer_not_filling) },
        genericSourceLabel = { uiString(R.string.ui_source) },
    )
    private val playbackHistoryStateRuntime = PlaybackHistoryStateRuntime(
        scope = scope,
        uiState = _uiState,
        playbackProgressStorage = playbackProgressStorage,
        watchHistoryCoordinator = watchHistoryCoordinator,
        playbackProgressOperations = playbackProgressOperations,
        playbackHistoryOperations = playbackHistoryOperations,
        profilePlaybackHistoryCache = profilePlaybackHistoryCache,
        saveProgressToSite = repository::saveProfileProgress,
        requestCaptchaRetry = { throwable, action -> requestCaptchaRetry(throwable, action) },
        isActiveProfile = ::isActiveProfile,
    )
    private val profileNotificationStateRuntime = ProfileNotificationStateRuntime(
        scope = scope,
        coordinator = profileNotificationCoordinator,
        currentState = currentUiState,
        updateState = updateUiState,
        requestCaptchaRetry = { throwable, action -> requestCaptchaRetry(throwable, action) },
        showErrorNotice = playerNoticeRuntime::showTransientNotice,
    )
    private val animeRatingStateRuntime = AnimeRatingStateRuntime(
        scope = scope,
        coordinator = animeRatingCoordinator,
        currentState = currentUiState,
        updateState = updateUiState,
        authenticatedDetailsAnimeId = ::authenticatedDetailsAnimeIdOrNull,
        cacheDetailsRouteState = ::cacheDetailsRouteState,
        requestCaptchaRetry = { throwable, action -> requestCaptchaRetry(throwable, action) },
        showErrorNotice = playerNoticeRuntime::showTransientNotice,
        invalidateDetailsRouteState = { detailsRouteCache.remove(it) },
    )
    private val videoSubscriptionStateCoordinator = VideoSubscriptionStateCoordinator(
        scope = scope,
        subscriptions = videoSubscriptionCoordinator,
        currentState = currentUiState,
        updateState = updateUiState,
        requestCaptchaRetry = { throwable, action -> requestCaptchaRetry(throwable, action) },
        cacheDetailsRouteState = ::cacheDetailsRouteState,
        cacheCurrentDetailsRouteState = ::cacheCurrentDetailsRouteState,
        errorMessage = { failure ->
            when {
                failure is kotlinx.serialization.SerializationException -> uiString(R.string.ui_subscription_bad_response)
                failure.message == SUBSCRIPTION_ENABLE_FAILED_KEY -> uiString(R.string.ui_subscription_enable_failed)
                failure.message == SUBSCRIPTION_DISABLE_FAILED_KEY -> uiString(R.string.ui_subscription_disable_failed)
                failure.message == SUBSCRIPTION_TARGET_NOT_FOUND_KEY -> uiString(R.string.ui_subscription_target_missing)
                else -> failure.userMessage()
            }
        },
        showToggleNotice = { subscribed ->
            playerNoticeRuntime.showTransientNotice(
                uiString(
                    if (subscribed) {
                        R.string.ui_subscription_enabled
                    } else {
                        R.string.ui_subscription_disabled
                    },
                ),
            )
        },
        showErrorNotice = playerNoticeRuntime::showTransientNotice,
        invalidateDetailsRouteState = { detailsRouteCache.remove(it) },
    )
    private val animeCardMarksCoordinator = AnimeCardMarksCoordinator(
        currentState = currentUiState,
        updateState = updateUiState,
        fetchMarks = repository::getUserAnimeMarks,
        readCachedMarks = repository::getCachedUserAnimeMarks,
        saveCachedMarks = repository::cacheUserAnimeMarks,
        onLoadFailure = { AppLog.w("YummyDroidMarks", "Failed to load card anime marks", it) },
    )
    private val animeMarkCoordinator = AnimeMarkCoordinator(
        scope = scope,
        currentState = currentUiState,
        updateState = updateUiState,
        getAnimeMark = repository::getAnimeMark,
        setAnimeListMark = repository::setAnimeListMark,
        removeAnimeListMark = repository::removeAnimeListMark,
        setFavorite = repository::setFavorite,
        authenticatedDetailsAnimeId = ::authenticatedDetailsAnimeIdOrNull,
        requestCaptchaRetry = { throwable, action -> requestCaptchaRetry(throwable, action) },
        cacheDetailsRouteState = ::cacheDetailsRouteState,
        onMutationFailure = playerNoticeRuntime::showTransientNotice,
        invalidateDetailsRouteState = { detailsRouteCache.remove(it) },
        onMarkChanged = animeCardMarksCoordinator::recordMark,
        onAutoMarkFailure = { throwable ->
            AppLog.w("YummyDroidMarks", "Failed to auto set anime mark", throwable)
        },
    )
    private val playbackSessionCoordinator = PlaybackSessionCoordinator(
        scope = scope,
        sourceCoordinator = PlaybackSourceCoordinator(
            resolveLocalStream = repository::resolveVideoStream,
            resolveBestPlayback = { candidates, preferredQuality, metadataCandidates, waitForRuntimeSubtitles ->
                repository.resolveBestPlaybackSource(
                    candidates = candidates,
                    preferredQuality = preferredQuality,
                    metadataCandidates = metadataCandidates,
                    waitForRuntimeSubtitles = waitForRuntimeSubtitles,
                )
            },
            couldNotSelectSourceMessage = { uiString(R.string.ui_could_not_select_video_source) },
            noFallbackAfterManualMessage = {
                uiString(R.string.ui_no_fallback_video_sources_after_manual_selection)
            },
            readPlaybackSelection = playbackProgressStorage::readSelection,
            savePlaybackSelection = playbackProgressStorage::saveSelection,
        ),
        currentState = currentUiState,
        updateState = updateUiState,
        resolvePlaybackMetadata = repository::resolvePlaybackMetadata,
        cachedSiteBaseUrl = repository::cachedSiteBaseUrl,
        offlineUnavailableMessage = { uiString(R.string.ui_episode_unavailable_offline) },
        sourceResolveTimeoutMessage = { uiString(R.string.ui_some_sources_did_not_respond) },
        onFallbackNotice = playerNoticeRuntime::showPlaybackSourceFallbackNotice,
        onVoiceFallbackNotice = playerNoticeRuntime::showPlaybackVoiceFallbackNotice,
        onMetadataFailure = { throwable ->
            AppLog.w("YummyDroidPlayer", "Playback metadata load failed", throwable)
        },
    )
    private val browseContentCoordinator = BrowseContentCoordinator(
        scope = scope,
        currentState = currentUiState,
        updateState = updateUiState,
        fetchCatalog = { filters, offset, limit -> repository.getFeatured(filters, offset, limit) },
        searchCatalog = { query, filters, offset, limit -> repository.search(query, filters, offset, limit) },
        fetchSchedule = repository::getSchedule,
        fetchOfflineEntries = repository::offlineInventory,
        isOfflineConnectivityFailure = { throwable -> throwable.isOfflineConnectivityFailure() },
        watchHistoryCoordinator = watchHistoryCoordinator,
        historyOperations = playbackHistoryOperations,
        requestCaptchaRetry = { throwable, action -> requestCaptchaRetry(throwable, action) },
        historyUnavailableMessage = { uiString(R.string.ui_history_temporarily_unavailable) },
        monotonicClockMs = SystemClock::elapsedRealtime,
        onOfflineFiltersUnavailable = { inventory ->
            playerNoticeRuntime.showTransientNotice(uiString(
                if (inventory) R.string.ui_offline_inventory_filters_paused else R.string.ui_offline_filters_unavailable,
            ))
        },
        onPlaybackHistoryUpdated = {
            _uiState.value.details.readyDataOrNull()?.id?.let(::refreshPlaybackProgressSnapshot)
        },
    )
    private val appSettingsRuntime = AppSettingsRuntime(
        scope = scope,
        settingsStorage = settingsStorage,
        repository = repository,
        siteDomainResolver = siteDomainResolver,
        currentState = currentUiState,
        updateState = updateUiState,
        reloadCurrentRoute = { route ->
            detailsRouteCache.clear()
            detailsLoadOperations.cancel()
            detailsExtrasOperations.cancel()
            commentsOperations.cancel()
            commentMutations.cancel()
            browseContentCoordinator.clearCaches()
            appContentRefreshRuntime.loadFilterCatalog()
            when (route) {
                AppRoute.Home -> browseContentCoordinator.reload()
                is AppRoute.Details -> openAnime(route.animeId, pushCurrent = false, reload = true)
                is AppRoute.Player -> {
                    route.video.animeId.takeIf { it > 0L }?.let { animeId ->
                        openAnime(animeId, pushCurrent = false, reload = true)
                    }
                }
            }
        },
        currentVersionInstalledMessage = { uiString(R.string.ui_current_version_installed) },
    )
    private val browseActionRuntime = BrowseActionRuntime(
        scope = scope,
        searchHistoryStorage = searchHistoryStorage,
        currentState = currentUiState,
        updateState = updateUiState,
        browseContentCoordinator = browseContentCoordinator,
        saveBrowseFilters = appSettingsRuntime::saveBrowseFilters,
        offlineUnavailableMessage = { uiString(R.string.ui_offline_mode_unavailable) },
        showNotice = playerNoticeRuntime::showTransientNotice,
    )

    private val detailsLoadOperations = LatestStateOperationCoordinator()
    private val detailsExtrasOperations = LatestStateOperationCoordinator()
    private val commentsOperations = LatestStateOperationCoordinator()
    private val commentMutations = SerialStateOperationCoordinator()
    private val cacheMaintenanceOperations = SerialStateOperationCoordinator()
    private val authOperations = LatestStateOperationCoordinator()
    private val detailsRouteCache = mutableMapOf<Long, DetailsRouteCache>()
    private val appContentRefreshRuntime = AppContentRefreshRuntime(
        scope = scope,
        repository = repository,
        currentState = currentUiState,
        updateState = updateUiState,
        networkChanges = observeNetworkChanges(application),
        appForeground = appForeground,
        onOffline = ::enterOfflineMode,
        onReconnect = {
            val state = currentUiState()
            if (state.route != AppRoute.Home || state.homeSection != BrowseSection.History) {
                playbackHistoryStateRuntime.syncPlaybackHistoryFromSite()
            }
        },
        reloadCurrentRoute = { route ->
            when (route) {
                AppRoute.Home -> browseContentCoordinator.reload()
                is AppRoute.Details -> openAnime(route.animeId, pushCurrent = false, reload = true)
                is AppRoute.Player -> Unit
            }
        },
    )
    private val offlineContentRuntime = OfflineContentRuntime(
        application = application,
        scope = scope,
        repository = repository,
        playbackProgressStorage = playbackProgressStorage,
        historyAnimeCacheStorage = historyAnimeCacheStorage,
        cacheMaintenanceOperations = cacheMaintenanceOperations,
        detailsLoadOperations = detailsLoadOperations,
        playbackProgressOperations = playbackProgressOperations,
        playbackHistoryOperations = playbackHistoryOperations,
        browseContentCoordinator = browseContentCoordinator,
        currentState = currentUiState,
        updateState = updateUiState,
        clearDetailsRouteCache = detailsRouteCache::clear,
        refresh = ::refresh,
        showNotice = playerNoticeRuntime::showTransientNotice,
        stringResource = { resId -> uiString(resId) },
    )
    private val authStateRuntime = AuthStateRuntime(
        application = application,
        scope = scope,
        repository = repository,
        authOperations = authOperations,
        playbackProgressOperations = playbackProgressOperations,
        playbackHistoryOperations = playbackHistoryOperations,
        animeRatingCoordinator = animeRatingCoordinator,
        animeRatingStateRuntime = animeRatingStateRuntime,
        videoSubscriptionStateCoordinator = videoSubscriptionStateCoordinator,
        animeMarkCoordinator = animeMarkCoordinator,
        playbackHistoryStateRuntime = playbackHistoryStateRuntime,
        profileNotificationStateRuntime = profileNotificationStateRuntime,
        browseContentCoordinator = browseContentCoordinator,
        detailsLoadOperations = detailsLoadOperations,
        detailsExtrasOperations = detailsExtrasOperations,
        commentsOperations = commentsOperations,
        commentMutations = commentMutations,
        currentState = currentUiState,
        updateState = updateUiState,
        saveBrowseFilters = appSettingsRuntime::saveBrowseFilters,
        clearDetailsRouteCache = detailsRouteCache::clear,
        loadAnimeDetails = ::loadAnimeDetails,
        loadAnimeExtras = ::loadAnimeExtras,
        syncPlaybackHistoryFromSite = { mergeLocalHistory, mergeCandidates, allowLocalHistoryMergePrompt ->
            syncPlaybackHistoryFromSite(
                mergeLocalHistory = mergeLocalHistory,
                mergeCandidates = mergeCandidates,
                allowLocalHistoryMergePrompt = allowLocalHistoryMergePrompt,
            )
        },
        enterLoginAndPasswordMessage = { uiString(R.string.ui_enter_login_and_password) },
    )
    private val playbackActionRuntime = PlaybackActionRuntime(
        scope = scope,
        repository = repository,
        playbackSessionCoordinator = playbackSessionCoordinator,
        animeMarkCoordinator = animeMarkCoordinator,
        playbackHistoryStateRuntime = playbackHistoryStateRuntime,
        playbackProgressStorage = playbackProgressStorage,
        historyAnimeCacheStorage = historyAnimeCacheStorage,
        playbackProgressOperations = playbackProgressOperations,
        profilePlaybackHistoryCache = profilePlaybackHistoryCache,
        browseContentCoordinator = browseContentCoordinator,
        currentState = currentUiState,
        updateState = updateUiState,
        updateCachedPlaybackProgress = ::updateCachedPlaybackProgress,
        clearCachedPlaybackProgress = ::clearCachedPlaybackProgress,
        isActiveProfile = ::isActiveProfile,
        requestCaptchaRetry = { throwable, action -> requestCaptchaRetry(throwable, action) },
        playbackFailureReason = playerNoticeRuntime::playbackFailureReason,
        openAnime = { animeId, pushCurrent -> openAnime(animeId, pushCurrent = pushCurrent) },
        showNotice = playerNoticeRuntime::showTransientNotice,
        loadNextAnime = { id, offline ->
            animeDetailsLoadCoordinator.loadNextTitleDetails(id, offline) { _uiState.value }
        },
        cacheLoadedAnime = animeDetailsLoadCoordinator::cache,
        cachedPlaybackAnime = { id ->
            detailsRouteCache[id]?.takeIf { it.context == _uiState.value.contentContext() }
                ?.details?.data?.toAnimeSummary()
        },
    )
    private val animeDetailsStateRuntime = AnimeDetailsStateRuntime(
        scope = scope,
        playbackProgressStorage = playbackProgressStorage,
        animeDetailsLoadCoordinator = animeDetailsLoadCoordinator,
        animeDetailsExtrasCoordinator = animeDetailsExtrasCoordinator,
        animeMarkCoordinator = animeMarkCoordinator,
        videoSubscriptionStateCoordinator = videoSubscriptionStateCoordinator,
        browseContentCoordinator = browseContentCoordinator,
        detailsLoadOperations = detailsLoadOperations,
        detailsExtrasOperations = detailsExtrasOperations,
        commentsOperations = commentsOperations,
        commentMutations = commentMutations,
        cacheMaintenanceOperations = cacheMaintenanceOperations,
        currentState = currentUiState,
        updateState = updateUiState,
        saveBrowseFilters = appSettingsRuntime::saveBrowseFilters,
        cachedDetailsRoute = { id -> detailsRouteCache[id]?.takeIf { it.context == _uiState.value.contentContext() } },
        cacheCurrentDetailsRouteState = ::cacheCurrentDetailsRouteState,
        cacheDetailsRouteState = { animeId -> cacheDetailsRouteState(animeId) },
        updateCachedPlaybackProgress = ::updateCachedPlaybackProgressWithSelection,
        restoreNavigationEntry = { entry, remainingBackStack, preserveHomeSection ->
            restoreNavigationEntry(
                entry = entry,
                remainingBackStack = remainingBackStack,
                preserveHomeSection = preserveHomeSection,
            )
        },
        authenticatedDetailsAnimeId = ::authenticatedDetailsAnimeIdOrNull,
        requestCaptchaRetry = { throwable, action -> requestCaptchaRetry(throwable, action) },
        isOfflineConnectivityFailure = { throwable -> throwable.isOfflineConnectivityFailure() },
        offlineUnavailableMessage = { uiString(R.string.ui_offline_mode_unavailable) },
        showNotice = playerNoticeRuntime::showTransientNotice,
    )
    private val navigationStateRuntime = NavigationStateRuntime(
        currentState = currentUiState,
        publishState = { state -> updateUiState { state } },
        updateState = updateUiState,
        browseActionRuntime = browseActionRuntime,
        browseContentCoordinator = browseContentCoordinator,
        cachedDetailsRoute = { id -> detailsRouteCache[id]?.takeIf { it.context == _uiState.value.contentContext() } },
        cacheCurrentDetailsRouteState = ::cacheCurrentDetailsRouteState,
        loadAnimeDetails = ::loadAnimeDetails,
        openAnime = { animeId, pushCurrent -> openAnime(animeId, pushCurrent = pushCurrent) },
        playRouteVideo = { route ->
            playbackActionRuntime.playVideoAt(
                video = route.video,
                startPositionMs = route.startPositionMs,
                titleOverride = route.animeTitle,
                preferredQuality = route.preferredQuality,
            )
        },
    )

    init {
        scope.launch {
            observeShelfResume(_uiState, playbackProgressStorage, historyAnimeCacheStorage)
        }
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            observeAnimeCardRatings(_uiState, animeRatingCoordinator.cardRatings, updateUiState)
        }
        scope.launch {
            observeAnimeCardMarks(_uiState, animeCardMarksCoordinator)
        }
        scope.launch {
            observeHistoryBrowse(_uiState, updateUiState, repository::filterHistory)
        }
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            var revision = repository.animeMarksChanges.value.revision
            repository.animeMarksChanges.collect { change ->
                if (change.revision != revision) {
                    revision = change.revision
                    if (change.userId == _uiState.value.auth.profile?.id) browseContentCoordinator.invalidateAnimeMarks()
                }
            }
        }
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            var revision = repository.accountContentChanges.value
            repository.accountContentChanges.collect { current ->
                if (current != revision) {
                    revision = current
                    detailsRouteCache.clear()
                    browseContentCoordinator.invalidateAccountContent()
                }
            }
        }
        DownloadCenter.initialize(application)
        repository.updateContentLanguage(initialSettings.contentLanguage)
        // The storage revision flow supplies both the initial inventory and later changes.
        offlineContentRuntime.observeDownloadQueue()
        browseActionRuntime.restoreSearchHistory()
        // Profile restoration starts the visible section after reading the local identity.
        // Other sections load on demand through ensureLoaded.
        restoreProfile()
        appContentRefreshRuntime.loadFilterCatalog()
        appSettingsRuntime.refreshSiteBaseUrl()
        appContentRefreshRuntime.startOfflineRecoveryMonitor()
        if (!BuildConfig.UI_PREVIEW && initialSettings.autoCheckUpdates) {
            checkForUpdates()
        }
    }

    private fun enterOfflineMode() {
        updateUiState { it.copy(forcedOfflineMode = true, networkUnavailable = !repository.isNetworkAvailable()).withOfflineDetailsState() }
        detailsExtrasOperations.cancel()
        commentsOperations.cancel()
        animeMarkCoordinator.cancelLoad()
        playbackProgressOperations.cancelAll()
        playbackHistoryOperations.cancel()
        playbackSessionCoordinator.enterOfflineMode()
    }

    private val userContentRefreshCoordinator = UserContentRefreshCoordinator(
        scope = scope,
        currentState = currentUiState,
        invalidateRemoteCache = repository::invalidateContentCacheForRefresh,
        invalidateRouteCaches = {
            detailsRouteCache.clear()
            browseContentCoordinator.clearCaches()
            detailsLoadOperations.cancel()
            detailsExtrasOperations.cancel()
            commentsOperations.cancel()
            updateUiState { it.copy(
                detailsContentContext = null, details = LoadState.Loading, videos = LoadState.Loading,
                detailsExtras = LoadState.Loading, animeMark = LoadState.Ready(null),
                featured = LoadState.Loading, featuredPaging = PagingUiState(),
                searchResults = LoadState.Loading, searchPaging = PagingUiState(), schedule = LoadState.Loading,
            ) }
        },
        reloadRoute = { route -> when (route) {
            AppRoute.Home -> browseContentCoordinator.reload()
            is AppRoute.Details -> openAnime(route.animeId, pushCurrent = false, reload = true)
            is AppRoute.Player -> Unit
        } },
    )

    fun refresh() {
        if (currentUiState().forcedOfflineMode) {
            appContentRefreshRuntime.retryConnection()
            refreshOfflineDownloads()
        } else userContentRefreshCoordinator.refresh()
    }

    fun refreshOfflineDownloads() {
        browseContentCoordinator.loadOfflineEntries()
    }

    fun updateSearchQuery(query: String) {
        browseActionRuntime.updateSearchQuery(query)
    }

    fun editSearchHistory(query: String, catalog: Boolean, restoreAt: Int?) =
        browseActionRuntime.editSearchHistory(query, catalog, restoreAt)

    fun submitSearchQuery(query: String) {
        browseActionRuntime.submitSearchQuery(query)
    }

    fun selectSearchHistoryQuery(query: String) {
        browseActionRuntime.selectSearchHistoryQuery(query)
    }

    fun updateFilters(filters: BrowseFilters) {
        browseActionRuntime.updateFilters(filters)
    }

    fun resetFilters() {
        browseActionRuntime.resetFilters()
    }

    fun updateSettings(settings: AppSettings) {
        appSettingsRuntime.updateSettings(settings)
    }

    fun checkForUpdates() {
        appSettingsRuntime.checkForUpdates()
    }

    fun selectBrowseSection(section: BrowseSection) {
        navigationStateRuntime.selectBrowseSection(section)
    }

    fun openLibraryFilter() {
        browseActionRuntime.openLibraryFilter()
    }

    fun filterByGenre(animeId: Long, genre: FilterOption) {
        animeDetailsStateRuntime.filterByGenre(animeId, genre)
    }

    fun filterByYear(animeId: Long, year: Int) {
        animeDetailsStateRuntime.filterByYear(animeId, year)
    }

    fun filterByStudio(animeId: Long, studio: FilterOption) {
        animeDetailsStateRuntime.filterByStudio(animeId, studio)
    }

    fun filterByCreator(animeId: Long, creator: FilterOption) {
        animeDetailsStateRuntime.filterByCreator(animeId, creator)
    }

    fun resumeFromShelf(animeId: Long) {
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            val profileId = uiState.value.auth.profile?.id
            resumeShelfEpisode(
                state = uiState,
                animeId = animeId,
                readProgress = {
                    withContext(Dispatchers.IO) {
                        playbackProgressStorage.readForProfile(profileId, animeId).maxByOrNull { it.updatedAtMs }
                    }
                },
                open = { openAnime(it) },
                play = playbackActionRuntime::playVideoAt,
                unavailable = { playerNoticeRuntime.showTransientNotice(uiString(R.string.preview_resume_unavailable)) },
            )
        }
    }

    fun openAnime(animeId: Long, pushCurrent: Boolean = true, reload: Boolean = false) {
        animeDetailsStateRuntime.openAnime(animeId, pushCurrent, reload)
    }

    fun openAnime(target: AnimeOpenTarget, pushCurrent: Boolean = true, reload: Boolean = false) {
        animeDetailsStateRuntime.openAnime(target, pushCurrent, reload)
    }

    private fun cacheCurrentDetailsRouteState() {
        val state = _uiState.value
        val animeId = (state.route as? AppRoute.Details)?.animeId
            ?: state.details.readyDataOrNull()?.id
            ?: (state.route as? AppRoute.Player)?.video?.animeId
                ?.takeIf { it > 0L }
            ?: return
        cacheDetailsRouteState(animeId, state)
    }

    private fun cacheDetailsRouteState(animeId: Long, state: YummyDroidUiState = _uiState.value) {
        if (state.details.readyDataOrNull()?.id != animeId) return
        val snapshot = if (animeMarkCoordinator.hasPendingMutation(animeId) || animeRatingCoordinator.hasPendingMutation(animeId)) {
            null
        } else state.toDetailsRouteCacheOrNull(animeId)
        if (snapshot == null) detailsRouteCache.remove(animeId)
        else detailsRouteCache[animeId] = snapshot
    }

    private fun updateCachedPlaybackProgress(progress: PlaybackProgress, history: List<PlaybackProgress>) {
        updateCachedPlaybackProgress(
            progress = progress,
            history = history,
            selectedGroup = progress.groupKey.takeIf { it.isNotBlank() },
        )
    }

    private fun updateCachedPlaybackProgressWithSelection(
        progress: PlaybackProgress,
        history: List<PlaybackProgress>,
        selection: PlaybackSelection?,
    ) {
        val cachedRoute = detailsRouteCache[progress.animeId] ?: return
        val videos = cachedRoute.videos.readyListOrEmpty()
        val selectedGroup = resolveSelectedPlaybackGroup(
            videos = videos,
            playbackSelection = selection,
            progressGroupKey = progress.groupKey,
            currentGroupKey = cachedRoute.selectedVideoGroup,
            offlineMode = cachedRoute.context.offline,
        )
        updateCachedPlaybackProgress(progress, history, selectedGroup)
    }

    private fun updateCachedPlaybackProgress(
        progress: PlaybackProgress,
        history: List<PlaybackProgress>,
        selectedGroup: String?,
    ) {
        val cachedRoute = detailsRouteCache[progress.animeId] ?: return
        detailsRouteCache[progress.animeId] = cachedRoute.copy(
            selectedVideoGroup = selectedGroup ?: cachedRoute.selectedVideoGroup,
            playbackProgress = progress,
            playbackHistory = history,
        )
    }

    private fun refreshPlaybackProgressSnapshot(animeId: Long) {
        animeDetailsStateRuntime.refreshPlaybackProgressSnapshot(animeId)
    }

    private fun clearCachedPlaybackProgress(animeId: Long) {
        val cachedRoute = detailsRouteCache[animeId] ?: return
        detailsRouteCache[animeId] = cachedRoute.copy(
            playbackProgress = null,
            playbackHistory = emptyList(),
        )
    }

    private fun loadAnimeDetails(animeId: Long) {
        animeDetailsStateRuntime.loadAnimeDetails(animeId)
    }

    fun selectVideoGroup(groupKey: String) {
        currentUiState().videos.readyListOrEmpty()
            .firstOrNull { video -> video.groupKey == groupKey }
            ?.let(playbackSessionCoordinator::rememberManualSource)
        animeDetailsStateRuntime.selectVideoGroup(groupKey)
    }

    fun downloadVideoForOffline(video: VideoVariant, preferredQuality: PreferredQuality = PreferredQuality.Auto) {
        offlineContentRuntime.downloadVideoForOffline(video, preferredQuality)
    }

    suspend fun resolveAvailableDownloadQualities(
        video: VideoVariant,
        videos: List<VideoVariant>,
        allEpisodes: Boolean,
    ): List<PreferredQuality> {
        return offlineContentRuntime.resolveAvailableDownloadQualities(video, videos, allEpisodes)
    }

    suspend fun resolveSampledDownloadQualities(
        selectedVoiceKeys: Set<String>,
        videos: List<VideoVariant>,
    ): Map<String, List<PreferredQuality>> {
        return offlineContentRuntime.resolveSampledDownloadQualities(selectedVoiceKeys, videos)
    }

    fun downloadAllVideosForOffline(plan: DownloadPlan) {
        offlineContentRuntime.downloadAllVideosForOffline(plan)
    }

    fun deleteOfflineVideo(animeId: Long, videoId: Long, playbackUrl: String? = null) {
        offlineContentRuntime.deleteOfflineVideo(animeId, videoId, playbackUrl)
    }

    fun deleteOfflineAnime(animeId: Long) {
        offlineContentRuntime.deleteOfflineAnime(animeId)
    }

    fun refreshAppContentCacheSize() {
        offlineContentRuntime.refreshAppContentCacheSize()
    }

    fun clearAppContentCache() {
        offlineContentRuntime.clearAppContentCache()
    }

    fun clearDownloadHistory() {
        offlineContentRuntime.clearDownloadHistory()
    }

    fun cancelDownload(taskId: Long) {
        offlineContentRuntime.cancelDownload(taskId)
    }

    fun pauseDownload(taskId: Long) {
        offlineContentRuntime.pauseDownload(taskId)
    }

    fun resumeDownload(taskId: Long) {
        offlineContentRuntime.resumeDownload(taskId)
    }

    fun loadMoreAnime() {
        browseContentCoordinator.loadMore()
    }

    fun playVideo(video: VideoVariant) {
        playbackActionRuntime.playVideo(video)
    }

    fun playVideo(video: VideoVariant, animeTitle: String) {
        playbackActionRuntime.playVideo(video, animeTitle)
    }

    fun playVideoAt(video: VideoVariant, startPositionMs: Long) {
        playbackActionRuntime.playVideoAt(video, startPositionMs)
    }

    fun playVideoAtQuality(video: VideoVariant, startPositionMs: Long, preferredQuality: PreferredQuality) {
        playbackActionRuntime.playVideoAtQuality(video, startPositionMs, preferredQuality)
    }

    fun selectPlaybackSource(video: VideoVariant, startPositionMs: Long) {
        playbackActionRuntime.selectPlaybackSource(video, startPositionMs)
    }

    fun playVideoWithResumeChoice(video: VideoVariant, resumePositionMs: Long) {
        playbackActionRuntime.playVideoWithResumeChoice(video, resumePositionMs)
    }

    fun choosePlayerResumePosition(startPositionMs: Long) {
        playbackActionRuntime.choosePlayerResumePosition(startPositionMs)
    }

    fun consumePlayerNotice(id: Long) {
        _uiState.update { state ->
            if (state.playerNotice?.id == id) state.copy(playerNotice = null) else state
        }
    }

    private fun uiString(@StringRes resId: Int, vararg formatArgs: Any): String {
        val language = _uiState.value.settings.contentLanguage
        val context = application
        return if (formatArgs.isEmpty()) {
            context.localizedString(resId, language)
        } else {
            context.localizedString(resId, language, *formatArgs)
        }
    }

    private fun Throwable.isOfflineConnectivityFailure(): Boolean {
        return causalChain().any { it is UnknownHostException } ||
            userMessage().contains("Unable to resolve host", ignoreCase = true) ||
            userMessage().contains("No address associated with hostname", ignoreCase = true)
    }

    private fun Throwable.causalChain(): Sequence<Throwable> = sequence {
        val visited = mutableSetOf<Throwable>()
        var current: Throwable? = this@causalChain
        while (current != null && visited.add(current)) {
            yield(current)
            current = current.cause
        }
    }

    fun fallbackPlaybackSource(failedVideo: VideoVariant, playbackPositionMs: Long, failure: PlaybackFailure) {
        playbackActionRuntime.fallbackPlaybackSource(failedVideo, playbackPositionMs, failure)
    }

    fun confirmPlaybackSource(video: VideoVariant) {
        playbackActionRuntime.confirmPlaybackSource(video)
    }

    fun handlePlaybackEnded(video: VideoVariant) {
        playbackActionRuntime.handlePlaybackEnded(video)
    }

    fun confirmNextTitleSuggestion(requestId: Long) { playbackActionRuntime.confirmNextTitleSuggestion(requestId) }
    fun dismissNextTitleSuggestion(requestId: Long) { playbackActionRuntime.dismissNextTitleSuggestion(requestId) }

    fun updatePendingPlaybackIntent(video: VideoVariant, playWhenReady: Boolean) {
        playbackActionRuntime.updatePendingPlaybackIntent(video, playWhenReady)
    }

    fun updatePendingPlaybackPosition(video: VideoVariant, positionMs: Long) {
        playbackActionRuntime.updatePendingPlaybackPosition(video, positionMs)
    }

    fun updatePendingRecoveryIntent(video: VideoVariant, playWhenReady: Boolean) {
        playbackActionRuntime.updatePendingRecoveryIntent(video, playWhenReady)
    }

    fun updatePendingRecoveryPosition(video: VideoVariant, positionMs: Long) {
        playbackActionRuntime.updatePendingRecoveryPosition(video, positionMs)
    }

    fun savePlaybackProgress(video: VideoVariant, positionMs: Long, durationMs: Long) {
        playbackActionRuntime.savePlaybackProgress(video, positionMs, durationMs)
    }

    fun resetAnimeWatchProgress(animeId: Long) {
        playbackActionRuntime.resetAnimeWatchProgress(animeId)
    }

    fun retryMetadata() = playbackSessionCoordinator.retryMetadata()

    fun retryVideo() {
        playbackActionRuntime.retryVideo()
    }

    fun submitCaptchaResponse(captchaResponse: String) {
        authStateRuntime.submitCaptchaResponse(captchaResponse)
    }

    fun cancelCaptchaChallenge(error: String?) {
        authStateRuntime.cancelCaptchaChallenge(error)
    }

    private fun requestCaptchaRetry(throwable: Throwable, action: suspend () -> Unit): Boolean {
        return authStateRuntime.requestCaptchaRetry(throwable, action)
    }

    fun login(login: String, password: String, captchaResponse: String? = null) {
        authStateRuntime.login(login, password, captchaResponse)
    }

    fun logout() {
        authStateRuntime.logout()
    }

    private fun authenticatedDetailsAnimeIdOrNull(): Long? {
        return authStateRuntime.authenticatedDetailsAnimeIdOrNull()
    }

    fun selectAnimeListMark(mark: UserAnimeListMark) {
        animeMarkCoordinator.toggleListMark(mark)
    }

    fun toggleFavorite() {
        animeMarkCoordinator.toggleFavorite()
    }

    fun navigateBack() {
        navigationStateRuntime.navigateBack()
    }

    private fun restoreNavigationEntry(
        entry: NavigationEntry,
        remainingBackStack: List<NavigationEntry>,
        preserveHomeSection: Boolean = false,
    ) {
        navigationStateRuntime.restoreNavigationEntry(entry, remainingBackStack, preserveHomeSection)
    }
    fun refreshFilterCatalog() {
        appContentRefreshRuntime.loadFilterCatalog()
    }

    private fun restoreProfile() {
        authStateRuntime.restoreProfile()
    }

    private fun loadAnimeExtras(animeId: Long) {
        animeDetailsStateRuntime.loadAnimeExtras(animeId)
    }

    fun loadMoreAnimeComments() {
        animeDetailsStateRuntime.loadMoreAnimeComments()
    }
    fun setAnimeRating(rating: Int?) {
        animeRatingStateRuntime.setRating(rating)
    }

    fun refreshVideoSubscriptions() {
        videoSubscriptionStateCoordinator.synchronize()
    }

    fun refreshProfileNotifications() {
        profileNotificationStateRuntime.refresh()
    }

    fun markProfileNotificationRead(notification: SiteNotification) {
        profileNotificationStateRuntime.markRead(notification)
    }

    fun markAllProfileNotificationsRead() {
        profileNotificationStateRuntime.markAllRead()
    }

    fun deleteProfileNotification(notification: SiteNotification) {
        profileNotificationStateRuntime.delete(notification)
    }

    private fun isActiveProfile(profileId: Long): Boolean {
        return authStateRuntime.isActiveProfile(profileId)
    }

    fun addAnimeComment(text: String) {
        animeDetailsStateRuntime.addAnimeComment(text)
    }
    fun toggleVideoSubscription(video: VideoVariant) {
        videoSubscriptionStateCoordinator.toggle(video, showNotice = false)
    }

    fun togglePlayerVideoSubscription(video: VideoVariant) {
        videoSubscriptionStateCoordinator.toggle(video, showNotice = true)
    }

    fun unsubscribeVideoSubscription(subscription: VideoSubscription) {
        videoSubscriptionStateCoordinator.unsubscribe(subscription)
    }

    private fun syncPlaybackHistoryFromSite(
        mergeLocalHistory: Boolean = false,
        mergeCandidates: List<PlaybackProgress>? = null,
        allowLocalHistoryMergePrompt: Boolean = false,
    ) {
        playbackHistoryStateRuntime.syncPlaybackHistoryFromSite(
            mergeLocalHistory = mergeLocalHistory,
            mergeCandidates = mergeCandidates,
            allowLocalHistoryMergePrompt = allowLocalHistoryMergePrompt,
        )
    }

    fun confirmLocalWatchHistoryMerge() {
        playbackHistoryStateRuntime.confirmLocalWatchHistoryMerge()
    }

    fun dismissLocalWatchHistoryMerge() {
        playbackHistoryStateRuntime.dismissLocalWatchHistoryMerge()
    }
}

internal fun createProfileNotificationCoordinator(
    application: Application,
    authStorage: AuthStorage,
    repository: YummyAnimeRepository,
): ProfileNotificationCoordinator {
    return ProfileNotificationCoordinator(
        runtime = AndroidProfileNotificationRuntime(application, authStorage),
        fetchNotifications = { limit -> repository.getProfileNotifications(limit = limit) },
        markNotificationRead = { notificationId ->
            repository.markProfileNotificationRead(notificationId)
        },
        markAllNotificationsRead = {
            repository.markProfileNotificationsRead()
        },
        deleteNotification = { notificationId ->
            repository.deleteProfileNotification(notificationId)
        },
    )
}

internal fun createAnimeRatingCoordinator(
    application: Application,
    repository: YummyAnimeRepository,
): AnimeRatingCoordinator {
    val ratingStorage = AnimeRatingStateStorage(application)
    return AnimeRatingCoordinator(
        readRatings = ratingStorage::read,
        saveRatings = ratingStorage::save,
        setRating = repository::setAnimeRating,
        deleteRating = repository::deleteAnimeRating,
        fetchUserRating = { animeId -> repository.getAnime(animeId).userRating },
    )
}

internal fun createVideoSubscriptionCoordinator(
    repository: YummyAnimeRepository,
): VideoSubscriptionCoordinator {
    return VideoSubscriptionCoordinator(
        fetchSubscriptions = repository::getVideoSubscriptions,
        fetchVideos = repository::getVideos,
        subscribeVideo = repository::subscribeVideo,
        unsubscribeVideo = repository::unsubscribeVideo,
        deleteSubscription = repository::deleteVideoSubscription,
    )
}

internal fun createAnimeDetailsLoadCoordinator(
    repository: YummyAnimeRepository,
    animeRatingCoordinator: AnimeRatingCoordinator,
    historyAnimeCacheStorage: HistoryAnimeCacheStorage,
    playbackProgressStorage: PlaybackProgressStorage,
): AnimeDetailsLoadCoordinator {
    return AnimeDetailsLoadCoordinator(
        fetchAnimeWithVideos = { repository.getAnimeWithVideos(it, deferOfflineCache = true) },
        fetchAnimeWithVideosByAlias = { repository.getAnimeWithVideos(it, deferOfflineCache = true) },
        fetchOfflineAnimeWithVideos = repository::getOfflineAnimeWithVideos,
        resolveEffectiveRating = animeRatingCoordinator::effectiveRating,
        saveAnimeSummary = historyAnimeCacheStorage::save,
        readPlaybackSelection = playbackProgressStorage::readSelection,
    )
}

internal fun createAnimeDetailsExtrasCoordinator(
    repository: YummyAnimeRepository,
    animeRatingCoordinator: AnimeRatingCoordinator,
): AnimeDetailsExtrasCoordinator {
    return AnimeDetailsExtrasCoordinator(
        fetchComments = repository::getAnimeComments,
        fetchRecommendations = repository::getAnimeRecommendations,
        fetchRatingSummary = repository::getAnimeRatingSummary,
        resolveEffectiveRating = animeRatingCoordinator::effectiveRating,
        addComment = repository::addAnimeComment,
    )
}

internal fun createWatchHistoryCoordinator(
    playbackProgressStorage: PlaybackProgressStorage,
    historyAnimeCacheStorage: HistoryAnimeCacheStorage,
    repository: YummyAnimeRepository,
): WatchHistoryCoordinator {
    return WatchHistoryCoordinator(
        readProgress = playbackProgressStorage::readAll,
        saveProgressIfNewer = playbackProgressStorage::saveIfNewer,
        replaceProgressHistory = playbackProgressStorage::replaceAll,
        readHistoryRevision = playbackProgressStorage::readHistoryRevision,
        replaceHistoryIfRevision = playbackProgressStorage::replaceAllIfRevision,
        replaceAnimeProgressHistory = playbackProgressStorage::replaceAnime,
        replaceAnimeHistoryIfRevision = playbackProgressStorage::replaceAnimeIfRevision,
        readCachedAnime = historyAnimeCacheStorage::readMany,
        saveCachedAnime = historyAnimeCacheStorage::save,
        fetchHistoryPage = repository::getWatchHistory,
        uploadProgress = repository::saveWatchProgress,
        pendingSync = PendingHistorySync(
            playbackProgressStorage, repository::saveProfileProgress, repository::deleteProfileProgress,
        ),
        fetchAnimeSummary = { animeId -> repository.getAnime(animeId).toAnimeSummary() },
        monotonicClockMs = SystemClock::elapsedRealtime,
    )
}

private fun observeNetworkChanges(context: Context): Flow<Unit> = callbackFlow {
    val connectivity = context.getSystemService(ConnectivityManager::class.java)
    val callback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) { trySend(Unit) }
        override fun onLost(network: Network) { trySend(Unit) }
        override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
            trySend(Unit)
        }
        override fun onBlockedStatusChanged(network: Network, blocked: Boolean) {
            trySend(Unit)
        }
    }
    connectivity.registerDefaultNetworkCallback(callback)
    trySend(Unit)
    awaitClose { connectivity.unregisterNetworkCallback(callback) }
}

internal class AppContentRefreshRuntime(
    private val scope: CoroutineScope,
    private val repository: YummyAnimeRepository,
    private val currentState: () -> YummyDroidUiState,
    private val updateState: ((YummyDroidUiState) -> YummyDroidUiState) -> Unit,
    private val reloadCurrentRoute: (AppRoute) -> Unit,
    private val networkChanges: Flow<Unit> = emptyFlow(),
    private val onOffline: () -> Unit = {},
    private val onReconnect: () -> Unit = {},
    private val appForeground: StateFlow<Boolean>,
    private val awaitOfflineConfirmation: suspend () -> Unit = { delay(1_500L) },
    private val checkReachableSiteBaseUrl: suspend () -> String? = repository::checkReachableSiteBaseUrl,
) {
    private val filterCatalogOperations = LatestStateOperationCoordinator()
    private var offlineRecoveryJob: Job? = null

    fun loadFilterCatalog() {
        val language = currentState().settings.contentLanguage
        updateState { it.copy(filterCatalog = LoadState.Loading) }
        filterCatalogOperations.launchLatest(scope) { lease ->
            runCatching { repository.getFilterCatalog() }
                .onSuccess { catalog ->
                    if (!lease.isCurrent || currentState().settings.contentLanguage != language) return@onSuccess
                    updateState { it.copy(filterCatalog = LoadState.Ready(catalog)) }
                }
                .onFailure { throwable ->
                    if (throwable is CancellationException) throw throwable
                    if (!lease.isCurrent || currentState().settings.contentLanguage != language) return@onFailure
                    updateState { it.copy(filterCatalog = LoadState.Error(throwable.userMessage())) }
                }
        }
    }

    private val manualCheck = kotlinx.coroutines.flow.MutableSharedFlow<Unit>(extraBufferCapacity = 1)

    fun retryConnection() {
        manualCheck.tryEmit(Unit)
    }

    fun startOfflineRecoveryMonitor() {
        offlineRecoveryJob?.cancel()
        offlineRecoveryJob = scope.launch {
            offlineRecoveryForeground().collectLatest { foreground ->
                if (foreground && appForeground.value) recoverOfflineConnection()
            }
        }
    }

    private fun offlineRecoveryForeground(): Flow<Boolean> = combine(
        appForeground,
        merge(networkChanges, offlineRecoveryTicks(), manualCheck).onStart { emit(Unit) },
    ) { foreground, _ -> foreground }

    private fun offlineRecoveryTicks(): Flow<Unit> = flow {
        while (true) {
            delay(OFFLINE_RECOVERY_CHECK_INTERVAL_MS)
            emit(Unit)
        }
    }

    private suspend fun recoverOfflineConnection() {
        val checking = currentState().forcedOfflineMode
        if (checking) updateState { it.copy(checkingConnection = true) }
        try {
            if (!networkAvailableAfterConfirmation()) return
            if (!currentState().forcedOfflineMode) return
            val reachableBaseUrl = reachableSiteBaseUrl() ?: return
            if (!appForeground.value || !repository.isNetworkAvailable()) return
            updateState { it.copy(forcedOfflineMode = false, siteBaseUrl = reachableBaseUrl) }
            onReconnect()
            reloadCurrentRoute(currentState().route)
        } finally {
            if (checking) updateState { it.copy(checkingConnection = false, networkUnavailable = !repository.isNetworkAvailable()) }
        }
    }

    private suspend fun networkAvailableAfterConfirmation(): Boolean {
        if (repository.isNetworkAvailable()) return true
        awaitOfflineConfirmation()
        if (!appForeground.value) return false
        if (repository.isNetworkAvailable()) return true
        if (!currentState().forcedOfflineMode) onOffline()
        return false
    }

    private suspend fun reachableSiteBaseUrl(): String? = try {
        checkReachableSiteBaseUrl()
    } catch (throwable: Throwable) {
        if (throwable is CancellationException) throw throwable
        null
    }

    private companion object {
        const val OFFLINE_RECOVERY_CHECK_INTERVAL_MS = 30_000L
    }
}

internal class UserContentRefreshCoordinator(
    private val scope: CoroutineScope,
    private val currentState: () -> YummyDroidUiState,
    private val invalidateRemoteCache: suspend () -> Unit,
    private val invalidateRouteCaches: () -> Unit,
    private val reloadRoute: (AppRoute) -> Unit,
) {
    private val operations = LatestStateOperationCoordinator()

    fun refresh() {
        val requested = currentState()
        if (requested.route is AppRoute.Player) return
        operations.launchLatest(scope) { lease ->
            if (!requested.forcedOfflineMode) invalidateRemoteCache()
            val current = currentState()
            if (!lease.isCurrent || current.route != requested.route || current.contentContext() != requested.contentContext()) {
                return@launchLatest
            }
            invalidateRouteCaches()
            reloadRoute(requested.route)
        }
    }
}

internal class AppSettingsRuntime(
    private val scope: CoroutineScope,
    private val settingsStorage: AppSettingsStorage,
    private val repository: YummyAnimeRepository,
    private val siteDomainResolver: SiteDomainResolver,
    private val currentState: () -> YummyDroidUiState,
    private val updateState: ((YummyDroidUiState) -> YummyDroidUiState) -> Unit,
    private val reloadCurrentRoute: (AppRoute) -> Unit,
    private val currentVersionInstalledMessage: () -> String,
) {
    private val updateChecker = GitHubUpdateChecker()
    private val siteBaseUrlOperations = LatestStateOperationCoordinator()
    private val settingsSaveOperations = LatestStateOperationCoordinator()
    private val updateCheckOperations = LatestStateOperationCoordinator()

    fun refreshSiteBaseUrl() {
        updateState { it.copy(siteBaseUrl = repository.cachedSiteBaseUrl()) }
        if (currentState().forcedOfflineMode) return
        siteBaseUrlOperations.launchLatest(scope) { lease ->
            runCatching { repository.activeSiteBaseUrl() }
                .onSuccess { baseUrl ->
                    if (lease.isCurrent) {
                        updateState { it.copy(siteBaseUrl = baseUrl) }
                    }
                }
        }
    }

    fun updateSettings(settings: AppSettings) {
        val previousSettings = currentState().settings
        val normalizedSettings = settings.normalized()
        val languageChanged = previousSettings.contentLanguage != normalizedSettings.contentLanguage
        persistSettings(normalizedSettings)
        repository.updateContentLanguage(normalizedSettings.contentLanguage)
        siteDomainResolver.updateCandidates(normalizedSettings.siteDomains)
        updateState {
            it.copy(
                settings = normalizedSettings,
                siteBaseUrl = siteDomainResolver.cachedOrDefaultBaseUrl(),
            )
        }
        refreshSiteBaseUrl()
        if (languageChanged) {
            reloadCurrentRoute(currentState().route)
        }
    }

    fun saveBrowseFilters(filters: BrowseFilters): AppSettings {
        val updatedSettings = currentState().settings.copy(savedBrowseFilters = filters).normalized()
        persistSettings(updatedSettings)
        return updatedSettings
    }

    fun checkForUpdates() {
        if (currentState().forcedOfflineMode) return
        updateState { it.copy(updateState = LoadState.Loading) }
        updateCheckOperations.launchLatest(scope) { lease ->
            runCatching { updateChecker.latestRelease() }
                .onSuccess { updateInfo ->
                    if (!lease.isCurrent) return@onSuccess
                    updateState {
                        it.copy(
                            updateState = LoadState.Ready(
                                updateInfo.copy(
                                    title = if (updateInfo.isNewerThanVersion(BuildConfig.VERSION_NAME)) {
                                        updateInfo.title
                                    } else {
                                        currentVersionInstalledMessage()
                                    },
                                ),
                            ),
                        )
                    }
                }
                .onFailure { throwable ->
                    if (throwable is CancellationException) throw throwable
                    if (lease.isCurrent) {
                        updateState { it.copy(updateState = LoadState.Error(throwable.userMessage())) }
                    }
                }
        }
    }

    private fun persistSettings(settings: AppSettings) {
        settingsSaveOperations.launchLatest(scope) {
            withContext(Dispatchers.IO) {
                settingsStorage.save(settings)
            }
        }
    }
}
