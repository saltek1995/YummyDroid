package me.yummydroid.app.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import me.yummydroid.app.LibraryIndexUpdate
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import me.yummydroid.app.BrowseSection
import me.yummydroid.app.CatalogLoad
import me.yummydroid.app.LibraryPreferenceStorage
import me.yummydroid.app.LibrarySection
import me.yummydroid.app.LibraryPreferences
import me.yummydroid.app.LibrarySelection
import me.yummydroid.app.librarySectionCache
import me.yummydroid.app.LoadState
import me.yummydroid.app.R
import me.yummydroid.app.YummyDroidUiState
import me.yummydroid.app.blocksLibraryImport
import me.yummydroid.app.contentContext
import me.yummydroid.app.data.Anime
import me.yummydroid.app.data.BrowseFilters
import me.yummydroid.app.data.OfflineAccountAction
import me.yummydroid.app.data.RepositoryContent
import me.yummydroid.app.data.UserAnimeMark
import me.yummydroid.app.readOfflineLibrary
import me.yummydroid.app.readyListOrEmpty
import me.yummydroid.app.unfinishedHistory

@Composable
internal fun LibraryDialog(
    state: YummyDroidUiState,
    loadPage: (suspend (BrowseFilters, Int, Int) -> RepositoryContent<List<Anime>>)? = null,
    onOpenAnime: (Long) -> Unit,
    onDismiss: () -> Unit,
    onLibraryIndex: LibraryIndexUpdate? = null,
    onOpenCatalog: (() -> Unit)? = null,
    onLibraryMarkChanged: (Long, Long, UserAnimeMark) -> Unit = { _, _, _ -> },
    initialSection: LibrarySection? = null,
): Unit = key(state.auth.profile?.id) {
    val profile = state.auth.profile
    val context = LocalContext.current
    val storage = remember(context) { LibraryPreferenceStorage(context) }
    var settings by remember(storage) { mutableStateOf(storage.load(profile?.id)) }
    val order = remember(settings.order, state.forcedOfflineMode) { settings.sections(state.forcedOfflineMode) }
    var selected by rememberSaveable(initialSection) {
        mutableStateOf((initialSection ?: storage.initialSection(profile?.id, settings)).name)
    }
    val section = order.find { it.name == selected } ?: storage.initialSection(profile?.id, settings)
    var unfinishedOnly by rememberSaveable { mutableStateOf(state.historyFilters.unfinishedOnly) }
    val grids = rememberSaveableStateHolder()
    val gridTabs = remember(order) { GridTabFocus() }
    val tabs = remember { LibrarySection.entries.associateWith { FocusRequester() } }
    var gridFocus by rememberSaveable { mutableLongStateOf(0L) }
    var nextGridRequest by rememberSaveable { mutableLongStateOf(1L) }
    fun enterGrid() { gridFocus = nextGridRequest++ }
    val retainGrids = LocalClientInput.current.keepAdjacentPages
    val repository = LocalCommunity.current?.repository
    val onlineLoad = loadPage?.takeUnless { state.forcedOfflineMode || state.networkUnavailable }
    // A new viewer, sort or set of edits must not inherit another visit’s results.
    val pages = remember(
        state.contentContext(), onlineLoad == null, state.auth.loading, settings.sort, settings.reverse,
        state.cardAnimeMarks, state.accountEdits.pending,
    ) { LibraryTabPages(context = state.contentContext(), onIndex = onLibraryIndex) }
    val refreshes = remember { mutableStateMapOf<LibrarySection, Int>() }
    val refresh = refreshes[section] ?: 0
    fun reload() {
        refreshes[section] = refresh + 1
    }
    var fallback by remember(state.contentContext(), settings.gridKey(section), refresh, onlineLoad == null) {
        mutableStateOf(false)
    }
    val transferAvailable = profile != null && !state.auth.loading && repository != null && onlineLoad != null && !fallback
    val selection = LibrarySelection(settings, section)
    fun change(target: LibrarySection = section, preferences: LibraryPreferences = settings) {
        val change = selection.change(target, preferences, state.forcedOfflineMode) ?: return
        if (section != target || change.resetGrid) gridFocus = 0L
        if (change.saveSettings) storage.save(profile?.id, preferences)
        if (change.saveSection) storage.saveSection(profile?.id, target)
        selected = target.name
        settings = preferences
    }
    CatalogPage(title = uiText(UiStringKey.Library), onBack = onDismiss) { pageWidth ->
        val inset = Modifier.fillMaxWidth().padding(horizontal = shelfHorizontalPadding(pageWidth))
        val touch = browseUsesTouchInput()
        val gridRequest = if (touch) 0L else gridFocus
        LibraryScreen(
            modifier = inset.cancelGridTabEntryOnInput(gridTabs),
            settings = settings, section = section, order = order,
            tabs = tabs, focusTabs = gridRequest == 0L,
            unfinishedOnly = unfinishedOnly,
            onUnfinishedChange = { unfinishedOnly = it },
            transfer = if (transferAvailable) LibraryTransferAccess(state.contentContext(), pages) { dismiss ->
                LibraryTransferDialog(
                    repository = checkNotNull(repository),
                    profile = checkNotNull(profile),
                    importBlocked = state.accountEdits.blocksLibraryImport,
                    onMarkChanged = onLibraryMarkChanged,
                    onDismiss = dismiss,
                )
            } else null,
            onRefresh = ::reload,
            onSelect = { change(target = it) },
            onEnterGrid = ::enterGrid,
            onApply = { change(preferences = it) },
        ) { settled, step ->
            LibraryPageHost(
                section, pages, retainGrids && onlineLoad != null && !fallback && !state.auth.loading, settled,
            ) { pageSection, active ->
                val filterHistory = pageSection == LibrarySection.OfflineHistory && unfinishedOnly
                val gridKey = if (filterHistory) "${pageSection.name}:unfinished" else settings.gridKey(pageSection)
                grids.SaveableStateProvider(gridKey) {
                    LibraryGrid(
                        modifier = inset,
                        state = state,
                        selection = LibrarySelection(settings, pageSection),
                        active = active,
                        pages = pages,
                        storage = storage,
                        gridKey = gridKey,
                        filters = remember(pageSection, settings.sort, settings.reverse) { settings.filters(pageSection) },
                        refresh = refreshes[pageSection] ?: 0,
                        gridFocus = if (active) gridRequest else 0L,
                        gridTab = remember(gridTabs, pageSection) { GridTabPage(gridTabs, order.indexOf(pageSection)) },
                        loadPage = onlineLoad,
                        unfinishedOnly = filterHistory,
                        onOfflineFallback = {
                            // Connectivity may lag behind the repository's offline response.
                            pages.clear()
                            fallback = true
                        },
                        onRetry = ::reload,
                        onOpenCatalog = onOpenCatalog,
                        onExitUp = { tabs.getValue(section).requestFocusSafely() },
                        onExitHorizontal = { direction ->
                            step(if (direction == VisualGridDirection.Left) -1 else 1)
                        },
                        onOpenAnime = {
                            if (touch) gridFocus = 0L else enterGrid()
                            onOpenAnime(it)
                        },
                    )
                }
            }
        }
    }
}

// Keep up to three already-loaded grids beside the current one on TVs with enough
// memory. Only the selected grid is measured, placed, accessible or allowed to fetch.
// In particular, do not compose unvisited tabs just to prepare for a possible swipe.
@Composable
private fun LibraryPageHost(
    selected: LibrarySection,
    pages: LibraryTabPages,
    retain: Boolean,
    settled: Boolean,
    content: @Composable (LibrarySection, Boolean) -> Unit,
) {
    val recent = remember(pages, retain) { mutableListOf<LibrarySection>() }
    val cached = if (retain) pages.cachedSections else emptySet()
    val visible = remember(pages, selected, cached, retain) {
        retainedLibrarySections(selected, recent, cached)
    }
    SideEffect {
        if (retain) {
            pages.touch(selected)
            recent.clear()
            recent.addAll(visible)
        }
    }
    RetainedTabPages(visible, prefetchEnabled = settled, content = content)
}

// Keep the main four lists warm on TV, without composing other cached pages.
internal fun retainedLibrarySections(
    selected: LibrarySection,
    recent: List<LibrarySection>,
    cached: Set<LibrarySection>,
) = listOf(selected) + recent.filter { it != selected && it in cached }.take(3)

@Composable
private fun LibraryGrid(
    modifier: Modifier,
    state: YummyDroidUiState,
    pages: LibraryTabPages,
    selection: LibrarySelection,
    active: Boolean,
    storage: LibraryPreferenceStorage,
    gridKey: String,
    filters: BrowseFilters?,
    refresh: Int,
    gridFocus: Long,
    gridTab: GridTabPage,
    loadPage: (suspend (BrowseFilters, Int, Int) -> RepositoryContent<List<Anime>>)?,
    unfinishedOnly: Boolean,
    onOfflineFallback: () -> Unit,
    onOpenCatalog: (() -> Unit)?,
    onRetry: () -> Unit,
    onExitUp: () -> Boolean,
    onExitHorizontal: (VisualGridDirection) -> Boolean,
    onOpenAnime: (Long) -> Unit,
) {
    val section = selection.section
    val context = state.contentContext()
    val viewer = context.profileId
    val initial = remember(storage, viewer, gridKey) { storage.position(viewer, gridKey) }
    val grid = rememberLazyGridState(initial.first, initial.offset)
    val focus = rememberSaveable { mutableIntStateOf(initial.focused) }
    val viewport = remember(grid, initial) { LibraryGridViewport(initial, grid, focus) }
    val app = LocalContext.current.applicationContext
    val offlineMessage = uiText(R.string.ui_offline_mode_unavailable)
    val incompleteMessage = uiText(R.string.library_incomplete)
    val edits = state.accountEdits.pending
    val pending = filters != null && edits.any { it !is OfflineAccountAction.Rating }
    // A changed mark invalidates other tabs, without restarting this visit for every edit in a batch.
    val visit = remember(context, gridKey, loadPage == null, state.auth.loading) {
        LibraryVisit(context, selection, viewport, pages, edits)
    }
    val initialRefresh = remember(visit) { refresh }
    var request by remember(visit, refresh) {
        mutableStateOf<CatalogLoad?>(if (initialRefresh == refresh) CatalogLoad.Enter else CatalogLoad.Refresh)
    }
    suspend fun readOffline() = withContext(Dispatchers.IO) { state.readOfflineLibrary(app, section, filters) }
    LaunchedEffect(visit, active, refresh, request) {
        val action = request ?: return@LaunchedEffect
        if (!active || loadPage == null || filters == null || state.auth.loading) return@LaunchedEffect
        var consumed = false
        try {
            visit.load(
                action, loadPage, offlineMessage, incompleteMessage, ::readOffline,
                save = { next, marks ->
                    withContext(Dispatchers.IO) {
                        app.librarySectionCache().save(context, section, filters, next, marks ?: state.cardAnimeMarks)
                    }
                },
                refreshPages = pages,
                onResult = {
                    consumed = true
                    if (visit.saved != null) onOfflineFallback()
                },
            )
        } finally {
            // Deactivation during IO must not replay a consumed request on the next cursor.
            if (consumed) request = null
        }
    }
    LaunchedEffect(visit, active, edits, visit.busy) {
        if (!active || visit.busy || filters == null || loadPage == null) return@LaunchedEffect
        when (visit.editsChanged(edits)) {
            LibraryVisit.EditChange.Refresh -> onRetry()
            LibraryVisit.EditChange.Project -> visit.project(read = ::readOffline)
            LibraryVisit.EditChange.None -> Unit
        }
    }
    LaunchedEffect(
        visit, active, refresh, state.historyAnime, state.historyProgress, state.offlineEntries,
        state.cardAnimeMarks, state.cardAnimeMarksComplete, if (loadPage == null) edits else null, state.settings,
        state.details, state.featured, state.searchResults,
    ) {
        if (active && (loadPage == null || visit.saved != null)) visit.project(read = ::readOffline)
    }
    val saved = visit.saved
    val page = visit.page
    val offline = loadPage == null || saved != null
    val content = if (saved != null && unfinishedOnly) {
        remember(saved, state.settings.watchedPolicy) {
            LoadState.Ready(saved.items.unfinishedHistory(saved.progress, saved.marks, state.settings.watchedPolicy))
        }
    } else page.items
    val canPage = active && LocalUiControlEffectsEnabled.current
    val exitDown = LocalCatalogExitDown.current
    val paging = visit.paging(canPage && !offline)
    val refreshError = visit.refreshError
    val count = content.readyListOrEmpty().size
    // The tab and the grid share a focus channel. On a row-edge move only anchor
    // focus to the tab while there is no card or Retry button to receive it.
    UiControlEffect(
        section, gridFocus, operation = UiControlOperation.RestoreFocus,
        enabled = gridFocus > 0L && count == 0 && content !is LoadState.Error,
    ) {
        withFrameNanos { }
        onExitUp()
    }
    viewport.Track(
        items = content.readyListOrEmpty(),
        active = canPage && viewer != null,
        loading = !offline && visit.busy,
        failed = paging.error != null || refreshError != null,
        partial = if (offline) saved?.partial != false else page.incomplete || page.paging.canLoadMore,
        enteringFromEdge = gridTab.entry != null,
    ) { storage.savePosition(viewer, gridKey, it) }
    val warning = refreshError ?: if (!offline && page.incomplete) incompleteMessage else null
    ShelfOverlay(header = {
        if (offline || pending || warning != null) {
            Column(modifier) {
                if (offline) {
                    Text(
                        uiText(if (saved?.partial == false) R.string.library_offline_copy else R.string.library_offline_partial),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(vertical = 4.dp),
                    )
                }
                if (offline || pending) AccountEditNotice(offline = offline)
                if (!offline) warning?.let { InlineErrorMessage(it) }
            }
        }
    }) {
        CompositionLocalProvider(
            LocalBrowsePageActive provides active,
            LocalBrowseSelection provides viewport.selection,
            LocalGridTabPage provides gridTab,
            imageNetworkAccess(offline),
            LocalAnimeCardMarks provides (saved?.marks
                ?: state.cardAnimeMarks.takeIf { state.cardAnimeMarksComplete }
                ?: visit.marks ?: LocalAnimeCardMarks.current),
            LocalHistoryProgress provides (saved?.progress ?: state.historyProgress),
        ) {
            // Loading, empty and populated pages occupy the same space under the tab strip.
            AnimeGridSection(
                contentState = content,
                pagingState = paging,
                gridState = grid,
                focusFirstRequest = FocusFirstRequest(),
                focusCurrentRequestNonce = gridFocus,
                contentFocusEnabled = active && (content !is LoadState.Error || gridFocus > 0L),
                currentFocusedIndex = { viewport.focusedIndex },
                onFocusedIndexChange = { viewport.focusedIndex = it },
                backToTopSection = BrowseSection.History,
                empty = libraryEmptyState(section, offline, unfinishedOnly, onOpenCatalog),
                onRetry = onRetry,
                onLoadMore = { if (request == null && paging.canLoadMore) request = CatalogLoad.More },
                onExitUp = onExitUp,
                onExitDown = exitDown ?: { false },
                onExitHorizontalDirection = onExitHorizontal,
                onOpenAnime = onOpenAnime,
            )
        }
    }
}
