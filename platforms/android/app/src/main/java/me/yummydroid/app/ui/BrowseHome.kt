package me.yummydroid.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import me.yummydroid.app.BrowseSection
import me.yummydroid.app.browseControls
import me.yummydroid.app.browseState
import me.yummydroid.app.effectiveHomeSection
import me.yummydroid.app.DownloadTaskState
import me.yummydroid.app.InputAction
import me.yummydroid.app.LoadState
import me.yummydroid.app.PagingUiState
import me.yummydroid.app.YummyDroidUiState
import me.yummydroid.app.contentContext
import me.yummydroid.app.data.BrowseFilters
import me.yummydroid.app.data.uiLanguage
import me.yummydroid.app.readyListOrEmpty
import me.yummydroid.app.visibleHistoryAnime
import me.yummydroid.app.historyBrowseRequest
import me.yummydroid.app.filterError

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
    if (!catalogActionsEnabled || (!searchDialogOpen && !filtersDialogOpen)) return
    val controls = state.browseControls()
    if (searchDialogOpen) {
        SearchDialog(
            query = controls.criteria.query,
            catalogSearch = !controls.history,
            searchHistory = controls.suggestions,
            keyboardDismissRequest = searchKeyboardDismissRequest,
            onKeyboardVisibilityChanged = onSearchKeyboardVisibilityChanged,
            onQueryChange = onQueryChange,
            onSubmitQuery = onSearchSubmitted,
            onHistorySelected = onSearchHistorySelected,
            onDismiss = onDismissSearch,
            onExitDown = onSearchExitDown,
        )
    }
    if (filtersDialogOpen) {
        FiltersDialogAccordion(
            filters = controls.criteria.filters,
            isHistory = controls.history,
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
    val forcedOfflineMode: Boolean,
    val dpadFocusEnabled: Boolean,
    val active: Boolean,
    val loginDialogOpen: Boolean,
    val profileDialogOpen: Boolean,
    val settingsDialogOpen: Boolean,
    val density: Density,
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
    BrowseBackgroundFocusBoundary(
        dialogOpen = model.catalogDialogOpen,
        modifier = Modifier.cancelGridTabEntryOnInput(model.pagerRuntime.gridTabs),
    ) {
        AdaptiveBrowseHome(
            model, actions,
            createLayoutState(model),
            createLayoutActions(model, actions),
        )
    }
    key(state.auth.profile?.id, state.contentSessionRevision) {
        BrowseHomeCatalogDialogs(model, actions)
    }
}

private val BrowseHomeContentModel.catalogDialogOpen: Boolean
    get() = catalogActionsEnabled && (catalogDialogRuntime.searchDialogOpen || catalogDialogRuntime.filtersDialogOpen)

@Composable
internal fun BrowseBackgroundFocusBoundary(
    dialogOpen: Boolean, modifier: Modifier = Modifier, content: @Composable () -> Unit,
) {
    val enabled = LocalUiControlEffectsEnabled.current && !dialogOpen
    Box(modifier.fillMaxSize().focusProperties { canFocus = enabled }.focusGroup()) {
        CompositionLocalProvider(LocalUiControlEffectsEnabled provides enabled, content = content)
    }
}

@Composable
internal fun rememberActiveDownloadCount(state: YummyDroidUiState): Int {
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
): BrowseHomeLayoutState {
    return BrowseHomeLayoutState(
        pager = model.pagerBinding.copy(
            active = model.active && !model.catalogDialogOpen,
            dpadFocusEnabled = model.dpadFocusEnabled && !model.catalogDialogOpen,
        ),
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
            val base = LocalShelfInsets.current
            val insets = pageShelfInsets(base, section, model.state.searchQuery, model.state.historySearchQuery)
            CompositionLocalProvider(
                LocalShelfInsets provides insets,
            ) {
                BrowseSectionPageContent(
                    model, actions, section, page, canReceiveFocus, focusRequestNonce, insets.calculateBottomPadding(),
                )
            }
        },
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
        dpadFocusEnabled: Boolean,
        section: BrowseSection,
        browseCoordinator: BrowseRootUiCoordinator,
    ): Boolean {
        uiControls.cancel(UiControlOperation.NavigationLatest)
        if (dpadFocusEnabled && topActionsFocusRequester.requestFocusSafely()) {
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
    onRegisterHomeBackToTopHandler: (BrowseSection, HomeBackToTopHandler?) -> Unit,
): BrowseFocusActions {
    return BrowseFocusActions(
        requestCurrentContentFocus = { requestCurrentContentFocus(pagerRuntime) },
        requestFirstContentFocus = { requestFirstContentFocus(section, pagerRuntime) },
        requestScheduleCalendarFocus = {
            requestScheduleCalendarFocus(
                scheduleGridState,
                browseCoordinator,
                pagerRuntime,
            )
        },
        requestTopActionsFocus = {
            requestTopActionsFocus(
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

// BrowseHomeLayoutModel
internal data class BrowseHomeLayoutState(
    val pager: BrowsePagerBinding,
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
        onBrowseSectionChange = actions.onBrowseSectionChange,
    )
    val focusBinding = rememberBrowseFocusBinding(environment.pagerSections)
    val pagerRuntime = rememberBrowsePagerRuntime(
        initialPage = environment.pagerPage,
        initialSection = environment.effectiveSection,
        sectionOrder = environment.pagerSections,
        pageCount = { environment.pagerSections.size },
    )
    var scheduleSelectedEpochDay by rememberSaveable(state.auth.profile?.id, state.contentSessionRevision) {
        mutableLongStateOf(Long.MIN_VALUE)
    }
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
            scheduleDays = rememberHomeSchedule(
                state,
                show = config.active && environment.effectiveSection == BrowseSection.Schedule &&
                    (!environment.usePager || navigation.pagerBinding.pagerSettledAtTarget),
            ),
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

// A TV pager also lays out off-screen sections. A network response arriving
// while passing through Schedule must not build the calendar and all its posters
// in the outgoing frame. Keep an already presented schedule mounted on return.
@Composable
private fun rememberHomeSchedule(
    state: YummyDroidUiState,
    show: Boolean,
): LoadState<ScheduleDays> {
    val days = rememberScheduleDays(state.schedule, locale = state.settings.uiLanguage.uiLocale())
    if (days !is LoadState.Ready ||
        !LocalClientInput.current.remote
    ) return days
    val context = state.contentContext()
    var presented by remember(context, days.data.zone, days.data.locale) {
        mutableStateOf<LoadState<ScheduleDays>>(LoadState.Loading)
    }
    val visible by rememberUpdatedState(show)
    LaunchedEffect(context, days.data) {
        // Prepare the groups, calendar positions and localised labels before the first grid measure.
        withContext(Dispatchers.Default) { days.data.calendar }
        snapshotFlow { visible }.first { it }
        presented = days
    }
    return presented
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
    val focusStore: BrowseFocusStore,
) {
    fun gridState(section: BrowseSection): LazyGridState? = when (section) {
        BrowseSection.Catalog -> catalogGridState
        BrowseSection.Schedule -> scheduleGridState
        BrowseSection.History -> historyGridState
        BrowseSection.Downloads -> null
    }

    suspend fun scrollToTop(section: BrowseSection) {
        gridState(section)?.animateScrollToItem(0, 0)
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
    forcedOfflineMode = environment.forcedOfflineMode,
    dpadFocusEnabled = environment.dpadFocusEnabled,
    active = config.active,
    loginDialogOpen = config.loginDialogOpen,
    profileDialogOpen = config.profileDialogOpen,
    settingsDialogOpen = config.settingsDialogOpen,
    density = environment.density,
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
    val forcedOfflineMode: Boolean,
)

@Composable
internal fun rememberBrowseScreenEnvironment(
    state: YummyDroidUiState,
    onBrowseSectionChange: (BrowseSection) -> Unit,
): BrowseScreenEnvironment {
    val forcedOffline = state.forcedOfflineMode
    val savedOrder = state.settings.savedHomeSectionOrder(state.auth.profile?.id)
    val pagerSections = remember(forcedOffline, savedOrder) { homeSectionOrder(savedOrder, forcedOffline) }
    val effectiveSection = state.homeSection.effectiveHomeSection(forcedOffline)
    LaunchedEffect(state.homeSection, effectiveSection) {
        if (state.homeSection != effectiveSection) onBrowseSectionChange(effectiveSection)
    }
    val density = LocalDensity.current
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
        forcedOfflineMode = forcedOffline,
    )
}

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
        onRegisterHomeBackToTopHandler = config.onRegisterHomeBackToTopHandler,
    )
    val focusableContentSections = browseFocusableContentSections(state, environment.isSearching)
    val recoverFocus by rememberUpdatedState {
        focusRuntime.recoverFocus(state, environment, pagerRuntime, focusActions, focusableContentSections)
    }
    DisposableEffect(config.onRegisterDpadFocusRecoveryHandler, pagerRuntime) {
        config.onRegisterDpadFocusRecoveryHandler { recoverFocus() }
        onDispose { config.onRegisterDpadFocusRecoveryHandler(null) }
    }
    val focusFirstRequests = resolveBrowseFocusFirstRequests(
        section = environment.effectiveSection,
        persistentCatalogNonce = state.homeFocusResetNonce,
        transientNonce = focusRuntime.firstFocusRequestNonce,
    )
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

private fun BrowseFocusRuntime.recoverFocus(
    state: YummyDroidUiState,
    environment: BrowseScreenEnvironment,
    pagerRuntime: BrowsePagerRuntime,
    actions: BrowseFocusActions,
    focusableContentSections: Set<BrowseSection>,
): Boolean {
    val section = environment.effectiveSection
    val loadingDownloads = section == BrowseSection.Downloads && state.offlineEntries is LoadState.Loading &&
        state.downloadQueue.tasks.isEmpty()
    return when {
        layerHasFocus -> false
        environment.usePager && pagerRuntime.pagerState.isScrollInProgress -> true
        section !in focusableContentSections || loadingDownloads -> actions.parkFocusOnTab(environment, pagerRuntime)
        else -> actions.requestCurrentContentFocus()
    }
}

private fun BrowseFocusActions.parkFocusOnTab(
    environment: BrowseScreenEnvironment,
    pagerRuntime: BrowsePagerRuntime,
): Boolean {
    val section = environment.effectiveSection
    if (!requestSectionTabsFocus(section, false)) return false
    // A move from another grid still owns entry when the first row becomes available.
    if (pagerRuntime.gridTabs.entry(environment.pagerSections.indexOf(section)) == null) {
        pagerRuntime.suppressedContentFocusSection = section
    }
    return true
}

internal fun browseFocusableContentSections(
    state: YummyDroidUiState,
    isSearching: Boolean,
): Set<BrowseSection> {
    val catalog = if (isSearching) state.searchResults else state.featured
    return buildSet {
        if (catalog.hasFocusableListContent(!state.forcedOfflineMode)) add(BrowseSection.Catalog)
        if (state.visibleHistoryAnime.hasFocusableListContent(!state.forcedOfflineMode && !state.historyRefreshing)) add(BrowseSection.History)
        if (state.schedule.hasFocusableListContent(!state.forcedOfflineMode && !state.scheduleRefreshing)) add(BrowseSection.Schedule)
        add(BrowseSection.Downloads)
    }
}

private fun LoadState<List<*>>.hasFocusableListContent(emptyAction: Boolean): Boolean = when (this) {
    LoadState.Loading -> false
    is LoadState.Error -> true
    is LoadState.Ready -> data.isNotEmpty() || emptyAction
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
    contentBottomPadding: Dp,
) = CompositionLocalProvider(
    LocalBrowseSelection provides model.browseCoordinator.focusStore[pageSection],
) {
    ClientHomePage(
        section = pageSection, enabled = pageCanReceiveFocus,
        titles = { section ->
            BrowseTitles(
                model, actions, section, pageIndex, pageCanReceiveFocus, pageFocusCurrentRequestNonce, contentBottomPadding,
            )
        },
        schedule = {
            BrowseScheduleSectionPage(
                model, actions, pageIndex, pageCanReceiveFocus, pageFocusCurrentRequestNonce, contentBottomPadding,
            )
        },
        downloads = {
            DownloadsSection(
                state = model.state,
                contentFocusEnabled = pageCanReceiveFocus,
                focusCurrentRequestNonce = pageFocusCurrentRequestNonce,
                contentBottomPadding = contentBottomPadding,
                onClearHistory = actions.onClearDownloadHistory,
                onCancelDownload = actions.onCancelDownload,
                onPauseDownload = actions.onPauseDownload,
                onResumeDownload = actions.onResumeDownload,
                onOpenAnime = actions.onOpenAnime,
                onRetry = actions.onRefresh,
                onRequestSectionTabsFocus = { model.focusActions.requestSectionTabsFocus(model.effectiveSection, true) },
                onRegisterBackToTopHandler = {
                    model.focusActions.updateHomeBackToTopHandler(BrowseSection.Downloads, it)
                },
            )
        },
    )
}

private val YummyDroidUiState.siteHistoryDisabled get() = auth.profile != null && !historyMode.receive

private fun YummyDroidUiState.hasHistoryFilterError(section: BrowseSection): Boolean =
    section == BrowseSection.History && historyBrowseRequest().filterError(historyBrowseResult) != null

private fun YummyDroidUiState.titlePaging(results: BrowseResults): PagingUiState = when {
    results.section == BrowseSection.History -> PagingUiState(canLoadMore = false).displayPaging(busy = historyRefreshing)
    results.searching -> searchPaging.displayPaging()
    else -> featuredPaging.displayPaging()
}

// Keep event callbacks stable across tab selections. Each retained grid reads
// the latest navigation state on input, instead of rebinding all visible cells.
@Composable
private fun BrowseTitles(
    model: BrowseHomeContentModel,
    actions: BrowseHomeContentActions,
    section: BrowseSection,
    page: Int,
    enabled: Boolean,
    focusNonce: Long,
    bottom: Dp,
) {
    val state = model.state
    val current by rememberUpdatedState(model)
    val callbacks by rememberUpdatedState(actions)
    val history = section == BrowseSection.History
    val results = BrowseResults(
        state.browseState(section), hasHistory = state.historyAnime.readyListOrEmpty().isNotEmpty(),
    )
    val paging = state.titlePaging(results)
    val coordinator = model.browseCoordinator
    val topTabs = !model.forcedOfflineMode && currentWindowSizeDp().let {
        useShelfTopTabs(it.width, it.height, state.settings.interfaceMode)
    }
    CompositionLocalProvider(LocalHistoryProgress provides if (history) state.historyProgress else emptyMap()) {
        AnimeGridSection(
            contentState = if (history) state.visibleHistoryAnime else state.catalogItems,
            pagingState = paging,
            gridState = checkNotNull(coordinator.gridState(section)),
            contentTopPadding = LocalShelfInsets.current.calculateTopPadding(),
            contentBottomPadding = bottom,
            focusFirstRequest = if (history) model.historyFocusFirstRequest else model.catalogFocusFirstRequest,
            focusCurrentRequestNonce = focusNonce,
            contentFocusEnabled = enabled,
            currentFocusedIndex = { coordinator.focusedIndex(section) },
            onFocusedIndexChange = { coordinator.setFocusedIndex(section, it) },
            backToTopSection = section,
            onRegisterBackToTopHandler = { current.focusActions.updateHomeBackToTopHandler(section, it) },
            empty = browseEmptyState(
                results, model.forcedOfflineMode,
                editQuery = { current.catalogDialogRuntime.openSearch() },
                editFilters = { current.catalogDialogRuntime.openFilters() },
                openCatalog = { current.pagerBinding.onSectionSelected(BrowseSection.Catalog) },
                refresh = { callbacks.onRefresh() },
                siteHistoryDisabled = state.siteHistoryDisabled,
                historyFilterFailed = state.hasHistoryFilterError(section),
            ),
            onRetry = { callbacks.onRefresh() },
            onLoadMore = { if (!history) callbacks.onLoadMoreAnime() },
            onExitHorizontalDirection = { current.pagerBinding.onHorizontalExit(page, it) },
            onExitUp = {
                if (topTabs) current.focusActions.requestSectionTabsFocus(section, false)
                else current.focusActions.requestTopActionsFocus()
            },
            onExitDown = { !topTabs && current.focusActions.requestSectionTabsFocus(section, false) },
            onOpenAnime = { callbacks.onOpenAnime(it) },
        )
    }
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
    val showCalendar = !model.forcedOfflineMode
    ScheduleSection(
        state = model.scheduleDays,
        refreshing = model.state.scheduleRefreshing, refreshError = model.state.scheduleRefreshError,
        viewer = model.state,
        gridState = browseCoordinator.scheduleGridState,
        focusFirstRequest = model.scheduleFocusFirstRequest,
        focusCurrentRequestNonce = pageFocusCurrentRequestNonce,
        calendarFocusRequestNonce = model.focusBinding.runtime.scheduleCalendarFocusRequestNonce,
        contentFocusEnabled = pageCanReceiveFocus,
        showCalendarInGrid = showCalendar,
        selectedEpochDay = model.scheduleSelectedEpochDay,
        onSelectedEpochDayChange = { callbacks.onScheduleSelectedEpochDayChange(it) },
        currentFocusedIndex = { browseCoordinator.focusedIndex(BrowseSection.Schedule) },
        onFocusedIndexChange = { browseCoordinator.setFocusedIndex(BrowseSection.Schedule, it) },
        pinnedTopPadding = LocalShelfInsets.current.calculateTopPadding() + BrowseTvScheduleBlockGap,
        contentBottomPadding = contentBottomPadding,
        onRegisterBackToTopHandler = { current.focusActions.updateHomeBackToTopHandler(BrowseSection.Schedule, it) },
        onRetry = { callbacks.onRefresh() },
        onExitHorizontalDirection = { current.pagerBinding.onHorizontalExit(pageIndex, it) },
        onExitUp = if (showCalendar) {
            { current.focusActions.requestSectionTabsFocus(current.effectiveSection, true) }
        } else {
            { current.focusActions.requestTopActionsFocus() }
        },
        onExitDown = if (showCalendar) {
            { false }
        } else {
            { current.focusActions.requestScheduleCalendarFocus() }
        },
        onOpenAnime = { callbacks.onOpenAnime(it) },
    )
}
