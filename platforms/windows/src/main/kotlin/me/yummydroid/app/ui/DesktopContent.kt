package me.yummydroid.app.ui

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.*
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import me.yummydroid.app.R
import me.yummydroid.app.BrowseSection
import me.yummydroid.app.ClientBrowseState
import me.yummydroid.app.CatalogRouteCache
import me.yummydroid.app.LoadedAnimeDetails
import me.yummydroid.app.latestResumeCandidate
import me.yummydroid.app.data.*
import me.yummydroid.app.ui.theme.YummyDroidTheme
import me.yummydroid.app.ui.theme.YummyRadii
import me.yummydroid.app.ui.theme.YummySpacing
import java.awt.Desktop
import java.net.URI

private data class DesktopScreenSnapshot(
    val grid: LazyGridState,
    val scroll: ScrollState,
    val browse: ClientBrowseState,
    val target: CatalogTarget,
    val rows: CatalogRouteCache,
    val offlineLibrary: Boolean,
    val schedulePage: SchedulePage? = null,
    val navigation: DesktopNavigation,
    val page: CatalogEntry? = null,
    val session: DesktopPlaybackSession? = null,
    val details: LoadedAnimeDetails? = null,
    val history: List<PlaybackProgress> = emptyList(),
    val panel: DesktopPanel? = null,
    val loading: Boolean = false,
    val error: String? = null,
)

@Composable
internal fun DesktopContent(state: DesktopState, frame: DesktopFrame = DesktopFrame()) = DesktopCommunityProvider(state) {
    SideEffect { state.playbackScreenHeightPx = frame.screenHeightPx }
    LaunchedEffect(state) { state.observeCardMarks() }
    val edits = state.accountEdits
    LaunchedEffect(edits) { edits?.observe() }
    YummyDroidTheme {
        val activeRevision = state.sessionRevision
        ClientApp(
            state.preferences.current, state.context, state.viewerMarks,
            state.details?.info, state.historyMode,
            onSetEpisodesWatched = { videos, watched ->
                if (state.sessionRevision == activeRevision) state.setEpisodesWatched(videos, watched)
            },
        ) {
            DesktopWindowContent(state, frame)
        }
    }
}

@Composable
private fun rememberDesktopNavigation(state: DesktopState, runtime: BrowsePagerRuntime): DesktopNavigation {
    val libraryRoute = state.list == CatalogTarget.Library
    val gridTabs = if (libraryRoute) remember(state.context, state.library.settings.order) {
        GridTabFocus()
    } else runtime.gridTabs
    val homeFocus = remember(state.context, state.list) { BrowseFocusStore() }
    return remember(gridTabs, homeFocus, if (libraryRoute) null else state.grid) {
        val selection = if (state.onListPage) null else homeFocus[state.section]
        DesktopNavigation(gridTabs, selection ?: BrowseGridSelection())
    }
}

@Composable
private fun rememberDesktopPager(
    state: DesktopState,
    runtime: BrowsePagerRuntime,
    navigation: DesktopNavigation,
): BrowsePagerBinding {
    val sections = state.sections
    val liveNavigation by rememberUpdatedState(navigation)
    val home = !state.onListPage || state.currentPage?.primarySection != null
    val interactive = home && !state.initializing && !state.hasBlockingDialog &&
        state.selected == null && state.player.session == null
    return rememberBrowsePagerBinding(
        active = interactive, effectiveSection = state.section, pagerSections = sections,
        usePager = home && sections.size > 1, dpadFocusEnabled = interactive,
        dpadLayerFocusRequestNonce = 0L, runtime = runtime,
        focusableContentSections = sections.toSet(),
        onBrowseSectionChange = { state.select(it) },
        onHomeBrowseBackStateChange = {},
        onRequestSectionTabsFocus = { section, _ ->
            val target = if (state.context.offline) liveNavigation.settings else liveNavigation.tabs.getValue(section)
            target.requestFocusSafely()
        },
    )
}

private fun DesktopState.screenSnapshot(navigation: DesktopNavigation): DesktopScreenSnapshot =
    DesktopScreenSnapshot(
        grid = grid, scroll = detailsScroll, page = currentPage,
        browse = browse, target = list, navigation = navigation,
        offlineLibrary = list == CatalogTarget.Library && cachedLibraryMarks != null,
        rows = CatalogRouteCache(
            items, if (savingLibrary) paging.copy(canLoadMore = false) else paging, context,
        ),
        schedulePage = schedulePage.takeIf { section == BrowseSection.Schedule },
        session = player.session, details = details,
        history = details?.let { episodeHistory(it.info.id) }.orEmpty(),
        panel = panel, loading = loading && !savingLibrary, error = error,
    )

private fun DesktopState.windowBack(header: DesktopSectionHeader, navigateBack: () -> Unit) {
    val inner = header.back
    when {
        showUpdateOffer -> updates.dismissPrompt()
        inner != null && !hasBlockingDialog -> inner()
        else -> navigateBack()
    }
}

@Composable
private fun DesktopWindowContent(state: DesktopState, frame: DesktopFrame) {
    val sections = state.sections
    val runtime = key(state.context, state.currentPage) {
        rememberBrowsePagerRuntime(sections.indexOf(state.section).coerceAtLeast(0), state.section, sections) {
            sections.size
        }
    }
    val navigation = rememberDesktopNavigation(state, runtime)
    val pager = rememberDesktopPager(state, runtime, navigation)
    val sectionHeader = remember(state.currentPage) { DesktopSectionHeader() }
    val navigateBack = rememberDesktopBack(state, navigation, state.detailsScroll, runtime)
    val back = { state.windowBack(sectionHeader, navigateBack) }
    val snapshot = state.screenSnapshot(navigation)
    val layers = rememberClientLayers(state.context, state.screenPath, snapshot) {
        snapshot.copy(page = null, session = null, details = null, history = emptyList(), panel = null)
    }
    // Moving focus between the catalog and the update panel stays within this window.
    val window = Modifier.fillMaxSize()
    Surface(
        modifier = if (snapshot.session == null) window.recoverDesktopFocus(state, navigation) else window,
        color = MaterialTheme.colorScheme.background,
    ) {
        ClientRoot(
            layers = layers, navigation = state.catalogPages, dialogs = state.dialogs,
            answerHistory = state::answerGuestHistory,
            modifier = if (snapshot.session == null) Modifier.secondaryClickBack(back).desktopShortcuts(state, back)
                .cancelGridTabEntryOnInput(navigation.gridTabs) else Modifier,
            chrome = { layer, foreground, content ->
                // Keep each viewport's measured inset while its toolbar belongs to the new screen.
                var toolbarHeight by remember { mutableStateOf(primaryBarHeight) }
                val density = LocalDensity.current
                ShelfOverlay(header = {
                    if (foreground) {
                        Box(Modifier.onSizeChanged { toolbarHeight = with(density) { it.height.toDp() } }) {
                            WindowToolbar(state, frame, navigation, pager, toolbarHeight, sectionHeader)
                        }
                    } else Spacer(Modifier.height(toolbarHeight))
                }) {
                    if (state.initializing) {
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { LoadingIndicator() }
                    } else CompositionLocalProvider(LocalEpisodeAnime provides layer.state.details?.info) {
                        content()
                    }
                }
            },
            player = { layer, _ ->
                layer.state.session?.let {
                    DesktopPlayerLayer(it, frame, state::episodeHistory, state.preferences,
                        context = state.context, qualityPreferences = state.playbackQualities)
                }
            },
            details = { layer, active -> DesktopDetailsLayer(state, frame, navigation, layer.state, active) },
            catalog = { layer, entry, active ->
                DesktopCatalogLayer(state, navigation, sectionHeader, layer.state, entry, active, back)
            },
            home = { layer, active -> DesktopHomeLayer(state, pager, layer, active) },
            notice = { DesktopNotice(state) },
            panels = {
                if (!state.initializing) CompositionLocalProvider(LocalSectionWindow provides frame) {
                    DesktopPanels(state, frame)
                }
            },
            playbackPrompts = { DesktopPlaybackPrompts(state) },
        )
        if (state.updates.prompt != null) {
            DesktopUpdateDialog(
                state.updates, frame.close, state.updates::dismissPrompt,
                modeless = true, visible = state.showUpdateOffer,
            )
        }
    }
}

@Composable
private fun DesktopDetailsLayer(
    state: DesktopState, frame: DesktopFrame, navigation: DesktopNavigation, view: DesktopScreenSnapshot, active: Boolean,
) {
    val details = view.details
    if (details == null) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            if (view.loading) LoadingIndicator()
            else Box(Modifier.focusRequester(navigation.titleHeading)) {
                Retry(view.error) { if (active && state.detailsScroll === view.scroll) state.reload() }
            }
        }
        return
    }

    val language = LocalUiLanguage.current
    val revision = state.sessionRevision
    // A transitioning layer can outlive both its title and its viewer.
    fun whenCurrent(action: () -> Unit) {
        if (!active || state.sessionRevision != revision || state.details !== details) return
        if (state.visibleTitle != details.info.id || state.player.session != null || state.hasBlockingDialog) return
        action()
    }
    DesktopDetailsScreen(
        details, view.history,
        { video, from -> whenCurrent { state.play(video, from) } },
        onReset = { whenCurrent { state.resetTitleProgress(details.info.id) } },
        headingFocus = navigation.titleHeading,
        onRelated = { whenCurrent { state.open(it) } },
        onSite = { link ->
            whenCurrent {
                runCatching {
                    val url = URI(link)
                    require(url.scheme == "https" && url.host != null && url.userInfo == null)
                    Desktop.getDesktop().browse(url)
                }.onFailure { state.message = desktopText(language, R.string.window_open_failed) }
            }
        },
        onComments = { whenCurrent { state.panel = DesktopPanel.Comments } },
        onMaterialPage = { whenCurrent { state.openTitleMaterial(it) } },
        downloads = state.downloads,
        onDownload = { plan, videos -> whenCurrent { state.startDownload(plan, videos) } },
        api = state.catalog.api,
        token = state.token,
        accountEdits = state.accountEdits,
        onLibraryChanged = { state.libraryChanged(revision) },
        onRatingChanged = { rating, average ->
            state.ratingChanged(revision, details.info.id, rating, average)
        },
        heroFilters = if (details.offlineMode) null else remember(state, details, revision, active) {
            titleCatalogFilters { filters ->
                whenCurrent { state.openTitleCatalog(details.info.id, filters) }
            }
        },
        viewerId = state.profile?.id,
        preferences = state.preferences,
        commentsOpen = view.panel == DesktopPanel.Comments,
        scroll = view.scroll,
        frame = frame,
    )
}

@Composable
private fun DesktopCatalogLayer(
    state: DesktopState, navigation: DesktopNavigation, sectionHeader: DesktopSectionHeader,
    view: DesktopScreenSnapshot, entry: CatalogEntry, active: Boolean, back: () -> Unit,
) {
    fun mounted() = view.grid === state.grid && state.currentPage === entry && state.player.session == null
    if (view.page !== entry || !mounted()) return
    fun current() = active && mounted() && !state.hasBlockingDialog
    val account = state.mainAccount
    val page = state.mainPage
    val accountContent: @Composable () -> Unit = {
        if (account != null && page != null) Box(Modifier.fillMaxSize().focusRequester(navigation.content)) {
            CompositionLocalProvider(LocalDesktopSectionHeader provides sectionHeader) {
                DesktopAccountContent(state, account, page)
            }
        }
    }
    ClientCatalog(
        entry, state.context, back = { if (current()) back() },
        community = { _, _ -> accountContent() },
        library = { DesktopLibraryHost(state, navigation, view) },
        subscriptions = { accountContent() },
        userCollections = { accountContent() },
        collection = { accountContent() },
        collections = { accountContent() },
        userTitles = accountContent,
        feed = { DesktopPersonalFeed(state, navigation) },
        selection = { action -> DesktopSelection(state, navigation, view, action, active, ::current) },
        recommendations = { DesktopRecommendations(state, navigation, ::current) },
    )
}

@Composable
private fun DesktopSelection(
    state: DesktopState, navigation: DesktopNavigation, view: DesktopScreenSnapshot,
    action: CatalogTarget, active: Boolean, current: () -> Boolean,
) {
    val shelf = state.selection?.takeIf { it.target == action } ?: return
    BoxWithConstraints(Modifier.fillMaxSize().focusRequester(navigation.content)) {
        ClientSiteCatalog(
            shelf, maxWidth, view.grid, active = active,
            request = { if (current() && state.selection === shelf) state.loadShelf(it) },
            open = { if (current() && state.selection === shelf) state.open(it) },
        )
    }
}

@Composable
private fun DesktopRecommendations(state: DesktopState, navigation: DesktopNavigation, current: () -> Boolean) {
    val session = state.recommendations ?: return
    BoxWithConstraints(Modifier.fillMaxSize().focusRequester(navigation.content)) {
        RecommendationsScreen(
            session, maxWidth,
            load = { source, preview ->
                state.catalog.recommendations(state.token, source, preview)
            },
            onOpenAnime = { if (current() && state.recommendations === session) state.open(it) },
        )
    }
}

@Composable
private fun DesktopHomeLayer(
    state: DesktopState, pager: BrowsePagerBinding, layer: ClientScreenLayer<DesktopScreenSnapshot>, active: Boolean,
) {
    val view = layer.state
    if (view.page?.owner != layer.key.ownerId()) return
    val live = view.grid === state.grid && view.page === state.currentPage
    if (!live) {
        if (!active && view.page?.primarySection != null) DesktopHomePage(state, view, false) { false }
        return
    }
    val pageFor = rememberHomePages(pager, view)
    ClientHomePager(pager) { section, _, enabled, _ ->
        val page = pageFor(section)
        if (page == null) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { LoadingIndicator() }
        } else {
            DesktopHomePage(state, page, enabled, pager::step)
        }
    }
}

@Composable
private fun BoxScope.DesktopNotice(state: DesktopState) {
    val message = state.message ?: return
    LaunchedEffect(message) {
        kotlinx.coroutines.delay(4300)
        if (state.message == message) state.message = null
    }
    Snackbar(Modifier.align(Alignment.BottomCenter).padding(20.dp).widthIn(max = 610.dp),
        shape = YummyRadii.actionShape, containerColor = MaterialTheme.colorScheme.surface,
        contentColor = MaterialTheme.colorScheme.onSurface,
        dismissAction = { DialogHeaderAction(Icons.Default.Close, uiText(R.string.window_hide), { state.message = null }) },
    ) { Text(message) }
}

@Composable
private fun DesktopPlaybackPrompts(state: DesktopState) {
    if (state.panel != null) return
    if (state.localChoice == null) state.nextTitleSuggestion?.let { suggestion ->
        PlayerNextTitleDialog(
            suggestion,
            onConfirm = { state.confirmNextTitle(suggestion.requestId) },
            onDismiss = { state.dismissNextTitle(suggestion.requestId) },
        )
    }
    state.localChoice?.let { choice ->
        PlayerResumeChoiceDialog(
            video = choice.file.ticket?.video,
            positionMs = choice.position.positionMs,
            onStartOver = { state.confirmLocalResume(false) },
            onResume = { state.confirmLocalResume(true) },
            onDismiss = state::dismissLocalResume,
            title = choice.file.displayTitle,
        )
    }
}

@Composable
private fun DesktopHomePage(
    state: DesktopState,
    view: DesktopScreenSnapshot,
    enabled: Boolean,
    step: (Int) -> Boolean,
) {
    val input = view.navigation
    val language = LocalUiLanguage.current
    val live = view.grid === state.grid && view.page === state.currentPage && view.browse.section == state.section
    CompositionLocalProvider(LocalUiControlEffectsEnabled provides (LocalUiControlEffectsEnabled.current && live)) {
        Box(Modifier.fillMaxSize().focusRequester(input.content)) {
            val grid: @Composable () -> Unit = { DesktopGrid(state, input, view, homeStep = step) }
            ClientHomePage(
                view.browse.section, enabled = enabled, titles = { grid() }, schedule = grid,
                downloads = {
                    DesktopDownloadList(
                        state.downloads, state::chooseRecording, state::openSavedTitle, input,
                        { state.message = desktopText(language, R.string.download_remove_failed) },
                        if (state.context.offline) input.settings else input.tabs.getValue(BrowseSection.Downloads),
                        state.positions, step, input.downloadsRefresh, input.downloadsGrid,
                        refreshList = state::reload,
                    )
                },
            )
        }
    }
}

@Composable
private fun DesktopState.toolbarTitle(header: DesktopSectionHeader): String {
    header.title?.let { return it }
    mainPage?.mainTitle(profile?.id, LocalUiLanguage.current)?.let { return it }
    return when (list) {
        CatalogTarget.Library -> uiText(R.string.ui_library)
        CatalogTarget.Latest -> uiText(R.string.personal_feed_latest)
        else -> list.menu?.let { uiText(it.labelResource()) } ?: section.sectionTitle()
    }
}

@Composable
private fun WindowToolbar(
    state: DesktopState, frame: DesktopFrame, navigation: DesktopNavigation,
    pager: BrowsePagerBinding, toolbarHeight: Dp, sectionHeader: DesktopSectionHeader,
) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val sections = state.sections
        val width = maxWidth
        val page = state.mainPage
        val listPage = state.onListPage
        val title = state.toolbarTitle(sectionHeader)
        val showTabs = !state.initializing && state.visibleTitle == null
        val shelf = ClientShelf(
            page = state.shelfPage, sections = sections, targets = navigation.tabs,
            downloadCount = state.downloads.activeCount,
            select = { if (listPage) state.select(it) else pager.onSectionSelected(it) },
            nestedPrimaryPage = state.currentPage?.primarySection != null,
            enter = { navigation.enter(state) },
            profile = state.profile, menu = { state.panel = DesktopPanel.Shortcuts },
            settings = { state.panel = DesktopPanel.Settings }, account = { state.panel = DesktopPanel.Profile },
            settingsFocus = navigation.settings,
            search = { state.panel = DesktopPanel.Search }, filters = { state.openFilters() },
            clear = { state.applySearch("") }, refresh = state::refreshHistoryNow, refreshing = state.historyLoading,
            pageTools = when {
                !showTabs || !listPage -> null
                page != null -> sectionHeader.tools
                state.list == CatalogTarget.Feed -> state.feed.toolbarTools()
                else -> state.selection?.toolbarTools(state::loadShelf)
            },
            position = { pager.position },
        )
        val toolbar = ClientToolbarLayout(
            width = width, height = maxHeight, density = LocalDensity.current,
            sectionCount = sections.size, controlCount = 3, actions = shelf.actions,
        )
        shelf.Header(
            toolbar, title,
            captionOverlay = {
                // DesktopTitleWindow already has a drag surface behind the heading. A second
                // surface above it would intercept the chevron and clicks after a small scroll.
                val scroll = state.detailsScroll
                val height = with(LocalDensity.current) { toolbarHeight.roundToPx() }
                val scrolledPast by remember(scroll, height) { derivedStateOf { scroll.value >= height } }
                if (showTabs || state.details == null || scrolledPast) frame.dragArea(Modifier.matchParentSize())
            },
            windowControls = { control -> DesktopWindowActions(frame, control) },
        )
        // This effect must mount with the BoxWithConstraints content, after its focus targets.
        // This toolbar is mounted only for the foreground screen. Keep the
        // effect alive behind dialogs so dismissing one keeps the opening control.
        DesktopNavigationEffect(navigation, state)
    }
}

@Composable
internal fun DesktopWindowActions(frame: DesktopFrame, control: Modifier, playerFullScreen: (() -> Unit)? = null) {
    ToolbarButton(Icons.Default.Remove, uiText(R.string.window_minimize), control, onClick = frame.minimize)
    if (playerFullScreen != null) {
        ToolbarButton(Icons.Default.Fullscreen, uiText(R.string.controls_fullscreen), control, onClick = playerFullScreen)
    } else {
        ToolbarButton(if (frame.maximized) Icons.Default.FilterNone else Icons.Default.CropSquare,
            if (frame.maximized) uiText(R.string.window_restore) else uiText(R.string.window_maximize), control, onClick = frame.maximize)
    }
    ToolbarButton(Icons.Default.Close, uiText(R.string.window_close), control, onClick = frame.close)
}

@Composable
private fun DesktopLibraryHost(state: DesktopState, navigation: DesktopNavigation, view: DesktopScreenSnapshot) {
    val selection = state.library
    val viewport = state.libraryViewport ?: return
    val active = LocalUiControlEffectsEnabled.current && !state.hasBlockingDialog
    if (active && !state.loading && !state.savingLibrary) {
        LaunchedEffect(viewport, state.accountEdits?.pending) { state.refreshPendingLibrary() }
    }
    viewport.Track(
        items = state.items,
        active = active,
        loading = state.loading,
        failed = state.error != null && state.cachedLibraryMarks == null,
        partial = state.hasMore || state.offlineLibraryPartial,
        enteringFromEdge = navigation.gridTabs.hasPending,
    ) { state.saveLibraryPosition(viewport, it) }
    var entryRequest by remember(viewport) { mutableLongStateOf(0L) }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        LibraryScreen(
            modifier = Modifier.fillMaxWidth().padding(horizontal = shelfHorizontalPadding(maxWidth))
                .padding(top = YummySpacing.md),
            settings = selection.settings,
            section = selection.section,
            order = selection.settings.order,
            tabs = navigation.libraryTabs,
            focusTabs = false,
            transfer = state.libraryTransferAccess(),
            onSelect = state::selectLibrarySection,
            onEnterGrid = { if (!navigation.gridTabs.hasPending) entryRequest++ },
            onRefresh = state::reload,
            onApply = state::configureLibrary,
        ) { _, step ->
            Box(Modifier.fillMaxSize().focusRequester(navigation.content)) {
                DesktopGrid(state, navigation, view, step, entryRequest)
            }
        }
    }
}

@Composable
private fun DesktopGrid(
    state: DesktopState,
    navigation: DesktopNavigation,
    view: DesktopScreenSnapshot,
    adjacentTab: ((Int) -> Boolean)? = null,
    entryRequest: Long = 0L,
    homeStep: (Int) -> Boolean = { false },
) {
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val active = LocalUiControlEffectsEnabled.current && !state.hasBlockingDialog
        val page = DesktopGridPage(state, navigation, view, active, adjacentTab ?: homeStep)
        val tab = if (adjacentTab == null) LocalGridTabPage.current else {
            val index = state.library.settings.order.indexOf(state.library.section)
            remember(navigation, index) { GridTabPage(navigation.gridTabs, index) }
        }
        val history = page.rememberProgress()
        val resume = page.rememberResume(history)
        val short = maxWidth > maxHeight && maxHeight + primaryBarHeight < 420.dp
        CompositionLocalProvider(
            imageNetworkAccess(view.offlineLibrary),
            LocalHistoryProgress provides if (page.showProgress) history else emptyMap(),
        ) {
            val lead = page.lead(resume, short)
            val empty: @Composable () -> Unit = { page.Empty(tab, lead, resume != null) }
            if (page.gridItems.isEmpty() && lead == null) empty()
            else page.Posters(adaptiveGrid(maxWidth), lead, tab, entryRequest, resume != null, empty)
        }
    }
}

@Composable
private fun DesktopGridPage.rememberProgress(): Map<Long, PlaybackProgress> {
    if (!showProgress && !catalog) return emptyMap()
    return remember(state.history) { state.history.associate { it.anime.id to it.asProgress() } }
}

@Composable
private fun DesktopGridPage.rememberResume(history: Map<Long, PlaybackProgress>): DesktopProgress? {
    if (!catalog || !state.preferences.current.showResumeBanner(view.browse.catalog.query.isNotBlank())) return null
    val policy = LocalWatchedPolicy.current
    val visibility = state.preferences.resumeVisibility
    val viewer = LocalViewerId.current
    val hidden by remember(visibility, viewer) { visibility.observe(viewer) }
        .collectAsState(initial = remember(visibility, viewer) { visibility.read(viewer) })
    return remember(state.history, state.viewerMarks, policy, hidden) {
        val titles = state.history.associateBy { it.anime.id }
        val candidate = history.values.latestResumeCandidate(state.viewerMarks, policy, { titles[it]?.anime }, hidden)
        candidate?.let { titles[it.animeId] }
    }
}

// Each mounted viewport owns its focus targets. Callbacks recheck ownership because
// a screen may remain composed while an incoming route is already interactive.
private class DesktopGridPage(
    val state: DesktopState,
    val navigation: DesktopNavigation,
    val view: DesktopScreenSnapshot,
    val active: Boolean,
    val onGridEdge: (Int) -> Boolean,
) {
    val gridItems = view.rows.animes
    val currentGrid = view.grid
    val section = view.browse.section
    val historyTab = section == BrowseSection.History
    val catalog = section == BrowseSection.Catalog && view.target == CatalogTarget.All
    val schedulePage = view.schedulePage
    val libraryViewport = state.libraryViewport
    val libraryTab = if (view.target == CatalogTarget.Library) navigation.libraryTabs.getValue(state.library.section) else null
    val showProgress = historyTab || libraryTab != null
    val paging = if (historyTab) {
        view.rows.paging.displayPaging(state.historyLoading || state.historyFiltering, state.historyFilterError ?: state.historyError)
    } else view.rows.paging.displayPaging(view.loading, view.error)

    fun current() = active && currentGrid === state.grid && view.page === state.currentPage &&
        state.selected == null && state.player.session == null && !state.hasBlockingDialog

    fun loadMore() {
        if (current() && gridItems === state.items && state.hasMore && state.error == null) state.load()
    }

    fun retry() {
        if (current()) state.retry()
    }

    fun focusContentOrToolbar() = current() && (navigation.content.requestFocusSafely() ||
        (libraryTab ?: navigation.toolbarEntry(state)).requestFocusSafely())
}

private fun DesktopGridPage.lead(resume: DesktopProgress?, short: Boolean): BrowseLead? {
    val schedule = schedulePage
    if (schedule != null) return BrowseLead("schedule") {
        DesktopScheduleToolbar(
            state, schedule, navigation.schedule, navigation.tabs.getValue(BrowseSection.Schedule),
            onGridEdge, ::current,
        ) { current() && navigation.focusCard(state) }
    }
    if (resume == null) return null
    val visibility = state.preferences.resumeVisibility
    return BrowseLead("resume") {
        FeaturedTitle(resume.asProgress(), short, Modifier.fillMaxWidth()
            .tabEdge(onStep = onGridEdge)
            .focusRequester(navigation.resume)
            .onFocusChanged { if (it.hasFocus && current()) navigation.fromResume = true }
            .focusProperties { up = navigation.tabs.getValue(section) },
            visibility = visibility,
            beforeHide = { if (current()) navigation.focusCard(state) },
        ) {
            if (current()) {
                navigation.fromResume = true
                state.open(resume.anime.id, resume = resume)
            }
        }
    }
}

@Composable
private fun DesktopGridPage.emptyState(results: BrowseResults): BrowseEmptyState {
    val scheduleScope = schedulePage?.listing?.access?.selected ?: ScheduleScope.All
    val openCatalog = { state.select(BrowseSection.Catalog) }
    return when {
        section == BrowseSection.Schedule -> scheduleEmptyState(
            scheduleScope, schedulePage?.listing?.source?.empty == true,
        ) {
            if (current()) {
                if (scheduleScope == ScheduleScope.All) state.reload()
                else state.selectScheduleScope(ScheduleScope.All)
            }
        }
        libraryTab != null -> libraryEmptyState(
            state.library.section, offline = state.cachedLibraryMarks != null,
            unfinishedOnly = false, openCatalog = openCatalog,
        )
        else -> browseEmptyState(
            results,
            offline = state.context.offline, editQuery = { state.panel = DesktopPanel.Search },
            editFilters = { state.openFilters() }, openCatalog = openCatalog, refresh = state::reload,
            siteHistoryDisabled = state.profile != null && !state.siteHistory,
            historyFilterFailed = state.historyFilterError != null,
        )
    }
}

@Composable
private fun DesktopGridPage.Empty(tab: GridTabPage?, lead: BrowseLead?, showResume: Boolean) {
    val results = BrowseResults(view.browse, hasHistory = state.history.isNotEmpty())
    val searching = (catalog || historyTab) && results.searching
    ClientBrowsePane(
        BrowseResultStatus(paging.isLoadingMore, paging.error), emptyState(results), ::retry,
        if (lead == null) Modifier.padding(
            top = BrowseGridTopContentPadding, bottom = BrowseFocusedCardBottomGap,
        ) else Modifier,
        tab = tab, active = active,
        fallback = ::focusContentOrToolbar,
    ) {
        Modifier.tabEdge(onStep = onGridEdge)
            .focusProperties {
                if (libraryTab != null) up = libraryTab
                else if (schedulePage != null) up = navigation.schedule
                else if (showResume) up = navigation.resume
                else if (!searching) up = navigation.toolbarEntry(state)
            }
    }
}

@Composable
private fun DesktopGridPage.Posters(
    grid: AdaptiveGrid, lead: BrowseLead?, tab: GridTabPage?, entryRequest: Long,
    showResume: Boolean, emptyContent: @Composable () -> Unit,
) {
    ShelfScrollViewport(Modifier.fillMaxSize()) { insets ->
        val padding = insets.shelfGridPadding(grid.padding, bottom = BrowseFocusedCardBottomGap)
        val density = LocalDensity.current
        val selection = navigation.selectionFor(state)
        val focusController = browseGridFocusController(
            currentGrid, navigation.cards, gridItems.size, grid.columns, if (lead == null) 0 else 1,
            currentFocusedIndex = { libraryViewport?.focusedIndex ?: selection.index },
            updateFocusedIndex = { index ->
                navigation.fromResume = false
                selection.index = index
                libraryViewport?.focusedIndex = index
            },
            protectedTopPx = with(density) { padding.calculateTopPadding().toPx() },
            protectedBottomPx = with(density) { padding.calculateBottomPadding().toPx() },
            focusedItemHeightPx = with(density) { grid.itemHeight.toPx() },
            focusScope = rememberCoroutineScope(),
        )
        ClientBrowseGrid(
            state = currentGrid,
            grid = grid,
            padding = padding,
            titles = gridItems,
            lead = lead,
            paging = paging,
            enabled = active,
            onLoadMore = ::loadMore,
            onRetry = ::retry,
            retryInput = Modifier.tabEdge(onStep = onGridEdge),
            empty = emptyContent, schedule = schedulePage?.posters,
            navigation = BrowseGridNavigation(
                focusController, navigation.cards, selection, tab, current = entryRequest,
                active = { current() && gridItems === state.items },
                onSide = { direction ->
                    onGridEdge(if (direction == VisualGridDirection.Left) -1 else 1)
                },
                onUp = {
                    val target = when {
                        showResume -> navigation.resume
                        libraryTab != null -> libraryTab
                        section == BrowseSection.Schedule -> navigation.schedule
                        else -> navigation.toolbarEntry(state)
                    }
                    target.requestFocusSafely()
                },
                onDown = { false },
            ),
        ) { _, anime ->
            state.openGridTitle(anime.id)
        }
    }
}

@Composable
private fun Retry(message: String?, onRetry: () -> Unit) {
    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(message ?: uiText(R.string.window_no_data), style = MaterialTheme.typography.bodyMedium)
        DialogActionButton(uiText(R.string.ui_retry), onRetry)
    }
}
