package me.yummydroid.app.ui

import android.content.Context
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableLongState
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.SaveableStateHolder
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
import me.yummydroid.app.LibraryGridPosition
import me.yummydroid.app.LibraryIndexUpdate
import me.yummydroid.app.LibraryPreferenceStorage
import me.yummydroid.app.LibraryPreferences
import me.yummydroid.app.LibrarySection
import me.yummydroid.app.LibrarySelection
import me.yummydroid.app.LoadState
import me.yummydroid.app.PagingUiState
import me.yummydroid.app.R
import me.yummydroid.app.YummyDroidUiState
import me.yummydroid.app.blocksLibraryImport
import me.yummydroid.app.contentContext
import me.yummydroid.app.data.Anime
import me.yummydroid.app.data.BrowseFilters
import me.yummydroid.app.data.OfflineAccountAction
import me.yummydroid.app.data.RepositoryContent
import me.yummydroid.app.data.UserAnimeMark
import me.yummydroid.app.data.YummyAnimeRepository
import me.yummydroid.app.librarySectionCache
import me.yummydroid.app.readOfflineLibrary
import me.yummydroid.app.readyListOrEmpty
import me.yummydroid.app.unfinishedHistory

private typealias LibraryPageLoader = suspend (BrowseFilters, Int, Int) -> RepositoryContent<List<Anime>>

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
    val tabs = rememberLibraryTabs(state, initialSection)
    val retainGrids = LocalClientInput.current.keepAdjacentPages
    val repository = LocalCommunity.current?.repository
    val source = rememberLibrarySource(state, tabs, loadPage, onLibraryIndex)
    val transfer = source.transfer(repository, onLibraryMarkChanged)
    CatalogPage(title = uiText(UiStringKey.Library), onBack = onDismiss) { pageWidth ->
        val inset = Modifier.fillMaxWidth().padding(horizontal = shelfHorizontalPadding(pageWidth))
        val touch = browseUsesTouchInput()
        val gridRequest = if (touch) 0L else tabs.gridFocus
        LibraryScreen(
            modifier = inset.cancelGridTabEntryOnInput(tabs.gridTabs),
            settings = tabs.settings, section = tabs.section, order = tabs.order,
            tabs = tabs.requesters, focusTabs = gridRequest == 0L,
            unfinishedOnly = tabs.unfinishedOnly,
            onUnfinishedChange = { tabs.unfinishedOnly = it },
            transfer = transfer,
            onRefresh = source::reload,
            onSelect = { tabs.change(target = it) },
            onEnterGrid = tabs::enterGrid,
            onApply = { tabs.change(preferences = it) },
        ) { settled, step ->
            LibraryPageHost(tabs.section, source.pages, retainGrids && source.online, settled) { pageSection, active ->
                tabs.GridPage(
                    inset, source, pageSection, active, gridRequest, step, onOpenCatalog,
                    onOpenAnime = {
                        if (touch) tabs.gridFocus = 0L else tabs.enterGrid()
                        onOpenAnime(it)
                    },
                )
            }
        }
    }
}

private class LibraryTabState(
    val storage: LibraryPreferenceStorage,
    val section: LibrarySection,
    val order: List<LibrarySection>,
    val grids: SaveableStateHolder,
    val gridTabs: GridTabFocus,
    val requesters: Map<LibrarySection, FocusRequester>,
    settings: MutableState<LibraryPreferences>,
    private val selected: MutableState<String>,
    unfinishedOnly: MutableState<Boolean>,
    gridFocus: MutableLongState,
    nextGridRequest: MutableLongState,
    private val viewer: Long?,
    private val offline: Boolean,
) {
    var settings by settings
        private set
    var unfinishedOnly by unfinishedOnly
    var gridFocus by gridFocus
    private var nextGridRequest by nextGridRequest
    private val selection = LibrarySelection(this.settings, section)

    fun enterGrid() { gridFocus = nextGridRequest++ }

    fun change(target: LibrarySection = section, preferences: LibraryPreferences = settings) {
        val change = selection.change(target, preferences, offline) ?: return
        if (section != target || change.resetGrid) gridFocus = 0L
        if (change.saveSettings) storage.save(viewer, preferences)
        if (change.saveSection) storage.saveSection(viewer, target)
        selected.value = target.name
        settings = preferences
    }
}

@Composable
private fun rememberLibraryTabs(state: YummyDroidUiState, initialSection: LibrarySection?): LibraryTabState {
    val viewer = state.auth.profile?.id
    val context = LocalContext.current
    val storage = remember(context) { LibraryPreferenceStorage(context) }
    val settings = remember(storage) { mutableStateOf(storage.load(viewer)) }
    val order = remember(settings.value.order, state.forcedOfflineMode) { settings.value.sections(state.forcedOfflineMode) }
    val selected = rememberSaveable(initialSection) {
        mutableStateOf((initialSection ?: storage.initialSection(viewer, settings.value)).name)
    }
    val section = order.find { it.name == selected.value } ?: storage.initialSection(viewer, settings.value)
    val unfinishedOnly = rememberSaveable { mutableStateOf(state.historyFilters.unfinishedOnly) }
    val grids = rememberSaveableStateHolder()
    val gridTabs = remember(order) { GridTabFocus() }
    val requesters = remember { LibrarySection.entries.associateWith { FocusRequester() } }
    val gridFocus = rememberSaveable { mutableLongStateOf(0L) }
    val nextGridRequest = rememberSaveable { mutableLongStateOf(1L) }
    return LibraryTabState(
        storage, section, order, grids, gridTabs, requesters,
        settings, selected, unfinishedOnly, gridFocus, nextGridRequest, viewer, state.forcedOfflineMode,
    )
}

private class LibrarySource(
    val state: YummyDroidUiState,
    val pages: LibraryTabPages,
    val loadPage: LibraryPageLoader?,
    val refreshes: MutableMap<LibrarySection, Int>,
    private val section: LibrarySection,
    private val refresh: Int,
    private val fallback: MutableState<Boolean>,
) {
    val online get() = loadPage != null && !fallback.value && !state.auth.loading

    fun reload() {
        refreshes[section] = refresh + 1
    }

    fun useOfflineCopy() {
        // Connectivity may lag behind the repository's offline response.
        pages.clear()
        fallback.value = true
    }

    fun transfer(
        repository: YummyAnimeRepository?,
        onMarkChanged: (Long, Long, UserAnimeMark) -> Unit,
    ): LibraryTransferAccess? {
        val profile = state.auth.profile ?: return null
        if (!online || repository == null) return null
        return LibraryTransferAccess(state.contentContext(), pages) { dismiss ->
            LibraryTransferDialog(
                repository = repository,
                profile = profile,
                importBlocked = state.accountEdits.blocksLibraryImport,
                onMarkChanged = onMarkChanged,
                onDismiss = dismiss,
            )
        }
    }
}

@Composable
private fun rememberLibrarySource(
    state: YummyDroidUiState,
    tabs: LibraryTabState,
    loadPage: LibraryPageLoader?,
    onLibraryIndex: LibraryIndexUpdate?,
): LibrarySource {
    val onlineLoad = loadPage?.takeUnless { state.forcedOfflineMode || state.networkUnavailable }
    val settings = tabs.settings
    val section = tabs.section
    // A new viewer, sort or set of edits must not inherit another visit’s results.
    val pages = remember(
        state.contentContext(), onlineLoad == null, state.auth.loading, settings.sort, settings.reverse,
        state.cardAnimeMarks, state.accountEdits.pending,
    ) { LibraryTabPages(context = state.contentContext(), onIndex = onLibraryIndex) }
    val refreshes = remember { mutableStateMapOf<LibrarySection, Int>() }
    val refresh = refreshes[section] ?: 0
    val fallback = remember(state.contentContext(), settings.gridKey(section), refresh, onlineLoad == null) {
        mutableStateOf(false)
    }
    return LibrarySource(state, pages, onlineLoad, refreshes, section, refresh, fallback)
}

@Composable
private fun LibraryTabState.GridPage(
    modifier: Modifier,
    source: LibrarySource,
    pageSection: LibrarySection,
    active: Boolean,
    gridRequest: Long,
    step: (Int) -> Boolean,
    onOpenCatalog: (() -> Unit)?,
    onOpenAnime: (Long) -> Unit,
) {
    val filterHistory = pageSection == LibrarySection.OfflineHistory && unfinishedOnly
    val gridKey = if (filterHistory) "${pageSection.name}:unfinished" else settings.gridKey(pageSection)
    grids.SaveableStateProvider(gridKey) {
        LibraryGrid(
            modifier = modifier,
            source = source,
            selection = LibrarySelection(settings, pageSection),
            active = active,
            storage = storage,
            gridKey = gridKey,
            filters = remember(pageSection, settings.sort, settings.reverse) { settings.filters(pageSection) },
            refresh = source.refreshes[pageSection] ?: 0,
            gridFocus = if (active) gridRequest else 0L,
            gridTab = remember(gridTabs, pageSection) { GridTabPage(gridTabs, order.indexOf(pageSection)) },
            unfinishedOnly = filterHistory,
            onOpenCatalog = onOpenCatalog,
            onExitUp = { requesters.getValue(section).requestFocusSafely() },
            onExitHorizontal = { direction -> step(if (direction == VisualGridDirection.Left) -1 else 1) },
            onOpenAnime = onOpenAnime,
        )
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
    source: LibrarySource,
    selection: LibrarySelection,
    active: Boolean,
    storage: LibraryPreferenceStorage,
    gridKey: String,
    filters: BrowseFilters?,
    refresh: Int,
    gridFocus: Long,
    gridTab: GridTabPage,
    unfinishedOnly: Boolean,
    onOpenCatalog: (() -> Unit)?,
    onExitUp: () -> Boolean,
    onExitHorizontal: (VisualGridDirection) -> Boolean,
    onOpenAnime: (Long) -> Unit,
) {
    val state = source.state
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
    // A changed mark invalidates other tabs, without restarting this visit for every edit in a batch.
    val visit = remember(context, gridKey, source.loadPage == null, state.auth.loading) {
        LibraryVisit(context, selection, viewport, source.pages, edits)
    }
    val initialRefresh = remember(visit) { refresh }
    val request = remember(visit, refresh) {
        mutableStateOf<CatalogLoad?>(if (initialRefresh == refresh) CatalogLoad.Enter else CatalogLoad.Refresh)
    }
    val data = LibraryGridData(source, visit, app, filters, refresh, active, request)
    data.LoadPageEffect(offlineMessage, incompleteMessage)
    data.EditsEffect()
    data.OfflineLibraryEffect()
    val content = data.gridItems(unfinishedOnly)
    val canPage = active && LocalUiControlEffectsEnabled.current
    val paging = visit.paging(canPage && !data.offline)
    data.TrackViewport(viewport, content, paging, gridFocus, gridTab, canPage, onExitUp) {
        storage.savePosition(viewer, gridKey, it)
    }
    data.GridContent(
        modifier, viewport, content, paging, gridFocus, gridTab, unfinishedOnly, incompleteMessage,
        onOpenCatalog, onExitUp, onExitHorizontal, onOpenAnime,
    )
}

private class LibraryGridData(
    val source: LibrarySource,
    val visit: LibraryVisit,
    val app: Context,
    val filters: BrowseFilters?,
    val refresh: Int,
    val active: Boolean,
    request: MutableState<CatalogLoad?>,
) {
    val state = source.state
    val section = visit.selection.section
    val loadPage = source.loadPage
    val saved = visit.saved
    val page = visit.page
    val offline = loadPage == null || saved != null
    val showEditNotice = offline || (filters != null && state.accountEdits.pending.any { it !is OfflineAccountAction.Rating })
    val partial = if (offline) saved?.partial != false else page.incomplete || page.paging.canLoadMore
    var request by request

    suspend fun readOffline() = withContext(Dispatchers.IO) { state.readOfflineLibrary(app, section, filters) }
}

@Composable
private fun LibraryGridData.LoadPageEffect(offlineMessage: String, incompleteMessage: String) {
    LaunchedEffect(visit, active, refresh, request) {
        val action = request ?: return@LaunchedEffect
        if (!active || state.auth.loading) return@LaunchedEffect
        if (loadPage == null || filters == null) return@LaunchedEffect
        var consumed = false
        try {
            visit.load(
                action, loadPage, offlineMessage, incompleteMessage, this@LoadPageEffect::readOffline,
                save = { next, marks ->
                    withContext(Dispatchers.IO) {
                        app.librarySectionCache().save(visit.context, section, filters, next, marks ?: state.cardAnimeMarks)
                    }
                },
                refreshPages = source.pages,
                onResult = {
                    consumed = true
                    if (visit.saved != null) source.useOfflineCopy()
                },
            )
        } finally {
            // Deactivation during IO must not replay a consumed request on the next cursor.
            if (consumed) request = null
        }
    }
}

@Composable
private fun LibraryGridData.EditsEffect() {
    val edits = state.accountEdits.pending
    LaunchedEffect(visit, active, edits, visit.busy) {
        if (!active || visit.busy) return@LaunchedEffect
        if (filters == null || loadPage == null) return@LaunchedEffect
        when (visit.editsChanged(edits)) {
            LibraryVisit.EditChange.Refresh -> source.reload()
            LibraryVisit.EditChange.Project -> visit.project(read = this@EditsEffect::readOffline)
            LibraryVisit.EditChange.None -> Unit
        }
    }
}

@Composable
private fun LibraryGridData.OfflineLibraryEffect() {
    val edits = state.accountEdits.pending
    LaunchedEffect(
        visit, active, refresh, state.historyAnime, state.historyProgress, state.offlineEntries,
        state.cardAnimeMarks, state.cardAnimeMarksComplete, if (loadPage == null) edits else null, state.settings,
        state.details, state.featured, state.searchResults,
    ) {
        if (active && (loadPage == null || visit.saved != null)) visit.project(read = this@OfflineLibraryEffect::readOffline)
    }
}

@Composable
private fun LibraryGridData.gridItems(unfinishedOnly: Boolean): LoadState<List<Anime>> =
    if (saved != null && unfinishedOnly) {
        remember(saved, state.settings.watchedPolicy) {
            LoadState.Ready(saved.items.unfinishedHistory(saved.progress, saved.marks, state.settings.watchedPolicy))
        }
    } else page.items

@Composable
private fun LibraryGridData.TrackViewport(
    viewport: LibraryGridViewport,
    content: LoadState<List<Anime>>,
    paging: PagingUiState,
    gridFocus: Long,
    gridTab: GridTabPage,
    canPage: Boolean,
    onExitUp: () -> Boolean,
    savePosition: (LibraryGridPosition) -> Unit,
) {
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
        active = canPage && visit.context.profileId != null,
        loading = !offline && visit.busy,
        failed = paging.error != null || refreshError != null,
        partial = partial,
        enteringFromEdge = gridTab.entry != null,
        save = savePosition,
    )
}

@Composable
private fun LibraryGridData.GridNotices(modifier: Modifier, warning: String?) {
    if (!showEditNotice && warning == null) return
    Column(modifier) {
        if (offline) {
            Text(
                uiText(if (saved?.partial == false) R.string.library_offline_copy else R.string.library_offline_partial),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(vertical = 4.dp),
            )
        }
        if (showEditNotice) AccountEditNotice(offline = offline)
        if (!offline) warning?.let { InlineErrorMessage(it) }
    }
}

@Composable
private fun LibraryGridData.GridContent(
    modifier: Modifier,
    viewport: LibraryGridViewport,
    content: LoadState<List<Anime>>,
    paging: PagingUiState,
    gridFocus: Long,
    gridTab: GridTabPage,
    unfinishedOnly: Boolean,
    incompleteMessage: String,
    onOpenCatalog: (() -> Unit)?,
    onExitUp: () -> Boolean,
    onExitHorizontal: (VisualGridDirection) -> Boolean,
    onOpenAnime: (Long) -> Unit,
) {
    val exitDown = LocalCatalogExitDown.current
    val warning = visit.refreshError ?: if (!offline && page.incomplete) incompleteMessage else null
    ShelfOverlay(header = { GridNotices(modifier, warning) }) {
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
                gridState = viewport.grid,
                focusFirstRequest = FocusFirstRequest(),
                focusCurrentRequestNonce = gridFocus,
                contentFocusEnabled = active && (content !is LoadState.Error || gridFocus > 0L),
                currentFocusedIndex = { viewport.focusedIndex },
                onFocusedIndexChange = { viewport.focusedIndex = it },
                backToTopSection = BrowseSection.History,
                empty = libraryEmptyState(section, offline, unfinishedOnly, onOpenCatalog),
                onRetry = source::reload,
                onLoadMore = { if (request == null && paging.canLoadMore) request = CatalogLoad.More },
                onExitUp = onExitUp,
                onExitDown = exitDown ?: { false },
                onExitHorizontalDirection = onExitHorizontal,
                onOpenAnime = onOpenAnime,
            )
        }
    }
}
