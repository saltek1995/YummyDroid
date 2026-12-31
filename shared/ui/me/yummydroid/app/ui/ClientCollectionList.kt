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
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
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
    val owner = browser.ownerId
    val animeId = browser.animeId
    // Do not compose another viewer's private feed or issue a request with the new credentials.
    if (browser.hasForeignCollections(viewer)) {
        SideEffect { browser.bindCollectionViewer(viewer) }
        return
    }
    val list = browser.collections
    val target = owner ?: viewer.takeIf { browser.mine }
    val feed = remember(list, list.revision, target, animeId) { list.feed ?: source.feed(target, animeId) }
    val error = uiText(R.string.collections_load_error)
    if (list.feed !== feed || feed.loading) LaunchedEffect(feed) { list.load(feed, error) }
    val label = uiText(if (animeId == null) R.string.community_collections else R.string.anime_collections)
    val title = when {
        owner == null -> label
        owner == viewer -> uiText(R.string.collections_mine)
        else -> listOf(label, list.feed?.rows?.firstOrNull()?.ownerName.orEmpty())
            .filter(String::isNotBlank).joinToString(" · ")
    }
    var creating by rememberCollectionEditState()
    var created by remember { mutableStateOf<Long?>(null) }
    val canCreate = viewer != null && (owner == null || viewer == owner)
    val create: (() -> Unit)? = if (!canCreate) null else ({
        val draft = newCollectionDraft(language, animeId)
        creating = CollectionEdit(if (adding == null) draft else draft.withEntry(adding))
    })
    val selected = list.selected
    if (adding != null) {
        ClientCollectionFrame(uiText(R.string.collection_pages_picker), onDismiss, dialog = true) {
            ClientCollectionPicker(list, adding.title, create)
        }
    } else if (selected == null) {
        val scopes = owner == null && viewer != null
        val toolbar = remember(browser) { FocusRequester() }
        val visible = list.searchField.visible
        val total = list.feed?.rows?.size
        val canFilter = total != 0 || visible
        val currentCreate by rememberUpdatedState(create)
        val tools = remember(list, scopes, canFilter, visible, total, canCreate) {
            if (scopes || (!canFilter && !canCreate)) null else {
                val search = ShelfPageAction(
                    list::toggleFilter, if (visible) Icons.Default.SearchOff else Icons.Default.Search,
                    if (visible) R.string.collections_clear_filter else R.string.collections_filter, toolbar,
                )
                val add = if (canCreate) ShelfPageAction(
                    { currentCreate?.invoke() }, Icons.Default.Add, R.string.collection_create,
                ) else null
                ShelfPageTools(
                    action = add ?: search, leading = search.takeIf { add != null && canFilter },
                    count = total?.takeIf { it > 0 && !visible },
                )
            }
        }
        ClientCollectionFrame(title, onDismiss, pageTools = tools) {
            ClientCollectionList(
                browser, label, create, toolbar,
                onScopeChange = if (scopes) ({ browser.showMine(checkNotNull(viewer), it) }) else null,
            )
        }
    }

    if (canCreate) creating?.let { edit ->
        CollectionEditor(source, CollectionPageEdit(
            edit = edit, animeId = animeId ?: adding?.id, save = { source.save(null, it) },
            dismiss = { creating = null },
            saved = { id ->
                creating = null
                created = id
                if (owner == null) browser.showMine(checkNotNull(viewer), true)
                browser.invalidateCollections()
                if (adding == null) browser.collections.searchField.close()
                browser.collections.open(id)
            },
        ))
    }
    if (selected != null) key(selected.id, viewer) {
        ClientCollectionDetail(
            selected, source,
            initialTitle = list.feed?.rows?.firstOrNull { it.id == selected.id }?.title ?: title,
            onVoted = browser::voted, onChanged = browser::invalidateCollections,
            onOpenAnime = onOpenAnime, onOwner = onOwner,
            adding = if (adding != null) adding.takeIf { canCreate && selected.id != created }
                else animeId?.takeIf { it > 0 }?.let { CollectionEntry(it, "#$it") },
            inPicker = adding != null,
            onDismiss = {
                list.selected = null
                created = null
            },
        )
    }
}

private enum class CollectionFocus { Tab, Edge, Grid, Content }

@Composable
private fun ClientCollectionList(
    browser: ClientCollectionsState, label: String,
    create: (() -> Unit)?, toolbar: FocusRequester, onScopeChange: ((Boolean) -> Unit)?,
) = BoxWithConstraints(Modifier.fillMaxSize()) {
    val padding = shelfHorizontalPadding(maxWidth)
    val list = browser.collections
    val mine = browser.mine
    val search = list.searchField
    val searchField = remember { FocusRequester() }
    val motion = rememberTabMotion(if (mine) 1 else 0, if (onScopeChange == null) 1 else 2)
    val gridTabs = remember(browser) { GridTabFocus() }
    val gridTab = remember(browser, mine) { GridTabPage(gridTabs, if (mine) 1 else 0) }
    // Loading can complete before the first focus request. A new list enters through
    // its tab, while returning from a collection leaves focus to the saved card.
    var focus by remember {
        mutableStateOf(if (onScopeChange != null && list.lastOpened == null) CollectionFocus.Tab else CollectionFocus.Content)
    }
    // Toolbar arrows stay on the selected tab even if its request fails. At a grid edge
    // the retry button takes focus on failure, and its reverse arrow returns to the cards.
    val keepTabFocus = focus == CollectionFocus.Tab || (focus == CollectionFocus.Edge && list.feed?.failed != true)
    val canStep = onScopeChange != null && !search.visible
    fun stepTab(step: Int): Boolean {
        // The swipe detector survives a tab switch. Resolve the active list on release,
        // including its own search field, instead of closing over the first tab.
        val current = browser.collections
        val nextMine = step > 0
        if (onScopeChange == null || current.searchField.visible || browser.mine == nextMine) return false
        focus = when {
            gridTabs.hasPending -> CollectionFocus.Grid
            current.feed?.failed == true -> CollectionFocus.Content
            else -> CollectionFocus.Edge
        }
        onScopeChange(nextMine)
        return true
    }
    val previous = if (mine) browser.publicCollections else browser.personalCollections
    val matches = remember(list.feed?.rows, list.query) { list.feed?.rows.orEmpty().matchingCollections(list.query) }
    ShelfOverlay(
        modifier = Modifier.fillMaxSize().cancelGridTabEntryOnInput(gridTabs)
            .tabSwipe(motion = motion, enabled = canStep, onStep = ::stepTab),
        header = {
            Column(Modifier.padding(horizontal = padding)) {
                if (onScopeChange != null) CollectionBrowserControls(
                    modifier = Modifier, toolbar = toolbar, source = label,
                    forAnime = browser.animeId != null, mine = mine, motion = motion,
                    onScopeChange = { value ->
                        gridTabs.cancel()
                        focus = CollectionFocus.Tab
                        onScopeChange(value)
                    },
                    count = list.feed?.rows?.size?.takeIf { it > 0 && !search.visible },
                    focusScope = canStep && (keepTabFocus || (matches.isEmpty() && list.feed?.failed != true)),
                    canFilter = list.feed?.rows?.isNotEmpty() != false || search.visible,
                    filtering = search.visible,
                    toggleFilter = {
                        gridTabs.cancel()
                        focus = CollectionFocus.Content
                        list.toggleFilter()
                    },
                    onCreate = create,
                )
                if (search.visible) OutlinedTextField(
                    colors = shelfFieldColors(),
                    value = search.query, onValueChange = search::search,
                    label = { Text(uiText(R.string.collections_filter)) },
                    singleLine = true, shape = YummyRadii.actionShape,
                    modifier = Modifier.focusRequester(searchField).navigationEntryFocus(list.lastOpened == null)
                        .navigationFocusTarget(textInput = true).downToGridResults(matches.isNotEmpty())
                        .fillMaxWidth().padding(vertical = 4.dp),
                )
                if (search.visible) CollectionCount(list.feed, list.query, matches.size)
            }
        },
    ) {
        Box(Modifier.fillMaxSize().tabPage(motion)) {
            RetainedShelfPages(list, previous?.takeIf { it.feed?.rows?.isNotEmpty() == true }) { state, active ->
                val feed = state.feed
                val step = if (active && canStep) ::stepTab else null
                val edge = if (step == null) Modifier else Modifier.tabEdge(onStep = step)
                when {
                    feed == null -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { LoadingIndicator() }
                    feed.rows.isEmpty() -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        CollectionFooter(
                            feed, state.query, true, edge.padding(horizontal = padding), focus = active && !keepTabFocus,
                            forAnime = browser.animeId != null && state === browser.publicCollections,
                        )
                    }
                    else -> {
                        val rows = if (active) matches else remember(feed.rows, state.query) {
                            feed.rows.matchingCollections(state.query)
                        }
                        CollectionGrid(
                            state, feed, rows, active, step, gridTab.takeIf { active },
                            onExitUp = if (state.searchField.visible) searchField::requestFocusSafely else toolbar::requestFocusSafely,
                            focusGrid = active && focus == CollectionFocus.Content &&
                                (!state.searchField.visible || state.lastOpened != null),
                            onSelect = {
                                focus = CollectionFocus.Content
                                state.open(it)
                            },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun CollectionBrowserControls(
    modifier: Modifier,
    toolbar: FocusRequester,
    source: String,
    forAnime: Boolean,
    mine: Boolean,
    motion: TabMotion,
    onScopeChange: (Boolean) -> Unit,
    count: Int?,
    focusScope: Boolean,
    canFilter: Boolean,
    filtering: Boolean,
    toggleFilter: () -> Unit,
    onCreate: (() -> Unit)?,
) {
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
                fun Modifier.scopeTab(isMine: Boolean) = navigationEntryFocus(focusScope && mine == isMine)
                    .then(if (mine == isMine) Modifier.focusRequester(toolbar) else Modifier)
                    .tabEdge { delta ->
                        if (filtering || mine != isMine || (delta > 0) == isMine) return@tabEdge false
                        onScopeChange(!isMine)
                        true
                    }
                CatalogListTab(
                    text = if (showSource) source else uiText(R.string.ui_all),
                    selected = !mine,
                    onClick = { onScopeChange(false) },
                    modifier = Modifier.scopeTab(false).semantics { contentDescription = source },
                    motion = motion,
                    index = 0,
                )
                CatalogListTab(
                    text = if (compact) uiText(R.string.collections_mine_short) else own,
                    selected = mine,
                    onClick = { onScopeChange(true) },
                    modifier = Modifier.scopeTab(true).semantics { contentDescription = own },
                    motion = motion,
                    index = 1,
                )
            }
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
        if (empty && !feed.loading && !feed.failed) {
            val text = when {
                query.isNotBlank() -> R.string.collection_pages_no_match
                feed.nextOffset != null -> R.string.collection_pages_hidden
                forAnime -> R.string.anime_collections_empty
                else -> R.string.collections_empty
            }
            CommunityCaption(uiText(text))
        }
        if (feed.nextOffset != null) {
            val action = modifier.navigationEntryFocus(focus)
            if (feed.failed) Text(
                uiText(R.string.collections_load_error), Modifier.fillMaxWidth(),
                style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.error,
                textAlign = TextAlign.Center,
            )
            if (feed.loading || feed.failed || auto) {
                PagingGridFooter(feed.page.paging, feed::requestMore, action, loadOnComposition = active && auto)
            } else CenteredListAction(
                uiText(R.string.collections_load_more), feed::requestMore, action, enabled = active,
            )
        }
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
    ShelfGrid(list.scroll, Modifier.fillMaxSize()) { layout, posterWidth ->
        itemsIndexed(matches, key = { _, item -> item.id }) { index, item ->
            CatalogCollectionCard(
                item = item,
                count = list.countFor(item),
                posterWidthPx = posterWidth,
                modifier = Modifier.focusRequester(focus.requester(index))
                    .navigationKeyPolicy { event ->
                        if (!active || event.type != KeyEventType.KeyDown || event.isAltPressed || event.isCtrlPressed ||
                            event.isMetaPressed || event.isShiftPressed
                        ) return@navigationKeyPolicy false
                        val direction = when (event.key) {
                            Key.DirectionLeft -> if (rtl) VisualGridDirection.Right else VisualGridDirection.Left
                            Key.DirectionRight -> if (rtl) VisualGridDirection.Left else VisualGridDirection.Right
                            else -> event.key.toVisualGridDirectionOrNull() ?: return@navigationKeyPolicy false
                        }
                        val target = visualGridMoveTarget(index, matches.size, layout.columns, direction)
                        when {
                            target != null -> focus.move(target)
                            direction == VisualGridDirection.Up -> return@navigationKeyPolicy onExitUp()
                            direction == VisualGridDirection.Down -> when {
                                !paging.canLoadMore -> return@navigationKeyPolicy focus.exitDown()
                                manual || paging.error != null -> focus.move(matches.size)
                                !paging.isLoadingMore -> feed.requestMore()
                            }
                            else -> if (onStep != null) gridTab?.step(list.scroll, index, direction, onStep)
                        }
                        true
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
