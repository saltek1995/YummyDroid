package me.yummydroid.app.ui

import me.yummydroid.app.player.PlayerSelection
import me.yummydroid.app.player.playerSelection
import me.yummydroid.app.ContentContext
import me.yummydroid.app.contentContext
import me.yummydroid.app.data.SiteHistoryMode
import me.yummydroid.app.PasskeyLogin

import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
import androidx.compose.material3.MaterialTheme
import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.captionBar
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.runtime.Composable
import me.yummydroid.app.LibraryIndexUpdate
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusManager
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.InputModeManager
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.changedToDownIgnoreConsumed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalInputModeManager
import kotlinx.coroutines.CoroutineScope
import me.yummydroid.app.AnimeOpenTarget
import me.yummydroid.app.AppRoute
import me.yummydroid.app.screenPath
import me.yummydroid.app.BrowseSection
import me.yummydroid.app.TitleCatalogTransition
import me.yummydroid.app.DownloadPlan
import me.yummydroid.app.InputAction
import me.yummydroid.app.InputActionEvent
import me.yummydroid.app.PlaybackCheckpoint
import me.yummydroid.app.PlaybackFailure
import me.yummydroid.app.LocalWatchHistoryMergePrompt
import me.yummydroid.app.YummyDroidUiState
import me.yummydroid.app.catalogView
import me.yummydroid.app.withReadyCardMarks
import me.yummydroid.app.ClientHomeBack
import me.yummydroid.app.data.AppSettings
import me.yummydroid.app.data.AppUpdateInfo
import me.yummydroid.app.data.BrowseFilters
import me.yummydroid.app.data.PreferredQuality
import me.yummydroid.app.data.SiteNotification
import me.yummydroid.app.data.UserAnimeListMark
import me.yummydroid.app.data.VideoSubscription
import me.yummydroid.app.data.VideoVariant
import me.yummydroid.app.data.UserProfile
import me.yummydroid.app.data.AnimeComment
import me.yummydroid.app.data.YummyAnimeRepository
import me.yummydroid.app.data.uiLanguage
import me.yummydroid.app.readyDataOrNull
import me.yummydroid.app.withAccountEdits
import me.yummydroid.app.EditedCards
import me.yummydroid.app.readyListOrEmpty
import me.yummydroid.app.visibleHistoryAnime
import me.yummydroid.app.dispatchClientBack
import me.yummydroid.app.homeBackAction

// YummyDroidAppEntryPoint
@Composable
fun YummyDroidApp(
    state: YummyDroidUiState,
    isInPictureInPicture: Boolean,
    canUsePictureInPicture: Boolean,
    openProfileNotificationsRequest: Long,
    actions: YummyDroidAppActions,
) {
    YummyDroidAppRuntime(
        state = state,
        isInPictureInPicture = isInPictureInPicture,
        canUsePictureInPicture = canUsePictureInPicture,
        openProfileNotificationsRequest = openProfileNotificationsRequest,
        actions = actions,
    )
}

// YummyDroidAppActions
@Stable
class YummyDroidAppActions(
    val onEditSearchHistory: (String, Boolean, Int?) -> Unit = { _, _, _ -> },
    val onQueryChange: (String) -> Unit,
    val onSearchSubmitted: (String) -> Unit,
    val onSearchHistorySelected: (String) -> Unit,
    val onRefresh: () -> Unit,
    val onRetrySimilar: () -> Unit = {},
    val onRefreshFilterCatalog: () -> Unit,
    val onLoadMoreAnime: () -> Unit,
    val onBrowseSectionChange: (BrowseSection) -> Unit,
    val onFiltersChange: (BrowseFilters) -> Unit,
    val onResetFilters: () -> Unit,
    val onSettingsChange: (AppSettings) -> Unit,
    val onOpenAnime: (Long) -> Unit,
    val onResumeFromShelf: (Long) -> Unit = onOpenAnime,
    val onSetEpisodesWatched: (List<VideoVariant>, Boolean) -> Unit = { _, _ -> },
    val onOpenAnimeTarget: (AnimeOpenTarget) -> Unit,
    val onTitleCatalog: (Long, BrowseFilters) -> TitleCatalogTransition?,
    val onSelectVideoGroup: (String) -> Unit,
    val onPlayVideo: (VideoVariant) -> Unit,
    val onPlayVideoAt: (VideoVariant, Long) -> Unit,
    val onSelection: (PlayerSelection) -> Unit,
    val onFrameSelection: (PlayerSelection, Long) -> Boolean = { _, _ -> false },
    val onChoosePlayerResumePosition: (Long) -> Unit,
    val onRetryVideo: () -> Unit,
    val onRetryMetadata: () -> Unit = {},
    val lastVerifiedSite: kotlinx.coroutines.flow.StateFlow<Pair<String, Long>?>? = null,
    val onPlaybackFailed: (VideoVariant, Long, PlaybackFailure) -> Unit,
    val onPlaybackStarted: (VideoVariant) -> Unit,
    val onPlaybackEnded: (VideoVariant) -> Unit,
    val onPlaybackProgress: (VideoVariant, Long, Long) -> Unit,
    val onPlaybackCheckpoint: (PlaybackCheckpoint) -> Unit = {},
    val onPlaybackSeek: (VideoVariant, Long) -> Unit = { _, _ -> },
    val onPlaybackIntentChanged: (VideoVariant, Boolean) -> Unit = { _, _ -> },
    val onPlayerControlIntentChanged: (VideoVariant, Boolean) -> Unit = { _, _ -> },
    val onPlayerControlSeek: (VideoVariant, Long) -> Unit = { _, _ -> },
    val onConfirmNextTitle: (Long) -> Unit = {},
    val onDismissNextTitle: (Long) -> Unit = {},
    val onResetAnimeWatchProgress: (Long) -> Unit,
    val onEnterPictureInPicture: () -> Unit,
    val onLogin: (String, String, Boolean) -> Unit,
    val onPasskeyLogin: ((PasskeyLogin) -> Unit)? = null,
    val onCancelLogin: () -> Unit = {},
    val onCaptchaRetry: me.yummydroid.app.CaptchaRetry? = null,
    val onCaptchaSolved: (String) -> Unit,
    val onCaptchaCanceled: (String?) -> Unit,
    val onLogout: () -> Unit,
    val onHistoryModeChange: (ContentContext, SiteHistoryMode) -> Unit = { _, _ -> },
    val onClearHistory: (ContentContext) -> Unit = {},
    val onGuestHistoryAnswer: (LocalWatchHistoryMergePrompt, Boolean) -> Unit,
    val communityRepository: YummyAnimeRepository? = null,
    val onLoadLibraryHistory: (Boolean) -> Unit = {},
    val onProfileSaved: (UserProfile) -> Unit = {},
    val onSessionActivated: (UserProfile) -> Unit = {},
    val onSessionEnded: (Long) -> Unit = {},
    val onYummyIdReturn: () -> Unit = {},
    val onRetryAccountEdits: () -> Unit = {},
    val onLibraryIndex: LibraryIndexUpdate? = null,
    val onLibraryMarkChanged: (Long, Long, me.yummydroid.app.data.UserAnimeMark) -> Unit = { _, _, _ -> },
    val onMessagesRead: (Long, Int) -> Unit = { _, _ -> },
    val onCommentAdded: (Long, AnimeComment) -> Unit = { _, _ -> },
    val onCommentChanged: (Long, AnimeComment) -> Unit = { _, _ -> },
    val onSelectAnimeListMark: (UserAnimeListMark?) -> Unit,
    val onToggleFavorite: () -> Unit,
    val onSetAnimeRating: (Int?) -> Unit,
    val onAddAnimeComment: (String) -> Unit,
    val onToggleVideoSubscription: (VideoVariant) -> Unit,
    val onTogglePlayerVideoSubscription: (VideoVariant) -> Unit,
    val onUnsubscribeVideoSubscription: (VideoSubscription) -> Unit,
    val onRefreshVideoSubscriptions: () -> Unit,
    val onRefreshProfileNotifications: () -> Unit,
    val onLoadMoreProfileNotifications: () -> Unit = {},
    val onMarkProfileNotificationRead: (SiteNotification) -> Unit,
    val onMarkAllProfileNotificationsRead: () -> Unit,
    val onDeleteProfileNotification: (SiteNotification) -> Unit,
    val onDeleteSelectedProfileNotifications: ((Long, Set<Long>, (Set<Long>) -> Unit) -> Unit)? = null,
    val onResolveSampledDownloadQualities: suspend (Set<String>, List<VideoVariant>) -> Map<String, List<PreferredQuality>>,
    val onDownloadAllVideos: (DownloadPlan) -> Unit,
    val onDeleteOfflineVideo: (Long, Long, String?) -> Unit,
    val onDeleteOfflineAnime: (Long) -> Unit,
    val onClearAppContentCache: () -> Unit,
    val onRefreshAppContentCacheSize: () -> Unit,
    val onRefreshOfflineDownloads: () -> Unit,
    val onClearDownloadHistory: () -> Unit,
    val onCancelDownload: (Long) -> Unit,
    val onPauseDownload: (Long) -> Unit,
    val onResumeDownload: (Long) -> Unit,
    val onCheckForUpdates: () -> Unit,
    val onCloseUpdateCheck: () -> Unit = {},
    val onDismissUpdatePrompt: () -> Unit = {},
    val onConsumePlayerNotice: (Long) -> Unit,
    val onBack: () -> Unit,
    val onExitApp: () -> Unit,
    val onProfileNotificationsRequestConsumed: () -> Unit,
    val registerInputActionHandler: (((InputActionEvent) -> Boolean)?) -> Unit,
)

// YummyDroidAppInput
internal fun resolveActiveLayerFocusRequestNonce(
    inputModeIsTouch: Boolean,
    activeLayerFocusNonce: Long,
): Long = if (inputModeIsTouch) 0L else activeLayerFocusNonce

internal fun isAppInputHandlerOwnerActive(
    owner: Any?,
    activeLayerKey: AppScreenKey?,
): Boolean = owner !is AppScreenKey || owner == activeLayerKey

internal fun InputModeManager.clearFocusInTouchMode(focusManager: FocusManager) {
    requestInputMode(InputMode.Touch)
    // TV devices can reject touch mode. Clearing keyboard focus would scroll
    // to the first focusable control instead of preserving the current row.
    if (inputMode == InputMode.Touch) focusManager.clearFocus(force = true)
}

internal fun Modifier.trackAppContentFocus(inputState: AppNavigationController): Modifier =
    onFocusChanged { inputState.contentHasFocus = it.hasFocus }.focusGroup()

@Composable
internal fun rememberAppNavigationController(homeSection: BrowseSection): AppNavigationController {
    return remember { AppNavigationController(homeSection) }
}

@Composable
internal fun YummyDroidAppInputEffects(
    inputState: AppNavigationController,
    activeLayerKey: AppScreenKey?,
    homeSection: BrowseSection,
    topAppModal: AppModalBackTarget?,
) {
    SideEffect {
        inputState.synchronizeInputContext(
            activeLayerKey = activeLayerKey,
            homeSection = homeSection,
            topAppModal = topAppModal,
        )
    }
}

internal class AppNavigationBinding(
    private val state: YummyDroidUiState,
    private val actions: YummyDroidAppActions,
    private val modalState: YummyDroidAppModalState,
    private val inputState: AppNavigationController,
    private val browseCoordinator: BrowseRootUiCoordinator,
    private val inputModeManager: InputModeManager,
    private val focusManager: FocusManager,
    private val appScope: CoroutineScope,
    private val activeLayerKey: AppScreenKey?,
    private val detailsScreenUiStates: Map<AppScreenKey.Details, DetailsScreenUiState>,
    private val dialogs: ClientDialogs,
    private val isInPictureInPicture: Boolean,
    private val catalog: CatalogNavigation? = null,
) {
    private val hasTopAppModal: Boolean get() = dialogs.top != null

    fun handleInput(event: InputActionEvent): Boolean {
        if (event.action == InputAction.Back) return handleBackAction(event)
        val wasTouchInputMode = inputModeManager.inputMode == InputMode.Touch
        inputModeManager.requestInputMode(InputMode.Keyboard)
        val modalHandler = activeModalInputActionHandler()
        if (modalHandler?.invoke(event.action) == true) return true
        if (modalHandler != null || hasTopAppModal) return false
        return if (state.route is AppRoute.Player) {
            handlePlayerInput(event)
        } else {
            handleScreenInput(event, wasTouchInputMode)
        }
    }

    fun markPointerInputAndClearFocus() {
        inputModeManager.clearFocusInTouchMode(focusManager)
    }

    fun openDownloadsSection() {
        catalog?.reset()
        modalState.closeAllDialogs()
        actions.onBrowseSectionChange(BrowseSection.Downloads)
    }

    private fun handlePlayerInput(event: InputActionEvent): Boolean {
        return when {
            inputState.playerInputController?.handleInput(event) == true -> true
            event.action == InputAction.PreviousEpisode -> playAdjacentEpisode(false)
            event.action == InputAction.NextEpisode -> playAdjacentEpisode(true)
            else -> false
        }
    }

    private fun handleScreenInput(event: InputActionEvent, wasTouchInputMode: Boolean): Boolean {
        return when (event.action) {
            InputAction.Up,
            InputAction.Down,
            InputAction.Left,
            InputAction.Right,
            InputAction.Confirm -> inputState.restoreScreenFocusBeforeDispatch(
                event, activeLayerKey, wasTouchInputMode, catalogPage = catalog?.activePageFor(activeLayerKey) != null,
            )
            InputAction.PreviousEpisode -> playAdjacentEpisode(false)
            InputAction.NextEpisode -> playAdjacentEpisode(true)
            InputAction.Play,
            InputAction.Pause,
            InputAction.PlayPause,
            InputAction.Back -> false
        }
    }

    private fun handleBackAction(event: InputActionEvent): Boolean {
        val treatAsTouchBack = prepareBackInput(event)
        val modalHandler = activeModalInputActionHandler()
        val title = (activeLayerKey as? AppScreenKey.Details)?.takeIf {
            it.animeId == (state.route as? AppRoute.Details)?.animeId
        }
        val controls = inputState.playerInputController?.takeIf {
            state.route is AppRoute.Player && !isInPictureInPicture && it.hasVisibleControls()
        }
        val home = state.homeBackSnapshot(
            visual = inputState.homeBrowseBackState.visualSection,
            settled = inputState.homeBrowseBackState.settledAtStateSection,
            touch = treatAsTouchBack,
        )
        return dispatchClientBack(
            hasModal = hasTopAppModal,
            hasPage = catalog?.activePageFor(activeLayerKey) != null,
            hasParent = state.screenPath().hasParent,
            home = home,
            repeated = event.isRepeated,
            intercept = modalHandler?.let { { it(InputAction.Back) } },
            closeModal = ::closeTopAppModal,
            leavePage = { catalog?.backHandler?.invoke() },
            hidePlayerControls = controls?.let { { it.hideVisibleControls() } },
            scrollTitle = title?.let { { detailsScreenUiStates[it]?.onBackToTop?.invoke(!treatAsTouchBack) == true } },
            restoreTitleSource = title?.let { { catalog?.restoreSource(it) == true } },
            navigateBack = {
                if (!modalState.returnToSubscriptions(state, actions.onBack)) actions.onBack()
            },
            scrollHome = homeScroll(home.viewport, treatAsTouchBack),
            exit = actions.onExitApp,
        )
    }

    private fun prepareBackInput(event: InputActionEvent): Boolean {
        val treatAsTouchBack = event.followsPointerInput || inputState.activeLayerHadPointerInput ||
            inputModeManager.inputMode == InputMode.Touch
        if (treatAsTouchBack) inputModeManager.clearFocusInTouchMode(focusManager)
        return treatAsTouchBack
    }

    private fun closeTopAppModal() = dialogs.dismiss(actions.onGuestHistoryAnswer) {
        modalState.closeModal(it, actions.onDismissUpdatePrompt)
    }

    private fun homeScroll(section: BrowseSection, touch: Boolean): (() -> Boolean)? {
        val handler = inputState.homeBackToTopHandlers[section]
        val populated = when (section) {
            BrowseSection.Catalog -> state.catalogItems.readyListOrEmpty().isNotEmpty()
            BrowseSection.History -> state.visibleHistoryAnime.readyListOrEmpty().isNotEmpty()
            BrowseSection.Schedule -> state.schedule.readyListOrEmpty().isNotEmpty()
            BrowseSection.Downloads -> false
        }
        return rootHomeScroll(section, browseCoordinator.gridState(section), populated,
            registered = handler?.canHandleBackToTop() == true,
        ) { scrollRootHomeToTopFromBack(section, touch) }
    }

    private fun scrollRootHomeToTopFromBack(backSection: BrowseSection, treatAsTouchBack: Boolean): Boolean {
        val handler = inputState.homeBackToTopHandlers[backSection]
        val shouldMoveFocus = !treatAsTouchBack && inputModeManager.inputMode != InputMode.Touch
        // A pending arrow scroll or bringIntoView for the old row must not pull the list back.
        inputState.cancel(UiControlOperation.ContentScrollLatest)
        inputState.cancel(UiControlOperation.RelocationLatest)
        if (shouldMoveFocus && handler != null) focusManager.clearFocus(force = true)
        if (handler?.handleBackToTop(withFocus = shouldMoveFocus) == true) return true
        if (browseCoordinator.gridState(backSection) == null) return false
        if (treatAsTouchBack) {
            inputState.activeLayerHadPointerInput = true
            inputModeManager.clearFocusInTouchMode(focusManager)
        }
        inputState.launchRootUiTransition(appScope) {
            browseCoordinator.scrollToTop(backSection)
        }
        return true
    }

    private fun playAdjacentEpisode(forward: Boolean): Boolean {
        val route = state.route as? AppRoute.Player ?: return false
        val adjacent = findAdjacentPlayerVideo(
            currentVideo = route.video,
            allVideos = state.videos.readyListOrEmpty(),
            selectedGroup = state.selectedVideoGroup,
            forward = forward,
        ) ?: return false
        actions.onSelection(route.video.playerSelection(adjacent, 0L, route.preferredQuality, route.playWhenReady))
        return true
    }

    private fun activeModalInputActionHandler(): ((InputAction) -> Boolean)? {
        return inputState.activeModalInputActionHandler(activeLayerKey, dialogs.top)
    }
}

internal fun YummyDroidUiState.homeBackSnapshot(
    visual: BrowseSection = homeSection, settled: Boolean = true, touch: Boolean = false,
) = ClientHomeBack(homeSection, homeBackAction, forcedOfflineMode, settled, visual, touch)

@Composable
internal fun RegisterYummyDroidAppInputHandler(
    actions: YummyDroidAppActions,
    inputController: AppNavigationController,
    activeLayerKey: AppScreenKey?,
    section: BrowseSection,
    modal: AppModalBackTarget?,
) {
    // Re-register at input boundaries so an unfinished press cannot reach the new screen.
    DisposableEffect(actions.registerInputActionHandler, inputController, activeLayerKey, section, modal) {
        actions.registerInputActionHandler(inputController::handleInput)
        onDispose { actions.registerInputActionHandler(null) }
    }
}

// YummyDroidAppRuntime
private data class YummyDroidAppRuntimeCore(
    val context: Context,
    val modalState: YummyDroidAppModalState,
    val catalog: CatalogNavigation,
    val browseCoordinator: BrowseRootUiCoordinator,
    val layerSnapshot: YummyDroidAppLayerSnapshot,
    val inputState: AppNavigationController,
    val pendingUpdate: AppUpdateInfo?,
    val dialogs: ClientDialogs,
    val activeLayerFocusRequestNonce: Long,
    val openAnimeFromCatalog: (Long) -> Unit,
) {
    val topAppModal get() = dialogs.top
}

@Composable
internal fun YummyDroidAppRuntime(
    state: YummyDroidUiState,
    isInPictureInPicture: Boolean,
    canUsePictureInPicture: Boolean,
    openProfileNotificationsRequest: Long,
    actions: YummyDroidAppActions,
) {
    val editedCards = remember(state.accountEdits.pending, state.cardAnimeMarks, state.cardAnimeRatings) {
        EditedCards(state.accountEdits.pending, state.cardAnimeMarks, state.cardAnimeRatings)
    }
    val displayState = state.withReadyCardMarks().withAccountEdits(editedCards)
    InitialInterfaceInputMode(state.settings.interfaceMode)
    val core = rememberYummyDroidAppRuntimeCore(
        state = displayState,
        openProfileNotificationsRequest = openProfileNotificationsRequest,
        isInPictureInPicture = isInPictureInPicture,
        actions = actions,
    )
    CaptchaChallengeEffect(
        requestNonce = state.auth.captchaRequestNonce,
        onSolved = actions.onCaptchaSolved,
        onCanceled = actions.onCaptchaCanceled,
    )
    YummyDroidAppNoticeEffect(core.context, state, actions)
    ObserveTroubleshooting(state)
    RegisterYummyDroidAppInputHandler(
        actions, core.inputState, core.layerSnapshot.activeLayerKey, displayState.homeSection, core.topAppModal,
    )
    val cardRatings = rememberAnimeCardRatings(displayState)
    val community = remember(actions, state.auth.profile, state.forcedOfflineMode) {
        actions.communityRepository?.takeUnless { state.forcedOfflineMode }?.let {
            CommunityContext(it, state.auth.profile, actions.onMessagesRead, actions.onCommentAdded, actions.onCommentChanged)
        }
    }
    CompositionLocalProvider(
        LocalCommunity provides community,
        LocalCaptchaRetry provides actions.onCaptchaRetry,
        LocalCatalogNavigation provides core.catalog,
        LocalSocialDrafts provides (core.context.applicationContext as? me.yummydroid.app.YummyDroidApplication)?.socialDrafts,
        LocalPersonalFeedOpen provides rememberPersonalFeedOpen(displayState),
        LocalSiteMenuReturn provides remember(state.auth.profile?.id, state.contentSessionRevision, state.forcedOfflineMode) {
            mutableStateOf<SiteMenuAction?>(null)
        },
        LocalOpenSiteArea provides if (community != null) {
            rememberSiteAreaOpener(core.modalState, state.siteBaseUrl, state.settings.uiLanguage)
        } else null,
        LocalDeleteProfileNotifications provides actions.onDeleteSelectedProfileNotifications
            .takeUnless { state.forcedOfflineMode || state.auth.loading },
        LocalWindowCutouts provides rememberWindowCutouts(),
        LocalVerifiedSite provides actions.lastVerifiedSite,
        LocalSubtitleRecovery provides SubtitleRecovery(state.playbackMetadataFailed, actions.onRetryMetadata),
        LocalEditSearchHistory provides actions.onEditSearchHistory,
        LocalGoToCatalog provides { actions.onBrowseSectionChange(BrowseSection.Catalog) },
        LocalDownloadFileActions provides DownloadFileActions(
            actions.onDeleteOfflineVideo, actions.onDeleteOfflineAnime, actions.onRefreshOfflineDownloads,
            openSaved = { actions.onOpenAnimeTarget(AnimeOpenTarget(it.anime.id, savedTitle = it)) },
        ),
        LocalAccountEdits provides state.accountEdits,
        LocalRetryAccountEdits provides actions.onRetryAccountEdits,
        LocalAnimeCardRatings provides cardRatings,
        LocalUiStrings provides rememberUiStrings(state.settings.uiLanguage),
        LocalAppNavigationController provides core.inputState,
    ) {
        ClientApp(
            state.settings, state.contentContext(), displayState.cardAnimeMarks,
            state.details.readyDataOrNull(), state.historyMode, actions.onSetEpisodesWatched,
        ) {
            YummyDroidAppContent(
                state = displayState,
                actions = actions,
                core = core,
                isInPictureInPicture = isInPictureInPicture,
                canUsePictureInPicture = canUsePictureInPicture,
                openProfileNotificationsRequest = openProfileNotificationsRequest,
            )
        }
    }
}

@Composable
private fun rememberYummyDroidAppRuntimeCore(
    state: YummyDroidUiState,
    openProfileNotificationsRequest: Long,
    isInPictureInPicture: Boolean,
    actions: YummyDroidAppActions,
): YummyDroidAppRuntimeCore {
    val context = LocalContext.current
    val focusManager = LocalFocusManager.current
    val inputModeManager = LocalInputModeManager.current
    val appScope = rememberCoroutineScope()
    val modalState = rememberYummyDroidAppModalState(
        openProfileNotificationsRequest = openProfileNotificationsRequest,
        onSettingsOpened = {
            actions.onRefreshAppContentCacheSize()
            actions.onRefreshOfflineDownloads()
        },
    )
    val browseCoordinator = androidx.compose.runtime.key(state.auth.profile?.id) { rememberYummyDroidBrowseCoordinator() }
    val layerSnapshot = rememberYummyDroidAppLayerSnapshot(state)
    val catalog = rememberCatalogNavigation(state, modalState, layerSnapshot.titleVisits)
    val inputState = rememberAppNavigationController(state.homeSection)
    val pendingUpdate = resolvePendingAppUpdate(state, modalState)
    val dialogs = ClientDialogs(
        state.auth.profile, state.localWatchHistoryMergePrompt, state.route is AppRoute.Player,
        settings = modalState.settingsDialogOpen, profile = modalState.profileDialogOpen,
        login = modalState.loginDialogOpen, update = pendingUpdate != null,
    )
    val topAppModal = dialogs.top
    YummyDroidAppInputEffects(
        inputState = inputState,
        activeLayerKey = layerSnapshot.activeLayerKey,
        homeSection = state.homeSection,
        topAppModal = topAppModal,
    )
    val openAnimeFromCatalog: (Long) -> Unit = { animeId ->
        val view = state.catalogView()
        if (view.visible && view.page.paging.savedTitles) {
            val saved = state.offlineEntries.readyListOrEmpty().firstOrNull { it.anime.id == animeId }
            if (saved != null) actions.onOpenAnimeTarget(AnimeOpenTarget(animeId, savedTitle = saved.savedTitle))
            else actions.onRefreshOfflineDownloads()
        } else actions.onOpenAnime(animeId)
    }
    val inputRouter = AppNavigationBinding(
        catalog = catalog,
        state = state,
        actions = actions,
        modalState = modalState,
        inputState = inputState,
        browseCoordinator = browseCoordinator,
        inputModeManager = inputModeManager,
        focusManager = focusManager,
        appScope = appScope,
        activeLayerKey = layerSnapshot.activeLayerKey,
        detailsScreenUiStates = layerSnapshot.detailsScreenUiStates,
        dialogs = dialogs,
        isInPictureInPicture = isInPictureInPicture,
    )
    SideEffect { inputState.bindInput(inputRouter) }
    val activeLayerFocusRequestNonce = resolveActiveLayerFocusRequestNonce(
        inputModeIsTouch = inputModeManager.inputMode == InputMode.Touch,
        activeLayerFocusNonce = inputState.activeLayerFocusNonce,
    )
    return YummyDroidAppRuntimeCore(
        catalog = catalog,
        context = context,
        modalState = modalState,
        browseCoordinator = browseCoordinator,
        layerSnapshot = layerSnapshot,
        inputState = inputState,
        pendingUpdate = pendingUpdate,
        dialogs = dialogs,
        activeLayerFocusRequestNonce = activeLayerFocusRequestNonce,
        openAnimeFromCatalog = openAnimeFromCatalog,
    )
}

private fun resolvePendingAppUpdate(
    state: YummyDroidUiState,
    modalState: YummyDroidAppModalState,
): AppUpdateInfo? = state.updateState.prompt?.takeUnless {
    state.forcedOfflineMode || modalState.settingsDialogOpen || modalState.profileDialogOpen || modalState.loginDialogOpen
}

@Composable
private fun rememberYummyDroidBrowseCoordinator(): BrowseRootUiCoordinator {
    val catalogGridState = rememberBrowseRootLazyGridState()
    val scheduleGridState = rememberBrowseRootLazyGridState()
    val historyGridState = rememberBrowseRootLazyGridState()
    return rememberBrowseRootUiCoordinator(
        catalogGridState = catalogGridState,
        scheduleGridState = scheduleGridState,
        historyGridState = historyGridState,
    )
}

@Composable
private fun YummyDroidAppNoticeEffect(
    context: Context,
    state: YummyDroidUiState,
    actions: YummyDroidAppActions,
) {
    LaunchedEffect(state.playerNotice?.id) {
        val notice = state.playerNotice ?: return@LaunchedEffect
        Toast.makeText(context, notice.message, Toast.LENGTH_LONG).show()
        actions.onConsumePlayerNotice(notice.id)
    }
}

@Composable
private fun YummyDroidAppContent(
    state: YummyDroidUiState,
    actions: YummyDroidAppActions,
    core: YummyDroidAppRuntimeCore,
    isInPictureInPicture: Boolean,
    canUsePictureInPicture: Boolean,
    openProfileNotificationsRequest: Long,
) {
    val runtime = buildYummyDroidAppLayerRuntime(core, actions, isInPictureInPicture, canUsePictureInPicture)
    val panels = buildYummyDroidAppDialogRuntime(core, actions, openProfileNotificationsRequest, state)
    ClientRoot(
        layers = core.layerSnapshot.layers, navigation = core.catalog, dialogs = core.dialogs,
        answerHistory = actions.onGuestHistoryAnswer,
        interruptStartup = isInPictureInPicture || openProfileNotificationsRequest > 0L,
        modifier = Modifier
            .fillMaxSize()
            .trackAppContentFocus(core.inputState)
            .pointerInput(Unit) {
                awaitPointerEventScope {
                    while (true) {
                        val event = awaitPointerEvent(PointerEventPass.Initial)
                        if (event.changes.any { it.changedToDownIgnoreConsumed() }) {
                            core.inputState.markPointerInputAndClearFocus()
                        }
                    }
                }
            }
            .appChromeModifier(state.route),
        home = { layer, active -> HomeLayerScreen(layer, active, runtime) },
        details = { layer, active -> DetailsLayerScreen(layer, active, runtime) },
        catalog = { layer, entry, active -> CatalogDestination(entry, layer.state, runtime, core.catalog, active) },
        player = { layer, active -> PlayerLayerScreen(layer, active, runtime) },
        panels = { YummyDroidAppDialogHost(state, panels) },
        update = { AppUpdateDialog(panels) },
        chooseViewer = { blocked -> StartupViewerChooser(state, actions, core.modalState, blocked) },
        launchFeed = { blocked -> PersonalFeedHost(state, actions, core.modalState, blocked) },
        linkedContent = { LocalLinkedContent.current?.invoke(core.modalState::closeAllDialogs) },
    )
}

@Composable
private fun Modifier.appChromeModifier(route: AppRoute): Modifier {
    if (route is AppRoute.Player) return this
    return this
        .background(MaterialTheme.colorScheme.background)
        .windowInsetsPadding(WindowInsets.captionBar)
        .navigationBarsPadding()
}

private fun buildYummyDroidAppLayerRuntime(
    core: YummyDroidAppRuntimeCore,
    actions: YummyDroidAppActions,
    isInPictureInPicture: Boolean,
    canUsePictureInPicture: Boolean,
): YummyDroidAppLayerRuntime {
    val modalState = core.modalState
    val inputState = core.inputState
    return YummyDroidAppLayerRuntime(
        actions = actions,
        browseCoordinator = core.browseCoordinator,
        detailsScreenUiStates = core.layerSnapshot.detailsScreenUiStates,
        activeLayerFocusRequestNonce = core.activeLayerFocusRequestNonce,
        activeLayerFocusNonce = inputState.activeLayerFocusNonce,
        isInPictureInPicture = isInPictureInPicture,
        canUsePictureInPicture = canUsePictureInPicture,
        loginDialogOpen = modalState.loginDialogOpen,
        profileDialogOpen = modalState.profileDialogOpen,
        settingsDialogOpen = modalState.settingsDialogOpen,
        onOpenAnimeFromCatalog = core.openAnimeFromCatalog,
        onOpenLogin = modalState::openLogin,
        onOpenProfile = modalState::openProfile,
        onOpenSettings = modalState::openSettings,
        onOpenDownloads = core.inputState::openDownloadsSection,
        onHomeBackToTopHandlerChange = inputState::registerHomeBackToTopHandler,
        onHomeBrowseBackStateChange = { inputState.homeBrowseBackState = it },
        onRegisterDpadFocusRecoveryHandler = inputState::registerDpadFocusRecoveryHandler,
    )
}

private fun buildYummyDroidAppDialogRuntime(
    core: YummyDroidAppRuntimeCore,
    actions: YummyDroidAppActions,
    openProfileNotificationsRequest: Long,
    state: YummyDroidUiState,
): YummyDroidAppDialogRuntime {
    val modalState = core.modalState
    return YummyDroidAppDialogRuntime(
        context = core.context,
        actions = actions,
        openProfileNotificationsRequest = openProfileNotificationsRequest,
        loginDialogOpen = modalState.loginDialogOpen,
        profileDialogOpen = modalState.profileDialogOpen,
        hasSubscriptionReturn = modalState.hasSubscriptionReturn,
        profileEntry = modalState.profileEntry,
        profileVisit = modalState.profileVisit,
        onOpenSubscribedAnime = { animeId ->
            modalState.openSubscribedAnime(state, animeId)
            actions.onOpenAnime(animeId)
        },
        settingsDialogOpen = modalState.settingsDialogOpen,
        pendingUpdate = core.pendingUpdate,
        onLoginDialogOpenChange = { modalState.loginDialogOpen = it },
        onProfileDialogOpenChange = { modalState.profileDialogOpen = it },
        onSettingsDialogOpenChange = { modalState.settingsDialogOpen = it },
        onAutoUpdatePromptDismissed = actions.onDismissUpdatePrompt,
    )
}
