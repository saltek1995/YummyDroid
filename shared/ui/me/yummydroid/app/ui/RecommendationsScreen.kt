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
    val canStep = recent != null
    val source = session.source
    val language = LocalContentLanguage.current
    val pages = session.pagesFor(language)
    // Only keep completed pages. A cancelled preview must not suppress the next request.
    var preview by remember(session, source, language) { mutableStateOf<List<Anime>?>(null) }
    val results = pages[source] ?: preview
    var failed by remember(session, source, language) { mutableStateOf(false) }
    var loading by remember(session, source, language) { mutableStateOf(results == null) }
    val loaded = results != null
    val visible = results.orEmpty()
    LaunchedEffect(session, source, language, refresh) {
        if (!loading && !refresh) return@LaunchedEffect
        failed = false
        loading = true
        try {
            pages[source] = load(source) { rows ->
                if (pages[source] == null) preview = rows
            }
            preview = null
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            failed = true
        } finally {
            loading = false
            if (session.pages === pages) refresh = false
        }
    }
    fun reload() {
        if (!loading) refresh = true
    }
    LaunchedEffect(source, loaded, target) {
        if (target == RecommendationFocus.Grid && loaded) {
            focus = visible.getOrNull(grid.firstVisibleItemIndex)?.id ?: visible.firstOrNull()?.id
            target = RecommendationFocus.Retain
        }
    }
    fun chooseSource(nextSimilar: Boolean) {
        gridTabs.cancel()
        target = RecommendationFocus.Header
        focus = null
        similar = nextSimilar
    }
    fun stepTab(step: Int): Boolean {
        val nextSimilar = step > 0
        if (!canStep || similar == nextSimilar) return false
        focus = null
        target = if (gridTabs.hasPending) RecommendationFocus.Retain else RecommendationFocus.Grid
        similar = nextSimilar
        return true
    }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val inset = Modifier.fillMaxWidth().padding(horizontal = shelfHorizontalPadding(pageWidth))
        val compact = pageWidth < 620.dp * LocalDensity.current.fontScale.coerceAtLeast(1f)
        val gap = if (pageWidth < 380.dp) 4.dp else 8.dp
        val refreshFocus = remember { FocusRequester() }
        val siteFocus = remember { FocusRequester() }
        val similarFocus = remember { FocusRequester() }
        val retry = failed && results == null
        val activeTab = if (similar) similarFocus else siteFocus
        val header = buildList {
            if (recent != null) {
                add(siteFocus)
                add(similarFocus)
            }
            if (!retry) add(refreshFocus)
        }
        val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
        // A row-edge move parks focus on the new tab only while its posters load.
        // Any subsequent header movement cancels the pending entry into the grid.
        val focusHeader = target == RecommendationFocus.Header ||
            (target == RecommendationFocus.Grid && !loaded) || (gridTab.entry != null && visible.isEmpty())
        fun Modifier.headerControl(control: FocusRequester): Modifier =
            focusRequester(control)
                // Keep the grid's return target stable while its cells are acquiring focus.
                // Entering the header ends that visit, including a direct click on Refresh.
                .onFocusChanged { if (it.isFocused) focus = null }
                .navigationEntryFocus(
                    control == (if (recent == null) refreshFocus else activeTab) &&
                        focusHeader && !retry,
                    source,
                )
                .navigationKeyPolicy { event ->
                    if (event.type != KeyEventType.KeyDown) return@navigationKeyPolicy false
                    when (event.key) {
                        Key.DirectionLeft, Key.DirectionRight -> {
                            val delta = if ((event.key == Key.DirectionRight) xor rtl) 1 else -1
                            val next = header.getOrNull(header.indexOf(control) + delta)
                            if ((control == siteFocus && next == similarFocus) ||
                                (control == similarFocus && next == siteFocus)
                            ) chooseSource(next == similarFocus)
                            target = if (next?.requestFocusSafely() == false) RecommendationFocus.Header
                                else RecommendationFocus.Retain
                        }
                        Key.DirectionDown -> {
                            if (retry) return@navigationKeyPolicy false
                            if ((control == siteFocus && similar) || (control == similarFocus && !similar)) {
                                similar = control == similarFocus
                                target = RecommendationFocus.Grid
                            } else if (!loaded || visible.isNotEmpty()) target = RecommendationFocus.Grid
                        }
                        Key.DirectionUp -> {
                            target = RecommendationFocus.Retain
                            return@navigationKeyPolicy false
                        }
                        else -> return@navigationKeyPolicy false
                    }
                    true
                }
        val contextLabel = when {
            recent == null -> ""
            similar -> uiText(R.string.home_recommendations_based_on, recent.animeTitle)
            loaded -> uiText(R.string.collection_size, visible.size)
            else -> ""
        }
        // Wrap the full reference. If it would consume the grid in a short
        // window, let the label scroll within half of the remaining space.
        val reference = if (similar) {
            val available = if (compact) maxHeight - ToolbarTarget else maxHeight
            Modifier.heightIn(max = (available / 2).coerceAtLeast(0.dp)).verticalScroll(rememberScrollState())
        } else Modifier
        ShelfOverlay(
            modifier = Modifier.fillMaxSize().cancelGridTabEntryOnInput(gridTabs)
                .tabSwipe(motion = motion, enabled = canStep, onStep = ::stepTab),
            header = {
                Row(
                    inset.heightIn(min = ToolbarTarget),
                    horizontalArrangement = Arrangement.spacedBy(gap),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    val site = uiText(R.string.home_recommendations_site)
                    if (recent == null) {
                        ShelfListContext(site, if (loaded) visible.size else null, Modifier.weight(1f))
                    } else Row(
                        Modifier.weight(1f),
                        horizontalArrangement = Arrangement.spacedBy(gap),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        // Cap narrow tabs without stretching their touch targets across a TV.
                        val siteSlot = if (compact) Modifier.weight(1.25f, fill = false) else Modifier
                        val similarSlot = if (compact) Modifier.weight(1f, fill = false) else Modifier
                        CatalogListTab(
                            site, !similar, { chooseSource(false) },
                            siteSlot.headerControl(siteFocus),
                            motion = motion,
                            index = 0,
                        )
                        CatalogListTab(
                            uiText(R.string.ui_similar), similar, { chooseSource(true) },
                            similarSlot.headerControl(similarFocus),
                            motion = motion,
                            index = 1,
                        )
                        if (!compact) RecommendationContext(contextLabel, Modifier.weight(1f).then(reference))
                    }
                    if (!retry) CatalogListAction(
                        Icons.Default.Refresh, uiText(if (failed) R.string.ui_retry else R.string.ui_refresh), ::reload,
                        Modifier.headerControl(refreshFocus),
                    )
                }
            },
        ) {
            ShelfOverlay(
                modifier = Modifier.fillMaxSize().tabPage(motion),
                header = {
                    Column {
                        if (compact && recent != null) RecommendationContext(contextLabel, inset.then(reference))
                        if (loaded && failed) Text(uiText(R.string.home_recommendations_failed), inset, color = MaterialTheme.colorScheme.error)
                    }
                },
            ) {
                val other = if (similar) null else recent?.animeId
                val previous = (!similar).takeIf { recent != null && pages.containsKey(other) }
                RetainedShelfPages(similar, previous) { isSimilar, active ->
                    val cards = if (active) visible else pages[other].orEmpty()
                    val fill = Modifier.fillMaxSize()
                    when {
                        active && retry -> BrowsePlaceholder(
                            BrowsePlaceholderKind.Failure, uiText(R.string.home_recommendations_failed),
                            uiText(R.string.ui_retry), ::reload, fill.tabEdge(onStep = ::stepTab),
                            actionModifier = Modifier.navigationEntryFocus(recent == null || target != RecommendationFocus.Header),
                        )
                        active && (!loaded || loading && cards.isEmpty()) ->
                            Box(fill, contentAlignment = Alignment.Center) { LoadingIndicator() }
                        cards.isEmpty() -> BrowsePlaceholderContent(
                            BrowsePlaceholderKind.Catalog,
                            uiText(R.string.home_recommendations_empty),
                            fill,
                        ) {}
                        else -> Box(fill) {
                            ShelfAnimeGrid(
                                animes = cards,
                                grid = if (isSimilar) similarGrid else siteGrid,
                                modifier = Modifier.fillMaxSize(),
                                onOpenAnime = { id ->
                                    target = RecommendationFocus.Retain
                                    focus = id
                                    onOpenAnime(id)
                                },
                                focusId = if (active) focus else null,
                                onFocused = { if (active) target = RecommendationFocus.Retain },
                                onExitUp = { refreshFocus.requestFocusSafely() },
                                onStep = if (active) ::stepTab else null,
                                gridTab = gridTab.takeIf { active },
                            )
                            if (active && loading && preview == null) LinearProgressIndicator(inset)
                        }
                    }
                }
            }
        }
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
