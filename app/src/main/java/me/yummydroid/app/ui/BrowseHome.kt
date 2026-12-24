package me.yummydroid.app.ui

import android.app.ActivityManager
import android.content.res.Configuration
import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.SaveableStateHolder
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import me.yummydroid.app.AuthUiState
import me.yummydroid.app.BrowseSection
import me.yummydroid.app.DownloadTaskState
import me.yummydroid.app.InputAction
import me.yummydroid.app.LoadState
import me.yummydroid.app.PagingUiState
import me.yummydroid.app.YummyDroidUiState
import me.yummydroid.app.canExitRootCatalog
import me.yummydroid.app.canHandleRootHomeBackToTop
import me.yummydroid.app.data.Anime
import me.yummydroid.app.data.BrowseFilters
import me.yummydroid.app.data.PosterCardSize
import me.yummydroid.app.readyListOrEmpty
import me.yummydroid.app.visibleHistoryAnime
import me.yummydroid.app.historyBrowseActive

// BrowseHomeBackStateEffect
@Composable
internal fun BrowseHomeBackStateEffect(
    active: Boolean,
    effectiveSection: BrowseSection,
    pagerSections: List<BrowseSection>,
    pagerPage: Int,
    usePager: Boolean,
    runtime: BrowsePagerRuntime,
    onHomeBrowseBackStateChange: (HomeBrowseBackState) -> Unit,
) {
    val pagerState = runtime.pagerState
    // Keep midpoint changes local to Back handling, including on multi-page jumps.
    val visiblePage by remember(pagerState, usePager) {
        derivedStateOf {
            if (usePager) (pagerState.currentPage + pagerState.currentPageOffsetFraction).roundToInt() else 0
        }
    }
    val pagerAwayFromTarget by remember(pagerState, pagerPage, usePager) {
        derivedStateOf {
            usePager && (pagerState.currentPage != pagerPage || abs(pagerState.currentPageOffsetFraction) > 0.001f)
        }
    }
    val backState = resolveHomeBrowseBackState(
        effectiveSection = effectiveSection,
        pagerSections = if (usePager) pagerSections else emptyList(),
        pagerPosition = visiblePage.toFloat(),
        settledAtTarget = !pagerState.isScrollInProgress && !pagerAwayFromTarget,
    )
    LaunchedEffect(active, backState) {
        if (active) onHomeBrowseBackStateChange(backState)
    }
}

// BrowseHomeChrome
internal data class BrowseHomeChromeState(
    val auth: AuthUiState,
    val activeFilters: Int,
    val activeSearch: Boolean,
    val activeDownloadCount: Int,
    val forcedOfflineMode: Boolean,
    val catalogActionsEnabled: Boolean,
)

@Composable
internal fun BrowseCatalogDialogs(
    state: YummyDroidUiState,
    catalogActionsEnabled: Boolean,
    searchDialogOpen: Boolean,
    filtersDialogOpen: Boolean,
    searchKeyboardDismissRequest: Long,
    onSearchKeyboardVisibilityChanged: (Boolean) -> Unit,
    onQueryChange: (String) -> Unit,
    onSearchSubmitted: (String) -> Unit,
    onSearchHistorySelected: (String) -> Unit,
    onFiltersChange: (BrowseFilters) -> Unit,
    onResetFilters: () -> Unit,
    onRetryFilterCatalog: () -> Unit,
    onDismissSearch: () -> Unit,
    onDismissFilters: () -> Unit,
    onSearchExitDown: () -> Unit,
) {
    if (catalogActionsEnabled && searchDialogOpen) {
        SearchDialog(
            query = if (state.homeSection == BrowseSection.History) state.historySearchQuery else state.searchQuery,
            catalogSearch = state.homeSection != BrowseSection.History,
            searchHistory = if (state.homeSection == BrowseSection.History) state.historySearchHistory else state.searchHistory,
            keyboardDismissRequest = searchKeyboardDismissRequest,
            onKeyboardVisibilityChanged = onSearchKeyboardVisibilityChanged,
            onQueryChange = onQueryChange,
            onSubmitQuery = onSearchSubmitted,
            onHistorySelected = onSearchHistorySelected,
            onDismiss = onDismissSearch,
            onExitDown = onSearchExitDown,
        )
    }
    if (catalogActionsEnabled && filtersDialogOpen) {
        FiltersDialogAccordion(
            filters = if (state.homeSection == BrowseSection.History) state.historyFilters else state.filters,
            isHistory = state.homeSection == BrowseSection.History,
            auth = state.auth,
            catalogState = state.filterCatalog,
            offlineEntries = state.offlineEntries.readyListOrEmpty(),
            forcedOfflineMode = state.forcedOfflineMode,
            onApply = onFiltersChange,
            onReset = onResetFilters,
            onRetryCatalog = onRetryFilterCatalog,
            onDismiss = onDismissFilters,
        )
    }
}

// BrowseHomeContent

internal data class BrowseHomeContentModel(
    val state: YummyDroidUiState,
    val scheduleDays: LoadState<ScheduleDays>,
    val browseCoordinator: BrowseRootUiCoordinator,
    val effectiveSection: BrowseSection,
    val pagerSections: List<BrowseSection>,
    val pagerPage: Int,
    val usePager: Boolean,
    val catalogActionsEnabled: Boolean,
    val isSearching: Boolean,
    val isWide: Boolean,
    val forcedOfflineMode: Boolean,
    val dpadFocusEnabled: Boolean,
    val active: Boolean,
    val loginDialogOpen: Boolean,
    val profileDialogOpen: Boolean,
    val settingsDialogOpen: Boolean,
    val density: Density,
    val chromePolicy: BrowseChromePolicy,
    val scheduleSelectedEpochDay: Long,
    val dpadLayerFocusRequestNonce: Long,
    val catalogFocusFirstRequest: FocusFirstRequest,
    val scheduleFocusFirstRequest: FocusFirstRequest,
    val historyFocusFirstRequest: FocusFirstRequest,
    val focusBinding: BrowseFocusBinding,
    val focusActions: BrowseFocusActions,
    val pagerRuntime: BrowsePagerRuntime,
    val pagerBinding: BrowsePagerBinding,
    val catalogDialogRuntime: BrowseCatalogDialogRuntime,
)

internal data class BrowseHomeContentActions(
    val onQueryChange: (String) -> Unit,
    val onSearchSubmitted: (String) -> Unit,
    val onSearchHistorySelected: (String) -> Unit,
    val onRefresh: () -> Unit,
    val onRefreshFilterCatalog: () -> Unit,
    val onLoadMoreAnime: () -> Unit,
    val onFiltersChange: (BrowseFilters) -> Unit,
    val onResetFilters: () -> Unit,
    val onOpenSettings: () -> Unit,
    val onOpenDownloads: () -> Unit,
    val onClearDownloadHistory: () -> Unit,
    val onCancelDownload: (Long) -> Unit,
    val onPauseDownload: (Long) -> Unit,
    val onResumeDownload: (Long) -> Unit,
    val onOpenLogin: () -> Unit,
    val onOpenProfile: () -> Unit,
    val onScheduleSelectedEpochDayChange: (Long) -> Unit,
    val onResumeFromShelf: (Long) -> Unit,
    val onOpenAnime: (Long) -> Unit,
)

@Composable
internal fun BrowseHomeContent(
    model: BrowseHomeContentModel,
    actions: BrowseHomeContentActions,
) {
    val state = model.state
    val activeDownloadCount = rememberActiveDownloadCount(state)
    val homeChromeState = BrowseHomeChromeState(
        auth = state.auth,
        activeFilters = if (model.catalogActionsEnabled) {
            (if (model.effectiveSection == BrowseSection.History) state.historyFilters else state.filters).activeCount
        } else 0,
        activeSearch = model.catalogActionsEnabled && if (model.effectiveSection == BrowseSection.History) {
            state.historySearchQuery.isNotBlank()
        } else model.isSearching,
        activeDownloadCount = activeDownloadCount,
        forcedOfflineMode = model.forcedOfflineMode,
        catalogActionsEnabled = model.catalogActionsEnabled,
    )

    BrowseBackgroundFocusBoundary(dialogOpen = model.catalogDialogOpen) {
        AdaptiveBrowseHome(
            model, actions,
            createLayoutState(model, homeChromeState),
            createLayoutActions(model, actions),
        )
    }
    BrowseHomeCatalogDialogs(model, actions)
}

private val BrowseHomeContentModel.catalogDialogOpen: Boolean
    get() = catalogActionsEnabled && (catalogDialogRuntime.searchDialogOpen || catalogDialogRuntime.filtersDialogOpen)

@Composable
internal fun BrowseBackgroundFocusBoundary(dialogOpen: Boolean, content: @Composable () -> Unit) {
    val enabled = LocalUiControlEffectsEnabled.current && !dialogOpen
    Box(Modifier.fillMaxSize().focusProperties { canFocus = enabled }.focusGroup()) {
        CompositionLocalProvider(LocalUiControlEffectsEnabled provides enabled, content = content)
    }
}

@Composable
private fun rememberActiveDownloadCount(state: YummyDroidUiState): Int {
    return remember(state.downloadQueue.tasks) {
        state.downloadQueue.tasks.count { task ->
            task.state == DownloadTaskState.Queued ||
                task.state == DownloadTaskState.Running ||
                task.state == DownloadTaskState.Paused
        }
    }
}

private fun createLayoutState(
    model: BrowseHomeContentModel,
    homeChromeState: BrowseHomeChromeState,
): BrowseHomeLayoutState {
    return BrowseHomeLayoutState(
        active = model.active && !model.catalogDialogOpen,
        dpadFocusEnabled = model.dpadFocusEnabled && !model.catalogDialogOpen,
        homeChromeState = homeChromeState,
        effectiveSection = model.effectiveSection,
        pagerSections = model.pagerSections,
        pagerPage = model.pagerPage,
        usePager = model.usePager,
        pageStateHolder = model.pagerRuntime.pageStateHolder,
        pagerState = model.pagerRuntime.pagerState,
        pagerSettledAtTarget = model.pagerBinding.pagerSettledAtTarget,
        programmaticScrollTarget = model.pagerRuntime.programmaticScrollTarget,
        transitionFocusSourcePage = model.pagerRuntime.transitionFocusSourcePage,
        suppressedContentFocusSection = model.pagerRuntime.suppressedContentFocusSection,
        dpadLayerFocusRequestNonce = model.dpadLayerFocusRequestNonce,
        contentFocusRequestNonce = model.pagerBinding.focusRequestNonce,
        topActionsFocusRequester = model.focusBinding.runtime.topActionsFocusRequester,
        sectionTabFocusRequesters = model.focusBinding.sectionFocusRequesters,
    )
}

private fun createLayoutActions(
    model: BrowseHomeContentModel,
    actions: BrowseHomeContentActions,
): BrowseHomeLayoutActions {
    val focusRuntime = model.focusBinding.runtime
    return BrowseHomeLayoutActions(
        onLayerFocusChanged = { hasFocus -> focusRuntime.layerHasFocus = hasFocus },
        onOpenSearch = {
            if (model.catalogActionsEnabled) model.catalogDialogRuntime.openSearch()
        },
        onOpenFilters = {
            if (model.catalogActionsEnabled) model.catalogDialogRuntime.openFilters()
        },
        onOpenSettings = actions.onOpenSettings,
        onOpenDownloads = actions.onOpenDownloads,
        onOpenLogin = actions.onOpenLogin,
        onOpenProfile = actions.onOpenProfile,
        onSectionSelected = model.pagerBinding.onSectionSelected,
        onRequestTopActionsFocus = model.focusActions.requestTopActionsFocus,
        onRequestSectionTabsFocus = model.focusActions.requestSectionTabsFocus,
        onRequestContentFocus = model.focusActions.requestCurrentContentFocus,
        sectionPage = { section, page, canReceiveFocus, focusRequestNonce ->
            BrowseBoundSectionPage(
                model = model,
                actions = actions,
                section = section,
                page = page,
                canReceiveFocus = canReceiveFocus,
                focusRequestNonce = focusRequestNonce,
                catalogContentBottomPadding = LocalShelfInsets.current.calculateBottomPadding(),
                scheduleContentBottomPadding = LocalShelfInsets.current.calculateBottomPadding(),
            )
        },
    )
}

@Composable
private fun BrowseBoundSectionPage(
    model: BrowseHomeContentModel,
    actions: BrowseHomeContentActions,
    section: BrowseSection,
    page: Int,
    canReceiveFocus: Boolean,
    focusRequestNonce: Long,
    catalogContentBottomPadding: Dp,
    scheduleContentBottomPadding: Dp,
) {
    BrowseSectionPageContent(
        model = model,
        actions = actions,
        pageSection = section,
        pageIndex = page,
        pageCanReceiveFocus = canReceiveFocus,
        pageFocusCurrentRequestNonce = focusRequestNonce,
        catalogContentBottomPadding = catalogContentBottomPadding,
        scheduleContentBottomPadding = scheduleContentBottomPadding,
    )
}

@Composable
private fun BrowseHomeCatalogDialogs(
    model: BrowseHomeContentModel,
    actions: BrowseHomeContentActions,
) {
    val dialogRuntime = model.catalogDialogRuntime
    BrowseCatalogDialogs(
        state = model.state,
        catalogActionsEnabled = model.catalogActionsEnabled,
        searchDialogOpen = dialogRuntime.searchDialogOpen,
        filtersDialogOpen = dialogRuntime.filtersDialogOpen,
        searchKeyboardDismissRequest = dialogRuntime.searchKeyboardDismissRequest,
        onSearchKeyboardVisibilityChanged = { dialogRuntime.searchKeyboardVisible = it },
        onQueryChange = actions.onQueryChange,
        onSearchSubmitted = actions.onSearchSubmitted,
        onSearchHistorySelected = actions.onSearchHistorySelected,
        onFiltersChange = actions.onFiltersChange,
        onResetFilters = actions.onResetFilters,
        onRetryFilterCatalog = actions.onRefreshFilterCatalog,
        onDismissSearch = { dialogRuntime.searchDialogOpen = false },
        onDismissFilters = { dialogRuntime.filtersDialogOpen = false },
        onSearchExitDown = {
            dialogRuntime.searchDialogOpen = false
            // Apply the request after the background focus boundary becomes active again.
            model.focusActions.requestFirstContentFocus()
        },
    )
}

// BrowseHomeFocus
internal data class BrowseFocusFirstRequests(
    val catalog: FocusFirstRequest,
    val schedule: FocusFirstRequest,
    val history: FocusFirstRequest,
)

internal fun resolveBrowseFocusFirstRequests(
    section: BrowseSection,
    persistentCatalogNonce: Long,
    transientNonce: Long,
): BrowseFocusFirstRequests {
    return BrowseFocusFirstRequests(
        catalog = FocusFirstRequest(
            persistentNonce = persistentCatalogNonce,
            transientNonce = transientNonce.takeIf { section == BrowseSection.Catalog } ?: 0L,
        ),
        schedule = FocusFirstRequest(
            transientNonce = transientNonce.takeIf { section == BrowseSection.Schedule } ?: 0L,
        ),
        history = FocusFirstRequest(
            transientNonce = transientNonce.takeIf { section == BrowseSection.History } ?: 0L,
        ),
    )
}

internal class BrowseFocusRuntime(
    private val scope: CoroutineScope,
    val topActionsFocusRequester: FocusRequester,
    private val uiControls: AppNavigationController,
) {
    var contentFocusRequestNonce by mutableLongStateOf(0L)
    var firstFocusRequestNonce by mutableLongStateOf(0L)
    var layerHasFocus by mutableStateOf(false)
    var scheduleCalendarFocusRequestNonce by mutableLongStateOf(0L)
    var activeHomeBackToTopHandler by mutableStateOf<HomeBackToTopHandler?>(null)

    fun layerFocusRequestNonce(dpadFocusEnabled: Boolean, activeFocusRequestNonce: Long): Long {
        return if (dpadFocusEnabled && activeFocusRequestNonce > 0L) {
            activeFocusRequestNonce * 1_000_000L + contentFocusRequestNonce
        } else if (dpadFocusEnabled) {
            contentFocusRequestNonce
        } else {
            0L
        }
    }

    fun requestCurrentContentFocus(pagerRuntime: BrowsePagerRuntime): Boolean {
        uiControls.cancel(UiControlOperation.NavigationLatest)
        pagerRuntime.suppressedContentFocusSection = null
        pagerRuntime.pendingTabsFocusSection = null
        pagerRuntime.keepTabsFocusedForSectionChange = false
        contentFocusRequestNonce += 1L
        return true
    }

    fun requestFirstContentFocus(
        section: BrowseSection,
        pagerRuntime: BrowsePagerRuntime,
    ): Boolean {
        uiControls.cancel(UiControlOperation.NavigationLatest)
        pagerRuntime.suppressedContentFocusSection = null
        if (section == BrowseSection.Downloads) {
            contentFocusRequestNonce += 1L
        } else {
            firstFocusRequestNonce += 1L
        }
        return true
    }

    fun recoverFirstContentFocus(
        section: BrowseSection,
        pagerRuntime: BrowsePagerRuntime,
    ): Boolean {
        if (layerHasFocus) return false
        return requestFirstContentFocus(section, pagerRuntime)
    }

    fun requestScheduleCalendarFocus(
        scheduleGridState: LazyGridState,
        browseCoordinator: BrowseRootUiCoordinator,
        pagerRuntime: BrowsePagerRuntime,
    ): Boolean {
        pagerRuntime.suppressedContentFocusSection = null
        uiControls.cancel(UiControlOperation.NavigationLatest)
        uiControls.launch(scope, this, UiControlOperation.NavigationLatest) {
            if (scheduleGridState.firstVisibleItemIndex != 0 || scheduleGridState.firstVisibleItemScrollOffset != 0) {
                browseCoordinator.scrollToTop(BrowseSection.Schedule)
            }
            withFrameNanos { }
            scheduleCalendarFocusRequestNonce += 1L
        }
        return true
    }

    fun requestTopActionsFocus(
        topBarFullyVisible: Boolean,
        dpadFocusEnabled: Boolean,
        section: BrowseSection,
        browseCoordinator: BrowseRootUiCoordinator,
    ): Boolean {
        uiControls.cancel(UiControlOperation.NavigationLatest)
        if (topBarFullyVisible && dpadFocusEnabled && topActionsFocusRequester.requestFocusSafely()) {
            return true
        }
        uiControls.launch(scope, this, UiControlOperation.NavigationLatest) {
            browseCoordinator.scrollToTop(section)
            withFrameNanos { }
            if (dpadFocusEnabled) {
                topActionsFocusRequester.requestFocusSafely()
            }
        }
        return true
    }

    fun requestSectionTabsFocus(
        section: BrowseSection,
        releasePagerFocusTransition: Boolean,
        dpadFocusEnabled: Boolean,
        forcedOfflineMode: Boolean,
        sectionFocusRequesters: Map<BrowseSection, FocusRequester>,
        pagerRuntime: BrowsePagerRuntime,
    ): Boolean {
        if (!dpadFocusEnabled) return false
        if (forcedOfflineMode) return topActionsFocusRequester.requestFocusSafely()
        if (releasePagerFocusTransition) {
            pagerRuntime.releaseFocusTransition()
        }
        val requester = sectionFocusRequesters.sectionEntryRequester(section)
        fun focusVisibleTab(): Boolean {
            // A requester can exist before its tab is attached, or for a hidden section.
            if (requester?.requestFocusSafely() == true) return true
            val catalog = sectionFocusRequesters[BrowseSection.Catalog]
            if (catalog !== requester && catalog?.requestFocusSafely() == true) return true
            return topActionsFocusRequester.requestFocusSafely()
        }
        uiControls.cancel(UiControlOperation.NavigationLatest)
        if (releasePagerFocusTransition) {
            uiControls.launch(scope, this, UiControlOperation.NavigationLatest) {
                withFrameNanos { }
                focusVisibleTab()
            }
            return true
        }
        return focusVisibleTab()
    }

    fun updateHomeBackToTopHandler(
        section: BrowseSection,
        handler: HomeBackToTopHandler?,
        onRegister: (BrowseSection, HomeBackToTopHandler?) -> Unit,
    ) {
        if (handler == null) {
            if (activeHomeBackToTopHandler?.section == section) {
                activeHomeBackToTopHandler = null
            }
        } else {
            activeHomeBackToTopHandler = handler
        }
        onRegister(section, handler)
    }
}

internal data class BrowseFocusBinding(
    val runtime: BrowseFocusRuntime,
    val sectionFocusRequesters: Map<BrowseSection, FocusRequester>,
)

// A compact layout may omit a section focus target.
internal fun Map<BrowseSection, FocusRequester>.sectionEntryRequester(section: BrowseSection): FocusRequester? =
    get(section) ?: get(BrowseSection.Catalog) ?: values.firstOrNull()

internal data class BrowseFocusActions(
    val requestCurrentContentFocus: () -> Boolean,
    val requestFirstContentFocus: () -> Boolean,
    val recoverFirstContentFocus: () -> Boolean,
    val requestScheduleCalendarFocus: () -> Boolean,
    val requestTopActionsFocus: () -> Boolean,
    val requestSectionTabsFocus: (BrowseSection, Boolean) -> Boolean,
    val updateHomeBackToTopHandler: (BrowseSection, HomeBackToTopHandler?) -> Unit,
)

internal fun BrowseFocusRuntime.bindActions(
    section: BrowseSection,
    dpadFocusEnabled: Boolean,
    forcedOfflineMode: Boolean,
    scheduleGridState: LazyGridState,
    browseCoordinator: BrowseRootUiCoordinator,
    sectionFocusRequesters: Map<BrowseSection, FocusRequester>,
    pagerRuntime: BrowsePagerRuntime,
    topBarFullyVisible: () -> Boolean,
    onRegisterHomeBackToTopHandler: (BrowseSection, HomeBackToTopHandler?) -> Unit,
): BrowseFocusActions {
    return BrowseFocusActions(
        requestCurrentContentFocus = { requestCurrentContentFocus(pagerRuntime) },
        requestFirstContentFocus = { requestFirstContentFocus(section, pagerRuntime) },
        recoverFirstContentFocus = { recoverFirstContentFocus(section, pagerRuntime) },
        requestScheduleCalendarFocus = {
            requestScheduleCalendarFocus(
                scheduleGridState,
                browseCoordinator,
                pagerRuntime,
            )
        },
        requestTopActionsFocus = {
            requestTopActionsFocus(
                topBarFullyVisible(),
                dpadFocusEnabled,
                section,
                browseCoordinator,
            )
        },
        requestSectionTabsFocus = { targetSection, releaseTransition ->
            requestSectionTabsFocus(
                targetSection,
                releaseTransition,
                dpadFocusEnabled,
                forcedOfflineMode,
                sectionFocusRequesters,
                pagerRuntime,
            )
        },
        updateHomeBackToTopHandler = { targetSection, handler ->
            updateHomeBackToTopHandler(targetSection, handler, onRegisterHomeBackToTopHandler)
        },
    )
}

@Composable
internal fun rememberBrowseFocusBinding(sections: List<BrowseSection>): BrowseFocusBinding {
    val scope = rememberCoroutineScope()
    val uiControls = LocalAppNavigationController.current
    val topActionsFocusRequester = remember { FocusRequester() }
    val runtime = remember(scope, topActionsFocusRequester, uiControls) {
        BrowseFocusRuntime(scope, topActionsFocusRequester, uiControls)
    }
    val sectionFocusRequesters = remember(sections) {
        BrowseSection.entries.associateWith { FocusRequester() }
    }
    return remember(runtime, sectionFocusRequesters) {
        BrowseFocusBinding(runtime, sectionFocusRequesters)
    }
}

// BrowseHomeFocusPolicy
internal data class FocusFirstRequest(
    val persistentNonce: Long = 0L,
    val transientNonce: Long = 0L,
)

internal data class PagerAlignmentState(
    val isScrollInProgress: Boolean,
    val settledPage: Int,
    val currentPage: Int,
    val offset: Float,
)

internal fun PagerAlignmentState.isSettledAt(page: Int): Boolean {
    return !isScrollInProgress &&
        settledPage == page &&
        currentPage == page &&
        abs(offset) <= BrowsePagerAlignmentTolerance
}

internal class BrowseFocusTransition(
    private val targetPage: Int,
    private val pagerSettledAtTarget: Boolean,
    private val programmaticScrollTarget: Int?,
    private val transitionFocusSourcePage: Int?,
) {
    fun canReceiveFocus(page: Int, enabled: Boolean, contentFocusSuppressed: Boolean): Boolean {
        if (!enabled || contentFocusSuppressed) return false
        return page.isSettledFocusTarget(targetPage, pagerSettledAtTarget) ||
            page.isProgrammaticFocusTarget(targetPage, programmaticScrollTarget) ||
            page.isTransitionFocusSource(pagerSettledAtTarget, programmaticScrollTarget, transitionFocusSourcePage)
    }
}

private fun Int.isSettledFocusTarget(
    targetPage: Int,
    pagerSettledAtTarget: Boolean,
): Boolean = this == targetPage && pagerSettledAtTarget

private fun Int.isProgrammaticFocusTarget(
    targetPage: Int,
    programmaticScrollTarget: Int?,
): Boolean = programmaticScrollTarget == this && this == targetPage

private fun Int.isTransitionFocusSource(
    pagerSettledAtTarget: Boolean,
    programmaticScrollTarget: Int?,
    transitionFocusSourcePage: Int?,
): Boolean {
    return transitionFocusSourcePage == this &&
        programmaticScrollTarget != null &&
        !pagerSettledAtTarget
}

private const val BrowsePagerAlignmentTolerance = 0.001f

// BrowseHomeLayoutModel
internal data class BrowseHomeLayoutState(
    val active: Boolean,
    val dpadFocusEnabled: Boolean,
    val homeChromeState: BrowseHomeChromeState,
    val effectiveSection: BrowseSection,
    val pagerSections: List<BrowseSection>,
    val pagerPage: Int,
    val usePager: Boolean,
    val pageStateHolder: SaveableStateHolder,
    val pagerState: PagerState,
    val pagerSettledAtTarget: Boolean,
    val programmaticScrollTarget: Int?,
    val transitionFocusSourcePage: Int?,
    val suppressedContentFocusSection: BrowseSection?,
    val dpadLayerFocusRequestNonce: Long,
    val contentFocusRequestNonce: Long,
    val topActionsFocusRequester: FocusRequester,
    val sectionTabFocusRequesters: Map<BrowseSection, FocusRequester>,
)

internal data class BrowseHomeLayoutActions(
    val onLayerFocusChanged: (Boolean) -> Unit,
    val onOpenSearch: () -> Unit,
    val onOpenFilters: () -> Unit,
    val onOpenSettings: () -> Unit,
    val onOpenDownloads: () -> Unit,
    val onOpenLogin: () -> Unit,
    val onOpenProfile: () -> Unit,
    val onSectionSelected: (BrowseSection) -> Unit,
    val onRequestTopActionsFocus: () -> Boolean,
    val onRequestSectionTabsFocus: (BrowseSection, Boolean) -> Boolean,
    val onRequestContentFocus: () -> Boolean,
    val sectionPage: @Composable (
        section: BrowseSection,
        page: Int,
        canReceiveFocus: Boolean,
        focusRequestNonce: Long,
    ) -> Unit,
)

// BrowseHomePageHost
@Composable
internal fun BrowsePageHost(
    state: BrowseHomeLayoutState,
    actions: BrowseHomeLayoutActions,
) {
    if (state.usePager) BrowseHorizontalPager(state, actions) else BrowseSinglePage(state, actions)
}

@Composable
private fun BrowseSinglePage(
    state: BrowseHomeLayoutState,
    actions: BrowseHomeLayoutActions,
) {
    val focusSuppressed = state.effectiveSection == state.suppressedContentFocusSection
    state.pageStateHolder.SaveableStateProvider(state.effectiveSection) {
        actions.sectionPage(
            state.effectiveSection,
            state.pagerPage,
            state.active && state.dpadFocusEnabled && !focusSuppressed,
            if (focusSuppressed) 0L else state.contentFocusRequestNonce,
        )
    }
}

@Composable
private fun BrowseHorizontalPager(
    state: BrowseHomeLayoutState,
    actions: BrowseHomeLayoutActions,
) {
    val context = LocalContext.current
    val uiMode = LocalConfiguration.current.uiMode
    val retainPages = remember(context, uiMode) {
        val memory = context.getSystemService(ActivityManager::class.java)
        uiMode and Configuration.UI_MODE_TYPE_MASK == Configuration.UI_MODE_TYPE_TELEVISION &&
            memory != null && !memory.isLowRamDevice && memory.memoryClass > 128
    }
    val neighbours = if (retainPages) {
        rememberTvPagerNeighbours(state.pagerState, state.active, state.pagerSettledAtTarget)
    } else 1
    HorizontalPager(
        state = state.pagerState,
        beyondViewportPageCount = neighbours,
        userScrollEnabled = state.active,
        modifier = Modifier.fillMaxSize(),
    ) { page ->
        BrowsePagerPage(state, actions, page)
    }
}

// Do the extra layout after first paint, never halfway through a section animation.
// Retain the pages across short interruptions, then release them behind details or playback.
@Composable
internal fun rememberTvPagerNeighbours(pager: PagerState, active: Boolean, settled: Boolean): Int {
    var warm by remember(pager) { mutableStateOf(false) }
    LaunchedEffect(pager, active, settled) {
        if (!active) {
            delay(5_000)
            warm = false
        } else if (settled && !warm) {
            delay(500)
            if (!pager.isScrollInProgress) warm = true
        }
    }
    return if (warm) pager.pageCount - 1 else 1
}

@Composable
private fun BrowsePagerPage(
    state: BrowseHomeLayoutState,
    actions: BrowseHomeLayoutActions,
    page: Int,
) {
    val section = state.pagerSections.getOrNull(page) ?: BrowseSection.Catalog
    val transition = BrowseFocusTransition(
        state.pagerPage, state.pagerSettledAtTarget, state.programmaticScrollTarget, state.transitionFocusSourcePage,
    )
    val canReceiveFocus = transition.canReceiveFocus(
        page = page,
        enabled = state.active && state.dpadFocusEnabled,
        contentFocusSuppressed = section == state.suppressedContentFocusSection,
    )
    val focusRequestNonce = if (canReceiveFocus && page == state.pagerPage) {
        state.contentFocusRequestNonce
    } else {
        0L
    }
    state.pageStateHolder.SaveableStateProvider(section) {
        actions.sectionPage(section, page, canReceiveFocus, focusRequestNonce)
    }
}

// BrowseHomePolicy
internal data class BrowseChromePolicy(
    val pinTopChrome: Boolean,
    val showTvSectionTabs: Boolean,
    val showBottomChrome: Boolean,
)

internal fun resolveBrowseChromePolicy(
    isWide: Boolean,
    forcedOfflineMode: Boolean,
): BrowseChromePolicy {
    return BrowseChromePolicy(
        pinTopChrome = isWide,
        showTvSectionTabs = isWide && !forcedOfflineMode,
        showBottomChrome = !isWide,
    )
}

internal fun resolveBrowsePagerSections(
    isAuthorized: Boolean,
    forcedOfflineMode: Boolean,
): List<BrowseSection> {
    if (forcedOfflineMode) return listOf(BrowseSection.Downloads)
    return listOf(BrowseSection.Catalog, BrowseSection.History, BrowseSection.Schedule, BrowseSection.Downloads)
}

internal fun resolveEffectiveBrowseSection(
    requestedSection: BrowseSection,
    isAuthorized: Boolean,
    forcedOfflineMode: Boolean,
): BrowseSection {
    return when {
        forcedOfflineMode -> BrowseSection.Downloads
        else -> requestedSection
    }
}

internal fun resolveBrowseSectionCorrection(
    requestedSection: BrowseSection,
    isAuthorized: Boolean,
    forcedOfflineMode: Boolean,
): BrowseSection? {
    return resolveEffectiveBrowseSection(requestedSection, isAuthorized, forcedOfflineMode)
        .takeUnless { section -> section == requestedSection }
}

internal fun resolveHomeBrowseBackState(
    effectiveSection: BrowseSection,
    pagerSections: List<BrowseSection>,
    pagerPosition: Float,
    settledAtTarget: Boolean,
): HomeBrowseBackState {
    if (pagerSections.isEmpty()) {
        return HomeBrowseBackState(effectiveSection, settledAtStateSection = true)
    }
    val visiblePage = pagerPosition.roundToInt().coerceIn(0, pagerSections.lastIndex)
    return HomeBrowseBackState(
        visualSection = pagerSections[visiblePage],
        settledAtStateSection = settledAtTarget,
    )
}

internal data class HomeBrowseBackState(
    val visualSection: BrowseSection,
    val settledAtStateSection: Boolean,
)

// BrowseHomeScreenRuntime
internal data class BrowseScreenRuntimeConfig(
    val browseCoordinator: BrowseRootUiCoordinator,
    val activeFocusRequestNonce: Long,
    val onRegisterHomeBackToTopHandler: (BrowseSection, HomeBackToTopHandler?) -> Unit,
    val onHomeBrowseBackStateChange: (HomeBrowseBackState) -> Unit,
    val onRegisterModalInputActionHandler: (((InputAction) -> Boolean)?) -> Unit,
    val onRegisterDpadFocusRecoveryHandler: ((() -> Boolean)?) -> Unit,
    val loginDialogOpen: Boolean,
    val profileDialogOpen: Boolean,
    val settingsDialogOpen: Boolean,
    val active: Boolean,
)

internal data class BrowseScreenRuntimeActions(
    val onQueryChange: (String) -> Unit,
    val onSearchSubmitted: (String) -> Unit,
    val onSearchHistorySelected: (String) -> Unit,
    val onRefresh: () -> Unit,
    val onRefreshFilterCatalog: () -> Unit,
    val onLoadMoreAnime: () -> Unit,
    val onBrowseSectionChange: (BrowseSection) -> Unit,
    val onFiltersChange: (BrowseFilters) -> Unit,
    val onResetFilters: () -> Unit,
    val onOpenSettings: () -> Unit,
    val onOpenDownloads: () -> Unit,
    val onClearDownloadHistory: () -> Unit,
    val onCancelDownload: (Long) -> Unit,
    val onPauseDownload: (Long) -> Unit,
    val onResumeDownload: (Long) -> Unit,
    val onOpenLogin: () -> Unit,
    val onOpenProfile: () -> Unit,
    val onResumeFromShelf: (Long) -> Unit,
    val onOpenAnime: (Long) -> Unit,
)

@Composable
internal fun BrowseScreenRuntime(
    state: YummyDroidUiState,
    config: BrowseScreenRuntimeConfig,
    actions: BrowseScreenRuntimeActions,
) {
    val environment = rememberBrowseScreenEnvironment(
        state = state,
        browseCoordinator = config.browseCoordinator,
        onBrowseSectionChange = actions.onBrowseSectionChange,
    )
    val focusBinding = rememberBrowseFocusBinding(environment.pagerSections)
    val pagerRuntime = rememberBrowsePagerRuntime(
        initialPage = environment.pagerPage,
        initialSection = environment.effectiveSection,
        pageCount = { environment.pagerSections.size },
    )
    var scheduleSelectedEpochDay by rememberSaveable { mutableLongStateOf(Long.MIN_VALUE) }
    val dpadLayerFocusRequestNonce = focusBinding.runtime.layerFocusRequestNonce(
        environment.dpadFocusEnabled,
        config.activeFocusRequestNonce,
    )
    val catalogDialogRuntime = rememberBrowseCatalogDialogRuntime(
        config.active && environment.catalogActionsEnabled,
        config.onRegisterModalInputActionHandler,
        environment.effectiveSection,
    )
    val navigation = rememberBrowseScreenNavigation(
        state = state,
        environment = environment,
        config = config,
        focusBinding = focusBinding,
        pagerRuntime = pagerRuntime,
        dpadLayerFocusRequestNonce = dpadLayerFocusRequestNonce,
        onBrowseSectionChange = actions.onBrowseSectionChange,
    )

    BrowseHomeContent(
        model = createBrowseHomeContentModel(
            state = state,
            scheduleDays = rememberScheduleDays(state.schedule),
            config = config,
            environment = environment,
            navigation = navigation,
            focusBinding = focusBinding,
            pagerRuntime = pagerRuntime,
            catalogDialogRuntime = catalogDialogRuntime,
            scheduleSelectedEpochDay = scheduleSelectedEpochDay,
            dpadLayerFocusRequestNonce = dpadLayerFocusRequestNonce,
        ),
        actions = actions.toBrowseHomeContentActions { epochDay ->
            scheduleSelectedEpochDay = epochDay
        },
    )
}

internal fun browseCatalogActionsEnabledForSection(
    section: BrowseSection,
    forcedOfflineMode: Boolean,
): Boolean = !forcedOfflineMode && section in setOf(BrowseSection.Catalog, BrowseSection.History)

internal fun Modifier.browseTopBarExitDown(onExitDown: (() -> Boolean)?): Modifier {
    if (onExitDown == null) return this
    return navigationKeyPolicy { event ->
        if (event.type == KeyEventType.KeyDown && event.key == Key.DirectionDown) {
            onExitDown()
        } else {
            false
        }
    }
}
// BrowseCatalogDialogRuntime
internal class BrowseCatalogDialogRuntime(
    private val keyboardVisibleNow: () -> Boolean? = { null },
) {
    var searchDialogOpen by mutableStateOf(false)
    var filtersDialogOpen by mutableStateOf(false)
    var searchKeyboardVisible by mutableStateOf(false)
    var searchKeyboardDismissRequest by mutableLongStateOf(0L)

    fun openSearch() {
        filtersDialogOpen = false
        searchDialogOpen = true
    }

    fun openFilters() {
        searchDialogOpen = false
        filtersDialogOpen = true
    }

    fun closeCatalogDialogs() {
        filtersDialogOpen = false
        searchDialogOpen = false
    }

    fun resetSearchInputState() {
        searchKeyboardVisible = false
    }

    fun handleInputAction(action: InputAction): Boolean {
        return when {
            searchDialogOpen -> handleSearchInputAction(action)
            filtersDialogOpen && action == InputAction.Back -> {
                filtersDialogOpen = false
                true
            }
            else -> false
        }
    }

    private fun handleSearchInputAction(action: InputAction): Boolean {
        if (action != InputAction.Back) return false
        if (keyboardVisibleNow() ?: searchKeyboardVisible) {
            searchKeyboardDismissRequest += 1L
        } else {
            searchDialogOpen = false
        }
        return true
    }
}

@Composable
internal fun rememberBrowseCatalogDialogRuntime(
    catalogActionsEnabled: Boolean,
    onRegisterModalInputActionHandler: (((InputAction) -> Boolean)?) -> Unit,
    section: BrowseSection,
): BrowseCatalogDialogRuntime {
    val view = androidx.compose.ui.platform.LocalView.current
    val runtime = remember(view) {
        BrowseCatalogDialogRuntime {
            androidx.core.view.ViewCompat.getRootWindowInsets(view)
                ?.isVisible(androidx.core.view.WindowInsetsCompat.Type.ime())
        }
    }
    LaunchedEffect(catalogActionsEnabled, section) {
        runtime.closeCatalogDialogs()
    }
    LaunchedEffect(runtime.searchDialogOpen) {
        if (runtime.searchDialogOpen) runtime.resetSearchInputState()
    }
    val modalInputActionHandler by rememberUpdatedState { action: InputAction ->
        runtime.handleInputAction(action)
    }
    DisposableEffect(
        runtime.searchDialogOpen,
        runtime.filtersDialogOpen,
        onRegisterModalInputActionHandler,
    ) {
        if (runtime.searchDialogOpen || runtime.filtersDialogOpen) {
            onRegisterModalInputActionHandler { action -> modalInputActionHandler(action) }
        } else {
            onRegisterModalInputActionHandler(null)
        }
        onDispose { onRegisterModalInputActionHandler(null) }
    }
    return runtime
}

// BrowseFocusRequestJob
internal class FocusRequestJobRef(
    private val uiControls: AppNavigationController,
    private val awaitFrame: suspend () -> Unit = { withFrameNanos { } },
) {
    private class Request(val index: Int, val focus: (Int) -> Boolean)
    private var pending: Request? = null

    fun cancel() {
        pending = null
        uiControls.cancel(this, UiControlOperation.NavigationSerial)
    }

    fun requestFocusWhenReady(
        index: Int,
        focusScope: CoroutineScope,
        requestItemFocus: (Int) -> Boolean,
    ) {
        pending = Request(index, requestItemFocus)
        uiControls.launch(focusScope, this, UiControlOperation.NavigationSerial) {
            while (true) {
                val request = pending ?: break
                focusTargetWhilePending(request)
                if (pending === request) pending = null
            }
        }
    }

    private suspend fun focusTargetWhilePending(request: Request) {
        repeat(8) {
            awaitFrame()
            if (pending !== request || request.focus(request.index)) return
        }
    }
}

// BrowseFocusStore
internal class BrowseFocusStore {
    private var catalogFocusedIndex: Int = -1
    private var historyFocusedIndex: Int = -1
    private var scheduleFocusedIndex: Int = 0

    fun focusedIndex(section: BrowseSection): Int = when (section) {
        BrowseSection.Catalog -> catalogFocusedIndex
        BrowseSection.Schedule -> scheduleFocusedIndex
        BrowseSection.History -> historyFocusedIndex
        BrowseSection.Downloads -> -1
    }

    fun setFocusedIndex(section: BrowseSection, index: Int) {
        when (section) {
            BrowseSection.Catalog -> catalogFocusedIndex = index
            BrowseSection.Schedule -> scheduleFocusedIndex = index
            BrowseSection.History -> historyFocusedIndex = index
            BrowseSection.Downloads -> Unit
        }
    }
}

// BrowseRootTopBarPolicy
internal fun browseRootTopBarVisibilityProgress(
    section: BrowseSection,
    collapseDistancePx: Float,
    leadingScrollAnchorItems: Int,
    catalogGridState: LazyGridState,
    scheduleGridState: LazyGridState,
    historyGridState: LazyGridState,
): Float = when (section) {
    BrowseSection.Catalog -> catalogGridState.topBarScrollProgress(collapseDistancePx)
    BrowseSection.Schedule -> scheduleGridState.topBarScrollProgress(collapseDistancePx, leadingScrollAnchorItems)
    BrowseSection.History -> historyGridState.topBarScrollProgress(collapseDistancePx)
    BrowseSection.Downloads -> 1f
}

private fun LazyGridState.topBarScrollProgress(
    collapseDistancePx: Float,
    leadingScrollAnchorItems: Int = 0,
): Float = browseTopBarVisibilityProgress(
    firstVisibleItemIndex = firstVisibleItemIndex,
    firstVisibleItemScrollOffset = firstVisibleItemScrollOffset,
    canScrollBackward = canScrollBackward,
    collapseDistancePx = collapseDistancePx,
    leadingScrollAnchorItems = leadingScrollAnchorItems,
)

internal fun browseTopBarVisibilityProgress(
    firstVisibleItemIndex: Int,
    firstVisibleItemScrollOffset: Int,
    canScrollBackward: Boolean,
    collapseDistancePx: Float,
    leadingScrollAnchorItems: Int = 0,
): Float {
    if (collapseDistancePx <= 0f) return if (!canScrollBackward) 1f else 0f
    val anchorIndex = leadingScrollAnchorItems.coerceAtLeast(0)
    val consumedPx = when {
        firstVisibleItemIndex < anchorIndex -> 0f
        firstVisibleItemIndex == anchorIndex -> firstVisibleItemScrollOffset.toFloat()
        else -> collapseDistancePx
    }
    return (1f - consumedPx / collapseDistancePx).coerceIn(0f, 1f)
}

internal fun LazyGridState.canHandleBrowseRootBackToTop(section: BrowseSection): Boolean {
    return isScrollInProgress || canScrollBackward ||
        canHandleRootHomeBackToTop(
            isRootHome = true,
            homeSection = section,
            firstVisibleItemIndex = firstVisibleItemIndex,
            firstVisibleItemScrollOffset = firstVisibleItemScrollOffset,
        )
}

// BrowseRootUiCoordinator
@Composable
internal fun rememberBrowseRootUiCoordinator(
    catalogGridState: LazyGridState,
    scheduleGridState: LazyGridState,
    historyGridState: LazyGridState,
): BrowseRootUiCoordinator {
    val focusStore = remember { BrowseFocusStore() }
    return remember(catalogGridState, scheduleGridState, historyGridState, focusStore) {
        BrowseRootUiCoordinator(catalogGridState, scheduleGridState, historyGridState, focusStore)
    }
}

internal class BrowseRootUiCoordinator(
    val catalogGridState: LazyGridState,
    val scheduleGridState: LazyGridState,
    val historyGridState: LazyGridState,
    private val focusStore: BrowseFocusStore,
) {
    fun gridState(section: BrowseSection): LazyGridState? = when (section) {
        BrowseSection.Catalog -> catalogGridState
        BrowseSection.Schedule -> scheduleGridState
        BrowseSection.History -> historyGridState
        BrowseSection.Downloads -> null
    }

    fun topBarVisibilityProgress(
        section: BrowseSection,
        collapseDistancePx: Float,
        leadingScrollAnchorItems: Int = 0,
    ): Float = browseRootTopBarVisibilityProgress(
        section = section,
        collapseDistancePx = collapseDistancePx,
        leadingScrollAnchorItems = leadingScrollAnchorItems,
        catalogGridState = catalogGridState,
        scheduleGridState = scheduleGridState,
        historyGridState = historyGridState,
    )

    fun canScrollToTop(section: BrowseSection): Boolean =
        gridState(section)?.canHandleBrowseRootBackToTop(section) == true

    suspend fun scrollToTop(section: BrowseSection) {
        gridState(section)?.animateScrollToItem(0, 0)
    }

    fun canExitAppFromBack(section: BrowseSection, settledAtSection: Boolean, catalogVisible: Boolean): Boolean {
        if (!settledAtSection || (catalogVisible && catalogGridState.canScrollBackward)) return false
        return canExitRootCatalog(
            isRootHome = true,
            homeSection = section,
            firstVisibleItemIndex = if (catalogVisible) catalogGridState.firstVisibleItemIndex else 0,
            firstVisibleItemScrollOffset = if (catalogVisible) catalogGridState.firstVisibleItemScrollOffset else 0,
            browsePagerSettledAtStateSection = settledAtSection,
        )
    }

    fun focusedIndex(section: BrowseSection): Int = focusStore.focusedIndex(section)

    fun setFocusedIndex(section: BrowseSection, index: Int) = focusStore.setFocusedIndex(section, index)
}

// BrowseScreenContentBinding
internal fun createBrowseHomeContentModel(
    state: YummyDroidUiState,
    scheduleDays: LoadState<ScheduleDays>,
    config: BrowseScreenRuntimeConfig,
    environment: BrowseScreenEnvironment,
    navigation: BrowseScreenNavigation,
    focusBinding: BrowseFocusBinding,
    pagerRuntime: BrowsePagerRuntime,
    catalogDialogRuntime: BrowseCatalogDialogRuntime,
    scheduleSelectedEpochDay: Long,
    dpadLayerFocusRequestNonce: Long,
): BrowseHomeContentModel = BrowseHomeContentModel(
    state = state,
    scheduleDays = scheduleDays,
    browseCoordinator = config.browseCoordinator,
    effectiveSection = environment.effectiveSection,
    pagerSections = environment.pagerSections,
    pagerPage = environment.pagerPage,
    usePager = environment.usePager,
    catalogActionsEnabled = environment.catalogActionsEnabled,
    isSearching = environment.isSearching,
    isWide = environment.isWide,
    forcedOfflineMode = environment.forcedOfflineMode,
    dpadFocusEnabled = environment.dpadFocusEnabled,
    active = config.active,
    loginDialogOpen = config.loginDialogOpen,
    profileDialogOpen = config.profileDialogOpen,
    settingsDialogOpen = config.settingsDialogOpen,
    density = environment.density,
    chromePolicy = environment.chromePolicy,
    scheduleSelectedEpochDay = scheduleSelectedEpochDay,
    dpadLayerFocusRequestNonce = dpadLayerFocusRequestNonce,
    catalogFocusFirstRequest = navigation.focusFirstRequests.catalog,
    scheduleFocusFirstRequest = navigation.focusFirstRequests.schedule,
    historyFocusFirstRequest = navigation.focusFirstRequests.history,
    focusBinding = focusBinding,
    focusActions = navigation.focusActions,
    pagerRuntime = pagerRuntime,
    pagerBinding = navigation.pagerBinding,
    catalogDialogRuntime = catalogDialogRuntime,
)

internal fun BrowseScreenRuntimeActions.toBrowseHomeContentActions(
    onScheduleSelectedEpochDayChange: (Long) -> Unit,
): BrowseHomeContentActions = BrowseHomeContentActions(
    onQueryChange = onQueryChange,
    onSearchSubmitted = onSearchSubmitted,
    onSearchHistorySelected = onSearchHistorySelected,
    onRefresh = onRefresh,
    onRefreshFilterCatalog = onRefreshFilterCatalog,
    onLoadMoreAnime = onLoadMoreAnime,
    onFiltersChange = onFiltersChange,
    onResetFilters = onResetFilters,
    onOpenSettings = onOpenSettings,
    onOpenDownloads = onOpenDownloads,
    onClearDownloadHistory = onClearDownloadHistory,
    onCancelDownload = onCancelDownload,
    onPauseDownload = onPauseDownload,
    onResumeDownload = onResumeDownload,
    onOpenLogin = onOpenLogin,
    onOpenProfile = onOpenProfile,
    onScheduleSelectedEpochDayChange = onScheduleSelectedEpochDayChange,
    onResumeFromShelf = onResumeFromShelf,
    onOpenAnime = onOpenAnime,
)

// BrowseScreenEnvironment
internal data class BrowseScreenEnvironment(
    val effectiveSection: BrowseSection,
    val pagerSections: List<BrowseSection>,
    val pagerPage: Int,
    val usePager: Boolean,
    val catalogActionsEnabled: Boolean,
    val isSearching: Boolean,
    val density: Density,
    val dpadFocusEnabled: Boolean,
    val isWide: Boolean,
    val forcedOfflineMode: Boolean,
    val chromePolicy: BrowseChromePolicy,
    val topBarCollapseDistancePx: Float,
) {
    fun topBarFullyVisible(
        browseCoordinator: BrowseRootUiCoordinator,
        section: BrowseSection,
    ): Boolean {
        if (chromePolicy.pinTopChrome) return true
        return browseCoordinator.topBarVisibilityProgress(
            section = section,
            collapseDistancePx = topBarCollapseDistancePx,
        ) > 0.999f
    }
}

@Composable
internal fun rememberBrowseScreenEnvironment(
    state: YummyDroidUiState,
    browseCoordinator: BrowseRootUiCoordinator,
    onBrowseSectionChange: (BrowseSection) -> Unit,
): BrowseScreenEnvironment {
    val isAuthorized = state.auth.profile != null
    val forcedOffline = state.forcedOfflineMode
    val pagerSections = remember(isAuthorized, forcedOffline) {
        resolveBrowsePagerSections(isAuthorized, forcedOffline)
    }
    val effectiveSection = resolveEffectiveBrowseSection(state.homeSection, isAuthorized, forcedOffline)
    LaunchedEffect(state.homeSection, isAuthorized, forcedOffline) {
        resolveBrowseSectionCorrection(state.homeSection, isAuthorized, forcedOffline)
            ?.let(onBrowseSectionChange)
    }
    val density = LocalDensity.current
    val isWide = true
    val pagerPage = pagerSections.indexOf(effectiveSection).takeIf { it >= 0 } ?: 0
    return BrowseScreenEnvironment(
        effectiveSection = effectiveSection,
        pagerSections = pagerSections,
        pagerPage = pagerPage,
        usePager = !forcedOffline && pagerSections.size > 1,
        catalogActionsEnabled = browseCatalogActionsEnabledForSection(effectiveSection, forcedOffline),
        isSearching = state.searchQuery.isNotEmpty(),
        density = density,
        dpadFocusEnabled = !browseUsesTouchInput(),
        isWide = isWide,
        forcedOfflineMode = forcedOffline,
        chromePolicy = resolveBrowseChromePolicy(isWide, forcedOffline),
        topBarCollapseDistancePx = with(density) { BrowseTopBarScrollCollapseDistance.toPx() },
    )
}

private val BrowseTopBarScrollCollapseDistance = 180.dp

// BrowseScreenFacade
@Composable
internal fun BrowseScreen(
    state: YummyDroidUiState,
    browseCoordinator: BrowseRootUiCoordinator,
    activeFocusRequestNonce: Long,
    onRegisterHomeBackToTopHandler: (BrowseSection, HomeBackToTopHandler?) -> Unit,
    onHomeBrowseBackStateChange: (HomeBrowseBackState) -> Unit = {},
    onRegisterModalInputActionHandler: (((InputAction) -> Boolean)?) -> Unit,
    onRegisterDpadFocusRecoveryHandler: ((() -> Boolean)?) -> Unit = {},
    onQueryChange: (String) -> Unit,
    onSearchSubmitted: (String) -> Unit,
    onSearchHistorySelected: (String) -> Unit,
    onRefresh: () -> Unit,
    onRefreshFilterCatalog: () -> Unit,
    onLoadMoreAnime: () -> Unit,
    onBrowseSectionChange: (BrowseSection) -> Unit,
    onFiltersChange: (BrowseFilters) -> Unit,
    onResetFilters: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenDownloads: () -> Unit,
    onClearDownloadHistory: () -> Unit,
    onCancelDownload: (Long) -> Unit,
    onPauseDownload: (Long) -> Unit,
    onResumeDownload: (Long) -> Unit,
    onOpenLogin: () -> Unit,
    onOpenProfile: () -> Unit,
    loginDialogOpen: Boolean = false,
    profileDialogOpen: Boolean = false,
    settingsDialogOpen: Boolean = false,
    active: Boolean = true,
    onResumeFromShelf: (Long) -> Unit,
    onOpenAnime: (Long) -> Unit,
) {
    BrowseScreenRuntime(
        state = state,
        config = BrowseScreenRuntimeConfig(
            browseCoordinator = browseCoordinator,
            activeFocusRequestNonce = activeFocusRequestNonce,
            onRegisterHomeBackToTopHandler = onRegisterHomeBackToTopHandler,
            onHomeBrowseBackStateChange = onHomeBrowseBackStateChange,
            onRegisterModalInputActionHandler = onRegisterModalInputActionHandler,
            onRegisterDpadFocusRecoveryHandler = onRegisterDpadFocusRecoveryHandler,
            loginDialogOpen = loginDialogOpen,
            profileDialogOpen = profileDialogOpen,
            settingsDialogOpen = settingsDialogOpen,
            active = active,
        ),
        actions = BrowseScreenRuntimeActions(
            onQueryChange = onQueryChange,
            onSearchSubmitted = onSearchSubmitted,
            onSearchHistorySelected = onSearchHistorySelected,
            onRefresh = onRefresh,
            onRefreshFilterCatalog = onRefreshFilterCatalog,
            onLoadMoreAnime = onLoadMoreAnime,
            onBrowseSectionChange = onBrowseSectionChange,
            onFiltersChange = onFiltersChange,
            onResetFilters = onResetFilters,
            onOpenSettings = onOpenSettings,
            onOpenDownloads = onOpenDownloads,
            onClearDownloadHistory = onClearDownloadHistory,
            onCancelDownload = onCancelDownload,
            onPauseDownload = onPauseDownload,
            onResumeDownload = onResumeDownload,
            onOpenLogin = onOpenLogin,
            onOpenProfile = onOpenProfile,
            onResumeFromShelf = onResumeFromShelf,
            onOpenAnime = onOpenAnime,
        ),
    )
}

// BrowseScreenNavigationRuntime
internal data class BrowseScreenNavigation(
    val focusActions: BrowseFocusActions,
    val focusFirstRequests: BrowseFocusFirstRequests,
    val pagerBinding: BrowsePagerBinding,
)

@Composable
internal fun rememberBrowseScreenNavigation(
    state: YummyDroidUiState,
    environment: BrowseScreenEnvironment,
    config: BrowseScreenRuntimeConfig,
    focusBinding: BrowseFocusBinding,
    pagerRuntime: BrowsePagerRuntime,
    dpadLayerFocusRequestNonce: Long,
    onBrowseSectionChange: (BrowseSection) -> Unit,
): BrowseScreenNavigation {
    val focusRuntime = focusBinding.runtime
    val focusActions = focusRuntime.bindActions(
        section = environment.effectiveSection,
        dpadFocusEnabled = environment.dpadFocusEnabled,
        forcedOfflineMode = environment.forcedOfflineMode,
        scheduleGridState = config.browseCoordinator.scheduleGridState,
        browseCoordinator = config.browseCoordinator,
        sectionFocusRequesters = focusBinding.sectionFocusRequesters,
        pagerRuntime = pagerRuntime,
        topBarFullyVisible = {
            true
        },
        onRegisterHomeBackToTopHandler = config.onRegisterHomeBackToTopHandler,
    )
    DisposableEffect(config.onRegisterDpadFocusRecoveryHandler) {
        config.onRegisterDpadFocusRecoveryHandler(focusActions.recoverFirstContentFocus)
        onDispose { config.onRegisterDpadFocusRecoveryHandler(null) }
    }
    val focusFirstRequests = resolveBrowseFocusFirstRequests(
        section = environment.effectiveSection,
        persistentCatalogNonce = state.homeFocusResetNonce,
        transientNonce = focusRuntime.firstFocusRequestNonce,
    )
    val focusableContentSections = browseFocusableContentSections(state, environment.isSearching)
    val pagerBinding = rememberBrowsePagerBinding(
        active = config.active,
        effectiveSection = environment.effectiveSection,
        pagerSections = environment.pagerSections,
        usePager = environment.usePager,
        dpadFocusEnabled = environment.dpadFocusEnabled,
        dpadLayerFocusRequestNonce = dpadLayerFocusRequestNonce,
        runtime = pagerRuntime,
        focusableContentSections = focusableContentSections,
        onBrowseSectionChange = onBrowseSectionChange,
        onHomeBrowseBackStateChange = config.onHomeBrowseBackStateChange,
        onRequestSectionTabsFocus = focusActions.requestSectionTabsFocus,
    )
    return BrowseScreenNavigation(focusActions, focusFirstRequests, pagerBinding)
}

internal fun browseFocusableContentSections(
    state: YummyDroidUiState,
    isSearching: Boolean,
): Set<BrowseSection> {
    val catalog = if (isSearching) state.searchResults else state.featured
    return buildSet {
        if (catalog.hasFocusableListContent()) add(BrowseSection.Catalog)
        if (state.visibleHistoryAnime.hasFocusableListContent()) add(BrowseSection.History)
        if (state.schedule.hasFocusableListContent()) add(BrowseSection.Schedule)
        add(BrowseSection.Downloads)
    }
}

private fun LoadState<List<*>>.hasFocusableListContent(): Boolean = when (this) {
    LoadState.Loading -> false
    is LoadState.Error -> true
    is LoadState.Ready -> data.isNotEmpty()
}

internal val YummyDroidUiState.catalogItems
    get() = if (searchQuery.isNotEmpty()) searchResults else featured

// BrowseSectionPages
@Composable
internal fun BrowseSectionPageContent(
    model: BrowseHomeContentModel,
    actions: BrowseHomeContentActions,
    pageSection: BrowseSection,
    pageIndex: Int,
    pageCanReceiveFocus: Boolean,
    pageFocusCurrentRequestNonce: Long,
    catalogContentBottomPadding: Dp,
    scheduleContentBottomPadding: Dp,
) {
    val catalogContentState = model.state.catalogItems
    val catalogPagingState = if (model.isSearching) model.state.searchPaging else model.state.featuredPaging
    Box(
        modifier = Modifier
            .fillMaxSize()
            .focusProperties { canFocus = pageCanReceiveFocus }
            .focusGroup(),
    ) {
        when (pageSection) {
            BrowseSection.Catalog -> BrowseCatalogSectionPage(
                model = model,
                actions = actions,
                pageIndex = pageIndex,
                pageCanReceiveFocus = pageCanReceiveFocus,
                pageFocusCurrentRequestNonce = pageFocusCurrentRequestNonce,
                contentState = catalogContentState,
                pagingState = catalogPagingState,
                contentBottomPadding = catalogContentBottomPadding,
            )
            BrowseSection.Schedule -> BrowseScheduleSectionPage(
                model = model,
                actions = actions,
                pageIndex = pageIndex,
                pageCanReceiveFocus = pageCanReceiveFocus,
                pageFocusCurrentRequestNonce = pageFocusCurrentRequestNonce,
                contentBottomPadding = scheduleContentBottomPadding,
            )
            BrowseSection.History -> BrowseHistorySectionPage(
                model = model,
                actions = actions,
                pageIndex = pageIndex,
                pageCanReceiveFocus = pageCanReceiveFocus,
                pageFocusCurrentRequestNonce = pageFocusCurrentRequestNonce,
                contentBottomPadding = catalogContentBottomPadding,
            )
            BrowseSection.Downloads -> DownloadsSection(
                state = model.state,
                contentFocusEnabled = pageCanReceiveFocus,
                focusCurrentRequestNonce = pageFocusCurrentRequestNonce,
                contentBottomPadding = catalogContentBottomPadding,
                onClearHistory = actions.onClearDownloadHistory,
                onCancelDownload = actions.onCancelDownload,
                onPauseDownload = actions.onPauseDownload,
                onResumeDownload = actions.onResumeDownload,
                onOpenAnime = actions.onOpenAnime,
                onRetry = actions.onRefresh,
                onRequestSectionTabsFocus = { model.isWide && model.sectionTabsFocusRequester()(true) },
                onRegisterBackToTopHandler = {
                    model.focusActions.updateHomeBackToTopHandler(BrowseSection.Downloads, it)
                },
            )
        }
    }
}

// Keep event callbacks stable across tab selections. Each retained grid reads
// the latest navigation state on input, instead of rebinding all visible cells.
@Composable
private fun BrowseCatalogSectionPage(
    model: BrowseHomeContentModel,
    actions: BrowseHomeContentActions,
    pageIndex: Int,
    pageCanReceiveFocus: Boolean,
    pageFocusCurrentRequestNonce: Long,
    contentState: LoadState<List<Anime>>,
    pagingState: PagingUiState,
    contentBottomPadding: Dp,
) {
    val browseCoordinator = model.browseCoordinator
    val current by rememberUpdatedState(model)
    val callbacks by rememberUpdatedState(actions)
    BrowseAnimeGridPage(
        section = BrowseSection.Catalog,
        contentState = contentState,
        pagingState = pagingState,
        gridState = browseCoordinator.catalogGridState,
        cardSize = model.state.settings.posterCardSize,
        contentBottomPadding = contentBottomPadding,
        focusFirstRequest = model.catalogFocusFirstRequest,
        pageIndex = pageIndex,
        pageCanReceiveFocus = pageCanReceiveFocus,
        pageFocusCurrentRequestNonce = pageFocusCurrentRequestNonce,
        currentFocusedIndex = { browseCoordinator.focusedIndex(BrowseSection.Catalog) },
        onFocusedIndexChange = { browseCoordinator.setFocusedIndex(BrowseSection.Catalog, it) },
        onRegisterBackToTopHandler = { current.focusActions.updateHomeBackToTopHandler(BrowseSection.Catalog, it) },
        emptyMessage = if (model.isSearching) uiText(UiStringKey.NothingFound) else uiText(UiStringKey.CatalogIsEmpty),
        onRetry = { callbacks.onRefresh() },
        onLoadMore = { callbacks.onLoadMoreAnime() },
        onHorizontalExit = { page, direction -> current.pagerBinding.onHorizontalExit(page, direction) },
        onRequestSectionTabsFocus = { current.focusActions.requestSectionTabsFocus(current.effectiveSection, it) },
        onRequestTopActionsFocus = { current.focusActions.requestTopActionsFocus() },
        isWide = currentWindowSizeDp().let { useShelfTopTabs(it.width, it.height) },
        forcedOfflineMode = model.forcedOfflineMode,
        onOpenAnime = { callbacks.onOpenAnime(it) },
    )
}

@Composable
private fun BrowseScheduleSectionPage(
    model: BrowseHomeContentModel,
    actions: BrowseHomeContentActions,
    pageIndex: Int,
    pageCanReceiveFocus: Boolean,
    pageFocusCurrentRequestNonce: Long,
    contentBottomPadding: Dp,
) {
    val browseCoordinator = model.browseCoordinator
    val current by rememberUpdatedState(model)
    val callbacks by rememberUpdatedState(actions)
    val tvChromeVisible = model.isWide && !model.forcedOfflineMode
    ScheduleSection(
        state = model.scheduleDays,
        gridState = browseCoordinator.scheduleGridState,
        cardSize = model.state.settings.posterCardSize,
        locale = model.state.settings.contentLanguage.uiLocale(),
        focusFirstRequest = model.scheduleFocusFirstRequest,
        focusCurrentRequestNonce = pageFocusCurrentRequestNonce,
        calendarFocusRequestNonce = model.focusBinding.runtime.scheduleCalendarFocusRequestNonce,
        contentFocusEnabled = pageCanReceiveFocus,
        showCalendarInGrid = tvChromeVisible,
        selectedEpochDay = model.scheduleSelectedEpochDay,
        onSelectedEpochDayChange = { callbacks.onScheduleSelectedEpochDayChange(it) },
        currentFocusedIndex = { browseCoordinator.focusedIndex(BrowseSection.Schedule) },
        onFocusedIndexChange = { browseCoordinator.setFocusedIndex(BrowseSection.Schedule, it) },
        pinnedTopPadding = LocalShelfInsets.current.calculateTopPadding() + BrowseTvScheduleBlockGap,
        contentBottomPadding = contentBottomPadding,
        onRegisterBackToTopHandler = { current.focusActions.updateHomeBackToTopHandler(BrowseSection.Schedule, it) },
        onRetry = { callbacks.onRefresh() },
        onExitHorizontalDirection = { current.pagerBinding.onHorizontalExit(pageIndex, it) },
        onExitUp = if (tvChromeVisible) {
            { current.focusActions.requestSectionTabsFocus(current.effectiveSection, true) }
        } else {
            { current.focusActions.requestTopActionsFocus() }
        },
        onExitDown = if (tvChromeVisible) {
            { false }
        } else {
            { current.focusActions.requestScheduleCalendarFocus() }
        },
        onOpenAnime = { callbacks.onOpenAnime(it) },
    )
}

@Composable
private fun BrowseHistorySectionPage(
    model: BrowseHomeContentModel,
    actions: BrowseHomeContentActions,
    pageIndex: Int,
    pageCanReceiveFocus: Boolean,
    pageFocusCurrentRequestNonce: Long,
    contentBottomPadding: Dp,
) {
    val browseCoordinator = model.browseCoordinator
    val current by rememberUpdatedState(model)
    val callbacks by rememberUpdatedState(actions)
    CompositionLocalProvider(LocalHistoryProgress provides model.state.historyProgress) {
        BrowseAnimeGridPage(
            section = BrowseSection.History,
            contentState = model.state.visibleHistoryAnime,
            pagingState = PagingUiState(canLoadMore = false),
            gridState = browseCoordinator.historyGridState,
            cardSize = model.state.settings.posterCardSize,
            contentBottomPadding = contentBottomPadding,
            focusFirstRequest = model.historyFocusFirstRequest,
            pageIndex = pageIndex,
            pageCanReceiveFocus = pageCanReceiveFocus,
            pageFocusCurrentRequestNonce = pageFocusCurrentRequestNonce,
            currentFocusedIndex = { browseCoordinator.focusedIndex(BrowseSection.History) },
            onFocusedIndexChange = { browseCoordinator.setFocusedIndex(BrowseSection.History, it) },
            onRegisterBackToTopHandler = { current.focusActions.updateHomeBackToTopHandler(BrowseSection.History, it) },
            emptyMessage = uiText(if (model.state.historyBrowseActive) UiStringKey.NothingFound else UiStringKey.HistoryIsEmpty),
            onRetry = { callbacks.onRefresh() },
            onLoadMore = {},
            onHorizontalExit = { page, direction -> current.pagerBinding.onHorizontalExit(page, direction) },
            onRequestSectionTabsFocus = { current.focusActions.requestSectionTabsFocus(current.effectiveSection, it) },
            onRequestTopActionsFocus = { current.focusActions.requestTopActionsFocus() },
            isWide = currentWindowSizeDp().let { useShelfTopTabs(it.width, it.height) },
            forcedOfflineMode = model.forcedOfflineMode,
            onOpenAnime = { callbacks.onOpenAnime(it) },
        )
    }
}

private fun BrowseHomeContentModel.sectionTabsFocusRequester(): (Boolean) -> Boolean = { releaseTransition ->
    focusActions.requestSectionTabsFocus(effectiveSection, releaseTransition)
}

@Composable
private fun BrowseAnimeGridPage(
    section: BrowseSection,
    contentState: LoadState<List<Anime>>,
    pagingState: PagingUiState,
    gridState: LazyGridState,
    cardSize: PosterCardSize,
    contentBottomPadding: Dp,
    focusFirstRequest: FocusFirstRequest,
    pageIndex: Int,
    pageCanReceiveFocus: Boolean,
    pageFocusCurrentRequestNonce: Long,
    currentFocusedIndex: () -> Int,
    onFocusedIndexChange: (Int) -> Unit,
    onRegisterBackToTopHandler: (HomeBackToTopHandler?) -> Unit,
    emptyMessage: String,
    onRetry: () -> Unit,
    onLoadMore: () -> Unit,
    onHorizontalExit: (Int, VisualGridDirection) -> Boolean,
    onRequestSectionTabsFocus: (releasePagerFocusTransition: Boolean) -> Boolean,
    onRequestTopActionsFocus: () -> Boolean,
    isWide: Boolean,
    forcedOfflineMode: Boolean,
    onOpenAnime: (Long) -> Unit,
) {
    val tvChromeVisible = isWide && !forcedOfflineMode
    AnimeGridSection(
        contentState = contentState,
        pagingState = pagingState,
        gridState = gridState,
        cardSize = cardSize,
        contentTopPadding = LocalShelfInsets.current.calculateTopPadding(),
        contentBottomPadding = contentBottomPadding,
        focusFirstRequest = focusFirstRequest,
        focusCurrentRequestNonce = pageFocusCurrentRequestNonce,
        contentFocusEnabled = pageCanReceiveFocus,
        currentFocusedIndex = currentFocusedIndex,
        onFocusedIndexChange = onFocusedIndexChange,
        backToTopSection = section,
        onRegisterBackToTopHandler = onRegisterBackToTopHandler,
        emptyMessage = emptyMessage,
        onRetry = onRetry,
        onLoadMore = onLoadMore,
        onExitHorizontalDirection = { direction -> onHorizontalExit(pageIndex, direction) },
        onExitUp = if (tvChromeVisible) {
            { onRequestSectionTabsFocus(false) }
        } else {
            onRequestTopActionsFocus
        },
        onExitDown = if (tvChromeVisible) {
            { false }
        } else {
            { onRequestSectionTabsFocus(false) }
        },
        onOpenAnime = onOpenAnime,
    )
}
