package me.yummydroid.app.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import me.yummydroid.app.contentContext
import me.yummydroid.app.AppRoute
import me.yummydroid.app.BrowseSection
import me.yummydroid.app.YummyDroidUiState
import me.yummydroid.app.screenPath
import me.yummydroid.app.data.AnimeDetails
import me.yummydroid.app.data.canShowPlayerVideoSubscription
import me.yummydroid.app.readyDataOrNull
import me.yummydroid.app.readyListOrEmpty

// AppScreenLayerModels
internal typealias AppScreenLayer = ClientScreenLayer<YummyDroidUiState>

// YummyDroidAppLayers
internal class YummyDroidAppLayerRuntime(
    val actions: YummyDroidAppActions,
    val browseCoordinator: BrowseRootUiCoordinator,
    val detailsScreenUiStates: Map<AppScreenKey.Details, DetailsScreenUiState>,
    val activeLayerFocusRequestNonce: Long,
    val activeLayerFocusNonce: Long,
    val isInPictureInPicture: Boolean,
    val canUsePictureInPicture: Boolean,
    val loginDialogOpen: Boolean,
    val profileDialogOpen: Boolean,
    val settingsDialogOpen: Boolean,
    val onOpenAnimeFromCatalog: (Long) -> Unit,
    val onOpenLogin: () -> Unit,
    val onOpenProfile: () -> Unit,
    val onOpenSettings: () -> Unit,
    val onOpenDownloads: () -> Unit,
    val onHomeBackToTopHandlerChange: (BrowseSection, HomeBackToTopHandler?) -> Unit,
    val onHomeBrowseBackStateChange: (HomeBrowseBackState) -> Unit,
    val onRegisterDpadFocusRecoveryHandler: (Any, (() -> Boolean)?) -> Unit,
)

internal fun <T> activeLayerValue(active: Boolean, activeValue: T, inactiveValue: T): T =
    if (active) activeValue else inactiveValue

internal class YummyDroidAppLayerSnapshot(
    val layers: ClientLayers<YummyDroidUiState>,
    val detailsScreenUiStates: Map<AppScreenKey.Details, DetailsScreenUiState>,
    val titleVisits: Map<Long, List<Int>>,
) {
    val activeLayerKey get() = layers.activeLayerKey
}

// Each mounted title shares its loaded discussion and editor. Only the visit
// at the front of that title's branch supplies the viewport and focus handlers.
internal class DetailsVisits {
    private val byTitle = mutableMapOf<AppScreenKey.Details, MutableMap<Int, DetailsScreenUiState>>()

    fun visible(
        visits: Map<Long, List<Int>>,
        retained: Set<AppScreenKey>,
    ): Map<AppScreenKey.Details, DetailsScreenUiState> {
        byTitle.keys.removeAll { it !in retained }
        return retained.filterIsInstance<AppScreenKey.Details>().associateWith { key ->
            val screens = byTitle.getOrPut(key) { mutableMapOf() }
            val branch = visits[key.animeId]
            // An exiting layer still needs its last viewport for the fade.
            if (branch == null) return@associateWith screens.values.lastOrNull() ?: DetailsScreenUiState()
            val current = screens.getOrPut(branch.last()) {
                DetailsScreenUiState(screens.values.firstOrNull()?.comments ?: DetailsDiscussionState(), branch.last())
            }
            screens.keys.retainAll(branch)
            current
        }
    }
}

@Composable
internal fun rememberYummyDroidAppLayerSnapshot(state: YummyDroidUiState): YummyDroidAppLayerSnapshot {
    val path = state.screenPath()
    val layers = rememberClientLayers(
        state.contentContext(), path, state,
    ) { state.copy(route = AppRoute.Home) }
    val details = remember(layers.context) { DetailsVisits() }
    val visits = path.titleVisits
    val visible = remember(details, visits, layers.retained) { details.visible(visits, layers.retained) }
    return YummyDroidAppLayerSnapshot(layers, visible, visits)
}

@Stable
internal class YummyDroidAppModalState : CatalogModals {
    var loginDialogOpen by mutableStateOf(false)
    override var profileDialogOpen by mutableStateOf(false)
    override var profileVisit by mutableStateOf("")
        private set
    override var profileEntry by mutableStateOf<ProfileArea?>(null)
        private set
    var settingsDialogOpen by mutableStateOf(false)
    private var subscriptionReturn by mutableStateOf<SubscriptionDetailsReturn?>(null)
    val hasSubscriptionReturn: Boolean get() = subscriptionReturn != null

    fun openSubscribedAnime(state: YummyDroidUiState, animeId: Long) {
        val shouldPop = state.route != AppRoute.Details(animeId)
        subscriptionReturn = SubscriptionDetailsReturn(
            animeId = animeId,
            profileId = state.auth.profile?.id,
            detailsStackDepth = state.screenPath().openTitle(animeId).parents.size,
            shouldPop = shouldPop,
        )
        profileDialogOpen = false
    }

    fun returnToSubscriptions(state: YummyDroidUiState, navigateBack: () -> Unit): Boolean {
        val destination = subscriptionReturn ?: return false
        if (state.auth.profile?.id != destination.profileId) {
            subscriptionReturn = null
            return false
        }
        if (state.route != AppRoute.Details(destination.animeId) ||
            state.navigationBackStack.size != destination.detailsStackDepth
        ) return false
        subscriptionReturn = null
        if (destination.shouldPop) navigateBack()
        profileDialogOpen = true
        return true
    }

    fun openLogin() {
        closeAllDialogs()
        loginDialogOpen = true
    }

    fun openProfile() = showProfile(null)

    // Explicit entry starts a new visit even at the same stack depth. Back from
    // a child reuses the saved visit, including the original site menu group.
    override fun showProfile(area: ProfileArea?, visit: String?) {
        subscriptionReturn = null
        profileEntry = area
        profileVisit = visit ?: java.util.UUID.randomUUID().toString()
        closeAllDialogs()
        profileDialogOpen = true
    }

    fun openSettings() {
        closeAllDialogs()
        settingsDialogOpen = true
    }

    fun openProfileNotifications() {
        openProfile()
    }

    fun closeModal(target: AppModalBackTarget, dismissUpdate: () -> Unit): Boolean {
        when (target) {
            AppModalBackTarget.Update -> dismissUpdate()
            AppModalBackTarget.LocalHistoryMerge, AppModalBackTarget.Content -> return false
            AppModalBackTarget.Settings -> settingsDialogOpen = false
            AppModalBackTarget.Profile -> profileDialogOpen = false
            AppModalBackTarget.Login -> loginDialogOpen = false
        }
        return true
    }

    override fun closeAllDialogs() {
        loginDialogOpen = false
        profileDialogOpen = false
        settingsDialogOpen = false
    }
}

@Composable
internal fun rememberYummyDroidAppModalState(
    openProfileNotificationsRequest: Long,
    onSettingsOpened: () -> Unit,
): YummyDroidAppModalState {
    val modalState = remember { YummyDroidAppModalState() }
    LaunchedEffect(openProfileNotificationsRequest) {
        if (openProfileNotificationsRequest > 0L) {
            modalState.openProfileNotifications()
        }
    }
    LaunchedEffect(modalState.settingsDialogOpen) {
        if (modalState.settingsDialogOpen) {
            onSettingsOpened()
        }
    }
    return modalState
}

// YummyDroidDetailsLayer
private data class DetailsLayerFocus(
    val screenUiState: DetailsScreenUiState,
    val initialRequestNonce: Long,
    val retainedRequestNonce: Long,
)

@Composable
private fun rememberDetailsLayerFocus(
    layerKey: AppScreenKey.Details,
    active: Boolean,
    runtime: YummyDroidAppLayerRuntime,
): DetailsLayerFocus {
    val screenUiState = runtime.detailsScreenUiStates.getValue(layerKey)
    LaunchedEffect(active, screenUiState) {
        if (!active) screenUiState.suppressInitialFocusOnReactivation = true
    }
    val shouldRequestInitialFocus = active &&
        screenUiState.retainedFocusKey == null &&
        !screenUiState.suppressInitialFocusOnReactivation
    return DetailsLayerFocus(
        screenUiState = screenUiState,
        initialRequestNonce = activeLayerValue(shouldRequestInitialFocus, runtime.activeLayerFocusRequestNonce, 0L),
        retainedRequestNonce = activeLayerValue(active, runtime.activeLayerFocusNonce, 0L),
    )
}

@Composable
internal fun DetailsLayerScreen(
    layer: AppScreenLayer,
    interactive: Boolean,
    runtime: YummyDroidAppLayerRuntime,
) {
    val layerKey = layer.key as? AppScreenKey.Details ?: return
    val actions = runtime.actions
    val navigation = LocalCatalogNavigation.current
    val focus = rememberDetailsLayerFocus(layerKey, interactive, runtime)
    key(layerKey, focus.screenUiState.visit) {
        DetailsScreenModern(
            state = layer.state,
            screenUiState = focus.screenUiState,
            interactive = interactive,
            activeFocusRequestNonce = focus.initialRequestNonce,
            retainedFocusRequestNonce = focus.retainedRequestNonce,
            onRefresh = activeLayerValue(interactive, actions.onRefresh, {}),
            onRetrySimilar = activeLayerValue(interactive, actions.onRetrySimilar, {}),
            onOpenAnime = activeLayerValue(interactive, actions.onOpenAnime, { _ -> }),
            onOpenLogin = activeLayerValue(interactive, runtime.onOpenLogin, {}),
            onTitleCatalog = { id, filters ->
                if (interactive) actions.onTitleCatalog(id, filters)?.let { transition ->
                    navigation?.open(transition.pageFor(AppScreenKey.Home))
                }
            },
            onSelectVideoGroup = activeLayerValue(interactive, actions.onSelectVideoGroup, { _ -> }),
            onPlayVideo = activeLayerValue(interactive, actions.onPlayVideo, { _ -> }),
            onPlayVideoAt = activeLayerValue(interactive, actions.onPlayVideoAt, { _, _ -> }),
            onSelectAnimeListMark = activeLayerValue(interactive, actions.onSelectAnimeListMark, { _ -> }),
            onToggleFavorite = activeLayerValue(interactive, actions.onToggleFavorite, {}),
            onSetAnimeRating = activeLayerValue(interactive, actions.onSetAnimeRating, { _ -> }),
            onAddAnimeComment = activeLayerValue(interactive, actions.onAddAnimeComment, { _ -> }),
            onToggleVideoSubscription = activeLayerValue(
                interactive,
                actions.onToggleVideoSubscription,
                { _ -> },
            ),
            onResolveSampledDownloadQualities = activeLayerValue(
                interactive,
                actions.onResolveSampledDownloadQualities,
                { _, _ -> emptyMap() },
            ),
            onDownloadAllVideos = activeLayerValue(interactive, actions.onDownloadAllVideos, { _ -> }),
            onResetAnimeWatchProgress = activeLayerValue(
                interactive,
                actions.onResetAnimeWatchProgress,
                { _ -> },
            ),
            onRegisterModalInputActionHandler = activeLayerValue(
                interactive,
                rememberModalInputRegistration(layerKey),
                {},
            ),
            onRegisterDpadFocusRecoveryHandler = activeLayerValue(
                interactive,
                { handler -> runtime.onRegisterDpadFocusRecoveryHandler(layerKey, handler) },
                {},
            ),
        )
    }
}

@Composable
private fun homeSectionNavigation(
    interactive: Boolean,
    actions: YummyDroidAppActions,
): (BrowseSection) -> Unit {
    val navigation = LocalCatalogNavigation.current
    val primary = navigation?.activePageFor(AppScreenKey.Home)?.takeIf { it.primarySection != null }
    if (navigation != null && primary != null && interactive) {
        DisposableEffect(navigation, primary, actions) {
            val back: () -> Unit = {
                navigation.leavePrimary(primary, actions.onBack, actions.onBrowseSectionChange)
            }
            navigation.backHandler = back
            onDispose { if (navigation.backHandler === back) navigation.backHandler = null }
        }
    }
    return { section ->
        if (primary != null) navigation.reset()
        actions.onBrowseSectionChange(section)
    }
}

// YummyDroidHomeLayer
@Composable
internal fun HomeLayerScreen(
    layer: AppScreenLayer,
    interactive: Boolean,
    runtime: YummyDroidAppLayerRuntime,
) {
    val actions = runtime.actions
    val changeSection = homeSectionNavigation(interactive, actions)
    key(AppScreenKey.Home) {
        BrowseScreen(
            state = layer.state,
            browseCoordinator = runtime.browseCoordinator,
            activeFocusRequestNonce = activeLayerValue(interactive, runtime.activeLayerFocusRequestNonce, 0L),
            onRegisterHomeBackToTopHandler = activeLayerValue(
                interactive,
                runtime.onHomeBackToTopHandlerChange,
                { _, _ -> },
            ),
            onHomeBrowseBackStateChange = activeLayerValue(
                interactive,
                runtime.onHomeBrowseBackStateChange,
                {},
            ),
            onRegisterModalInputActionHandler = activeLayerValue(
                interactive,
                rememberModalInputRegistration(AppScreenKey.Home),
                {},
            ),
            onRegisterDpadFocusRecoveryHandler = activeLayerValue(
                interactive,
                { handler -> runtime.onRegisterDpadFocusRecoveryHandler(AppScreenKey.Home, handler) },
                {},
            ),
            onQueryChange = activeLayerValue(interactive, actions.onQueryChange, { _ -> }),
            onSearchSubmitted = activeLayerValue(interactive, actions.onSearchSubmitted, { _ -> }),
            onSearchHistorySelected = activeLayerValue(interactive, actions.onSearchHistorySelected, { _ -> }),
            onRefresh = activeLayerValue(interactive, actions.onRefresh, {}),
            onRefreshFilterCatalog = activeLayerValue(interactive, actions.onRefreshFilterCatalog, {}),
            onLoadMoreAnime = activeLayerValue(interactive, actions.onLoadMoreAnime, {}),
            onBrowseSectionChange = activeLayerValue(interactive, changeSection, { _ -> }),
            onFiltersChange = activeLayerValue(interactive, actions.onFiltersChange, { _ -> }),
            onResetFilters = activeLayerValue(interactive, actions.onResetFilters, {}),
            onOpenSettings = activeLayerValue(interactive, runtime.onOpenSettings, {}),
            onOpenDownloads = activeLayerValue(interactive, runtime.onOpenDownloads, {}),
            onClearDownloadHistory = activeLayerValue(interactive, actions.onClearDownloadHistory, {}),
            onCancelDownload = activeLayerValue(interactive, actions.onCancelDownload, { _ -> }),
            onPauseDownload = activeLayerValue(interactive, actions.onPauseDownload, { _ -> }),
            onResumeDownload = activeLayerValue(interactive, actions.onResumeDownload, { _ -> }),
            onOpenLogin = activeLayerValue(interactive, runtime.onOpenLogin, {}),
            onOpenProfile = activeLayerValue(interactive, runtime.onOpenProfile, {}),
            loginDialogOpen = runtime.loginDialogOpen,
            profileDialogOpen = runtime.profileDialogOpen,
            settingsDialogOpen = runtime.settingsDialogOpen,
            active = interactive,
            onResumeFromShelf = activeLayerValue(interactive, actions.onResumeFromShelf, { _ -> }),
            onOpenAnime = activeLayerValue(interactive, runtime.onOpenAnimeFromCatalog, { _ -> }),
        )
    }
}

// YummyDroidPlayerLayer
@Composable
internal fun PlayerLayerScreen(
    layer: AppScreenLayer,
    interactive: Boolean,
    runtime: YummyDroidAppLayerRuntime,
) {
    val route = layer.state.route as? AppRoute.Player ?: return
    key(AppScreenKey.Player) {
        PlayerScreen(
            state = playerScreenStateForLayer(layer, route, interactive, runtime),
            actions = playerScreenActionsForLayer(interactive, runtime),
        )
    }
}

private data class SubscriptionDetailsReturn(
    val animeId: Long,
    val profileId: Long?,
    val detailsStackDepth: Int,
    val shouldPop: Boolean,
)

private fun playerScreenStateForLayer(
    layer: AppScreenLayer,
    route: AppRoute.Player,
    active: Boolean,
    runtime: YummyDroidAppLayerRuntime,
): PlayerScreenState = PlayerScreenState(
    animeTitle = route.animeTitle,
    video = route.video,
    interactive = active,
    settings = layer.state.settings,
    startPositionMs = route.startPositionMs,
    preferredQuality = route.preferredQuality,
    allVideos = layer.state.videos.readyListOrEmpty(),
    selectedGroup = layer.state.selectedVideoGroup,
    streamState = layer.state.playerStream,
    playbackMetadataLoading = layer.state.playbackMetadataLoading,
    resumeChoicePositionMs = route.resumeChoicePositionMs,
    episodeResumeChoice = route.episodeResumeChoice,
    nextTitleSuggestion = layer.state.nextTitleSuggestion?.takeIf { it.fromAnimeId == route.video.animeId },
    playWhenReady = route.playWhenReady,
    isInPictureInPicture = runtime.isInPictureInPicture,
    forcedOfflineMode = layer.state.offlineTitleMode,
    allowSubscriptions = active && shouldShowPlayerSubscription(
        layer.state.details.readyDataOrNull()?.takeIf { it.id == route.video.animeId },
        isAuthorized = layer.state.auth.profile != null,
        forcedOfflineMode = layer.state.offlineTitleMode,
    ),
    canUsePictureInPicture = active && runtime.canUsePictureInPicture,
)

internal fun shouldShowPlayerSubscription(
    details: AnimeDetails?,
    isAuthorized: Boolean,
    forcedOfflineMode: Boolean,
): Boolean {
    return isAuthorized && !forcedOfflineMode && details?.canShowPlayerVideoSubscription() == true
}

@Composable
private fun playerScreenActionsForLayer(
    active: Boolean,
    runtime: YummyDroidAppLayerRuntime,
): PlayerScreenActions {
    val actions = runtime.actions
    return PlayerScreenActions(
        onSelectGroup = activeLayerValue(active, actions.onSelectVideoGroup, { _ -> }),
        onSelection = activeLayerValue(active, actions.onSelection, {}),
        onFrameSelection = activeLayerValue(active, actions.onFrameSelection, { _, _ -> false }),
        onChooseResumePosition = activeLayerValue(active, actions.onChoosePlayerResumePosition, { _ -> }),
        onToggleVideoSubscription = activeLayerValue(
            active,
            actions.onTogglePlayerVideoSubscription,
            { _ -> },
        ),
        onRetry = activeLayerValue(active, actions.onRetryVideo, {}),
        onPlaybackFailed = activeLayerValue(active, actions.onPlaybackFailed, { _, _, _ -> }),
        onPlaybackStarted = activeLayerValue(active, actions.onPlaybackStarted, { _ -> }),
        onPlaybackEnded = activeLayerValue(active, actions.onPlaybackEnded, { _ -> }),
        onPlaybackProgress = activeLayerValue(active, actions.onPlaybackProgress, { _, _, _ -> }),
        onPlaybackCheckpoint = activeLayerValue(active, actions.onPlaybackCheckpoint, { _ -> }),
        onPlaybackSeek = activeLayerValue(active, actions.onPlaybackSeek, { _, _ -> }),
        onPlaybackIntentChanged = activeLayerValue(active, actions.onPlaybackIntentChanged, { _, _ -> }),
        onPlayerControlIntentChanged = activeLayerValue(active, actions.onPlayerControlIntentChanged, { _, _ -> }),
        onPlayerControlSeek = activeLayerValue(active, actions.onPlayerControlSeek, { _, _ -> }),
        onConfirmNextTitle = activeLayerValue(active, actions.onConfirmNextTitle, { _ -> }),
        onDismissNextTitle = activeLayerValue(active, actions.onDismissNextTitle, { _ -> }),
        onEnterPictureInPicture = activeLayerValue(active, actions.onEnterPictureInPicture, {}),
        onSettingsChange = activeLayerValue(active, actions.onSettingsChange, { _ -> }),
        onBack = activeLayerValue(active, actions.onBack, {}),
        onRegisterModalInputActionHandler = activeLayerValue(
            active,
            rememberModalInputRegistration(AppScreenKey.Player),
            {},
        ),
    )
}
