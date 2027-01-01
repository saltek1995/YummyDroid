package me.yummydroid.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import me.yummydroid.app.R
import me.yummydroid.app.data.Anime
import me.yummydroid.app.data.ContentLanguage
import me.yummydroid.app.data.PlaybackProgress

internal enum class RecommendationFocus { Header, Grid, Retain }

internal class RecommendationSession(
    val recent: PlaybackProgress?,
    val siteGrid: LazyGridState = LazyGridState(),
    val similarGrid: LazyGridState = LazyGridState(),
    initiallySimilar: Boolean = false,
    startInHeader: Boolean = true,
) {
    private var pageLanguage: ContentLanguage? = null
    var pages = mutableStateMapOf<Long?, List<Anime>>()
        private set

    // A suspended loader keeps its own map even if the retained page changes language.
    fun pagesFor(language: ContentLanguage): MutableMap<Long?, List<Anime>> {
        if (pageLanguage != language) {
            pages = mutableStateMapOf()
            pageLanguage = language
        }
        return pages
    }

    var similar by mutableStateOf(initiallySimilar && recent != null)
    val source get() = recent?.animeId?.takeIf { similar }
    val grid get() = if (similar) similarGrid else siteGrid
    var target by mutableStateOf(if (startInHeader) RecommendationFocus.Header else RecommendationFocus.Retain)
    var focus by mutableStateOf<Long?>(null)
    var refresh by mutableStateOf(false)

    fun enter() {
        val empty = pages[source]?.isEmpty() == true
        target = if (recent != null || empty) RecommendationFocus.Header else RecommendationFocus.Grid
    }
}

private class RecommendationRequest(initiallyLoading: Boolean) {
    var preview by mutableStateOf<List<Anime>?>(null)
    var failed by mutableStateOf(false)
    var loading by mutableStateOf(initiallyLoading)
}

private class RecommendationPage(
    val session: RecommendationSession,
    val source: Long?,
    val pages: MutableMap<Long?, List<Anime>>,
    val request: RecommendationRequest,
) {
    private val results = pages[source] ?: request.preview
    val loaded = results != null
    val visible = results.orEmpty()
    val retry = request.failed && !loaded
    val showLoading get() = !loaded || (request.loading && visible.isEmpty())

    fun reload() {
        if (!request.loading) session.refresh = true
    }

    suspend fun fetch(load: suspend (Long?, (List<Anime>) -> Unit) -> List<Anime>) {
        if (!request.loading && !session.refresh) return
        request.failed = false
        request.loading = true
        try {
            pages[source] = load(source) { rows ->
                if (pages[source] == null) request.preview = rows
            }
            request.preview = null
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            request.failed = true
        } finally {
            request.loading = false
            if (session.pages === pages) session.refresh = false
        }
    }
}

@Composable
private fun rememberRecommendationPage(
    session: RecommendationSession,
    load: suspend (Long?, (List<Anime>) -> Unit) -> List<Anime>,
): RecommendationPage {
    val source = session.source
    val language = LocalContentLanguage.current
    val pages = session.pagesFor(language)
    // Only keep completed pages. A cancelled preview must not suppress the next request.
    val request = remember(session, source, language) { RecommendationRequest(pages[source] == null) }
    val page = RecommendationPage(session, source, pages, request)
    LaunchedEffect(session, source, language, session.refresh) { page.fetch(load) }
    LaunchedEffect(source, page.loaded, session.target) {
        if (session.target == RecommendationFocus.Grid && page.loaded) {
            session.focus = page.visible.getOrNull(session.grid.firstVisibleItemIndex)?.id ?: page.visible.firstOrNull()?.id
            session.target = RecommendationFocus.Retain
        }
    }
    return page
}

private class RecommendationNavigation(
    val page: RecommendationPage,
    val gridTab: GridTabPage,
    val refreshFocus: FocusRequester,
    val siteFocus: FocusRequester,
    val similarFocus: FocusRequester,
    private val rtl: Boolean,
) {
    val session = page.session
    val canStep = session.recent != null
    private val activeTab = if (session.similar) similarFocus else siteFocus
    private val header = buildList {
        if (canStep) {
            add(siteFocus)
            add(similarFocus)
        }
        if (!page.retry) add(refreshFocus)
    }

    // A row-edge move parks focus on the new tab only while its posters load.
    // Any subsequent header movement cancels the pending entry into the grid.
    private val focusHeader = session.target == RecommendationFocus.Header ||
        (session.target == RecommendationFocus.Grid && !page.loaded) || (gridTab.entry != null && page.visible.isEmpty())

    fun chooseSource(nextSimilar: Boolean) {
        gridTab.focus.cancel()
        session.target = RecommendationFocus.Header
        session.focus = null
        session.similar = nextSimilar
    }

    fun stepTab(step: Int): Boolean {
        val nextSimilar = step > 0
        if (!canStep || session.similar == nextSimilar) return false
        session.focus = null
        session.target = if (gridTab.focus.hasPending) RecommendationFocus.Retain else RecommendationFocus.Grid
        session.similar = nextSimilar
        return true
    }

    fun Modifier.headerControl(control: FocusRequester): Modifier =
        focusRequester(control)
            // Keep the grid's return target stable while its cells are acquiring focus.
            // Entering the header ends that visit, including a direct click on Refresh.
            .onFocusChanged { if (it.isFocused) session.focus = null }
            .navigationEntryFocus(
                control == (if (canStep) activeTab else refreshFocus) && focusHeader && !page.retry,
                page.source,
            )
            .navigationKeyPolicy { event ->
                if (event.type != KeyEventType.KeyDown) return@navigationKeyPolicy false
                when (event.key) {
                    Key.DirectionLeft, Key.DirectionRight -> moveAcross(control, event.key)
                    Key.DirectionDown -> enterGrid(control)
                    Key.DirectionUp -> {
                        session.target = RecommendationFocus.Retain
                        false
                    }
                    else -> false
                }
            }

    private fun sourceFor(control: FocusRequester?) = when (control) {
        siteFocus -> false
        similarFocus -> true
        else -> null
    }

    private fun moveAcross(control: FocusRequester, key: Key): Boolean {
        val delta = if ((key == Key.DirectionRight) xor rtl) 1 else -1
        val next = header.getOrNull(header.indexOf(control) + delta)
        val nextSource = sourceFor(next)
        if (nextSource != null && sourceFor(control) != null) chooseSource(nextSource)
        session.target = if (next?.requestFocusSafely() == false) RecommendationFocus.Header else RecommendationFocus.Retain
        return true
    }

    private fun enterGrid(control: FocusRequester): Boolean {
        if (page.retry) return false
        val source = sourceFor(control)
        if (source != null && source != session.similar) {
            session.similar = source
            session.target = RecommendationFocus.Grid
        } else if (!page.loaded || page.visible.isNotEmpty()) session.target = RecommendationFocus.Grid
        return true
    }
}

@Composable
internal fun RecommendationsScreen(
    session: RecommendationSession,
    pageWidth: Dp,
    load: suspend (Long?, (List<Anime>) -> Unit) -> List<Anime>,
    onOpenAnime: (Long) -> Unit,
) = with(session) {
    val motion = rememberTabMotion(index = if (similar) 1 else 0, count = if (recent != null) 2 else 1)
    val gridTabs = remember(session) { GridTabFocus() }
    val gridTab = remember(session, similar) { GridTabPage(gridTabs, if (similar) 1 else 0) }
    val page = rememberRecommendationPage(session, load)
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val inset = Modifier.fillMaxWidth().padding(horizontal = shelfHorizontalPadding(pageWidth))
        val compact = pageWidth < 620.dp * LocalDensity.current.fontScale.coerceAtLeast(1f)
        val gap = if (pageWidth < 380.dp) 4.dp else 8.dp
        val navigation = RecommendationNavigation(
            page, gridTab, remember { FocusRequester() }, remember { FocusRequester() }, remember { FocusRequester() },
            rtl = LocalLayoutDirection.current == LayoutDirection.Rtl,
        )
        val contextLabel = page.contextLabel()
        // Wrap the full reference. If it would consume the grid in a short
        // window, let the label scroll within half of the remaining space.
        val reference = if (similar) {
            val available = if (compact) maxHeight - ToolbarTarget else maxHeight
            Modifier.heightIn(max = (available / 2).coerceAtLeast(0.dp)).verticalScroll(rememberScrollState())
        } else Modifier
        ShelfOverlay(
            modifier = Modifier.fillMaxSize().cancelGridTabEntryOnInput(gridTabs)
                .tabSwipe(motion = motion, enabled = navigation.canStep, onStep = navigation::stepTab),
            header = {
                RecommendationHeader(navigation, motion, inset, gap, compact, contextLabel, reference)
            },
        ) {
            ShelfOverlay(
                modifier = Modifier.fillMaxSize().tabPage(motion),
                header = {
                    RecommendationStatus(page, compact, contextLabel, inset, reference)
                },
            ) {
                RecommendationPages(navigation, inset, onOpenAnime)
            }
        }
    }
}

@Composable
private fun RecommendationPage.contextLabel(): String {
    val recent = session.recent ?: return ""
    return when {
        session.similar -> uiText(R.string.home_recommendations_based_on, recent.animeTitle)
        loaded -> uiText(R.string.collection_size, visible.size)
        else -> ""
    }
}

@Composable
private fun RecommendationHeader(
    navigation: RecommendationNavigation, motion: TabMotion, modifier: Modifier,
    gap: Dp, compact: Boolean, contextLabel: String, reference: Modifier,
) {
    val page = navigation.page
    val similar = navigation.session.similar
    Row(
        modifier.heightIn(min = ToolbarTarget),
        horizontalArrangement = Arrangement.spacedBy(gap),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val site = uiText(R.string.home_recommendations_site)
        if (!navigation.canStep) {
            ShelfListContext(site, if (page.loaded) page.visible.size else null, Modifier.weight(1f))
        } else Row(
            Modifier.weight(1f),
            horizontalArrangement = Arrangement.spacedBy(gap),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // Cap narrow tabs without stretching their touch targets across a TV.
            val siteSlot = if (compact) Modifier.weight(1.25f, fill = false) else Modifier
            val similarSlot = if (compact) Modifier.weight(1f, fill = false) else Modifier
            CatalogListTab(
                site, !similar, { navigation.chooseSource(false) },
                with(navigation) { siteSlot.headerControl(siteFocus) },
                motion = motion,
                index = 0,
            )
            CatalogListTab(
                uiText(R.string.ui_similar), similar, { navigation.chooseSource(true) },
                with(navigation) { similarSlot.headerControl(similarFocus) },
                motion = motion,
                index = 1,
            )
            if (!compact) RecommendationContext(contextLabel, Modifier.weight(1f).then(reference))
        }
        if (!page.retry) CatalogListAction(
            Icons.Default.Refresh, uiText(if (page.request.failed) R.string.ui_retry else R.string.ui_refresh), page::reload,
            with(navigation) { Modifier.headerControl(refreshFocus) },
        )
    }
}

@Composable
private fun RecommendationStatus(
    page: RecommendationPage, compact: Boolean, contextLabel: String, modifier: Modifier, reference: Modifier,
) {
    Column {
        if (compact && page.session.recent != null) RecommendationContext(contextLabel, modifier.then(reference))
        if (page.loaded && page.request.failed) Text(
            uiText(R.string.home_recommendations_failed), modifier, color = MaterialTheme.colorScheme.error,
        )
    }
}

@Composable
private fun RecommendationPages(
    navigation: RecommendationNavigation, modifier: Modifier, onOpenAnime: (Long) -> Unit,
) {
    val session = navigation.session
    val page = navigation.page
    val other = if (session.similar) null else session.recent?.animeId
    val previous = (!session.similar).takeIf { session.recent != null && page.pages.containsKey(other) }
    RetainedShelfPages(session.similar, previous) { isSimilar, active ->
        val cards = if (active) page.visible else page.pages[other].orEmpty()
        RecommendationResults(navigation, modifier, isSimilar, active, cards, onOpenAnime)
    }
}

@Composable
private fun RecommendationResults(
    navigation: RecommendationNavigation, modifier: Modifier, isSimilar: Boolean, active: Boolean,
    cards: List<Anime>, onOpenAnime: (Long) -> Unit,
) {
    val page = navigation.page
    val session = navigation.session
    val fill = Modifier.fillMaxSize()
    when {
        active && page.retry -> BrowsePlaceholder(
            BrowsePlaceholderKind.Failure, uiText(R.string.home_recommendations_failed),
            uiText(R.string.ui_retry), page::reload, fill.tabEdge(onStep = navigation::stepTab),
            actionModifier = Modifier.navigationEntryFocus(session.recent == null || session.target != RecommendationFocus.Header),
        )
        active && page.showLoading ->
            Box(fill, contentAlignment = Alignment.Center) { LoadingIndicator() }
        cards.isEmpty() -> BrowsePlaceholderContent(
            BrowsePlaceholderKind.Catalog, uiText(R.string.home_recommendations_empty), fill,
        ) {}
        else -> RecommendationGrid(navigation, modifier, isSimilar, active, cards, onOpenAnime)
    }
}

@Composable
private fun RecommendationGrid(
    navigation: RecommendationNavigation, modifier: Modifier, isSimilar: Boolean, active: Boolean,
    cards: List<Anime>, onOpenAnime: (Long) -> Unit,
) {
    val page = navigation.page
    val session = navigation.session
    Box(Modifier.fillMaxSize()) {
        ShelfAnimeGrid(
            animes = cards,
            grid = if (isSimilar) session.similarGrid else session.siteGrid,
            modifier = Modifier.fillMaxSize(),
            onOpenAnime = { id ->
                session.target = RecommendationFocus.Retain
                session.focus = id
                onOpenAnime(id)
            },
            focusId = if (active) session.focus else null,
            onFocused = { if (active) session.target = RecommendationFocus.Retain },
            onExitUp = { navigation.refreshFocus.requestFocusSafely() },
            onStep = if (active) navigation::stepTab else null,
            gridTab = navigation.gridTab.takeIf { active },
        )
        if (active && page.request.loading && page.request.preview == null) LinearProgressIndicator(modifier)
    }
}

@Composable
private fun RecommendationContext(text: String, modifier: Modifier) {
    Text(
        text, modifier,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}
