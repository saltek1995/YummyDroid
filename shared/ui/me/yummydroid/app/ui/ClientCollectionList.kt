package me.yummydroid.app.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.SearchOff
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.*
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import me.yummydroid.app.PagingUiState
import me.yummydroid.app.R
import me.yummydroid.app.data.AnimeCollectionSummary
import me.yummydroid.app.data.CollectionEntry
import me.yummydroid.app.ui.theme.YummyRadii

internal val CommunityDialogHeight = 360.dp

@Composable
internal fun ClientCollectionFrame(
    title: String, onBack: () -> Unit, dialog: Boolean = false, article: LazyGridState? = null,
    pageTools: ShelfPageTools? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    if (dialog) CompositionLocalProvider(LocalArticleScroll provides article) {
        ShelfDialog(
            title, onBack, modifier = Modifier.heightIn(max = CommunityDialogHeight),
            maxPanelWidth = if (article == null) 460.dp else DefaultShelfDialogWidth, content = content,
        )
    } else CollectionPageHost(title, onBack, pageTools, content)
}

@Composable
internal fun ClientCollections(
    browser: ClientCollectionsState,
    source: ClientCollectionSource,
    onOpenAnime: (Long) -> Unit,
    onDismiss: () -> Unit,
    onOwner: ((Long) -> Unit)? = null,
    adding: CollectionEntry? = null,
) {
    val language = LocalContentLanguage.current
    val viewer = source.viewer
    val animeId = browser.animeId
    // Do not compose another viewer's private feed or issue a request with the new credentials.
    if (browser.hasForeignCollections(viewer)) {
        SideEffect { browser.bindCollectionViewer(viewer) }
        return
    }
    val list = browser.collections
    LoadCollectionFeed(browser, list, source)
    val label = uiText(if (animeId == null) R.string.community_collections else R.string.anime_collections)
    val title = browser.collectionTitle(viewer, label)
    var creating by rememberCollectionEditState()
    var created by remember { mutableStateOf<Long?>(null) }
    val canCreate = browser.canCreate(viewer)
    val create: (() -> Unit)? = if (!canCreate) null else ({
        creating = CollectionEdit(newCollectionDraft(language, animeId, adding))
    })
    val selected = list.selected
    if (adding != null) {
        ClientCollectionFrame(uiText(R.string.collection_pages_picker), onDismiss, dialog = true) {
            ClientCollectionPicker(list, adding.title, create)
        }
    } else if (selected == null) {
        CollectionBrowserPage(browser, viewer, title, label, create, onDismiss)
    }
    if (canCreate) creating?.let { edit ->
        CollectionCreation(browser, source, edit, adding, dismiss = { creating = null }) { created = it }
    }
    if (selected != null) key(selected.id, viewer) {
        OpenCollection(browser, list, selected, source, title, adding, created, onOpenAnime, onOwner) {
            list.selected = null
            created = null
        }
    }
}

private fun ClientCollectionsState.canCreate(viewer: Long?) = viewer != null && (ownerId == null || viewer == ownerId)

@Composable
private fun ClientCollectionsState.collectionTitle(viewer: Long?, label: String) = when (ownerId) {
    null -> label
    viewer -> uiText(R.string.collections_mine)
    else -> listOf(label, collections.feed?.rows?.firstOrNull()?.ownerName.orEmpty())
        .filter(String::isNotBlank).joinToString(" · ")
}

@Composable
private fun OpenCollection(
    browser: ClientCollectionsState, list: ClientCollectionListState, selected: ClientSelectedCollection,
    source: ClientCollectionSource, title: String, adding: CollectionEntry?, created: Long?,
    onOpenAnime: (Long) -> Unit, onOwner: ((Long) -> Unit)?, onDismiss: () -> Unit,
) {
    val entry = if (adding != null) adding.takeIf { browser.canCreate(source.viewer) && selected.id != created }
        else browser.animeId?.takeIf { it > 0 }?.let { CollectionEntry(it, "#$it") }
    ClientCollectionDetail(
        selected, source,
        initialTitle = list.feed?.rows?.firstOrNull { it.id == selected.id }?.title ?: title,
        onVoted = browser::voted, onChanged = browser::invalidateCollections,
        onOpenAnime = onOpenAnime, onOwner = onOwner,
        adding = entry, inPicker = adding != null, onDismiss = onDismiss,
    )
}

@Composable
private fun LoadCollectionFeed(browser: ClientCollectionsState, list: ClientCollectionListState, source: ClientCollectionSource) {
    val animeId = browser.animeId
    val target = browser.ownerId ?: source.viewer.takeIf { browser.mine }
    val feed = remember(list, list.revision, target, animeId) { list.feed ?: source.feed(target, animeId) }
    val error = uiText(R.string.collections_load_error)
    if (list.feed !== feed || feed.loading) LaunchedEffect(feed) { list.load(feed, error) }
}

@Composable
private fun CollectionCreation(
    browser: ClientCollectionsState, source: ClientCollectionSource, edit: CollectionEdit,
    adding: CollectionEntry?, dismiss: () -> Unit, onCreated: (Long) -> Unit,
) {
    CollectionEditor(source, CollectionPageEdit(
        edit = edit, animeId = browser.animeId ?: adding?.id, save = { source.save(null, it) },
        dismiss = dismiss,
        saved = { id ->
            dismiss()
            onCreated(id)
            if (browser.ownerId == null) browser.showMine(checkNotNull(source.viewer), true)
            browser.invalidateCollections()
            if (adding == null) browser.collections.searchField.close()
            browser.collections.open(id)
        },
    ))
}

@Composable
private fun CollectionBrowserPage(
    browser: ClientCollectionsState, viewer: Long?, title: String, label: String,
    create: (() -> Unit)?, onDismiss: () -> Unit,
) {
    val scopes = browser.ownerId == null && viewer != null
    val toolbar = remember(browser) { FocusRequester() }
    val tools = rememberCollectionTools(browser.collections, scopes, toolbar, create)
    ClientCollectionFrame(title, onDismiss, pageTools = tools) {
        ClientCollectionList(
            browser, label, create, toolbar,
            onScopeChange = if (scopes) ({ browser.showMine(checkNotNull(viewer), it) }) else null,
        )
    }
}

@Composable
private fun rememberCollectionTools(
    list: ClientCollectionListState, scopes: Boolean, toolbar: FocusRequester, create: (() -> Unit)?,
): ShelfPageTools? {
    val canCreate = create != null
    val visible = list.searchField.visible
    val total = list.feed?.rows?.size
    val canFilter = list.canFilter
    val currentCreate by rememberUpdatedState(create)
    return remember(list, scopes, canFilter, visible, total, canCreate) {
        if (scopes || (!canFilter && !canCreate)) null else {
            val search = list.filterAction(visible, toolbar)
            val add = if (canCreate) ShelfPageAction(
                { currentCreate?.invoke() }, Icons.Default.Add, R.string.collection_create,
            ) else null
            ShelfPageTools(
                action = add ?: search, leading = search.takeIf { add != null && canFilter },
                count = total?.takeIf { it > 0 && !visible },
            )
        }
    }
}

private val ClientCollectionListState.canFilter get() = feed?.rows?.isNotEmpty() != false || searchField.visible

private fun ClientCollectionListState.filterAction(visible: Boolean, toolbar: FocusRequester) = ShelfPageAction(
    ::toggleFilter, if (visible) Icons.Default.SearchOff else Icons.Default.Search,
    if (visible) R.string.collections_clear_filter else R.string.collections_filter, toolbar,
)

private enum class CollectionFocus { Tab, Edge, Grid, Content }

private class CollectionListNavigation(
    val browser: ClientCollectionsState,
    val toolbar: FocusRequester,
    val searchField: FocusRequester,
    val gridTab: GridTabPage,
    val onScopeChange: ((Boolean) -> Unit)?,
    focusState: MutableState<CollectionFocus>,
) {
    val list = browser.collections
    var focus by focusState
    // Toolbar arrows stay on the selected tab even if its request fails. At a grid edge
    // the retry button takes focus on failure, and its reverse arrow returns to the cards.
    val keepTabFocus = focus == CollectionFocus.Tab || (focus == CollectionFocus.Edge && list.feed?.failed != true)
    val canStep = onScopeChange != null && !list.searchField.visible

    fun shouldFocusGrid(state: ClientCollectionListState, active: Boolean): Boolean =
        active && focus == CollectionFocus.Content && (!state.searchField.visible || state.lastOpened != null)

    fun exitTarget(state: ClientCollectionListState) = if (state.searchField.visible) searchField else toolbar

    fun stepTab(step: Int): Boolean {
        // The swipe detector survives a tab switch. Resolve the active list on release,
        // including its own search field, instead of closing over the first tab.
        val current = browser.collections
        val nextMine = step > 0
        if (onScopeChange == null || current.searchField.visible || browser.mine == nextMine) return false
        focus = when {
            gridTab.focus.hasPending -> CollectionFocus.Grid
            current.feed?.failed == true -> CollectionFocus.Content
            else -> CollectionFocus.Edge
        }
        onScopeChange(nextMine)
        return true
    }
}

@Composable
private fun ClientCollectionList(
    browser: ClientCollectionsState, label: String,
    create: (() -> Unit)?, toolbar: FocusRequester, onScopeChange: ((Boolean) -> Unit)?,
) = BoxWithConstraints(Modifier.fillMaxSize()) {
    val padding = shelfHorizontalPadding(maxWidth)
    val list = browser.collections
    val mine = browser.mine
    val searchField = remember { FocusRequester() }
    val motion = rememberTabMotion(if (mine) 1 else 0, if (onScopeChange == null) 1 else 2)
    val gridTabs = remember(browser) { GridTabFocus() }
    val gridTab = remember(browser, mine) { GridTabPage(gridTabs, if (mine) 1 else 0) }
    // Loading can complete before the first focus request. A new list enters through
    // its tab, while returning from a collection leaves focus to the saved card.
    val focus = remember {
        mutableStateOf(if (onScopeChange != null && list.lastOpened == null) CollectionFocus.Tab else CollectionFocus.Content)
    }
    val navigation = CollectionListNavigation(browser, toolbar, searchField, gridTab, onScopeChange, focus)
    val previous = if (mine) browser.publicCollections else browser.personalCollections
    val matches = remember(list.feed?.rows, list.query) { list.feed?.rows.orEmpty().matchingCollections(list.query) }
    ShelfOverlay(
        modifier = Modifier.fillMaxSize().cancelGridTabEntryOnInput(gridTabs)
            .tabSwipe(motion = motion, enabled = navigation.canStep, onStep = navigation::stepTab),
        header = {
            Column(Modifier.padding(horizontal = padding)) {
                CollectionListHeader(navigation, label, motion, matches.size, create)
            }
        },
    ) {
        Box(Modifier.fillMaxSize().tabPage(motion)) {
            RetainedShelfPages(list, previous?.takeIf { it.feed?.rows?.isNotEmpty() == true }) { state, active ->
                CollectionResults(state, active, navigation, matches, padding)
            }
        }
    }
}

@Composable
private fun CollectionListHeader(
    navigation: CollectionListNavigation, label: String, motion: TabMotion, matchCount: Int, create: (() -> Unit)?,
) {
    val list = navigation.list
    val search = list.searchField
    if (navigation.onScopeChange != null) CollectionBrowserControls(
        modifier = Modifier, navigation = navigation, source = label,
        forAnime = navigation.browser.animeId != null, motion = motion,
        onScopeChange = { value ->
            navigation.gridTab.focus.cancel()
            navigation.focus = CollectionFocus.Tab
            navigation.onScopeChange(value)
        },
        count = list.feed?.rows?.size?.takeIf { it > 0 && !search.visible },
        focusScope = navigation.canStep && (navigation.keepTabFocus || (matchCount == 0 && list.feed?.failed != true)),
        canFilter = list.canFilter,
        filtering = search.visible,
        toggleFilter = {
            navigation.gridTab.focus.cancel()
            navigation.focus = CollectionFocus.Content
            list.toggleFilter()
        },
        onCreate = create,
    )
    if (!search.visible) return
    OutlinedTextField(
        colors = shelfFieldColors(),
        value = search.query, onValueChange = search::search,
        label = { Text(uiText(R.string.collections_filter)) },
        singleLine = true, shape = YummyRadii.actionShape,
        modifier = Modifier.focusRequester(navigation.searchField).navigationEntryFocus(list.lastOpened == null)
            .navigationFocusTarget(textInput = true).downToGridResults(matchCount > 0)
            .fillMaxWidth().padding(vertical = 4.dp),
    )
    CollectionCount(list.feed, list.query, matchCount)
}

@Composable
private fun CollectionResults(
    state: ClientCollectionListState, active: Boolean, navigation: CollectionListNavigation,
    matches: List<AnimeCollectionSummary>, padding: Dp,
) {
    val feed = state.feed
    val step = if (active && navigation.canStep) navigation::stepTab else null
    val edge = if (step == null) Modifier else Modifier.tabEdge(onStep = step)
    when {
        feed == null -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { LoadingIndicator() }
        feed.rows.isEmpty() -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            CollectionFooter(
                feed, state.query, true, edge.padding(horizontal = padding), focus = active && !navigation.keepTabFocus,
                forAnime = navigation.browser.animeId != null && state === navigation.browser.publicCollections,
            )
        }
        else -> {
            val rows = if (active) matches else remember(feed.rows, state.query) {
                feed.rows.matchingCollections(state.query)
            }
            CollectionGrid(
                state, feed, rows, active, step, navigation.gridTab.takeIf { active },
                onExitUp = navigation.exitTarget(state)::requestFocusSafely,
                focusGrid = navigation.shouldFocusGrid(state, active),
                onSelect = {
                    navigation.focus = CollectionFocus.Content
                    state.open(it)
                },
            )
        }
    }
}

@Composable
private fun CollectionBrowserControls(
    modifier: Modifier,
    navigation: CollectionListNavigation,
    source: String,
    forAnime: Boolean,
    motion: TabMotion,
    onScopeChange: (Boolean) -> Unit,
    count: Int?,
    focusScope: Boolean,
    canFilter: Boolean,
    filtering: Boolean,
    toggleFilter: () -> Unit,
    onCreate: (() -> Unit)?,
) {
    val mine = navigation.browser.mine
    BoxWithConstraints(modifier.fillMaxWidth()) {
        val fontScale = LocalDensity.current.fontScale.coerceAtLeast(1f)
        val compact = maxWidth < 380.dp * fontScale
        val showSource = forAnime && maxWidth >= 560.dp * fontScale
        val gap = if (compact) 4.dp else 8.dp
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(gap),
        ) {
            Row(
                Modifier.weight(1f),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(gap),
            ) {
                val own = uiText(R.string.collections_mine)
                CatalogListTab(
                    text = if (showSource) source else uiText(R.string.ui_all),
                    selected = !mine,
                    onClick = { onScopeChange(false) },
                    modifier = Modifier.scopeTab(false, navigation, focusScope, onScopeChange).semantics { contentDescription = source },
                    motion = motion,
                    index = 0,
                )
                CatalogListTab(
                    text = if (compact) uiText(R.string.collections_mine_short) else own,
                    selected = mine,
                    onClick = { onScopeChange(true) },
                    modifier = Modifier.scopeTab(true, navigation, focusScope, onScopeChange).semantics { contentDescription = own },
                    motion = motion,
                    index = 1,
                )
            }
            CollectionToolbarActions(count, canFilter, filtering, toggleFilter, onCreate)
        }
    }
}

private fun Modifier.scopeTab(
    isMine: Boolean, navigation: CollectionListNavigation, focusScope: Boolean, onScopeChange: (Boolean) -> Unit,
): Modifier {
    val selected = navigation.browser.mine == isMine
    val filtering = navigation.list.searchField.visible
    return navigationEntryFocus(focusScope && selected)
        .then(if (selected) Modifier.focusRequester(navigation.toolbar) else Modifier)
        .tabEdge { delta ->
            if (filtering || !selected || (delta > 0) == isMine) return@tabEdge false
            onScopeChange(!isMine)
            true
        }
}

@Composable
private fun CollectionToolbarActions(
    count: Int?, canFilter: Boolean, filtering: Boolean, toggleFilter: () -> Unit, onCreate: (() -> Unit)?,
) {
    if (count != null) ShelfListCount(count)
    // Reserve the search slot while the other tab loads or has no results.
    Box(Modifier.size(48.dp)) {
        if (canFilter) CatalogListAction(
            if (filtering) Icons.Default.SearchOff else Icons.Default.Search,
            uiText(if (filtering) R.string.collections_clear_filter else R.string.collections_filter),
            toggleFilter,
        )
    }
    if (onCreate != null) {
        CatalogListAction(Icons.Default.Add, uiText(R.string.collection_create), onCreate)
    }
}

internal val collectionStatusModifier = Modifier.fillMaxWidth().heightIn(min = 144.dp)

@Composable
internal fun CollectionCount(
    feed: ClientCollectionFeed?, query: String, matches: Int, modifier: Modifier = Modifier,
) {
    if (feed != null && feed.rows.isNotEmpty()) Text(
        if (query.isBlank()) uiText(R.string.collection_pages_loaded, feed.rows.size)
        else uiText(R.string.collection_pages_matches, matches, feed.rows.size),
        modifier.semantics { liveRegion = LiveRegionMode.Polite },
        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
internal fun CollectionFooter(
    feed: ClientCollectionFeed, query: String, empty: Boolean, modifier: Modifier = Modifier,
    focus: Boolean = false, forAnime: Boolean = false, auto: Boolean = false, active: Boolean = true,
) {
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        if (empty && feed.ready) {
            CommunityCaption(uiText(feed.emptyMessage(query, forAnime)))
        }
        if (feed.nextOffset != null) {
            val action = modifier.navigationEntryFocus(focus)
            if (feed.failed) Text(
                uiText(R.string.collections_load_error), Modifier.fillMaxWidth(),
                style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.error,
                textAlign = TextAlign.Center,
            )
            if (!feed.ready || auto) {
                PagingGridFooter(feed.page.paging, feed::requestMore, action, loadOnComposition = active && auto)
            } else CenteredListAction(
                uiText(R.string.collections_load_more), feed::requestMore, action, enabled = active,
            )
        }
    }
}

private val ClientCollectionFeed.ready get() = !loading && !failed

private fun ClientCollectionFeed.emptyMessage(query: String, forAnime: Boolean) = when {
    query.isNotBlank() -> R.string.collection_pages_no_match
    nextOffset != null -> R.string.collection_pages_hidden
    forAnime -> R.string.anime_collections_empty
    else -> R.string.collections_empty
}

private class CollectionGridNavigation(
    val focus: ShelfGridFocus,
    val scroll: LazyGridState,
    val gridTab: GridTabPage?,
    val onStep: ((Int) -> Boolean)?,
    val onExitUp: () -> Boolean,
    val feed: ClientCollectionFeed,
    val paging: PagingUiState,
    val count: Int,
    val manual: Boolean,
) {
    fun handle(event: KeyEvent, index: Int, columns: Int, rtl: Boolean): Boolean {
        if (event.type != KeyEventType.KeyDown || !event.unmodified()) return false
        val direction = event.key.toVisualGridDirectionOrNull()?.logical(rtl) ?: return false
        val target = visualGridMoveTarget(index, count, columns, direction)
        when {
            target != null -> focus.move(target)
            direction == VisualGridDirection.Up -> return onExitUp()
            direction == VisualGridDirection.Down -> return moveDown()
            onStep != null -> gridTab?.step(scroll, index, direction, onStep)
        }
        return true
    }

    private fun moveDown(): Boolean {
        when {
            !paging.canLoadMore -> return focus.exitDown()
            manual || paging.error != null -> focus.move(count)
            !paging.isLoadingMore -> feed.requestMore()
        }
        return true
    }
}

@Composable
private fun CollectionGrid(
    list: ClientCollectionListState,
    feed: ClientCollectionFeed,
    matches: List<AnimeCollectionSummary>,
    active: Boolean,
    onStep: ((Int) -> Boolean)?,
    gridTab: GridTabPage?,
    onExitUp: () -> Boolean,
    focusGrid: Boolean,
    onSelect: (Long) -> Unit,
) {
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val paging = feed.page.paging
    val manual = list.query.isNotBlank()
    val footer = matches.isEmpty() || paging.canLoadMore
    val focus = rememberClientGridFocus(
        list.scroll, matches, list.lastOpened, gridTab, footer = footer,
        focusOnEntry = focusGrid, fallbackToVisible = true, id = { it.id },
    )
    val navigation = CollectionGridNavigation(focus, list.scroll, gridTab, onStep, onExitUp, feed, paging, matches.size, manual)
    ShelfGrid(list.scroll, Modifier.fillMaxSize()) { layout, posterWidth ->
        itemsIndexed(matches, key = { _, item -> item.id }) { index, item ->
            CatalogCollectionCard(
                item = item,
                count = list.countFor(item),
                posterWidthPx = posterWidth,
                modifier = Modifier.focusRequester(focus.requester(index))
                    .navigationKeyPolicy { event ->
                        active && navigation.handle(event, index, layout.columns, rtl)
                    }.then(LocalClientInput.current.bindTouchFocus(Modifier, true)),
                onClick = { if (active) onSelect(item.id) },
            )
        }
        if (footer) item(span = { GridItemSpan(maxLineSpan) }) {
            val entry = Modifier.focusRequester(focus.requester(matches.size)).navigationKeyPolicy { event ->
                event.type == KeyEventType.KeyDown && event.key == Key.DirectionDown && focus.exitDown()
            }
            CollectionFooter(
                feed, list.query, matches.isEmpty(), if (onStep == null) entry else entry.tabEdge(onStep = onStep),
                auto = !manual, active = active,
            )
        }
    }
}
