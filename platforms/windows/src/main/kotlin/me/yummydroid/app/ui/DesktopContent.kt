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
            val language = LocalUiLanguage.current
            val libraryRoute = state.list == CatalogTarget.Library
            val sections = state.sections
            val runtime = key(state.context, state.currentPage) {
                rememberBrowsePagerRuntime(sections.indexOf(state.section).coerceAtLeast(0), state.section, sections) {
                    sections.size
                }
            }
            val gridTabs = if (libraryRoute) remember(state.context, state.library.settings.order) {
                GridTabFocus()
            } else runtime.gridTabs
            val homeFocus = remember(state.context, state.list) { BrowseFocusStore() }
            val navigation = remember(gridTabs, homeFocus, if (libraryRoute) null else state.grid) {
                val selection = if (state.onListPage) null else homeFocus[state.section]
                DesktopNavigation(gridTabs, selection ?: BrowseGridSelection())
            }
            val detailsScroll = state.detailsScroll
            val liveNavigation by rememberUpdatedState(navigation)
            val home = !state.onListPage || state.currentPage?.primarySection != null
            val interactive = home && !state.initializing && !state.hasBlockingDialog &&
                state.selected == null && state.player.session == null
            val pager = rememberBrowsePagerBinding(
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
            val sectionHeader = remember(state.currentPage) { DesktopSectionHeader() }
            val navigateBack = rememberDesktopBack(state, navigation, detailsScroll, runtime)
            val back = {
                val inner = sectionHeader.back
                if (inner != null && !state.hasBlockingDialog) inner() else navigateBack()
            }
            val session = state.player.session
            val snapshot = DesktopScreenSnapshot(
                grid = state.grid, scroll = detailsScroll, page = state.currentPage,
                browse = state.browse, target = state.list, navigation = navigation,
                offlineLibrary = libraryRoute && state.cachedLibraryMarks != null,
                rows = CatalogRouteCache(
                    state.items, if (state.savingLibrary) state.paging.copy(canLoadMore = false) else state.paging, state.context,
                ),
                schedulePage = state.schedulePage.takeIf { state.section == BrowseSection.Schedule },
                session = session, details = state.details,
                history = state.details?.let { state.episodeHistory(it.info.id) }.orEmpty(),
                panel = state.panel, loading = state.loading && !state.savingLibrary, error = state.error,
            )
            val layers = rememberClientLayers(state.context, state.screenPath, snapshot) {
                snapshot.copy(page = null, session = null, details = null, history = emptyList(), panel = null)
            }
            Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                ClientRoot(
                    layers = layers, navigation = state.catalogPages, dialogs = state.dialogs,
                    answerHistory = state::answerGuestHistory,
                    modifier = if (session == null) Modifier.secondaryClickBack(back).desktopShortcuts(state, back)
                        .cancelGridTabEntryOnInput(gridTabs).recoverDesktopFocus(state, navigation) else Modifier,
                    chrome = { layer, foreground, content ->
                        // Keep each viewport's measured inset while its toolbar belongs to the new screen.
                        var toolbarHeight by remember { mutableStateOf(primaryBarHeight) }
                        val density = LocalDensity.current
                        ShelfOverlay(header = {
                            if (foreground) {
                                Box(Modifier.onSizeChanged { toolbarHeight = with(density) { it.height.toDp() } }) {
                                    WindowToolbar(state, frame, navigation, pager, toolbarHeight, sectionHeader, back)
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
                    details = { layer, active ->
                        val view = layer.state
                        val details = view.details
                        if (details != null) {
                            val revision = state.sessionRevision
                            fun current() = active && state.sessionRevision == revision && state.details === details &&
                                state.visibleTitle == details.info.id && state.player.session == null && !state.hasBlockingDialog
                            DesktopDetailsScreen(
                                details, view.history,
                                { video, from -> if (current()) state.play(video, from) },
                                onReset = { if (current()) state.resetTitleProgress(details.info.id) },
                                backFocus = navigation.back,
                                onRelated = { if (current()) state.open(it) },
                                onSite = openSite@{ link ->
                                    if (!current()) return@openSite
                                    runCatching {
                                        val url = URI(link)
                                        require(url.scheme == "https" && url.host != null && url.userInfo == null)
                                        Desktop.getDesktop().browse(url)
                                    }.onFailure { state.message = desktopText(language, R.string.window_open_failed) }
                                },
                                onComments = { if (current()) state.panel = DesktopPanel.Comments },
                                onMaterialPage = { if (current()) state.openTitleMaterial(it) },
                                downloads = state.downloads,
                                onDownload = { plan, videos ->
                                    if (current()) {
                                        val count = state.downloads.enqueuePlan(plan, videos).value.total
                                        state.message = when (count) {
                                            0 -> desktopText(language, R.string.download_none_queued)
                                            1 -> desktopText(language, R.string.download_one_queued)
                                            else -> desktopText(language, R.string.download_batch_queued, count)
                                        }
                                    }
                                },
                                api = state.catalog.api,
                                token = state.token,
                                accountEdits = edits,
                                onLibraryChanged = { state.libraryChanged(revision) },
                                onRatingChanged = { rating, average ->
                                    state.ratingChanged(revision, details.info.id, rating, average)
                                },
                                heroFilters = if (details.offlineMode) null else remember(state, details, revision, active) {
                                    titleCatalogFilters { filters ->
                                        if (current()) state.openTitleCatalog(details.info.id, filters)
                                    }
                                },
                                viewerId = state.profile?.id,
                                preferences = state.preferences,
                                commentsOpen = view.panel == DesktopPanel.Comments,
                                scroll = view.scroll,
                                frame = frame,
                            )
                        } else Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            if (view.loading) LoadingIndicator()
                            else {
                                Column(horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.spacedBy(YummySpacing.md)) {
                                    Retry(view.error) { if (active && state.detailsScroll === view.scroll) state.reload() }
                                    DialogActionButton(uiText(R.string.ui_back), {
                                        if (active && state.detailsScroll === view.scroll) back()
                                    })
                                }
                            }
                        }
                    },
                    catalog = catalog@{ layer, entry, active ->
                        if (layer.state.grid !== state.grid || layer.state.page !== entry ||
                            state.currentPage !== entry || state.player.session != null) return@catalog
                        val account = state.mainAccount
                        val page = state.mainPage
                        fun current() = active && state.currentPage === entry && layer.state.grid === state.grid &&
                            state.player.session == null && !state.hasBlockingDialog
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
                            library = { DesktopLibraryHost(state, navigation, layer.state) },
                            subscriptions = { accountContent() },
                            userCollections = { accountContent() },
                            collection = { accountContent() },
                            collections = { accountContent() },
                            userTitles = accountContent,
                            feed = { DesktopPersonalFeed(state, navigation) },
                            selection = { action ->
                                val shelf = state.selection?.takeIf { it.target == action }
                                if (shelf != null) BoxWithConstraints(Modifier.fillMaxSize().focusRequester(navigation.content)) {
                                    ClientSiteCatalog(
                                        shelf, maxWidth, layer.state.grid, active = active,
                                        request = { if (current() && state.selection === shelf) state.loadShelf(it) },
                                        open = { if (current() && state.selection === shelf) state.open(it) },
                                    )
                                }
                            },
                            recommendations = {
                                val session = state.recommendations
                                if (session != null) BoxWithConstraints(Modifier.fillMaxSize().focusRequester(navigation.content)) {
                                    RecommendationsScreen(
                                        session, maxWidth,
                                        load = { source, preview ->
                                            state.catalog.recommendations(state.token, source, preview)
                                        },
                                        onOpenAnime = { if (current() && state.recommendations === session) state.open(it) },
                                    )
                                }
                            },
                        )
                    },
                    home = home@{ layer, active ->
                        val view = layer.state
                        if (view.page?.owner != layer.key.ownerId()) return@home
                        val live = view.grid === state.grid && view.page === state.currentPage
                        if (!live && (active || view.page?.primarySection == null)) return@home
                        if (live) {
                            val pageFor = rememberHomePages(pager, view)
                            ClientHomePager(pager) { section, _, enabled, _ ->
                                val page = pageFor(section)
                                if (page == null) {
                                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { LoadingIndicator() }
                                } else {
                                    DesktopHomePage(state, page, enabled, pager::step)
                                }
                            }
                        } else {
                            DesktopHomePage(state, view, false) { false }
                        }
                    },
                    notice = {
                        val message = state.message
                        if (message != null) {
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
                    },
                    panels = {
                        if (!state.initializing) CompositionLocalProvider(LocalSectionWindow provides frame) {
                            DesktopPanels(state, frame)
                        }
                    },
                    update = {
                        state.updates.prompt?.let { offer ->
                            DesktopUpdateDialog(state.updates, frame.close, state.updates::dismissPrompt, offer)
                        }
                    },
                    playbackPrompts = {
                        if (state.panel != null) return@ClientRoot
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
                    },
                )
            }
        }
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
private fun WindowToolbar(
    state: DesktopState, frame: DesktopFrame, navigation: DesktopNavigation,
    pager: BrowsePagerBinding, toolbarHeight: Dp, sectionHeader: DesktopSectionHeader, back: () -> Unit,
) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val sections = state.sections
        val width = maxWidth
        val page = state.mainPage
        val listPage = state.onListPage
        val title = sectionHeader.title ?: page?.mainTitle(state.profile?.id, LocalUiLanguage.current) ?: when {
            state.list == CatalogTarget.Library -> uiText(R.string.ui_library)
            state.list == CatalogTarget.Latest -> uiText(R.string.personal_feed_latest)
            else -> state.list.menu?.let { uiText(it.labelResource()) } ?: state.section.sectionTitle()
        }
        val showTabs = !state.initializing && state.visibleTitle == null
        val shelf = ClientShelf(
            page = state.shelfPage, sections = sections, targets = navigation.tabs,
            downloadCount = state.downloads.activeCount,
            select = { if (listPage) state.select(it) else pager.onSectionSelected(it) },
            enter = { navigation.enter(state) },
            profile = state.profile, menu = { state.panel = DesktopPanel.Shortcuts },
            settings = { state.panel = DesktopPanel.Settings }, account = { state.panel = DesktopPanel.Profile },
            settingsFocus = navigation.settings,
            search = { state.panel = DesktopPanel.Search }, filters = { state.openFilters() },
            clear = { state.applySearch("") }, refresh = state::refreshHistoryNow, refreshing = state.historyLoading,
            back = back.takeIf { !state.initializing && (listPage || !showTabs) }, backFocus = navigation.back,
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
        val grid = adaptiveGrid(maxWidth)
        val section = view.browse.section
        val historyTab = section == BrowseSection.History
        val loading = if (historyTab) state.historyLoading || state.historyFiltering else view.loading
        val failure = if (historyTab) state.historyFilterError ?: state.historyError else view.error
        val short = maxWidth > maxHeight && maxHeight + primaryBarHeight < 420.dp
        val catalog = section == BrowseSection.Catalog && view.target == CatalogTarget.All
        val page = if (adjacentTab == null) state.sections.indexOf(section)
            else state.library.settings.order.indexOf(state.library.section)
        val onGridEdge: (Int) -> Boolean = adjacentTab ?: homeStep
        val libraryTab = if (view.target == CatalogTarget.Library) navigation.libraryTabs.getValue(state.library.section) else null
        val history = remember(state.history) { state.history.associate { it.anime.id to it.asProgress() } }
        val gridItems = view.rows.animes
        val policy = LocalWatchedPolicy.current
        val visibility = state.preferences.resumeVisibility
        val viewer = LocalViewerId.current
        val hidden by remember(visibility, viewer) { visibility.observe(viewer) }
            .collectAsState(initial = remember(visibility, viewer) { visibility.read(viewer) })
        val resume = remember(state.history, state.viewerMarks, policy, hidden) {
            val titles = state.history.associateBy { it.anime.id }
            val candidate = history.values.latestResumeCandidate(state.viewerMarks, policy, { titles[it]?.anime }, hidden)
            candidate?.let { titles[it.animeId] }
        }
        val showResume = catalog && resume != null &&
            state.preferences.current.showResumeBanner(view.browse.catalog.query.isNotBlank())
        val results = BrowseResults(view.browse, hasHistory = history.isNotEmpty())
        val searching = (catalog || historyTab) && results.searching
        val paging = view.rows.paging.displayPaging(loading, failure)
        val status = BrowseResultStatus(paging.isLoadingMore, paging.error)
        val currentGrid = view.grid
        fun current() = active && currentGrid === state.grid && view.page === state.currentPage &&
            state.selected == null && state.player.session == null && !state.hasBlockingDialog
        val libraryViewport = state.libraryViewport
        val schedulePage = view.schedulePage
        val scheduleScope = schedulePage?.listing?.access?.selected ?: ScheduleScope.All
        CompositionLocalProvider(
            imageNetworkAccess(view.offlineLibrary),
            LocalHistoryProgress provides if (historyTab || libraryTab != null) history else emptyMap(),
        ) {
            val schedule = section == BrowseSection.Schedule
            val lead = when {
                schedulePage != null -> BrowseLead("schedule") {
                    DesktopScheduleToolbar(
                        state, schedulePage, navigation.schedule, navigation.tabs.getValue(BrowseSection.Schedule),
                        onGridEdge, ::current,
                    ) { current() && navigation.focusCard(state) }
                }
                showResume -> BrowseLead("resume") {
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
                else -> null
            }
            val leading = if (lead == null) 0 else 1
            val tab = if (adjacentTab == null) LocalGridTabPage.current else remember(navigation, page) {
                GridTabPage(navigation.gridTabs, page)
            }
            val emptyContent: @Composable () -> Unit = {
                val openCatalog = { state.select(BrowseSection.Catalog) }
                val empty = when {
                    schedule -> scheduleEmptyState(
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
                ClientBrowsePane(
                    status, empty, { if (current()) state.retry() },
                    if (lead == null) Modifier.padding(
                        top = BrowseGridTopContentPadding, bottom = BrowseFocusedCardBottomGap,
                    ) else Modifier,
                    tab = tab, active = active,
                    fallback = {
                        current() && (navigation.content.requestFocusSafely() ||
                            (libraryTab ?: navigation.toolbarEntry(state)).requestFocusSafely())
                    },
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
            if (gridItems.isEmpty() && lead == null) emptyContent()
            else ShelfScrollViewport(Modifier.fillMaxSize()) { insets ->
                val padding = insets.shelfGridPadding(grid.padding, bottom = BrowseFocusedCardBottomGap)
                val density = LocalDensity.current
                val selection = navigation.selectionFor(state)
                val focusController = browseGridFocusController(
                    currentGrid, navigation.cards, gridItems.size, grid.columns, leading,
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
                    onLoadMore = {
                        if (current() && gridItems === state.items && state.hasMore && state.error == null) state.load()
                    },
                    onRetry = { if (current()) state.retry() },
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
                                schedule -> navigation.schedule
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
    }
}

@Composable
private fun Retry(message: String?, onRetry: () -> Unit) {
    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(message ?: uiText(R.string.window_no_data), style = MaterialTheme.typography.bodyMedium)
        DialogActionButton(uiText(R.string.ui_retry), onRetry)
    }
}
