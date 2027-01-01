package me.yummydroid.app

import me.yummydroid.app.data.SiteHistoryMode
import me.yummydroid.app.ui.messageResource
import android.app.Application
import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.SystemClock
import androidx.annotation.StringRes
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.yummydroid.app.data.AnimeRatingStateStorage
import me.yummydroid.app.data.OfflineAccountAction
import me.yummydroid.app.data.OfflineAccountActions
import me.yummydroid.app.data.UserAnimeMark
import me.yummydroid.app.data.overlayMark
import me.yummydroid.app.data.AppSettings
import me.yummydroid.app.data.AppSettingsStorage
import me.yummydroid.app.data.AuthStorage
import me.yummydroid.app.data.BrowseFilters
import me.yummydroid.app.data.GitHubUpdateChecker
import me.yummydroid.app.data.HistoryAnimeCacheStorage
import me.yummydroid.app.data.PlaybackProgress
import me.yummydroid.app.data.PlaybackProgressStorage
import me.yummydroid.app.data.PlaybackSelection
import me.yummydroid.app.data.PreferredQuality
import me.yummydroid.app.data.selectedOfflinePlayback
import me.yummydroid.app.data.SearchHistoryStorage
import me.yummydroid.app.data.SiteDomainResolver
import me.yummydroid.app.data.SiteNotification
import me.yummydroid.app.data.UserAnimeListMark
import me.yummydroid.app.data.VideoSubscription
import me.yummydroid.app.data.VideoVariant
import me.yummydroid.app.data.YummyAnimeApi
import me.yummydroid.app.data.YummyAnimeRepository
import me.yummydroid.app.data.playbackSourceResolver
import me.yummydroid.app.data.deleteSelectedProfileNotifications
import me.yummydroid.app.data.getProfileNotificationPage
import me.yummydroid.app.data.markAllProfileNotificationsReadForViewer
import me.yummydroid.app.data.markProfileNotificationReadForViewer
import me.yummydroid.app.data.normalized
import me.yummydroid.app.data.toAnimeSummary
import me.yummydroid.app.data.uiLanguage

internal class YummyDroidRuntime(
    private val application: Application,
    private val scope: CoroutineScope,
    api: YummyAnimeApi = YummyAnimeApi(),
    siteResolver: (List<String>) -> SiteDomainResolver = { SiteDomainResolver(candidates = it) },
    private val authStorage: AuthStorage = AuthStorage(application),
) {
    private val appForeground = MutableStateFlow(false)

    fun setAppForeground(foreground: Boolean) {
        val edits = uiState.value.accountEdits
        if (foreground && !appForeground.value && edits.canRetry) accountEdits.retry()
        appForeground.value = foreground
    }

    private val settingsStorage = AppSettingsStorage(application)
    private val playbackProgressStorage = PlaybackProgressStorage(application)
    private val historyAnimeCacheStorage = HistoryAnimeCacheStorage(application)
    private val searchHistoryStorage = SearchHistoryStorage(application)
    private val initialSettings = settingsStorage.read()
    private val siteDomainResolver = siteResolver(initialSettings.siteDomains)
    val lastVerifiedSite get() = siteDomainResolver.lastVerifiedSite
    internal val repository = YummyAnimeRepository(
        api = api,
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
    private val playbackProgressOperations = ClientProgressDelivery()
    private val watchHistoryCoordinator = createWatchHistoryCoordinator(
        playbackProgressStorage = playbackProgressStorage,
        historyAnimeCacheStorage = historyAnimeCacheStorage,
        repository = repository,
        delivery = playbackProgressOperations,
    )
    private val initiallyOffline = !repository.isNetworkAvailable()
    private val initialBrowse = ClientBrowseState().restore(searchHistoryStorage, null, initialSettings.savedBrowseFilters)
    private val _uiState = MutableStateFlow(
        YummyDroidUiState(
            settings = initialSettings,
            filters = initialBrowse.catalog.filters,
            historyFilters = initialBrowse.history.filters,
            forcedOfflineMode = initiallyOffline,
            homeSection = initialBrowse.select(BrowseSection.Catalog, initiallyOffline).section,
        ),
    )
    val uiState: StateFlow<YummyDroidUiState> = _uiState
    // Both the automatic History load and account sync use this same operation slot.
    private val playbackHistoryOperations = LatestStateOperationCoordinator(
        onActiveChanged = { active -> _uiState.update { it.copy(historyRefreshing = active) } },
    )
    private val currentUiState: () -> YummyDroidUiState = { _uiState.value }
    private val updateUiState: ((YummyDroidUiState) -> YummyDroidUiState) -> Unit = { transform ->
        _uiState.update { previous ->
            transform(previous).withContentContextTransition(previous)
                .withBrowseProfileTransition(previous, searchHistoryStorage)
                .withCurrentOfflineVideos(previous).withOfflineDetailsState(previous)
        }
    }
    private val profilePlaybackHistoryCache = ProfilePlaybackHistoryCache()
    private val playerNoticeRuntime = PlayerNoticeRuntime(
        updateState = updateUiState,
        playbackPlayerErrorMessage = { uiString(R.string.ui_playback_player_error) },
        playbackBufferingTimeoutMessage = { uiString(R.string.ui_playback_buffer_not_filling) },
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
        onUploadFailure = { playerNoticeRuntime.showTransientNotice(uiString(R.string.ui_history_upload_failed)) },
        requestCaptchaRetry = { throwable, action -> requestCaptchaRetry(throwable, action) },
        isActiveProfile = ::isActiveProfile,
    )
    private val profileNotificationStateRuntime = ProfileNotificationStateRuntime(
        scope = scope,
        coordinator = profileNotificationCoordinator,
        currentState = currentUiState,
        updateState = updateUiState,
        requestCaptchaRetry = { throwable, action -> requestCaptchaRetry(throwable, action) },
        showErrorNotice = { message ->
            playerNoticeRuntime.showTransientNotice(
                if (message == NOTIFICATION_DELETE_FAILED_KEY) uiString(R.string.notification_delete_rejected) else message,
            )
        },
    )
    private val accountEdits = AccountEditRuntime(
        scope, _uiState, updateUiState, OfflineAccountActions(application, repository),
        connected = repository.isNetworkAvailable, applied = ::onAccountEditApplied,
        awaitDirectEdits = ::awaitDirectEdits,
        onReplayFinished = { browseContentCoordinator.finishAccountReplay() },
        saveFailed = { playerNoticeRuntime.showTransientNotice(uiString(R.string.account_edit_failed)) },
    )
    private val voteSync = CommunityVoteRuntime(
        _uiState, appForeground, repository.communityVotes, repository.isNetworkAvailable,
        storageError = { playerNoticeRuntime.showTransientNotice(uiString(R.string.vote_storage_failed)) },
    )
    private val animeRatingStateRuntime = AnimeRatingStateRuntime(
        scope = scope,
        coordinator = animeRatingCoordinator,
        deferFailure = accountEdits::deferFailure,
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
    private val animeCardMarksCoordinator = androidCardMarks(
        currentState = currentUiState,
        updateState = updateUiState,
        fetchMarks = repository::getUserAnimeMarks,
        readCachedMarks = repository::getCachedUserAnimeMarks,
        saveCachedMarks = repository::cacheUserAnimeMarks,
        onIndexAccepted = ::onLibraryIndexAccepted,
        onLoadFailure = { AppLog.w("YummyDroidMarks", "Failed to load card anime marks", it) },
    )
    private val animeMarkCoordinator = AnimeMarkCoordinator(
        scope = scope,
        currentState = currentUiState,
        updateState = updateUiState,
        marks = repository.titleMarkActions,
        authenticatedDetailsAnimeId = ::authenticatedDetailsAnimeIdOrNull,
        requestCaptchaRetry = { throwable, action -> requestCaptchaRetry(throwable, action) },
        cacheDetailsRouteState = ::cacheDetailsRouteState,
        onMutationFailure = playerNoticeRuntime::showTransientNotice,
        invalidateDetailsRouteState = { detailsRouteCache.remove(it) },
        onMarkChanged = animeCardMarksCoordinator::recordMark,
        deferFailure = accountEdits::deferFailure,
        onAutoMarkFailure = { throwable ->
            AppLog.w("YummyDroidMarks", "Failed to auto set anime mark", throwable)
        },
    )
    var playbackScreenHeightPx: Int? = null
    private val sourceResolver = repository.playbackSourceResolver { playbackScreenHeightPx }
    private val playbackSessionCoordinator = PlaybackSessionCoordinator(
        scope = scope,
        screenHeightPx = { playbackScreenHeightPx },
        sourceCoordinator = PlaybackSourceCoordinator(
            resolveLocalStream = { video ->
                checkNotNull(video.selectedOfflinePlayback()) { uiString(R.string.ui_episode_unavailable_offline) }.stream
            },
            resolveBestPlayback = sourceResolver::resolveBestPlayback,
            couldNotSelectSourceMessage = { uiString(R.string.ui_could_not_select_video_source) },
            readPlaybackSelection = playbackProgressStorage::readSelection,
            savePlaybackSelection = playbackProgressStorage::saveSelection,
        ),
        currentState = currentUiState,
        updateState = updateUiState,
        resolvePlaybackMetadata = sourceResolver::resolvePlaybackMetadata,
        cachedSiteBaseUrl = repository::cachedSiteBaseUrl,
        offlineUnavailableMessage = { uiString(R.string.ui_episode_unavailable_offline) },
        sourceResolveTimeoutMessage = { uiString(R.string.ui_some_sources_did_not_respond) },
        onMetadataFailure = { throwable ->
            AppLog.w("YummyDroidPlayer", "Playback metadata load failed", throwable)
        },
    )
    private val browseContentCoordinator = BrowseContentCoordinator(
        scope = scope,
        currentState = currentUiState,
        updateState = updateUiState,
        fetchPage = repository::catalogPage,
        fetchSchedule = repository::getSchedule,
        scheduleMarks = animeCardMarksCoordinator,
        fetchOfflineEntries = repository::offlineInventory,
        watchHistoryCoordinator = watchHistoryCoordinator,
        historyOperations = playbackHistoryOperations,
        requestCaptchaRetry = { throwable, action -> requestCaptchaRetry(throwable, action) },
        historyUnavailableMessage = { uiString(R.string.ui_history_temporarily_unavailable) },
        monotonicClockMs = SystemClock::elapsedRealtime,
        onCatalogNotice = { playerNoticeRuntime.showTransientNotice(uiString(it.messageResource())) },
        onPlaybackHistoryUpdated = {
            _uiState.value.details.readyDataOrNull()?.id?.let(::refreshPlaybackProgressSnapshot)
        },
    )
    val updates = ClientUpdateChecks(
        scope = scope,
        installedVersion = BuildConfig.VERSION_NAME.takeUnless { BuildConfig.UI_PREVIEW },
        latest = { GitHubUpdateChecker().latestRelease() },
        online = { !uiState.value.forcedOfflineMode && repository.isNetworkAvailable() },
        publish = { result -> updateUiState { it.copy(updateState = result) } },
    )
    private val appSettingsRuntime = AppSettingsRuntime(
        scope = scope,
        settingsStorage = settingsStorage,
        searchHistoryStorage = searchHistoryStorage,
        repository = repository,
        siteDomainResolver = siteDomainResolver,
        currentState = currentUiState,
        updateState = updateUiState,
        reloadCurrentRoute = { route ->
            detailsRouteCache.clear()
            detailsLoadOperations.cancel()
            detailsExtrasOperations.cancel()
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
    private val commentMutations = SerialStateOperationCoordinator()
    private val cacheMaintenanceOperations = SerialStateOperationCoordinator()
    private val authOperations = LatestStateOperationCoordinator()
    private val detailsRouteCache = ClientTitleCache<DetailsRouteCache> { _uiState.value.contentContext() }
    private val appContentRefreshRuntime = AppContentRefreshRuntime(
        scope = scope,
        repository = repository,
        currentState = currentUiState,
        updateState = updateUiState,
        networkChanges = observeNetworkChanges(application).onEach {
            accountEdits.onNetworkChanged()
            voteSync.onNetworkChanged()
        },
        appForeground = appForeground,
        onOffline = ::enterOfflineMode,
        onReconnect = { syncHistory ->
            verifyYummyIdSession()
            if (syncHistory) playbackHistoryStateRuntime.syncPlaybackHistoryFromSite()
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
        commentMutations = commentMutations,
        currentState = currentUiState,
        updateState = updateUiState,
        onViewerChanged = ::onViewerChanged,
        clearDetailsRouteCache = detailsRouteCache::clear,
        loadAnimeDetails = ::loadAnimeDetails,
        loadAnimeExtras = ::loadAnimeExtras,
        enterLoginAndPasswordMessage = { uiString(R.string.ui_enter_login_and_password) },
        offlineLoginMessage = { uiString(R.string.saved_accounts_offline) },
        passkeyMessage = { uiString(it) },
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
            detailsRouteCache[id]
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
        commentMutations = commentMutations,
        addComment = repository::addAnimeComment,
        onCommentConfirmed = { request ->
            (application as? YummyDroidApplication)?.socialDrafts?.submitted(
                me.yummydroid.app.data.SocialDraftKey(
                    request.profileId, me.yummydroid.app.data.SocialDraftKind.AnimeComment, request.animeId,
                ),
                me.yummydroid.app.data.SocialDraft(request.draftText),
            )
        },
        cacheMaintenanceOperations = cacheMaintenanceOperations,
        currentState = currentUiState,
        updateState = updateUiState,
        saveBrowseFilters = appSettingsRuntime::saveBrowseFilters,
        detailsRouteCache = detailsRouteCache,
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
        offlineUnavailableMessage = { uiString(R.string.ui_offline_mode_unavailable) },
        showNotice = playerNoticeRuntime::showTransientNotice,
    )
    private val navigationStateRuntime = NavigationStateRuntime(
        currentState = currentUiState,
        publishState = { state -> updateUiState { state } },
        updateState = updateUiState,
        browseActionRuntime = browseActionRuntime,
        browseContentCoordinator = browseContentCoordinator,
        cachedDetailsRoute = detailsRouteCache::get,
        cacheCurrentDetailsRouteState = ::cacheCurrentDetailsRouteState,
        loadAnimeDetails = ::loadAnimeDetails,
        openAnime = { animeId, pushCurrent -> openAnime(animeId, pushCurrent = pushCurrent) },
        playRouteVideo = playbackActionRuntime::restorePlayer,
    )

    init {
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            SubscriptionNotificationSync.sessionRejections.collect { authStateRuntime.onBackgroundSessionRejected(it) }
        }
        scope.launch { observeContinueWidget(application, _uiState, playbackProgressStorage, historyAnimeCacheStorage) }
        scope.launch {
            observeShelfResume(_uiState, playbackProgressStorage, historyAnimeCacheStorage, HomeContinueStorage(application))
        }
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            observeAnimeCardRatings(_uiState, animeRatingCoordinator.cardRatings, updateUiState)
        }
        scope.launch {
            observeAnimeCardMarks(_uiState, animeCardMarksCoordinator)
        }
        scope.launch {
            observeHistoryBrowse(
                _uiState, updateUiState, repository::filterHistory,
                animeCardMarksCoordinator, playerNoticeRuntime::showTransientNotice,
            )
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
        // Profile restoration starts the visible section after reading the local identity.
        // Other sections load on demand through ensureLoaded.
        restoreProfile()
        scope.launch { accountEdits.observe() }
        scope.launch { voteSync.observe() }
        scope.launch { browseActionRuntime.observeSearchProfile(_uiState) }
        appContentRefreshRuntime.loadFilterCatalog()
        appSettingsRuntime.refreshSiteBaseUrl()
        appContentRefreshRuntime.startOfflineRecoveryMonitor()
        updates.checkOnStartup(initialSettings.autoCheckUpdates)
        scope.launch {
            uiState.map { it.forcedOfflineMode }.distinctUntilChanged().collect { offline ->
                if (offline) updates.offline() else updates.onReconnect()
            }
        }
    }

    private fun enterOfflineMode() {
        updateUiState { it.copy(forcedOfflineMode = true, networkUnavailable = !repository.isNetworkAvailable()).withOfflineDetailsState() }
        detailsExtrasOperations.cancel()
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
            updateUiState { it.forManualBrowseRefresh().copy(
                detailsContentContext = null, details = LoadState.Loading, videos = LoadState.Loading,
                detailsExtras = LoadState.Loading, animeMark = LoadState.Ready(null),
            ) }
        },
        reloadRoute = { route -> when (route) {
            AppRoute.Home -> browseContentCoordinator.reload()
            is AppRoute.Details -> openAnime(route.animeId, pushCurrent = false, reload = true)
            is AppRoute.Player -> Unit
        } },
    )

    fun refresh() {
        val state = currentUiState()
        if (state.savedTitleId != null && state.route == AppRoute.Details(state.savedTitleId)) {
            refreshOfflineDownloads()
            return
        }
        if (state.forcedOfflineMode) {
            appContentRefreshRuntime.retryConnection()
            refreshOfflineDownloads()
        } else if (state.route == AppRoute.Home && state.homeSection == BrowseSection.History) {
            refreshHistory(state)
        } else userContentRefreshCoordinator.refresh()
    }

    private fun refreshHistory(state: YummyDroidUiState) {
        if (playbackHistoryOperations.isActive) return
        if (!state.canReceiveSiteHistory) {
            browseContentCoordinator.loadHistory(force = true)
            playerNoticeRuntime.showTransientNotice(uiString(
                if (state.auth.profile == null) R.string.ui_history_sync_sign_in else R.string.settings_enable_history_first,
            ))
        } else {
            playbackHistoryStateRuntime.syncPlaybackHistoryFromSite(onManualRefresh = { success ->
                playerNoticeRuntime.showTransientNotice(uiString(
                    if (success) R.string.ui_history_refreshed else R.string.ui_history_refresh_failed,
                ))
            })
        }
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
        if (!settings.autoCheckUpdates) updates.dismissPrompt()
    }

    fun selectBrowseSection(section: BrowseSection) {
        navigationStateRuntime.selectBrowseSection(section)
    }

    fun loadLibraryHistory(force: Boolean) = browseContentCoordinator.loadHistory(force)

    fun onSessionActivated(profile: me.yummydroid.app.data.UserProfile) = authStateRuntime.activateSession(profile)
    fun onSessionEnded(profileId: Long) {
        scope.launch { authStateRuntime.onBackgroundSessionRejected(profileId) }
    }
    fun verifyYummyIdSession() = authStateRuntime.verifyYummyIdSession()

    private fun onViewerChanged() {
        playbackActionRuntime.onViewerChanged()
    }

    fun setEpisodesWatched(videos: List<VideoVariant>, watched: Boolean) {
        playbackActionRuntime.setEpisodesWatched(videos, watched)
    }

    private fun onLibraryIndexAccepted(profileId: Long, marks: Map<Long, UserAnimeMark>, newer: Set<Long>) {
        animeMarkCoordinator.reconcileIndex(profileId, marks, newer)
    }

    val onLibraryIndex: LibraryIndexUpdate = animeCardMarksCoordinator::beginIndex

    fun onLibraryMarkChanged(profileId: Long, animeId: Long, mark: UserAnimeMark) {
        animeMarkCoordinator.acceptExternalMark(profileId, animeId, mark)
    }

    fun retryAccountEdits() = accountEdits.retry()

    private suspend fun awaitDirectEdits() {
        animeMarkCoordinator.awaitPendingMutations()
        animeRatingStateRuntime.awaitPendingMutations()
    }

    private suspend fun onAccountEditApplied(owner: Long, edit: OfflineAccountAction, confirmed: UserAnimeMark?) {
        val state = _uiState.value
        if (state.auth.profile?.id != owner) return
        val id = edit.animeId
        detailsRouteCache.remove(id)
        if (edit is OfflineAccountAction.Rating) {
            animeRatingCoordinator.acceptQueuedRating(owner, id, edit.rating)
        } else {
            val current = confirmed ?: state.animeMark.readyDataOrNull()?.takeIf { state.details.readyDataOrNull()?.id == id }
                ?: state.cardAnimeMarks[id]
            onLibraryMarkChanged(owner, id, listOf(edit).overlayMark(id, current) ?: UserAnimeMark())
        }
    }

    fun onProfileSaved(profile: me.yummydroid.app.data.UserProfile) {
        updateUiState { state ->
            if (state.auth.profile?.id != profile.id) state
            else state.copy(auth = state.auth.copy(profile = profile))
        }
    }

    fun onMessagesRead(profileId: Long, count: Int) {
        if (count <= 0) return
        updateUiState { state ->
            val profile = state.auth.profile
            if (profile == null || profile.id != profileId) state
            else state.copy(auth = state.auth.copy(profile = profile.copy(
                unreadMessages = (profile.unreadMessages - count).coerceAtLeast(0),
            )))
        }
        scope.launch(Dispatchers.IO) { authStorage.decreaseUnreadMessages(profileId, count) }
    }

    fun onCommentAdded(animeId: Long, comment: me.yummydroid.app.data.AnimeComment) {
        updateUiState { state -> state.withPostedComment(animeId, comment) }
        cacheDetailsRouteState(animeId)
    }

    fun onCommentChanged(animeId: Long, comment: me.yummydroid.app.data.AnimeComment) {
        updateUiState { state ->
            val extras = state.detailsExtras.readyDataOrNull()
            if (state.details.readyDataOrNull()?.id != animeId || extras == null) state
            else state.copy(detailsExtras = LoadState.Ready(extras.copy(
                comments = extras.comments.map { if (it.id == comment.id) comment else it },
            )))
        }
        cacheDetailsRouteState(animeId)
    }

    fun openTitleCatalog(animeId: Long, filters: BrowseFilters) =
        animeDetailsStateRuntime.openTitleCatalog(animeId, filters)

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
        else detailsRouteCache.save(animeId, snapshot.context, snapshot)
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
        detailsRouteCache.save(progress.animeId, cachedRoute.context, cachedRoute.copy(
            selectedVideoGroup = selectedGroup ?: cachedRoute.selectedVideoGroup,
            playbackProgress = progress,
            playbackHistory = history,
        ))
    }

    private fun refreshPlaybackProgressSnapshot(animeId: Long) {
        animeDetailsStateRuntime.refreshPlaybackProgressSnapshot(animeId)
    }

    private fun clearCachedPlaybackProgress(animeId: Long) {
        val cachedRoute = detailsRouteCache[animeId] ?: return
        detailsRouteCache.save(animeId, cachedRoute.context, cachedRoute.copy(
            playbackProgress = null,
            playbackHistory = emptyList(),
        ))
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

    fun playVideo(video: VideoVariant, animeTitle: String, startPositionMs: Long = 0L) {
        playbackActionRuntime.playVideo(video, animeTitle, startPositionMs)
    }

    fun playVideoAt(video: VideoVariant, startPositionMs: Long) {
        playbackActionRuntime.playVideoAt(video, startPositionMs)
    }

    fun selectPlayerVideo(change: me.yummydroid.app.player.PlayerSelection) = playbackActionRuntime.selectPlayerVideo(change)
    fun selectFrameSelection(change: me.yummydroid.app.player.PlayerSelection, generation: Long) =
        playbackActionRuntime.selectFrameSelection(change, generation)

    fun choosePlayerResumePosition(startPositionMs: Long) {
        playbackActionRuntime.choosePlayerResumePosition(startPositionMs)
    }

    fun consumePlayerNotice(id: Long) {
        _uiState.update { state ->
            if (state.playerNotice?.id == id) state.copy(playerNotice = null) else state
        }
    }

    private fun uiString(@StringRes resId: Int, vararg formatArgs: Any): String {
        val language = _uiState.value.settings.uiLanguage
        val context = application
        return if (formatArgs.isEmpty()) {
            context.localizedString(resId, language)
        } else {
            context.localizedString(resId, language, *formatArgs)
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

    fun savePlaybackCheckpoint(checkpoint: PlaybackCheckpoint) =
        playbackSessionCoordinator.savePlaybackCheckpoint(checkpoint)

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

    fun requestScreenVerification(failure: Throwable, resume: suspend () -> Unit) =
        authStateRuntime.requestScreenVerification(failure, resume)

    private fun requestCaptchaRetry(throwable: Throwable, action: suspend () -> Unit): Boolean {
        return authStateRuntime.requestCaptchaRetry(throwable, action)
    }

    fun login(login: String, password: String, remember: Boolean = false) {
        authStateRuntime.login(login, password, remember)
    }

    fun loginWithPasskey(request: PasskeyLogin) = authStateRuntime.loginWithPasskey(request)

    fun cancelLogin() = authStateRuntime.cancelLogin()

    fun logout() {
        authStateRuntime.logout()
    }

    private fun authenticatedDetailsAnimeIdOrNull(): Long? {
        return authStateRuntime.authenticatedDetailsAnimeIdOrNull()
    }

    fun selectAnimeListMark(mark: UserAnimeListMark?) {
        if (accountEdits.deferIfNeeded { id, _ -> OfflineAccountAction.ListMark(id, mark) }) return
        animeMarkCoordinator.selectListMark(mark)
    }

    fun toggleFavorite() {
        if (accountEdits.deferIfNeeded { id, current -> OfflineAccountAction.Favorite(id, !current.isFavorite) }) return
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

    fun retrySimilarTitles() = animeDetailsStateRuntime.retrySimilarTitles()

    private fun loadAnimeExtras(animeId: Long) {
        animeDetailsStateRuntime.loadAnimeExtras(animeId)
    }

    fun setAnimeRating(rating: Int?) {
        if (accountEdits.deferIfNeeded { id, _ -> OfflineAccountAction.Rating(id, rating) }) return
        animeRatingStateRuntime.setRating(rating)
    }

    fun refreshVideoSubscriptions() {
        videoSubscriptionStateCoordinator.synchronize()
    }

    fun refreshProfileNotifications() {
        profileNotificationStateRuntime.refresh()
    }

    fun loadMoreProfileNotifications() = profileNotificationStateRuntime.loadMore()

    fun markProfileNotificationRead(notification: SiteNotification) {
        profileNotificationStateRuntime.markRead(notification)
    }

    fun markAllProfileNotificationsRead() {
        profileNotificationStateRuntime.markAllRead()
    }

    fun deleteProfileNotification(notification: SiteNotification) {
        profileNotificationStateRuntime.delete(notification)
    }

    fun deleteSelectedProfileNotifications(profileId: Long, ids: Set<Long>, onRemaining: (Set<Long>) -> Unit) {
        profileNotificationStateRuntime.deleteSelected(profileId, ids, onRemaining)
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

    fun setHistoryMode(expected: ContentContext, mode: SiteHistoryMode) {
        if (uiState.value.contentContext() != expected || uiState.value.historyMode == mode) return
        playbackActionRuntime.cancelEpisodeEdits()
        playbackHistoryStateRuntime.setHistoryMode(expected, mode)
    }

    fun clearHistory(expected: ContentContext) {
        playbackHistoryStateRuntime.clearHistory(
            expected, cancelEdits = playbackActionRuntime::cancelEpisodeEdits,
            onFailure = { playerNoticeRuntime.showTransientNotice(uiString(R.string.viewer_history_clear_failed)) },
        )
    }

    fun answerGuestHistory(offer: LocalWatchHistoryMergePrompt, accept: Boolean) {
        playbackHistoryStateRuntime.answerGuestHistory(offer, accept)
    }
}

internal fun createProfileNotificationCoordinator(
    application: Application,
    authStorage: AuthStorage,
    repository: YummyAnimeRepository,
): ProfileNotificationCoordinator {
    return ProfileNotificationCoordinator(
        runtime = AndroidProfileNotificationRuntime(application, authStorage),
        fetchNotifications = repository::getProfileNotificationPage,
        markNotificationRead = repository::markProfileNotificationReadForViewer,
        markAllNotificationsRead = repository::markAllProfileNotificationsReadForViewer,
        deleteNotifications = repository::deleteSelectedProfileNotifications,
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
        ratings = repository.titleRatingActions,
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
        fetchRecommendations = repository::getAnimeRecommendations,
        fetchRatingSummary = repository::getAnimeRatingSummary,
        resolveEffectiveRating = animeRatingCoordinator::effectiveRating,
    )
}

internal fun createWatchHistoryCoordinator(
    playbackProgressStorage: PlaybackProgressStorage,
    historyAnimeCacheStorage: HistoryAnimeCacheStorage,
    repository: YummyAnimeRepository,
    delivery: ClientProgressDelivery,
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
        pendingSync = PendingHistorySync(
            playbackProgressStorage, repository::saveProfileProgress, repository::deleteProfileProgress, delivery,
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
    reloadCurrentRoute: (AppRoute) -> Unit,
    networkChanges: Flow<Unit> = emptyFlow(),
    onOffline: () -> Unit = {},
    onReconnect: (syncHistory: Boolean) -> Unit,
    appForeground: StateFlow<Boolean>,
    awaitOfflineConfirmation: suspend () -> Unit = ClientConnectionMonitor.defaultOfflineConfirmation,
    checkReachableSiteBaseUrl: suspend () -> String? = repository::checkReachableSiteBaseUrl,
) {
    private val filterCatalogOperations = LatestStateOperationCoordinator()
    private var offlineRecoveryJob: Job? = null
    private val connectionMonitor = ClientConnectionMonitor(
        appForeground = appForeground,
        networkChanges = networkChanges,
        isNetworkAvailable = repository.isNetworkAvailable,
        isOffline = { currentState().forcedOfflineMode },
        checkReachableSiteBaseUrl = checkReachableSiteBaseUrl,
        onOffline = onOffline,
        onReconnect = { baseUrl ->
            updateState { it.copy(forcedOfflineMode = false, siteBaseUrl = baseUrl) }
            val current = currentState()
            val recovery = current.route.siteRecovery(current.homeSection, current.savedTitleId)
            onReconnect(recovery.syncHistory)
            recovery.reload?.let(reloadCurrentRoute)
        },
        onChecking = { checking, available ->
            updateState {
                if (checking) it.copy(checkingConnection = true)
                else it.copy(checkingConnection = false, networkUnavailable = !available)
            }
        },
        awaitOfflineConfirmation = awaitOfflineConfirmation,
    )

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

    fun retryConnection() = connectionMonitor.retryConnection()

    fun startOfflineRecoveryMonitor() {
        offlineRecoveryJob?.cancel()
        offlineRecoveryJob = connectionMonitor.start(scope)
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

    private fun YummyDroidUiState.refreshCriteria(): BrowseCriteria? = when (homeSection) {
        BrowseSection.Catalog, BrowseSection.History -> browseControls().criteria
        BrowseSection.Schedule, BrowseSection.Downloads -> null
    }

    private fun YummyDroidUiState.matchesRefresh(requested: YummyDroidUiState): Boolean {
        if (route != requested.route || contentContext() != requested.contentContext()) return false
        return route != AppRoute.Home ||
            (homeSection == requested.homeSection && refreshCriteria() == requested.refreshCriteria())
    }

    fun refresh() {
        val requested = currentState()
        if (requested.route is AppRoute.Player) return
        operations.launchLatest(scope) { lease ->
            if (!requested.forcedOfflineMode) invalidateRemoteCache()
            val current = currentState()
            if (!lease.isCurrent || !current.matchesRefresh(requested)) return@launchLatest
            invalidateRouteCaches()
            reloadRoute(requested.route)
        }
    }
}

internal class AppSettingsRuntime(
    private val scope: CoroutineScope,
    private val settingsStorage: AppSettingsStorage,
    private val searchHistoryStorage: SearchHistoryStorage,
    private val repository: YummyAnimeRepository,
    private val siteDomainResolver: SiteDomainResolver,
    private val currentState: () -> YummyDroidUiState,
    private val updateState: ((YummyDroidUiState) -> YummyDroidUiState) -> Unit,
    private val reloadCurrentRoute: (AppRoute) -> Unit,
) {
    private val siteBaseUrlOperations = LatestStateOperationCoordinator()
    private val settingsSaveOperations = LatestStateOperationCoordinator()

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
        val state = currentState()
        return searchHistoryStorage.persistCatalogFilters(state.auth.profile?.id, filters, state.settings) {
            persistSettings(it)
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
