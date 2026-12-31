package me.yummydroid.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import me.yummydroid.app.BrowseControls
import me.yummydroid.app.BrowseSection
import me.yummydroid.app.R
import me.yummydroid.app.data.UserProfile
import me.yummydroid.app.ui.components.focusRing
import me.yummydroid.app.ui.theme.YummyRadii

internal fun browseCatalogActionsEnabledForSection(
    section: BrowseSection,
    forcedOfflineMode: Boolean,
): Boolean = !forcedOfflineMode && section in setOf(BrowseSection.Catalog, BrowseSection.History)

internal fun pageShelfInsets(
    base: PaddingValues, section: BrowseSection, catalogQuery: String, historyQuery: String,
): PaddingValues {
    val hasQuery = when (section) {
        BrowseSection.Catalog -> catalogQuery.isNotBlank()
        BrowseSection.History -> historyQuery.isNotBlank()
        else -> false
    }
    return if (!hasQuery) base else PaddingValues(
        top = base.calculateTopPadding() + ToolbarTarget, bottom = base.calculateBottomPadding(),
    )
}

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

// The bar and keyboard shortcuts must agree on which result set owns search.
// An independent page has no selected primary tab, even if it covers the catalog.
internal class ClientShelfPage(
    val section: BrowseSection?,
    controls: BrowseControls? = null,
    val offline: Boolean = false,
    val visible: Boolean = true,
) {
    val searchable = visible && section != null && browseCatalogActionsEnabledForSection(section, offline)
    private val criteria = controls?.takeIf { searchable && it.history == (section == BrowseSection.History) }?.criteria
    val query = criteria?.query.orEmpty().takeIf { it.isNotBlank() }.orEmpty()
    val filters = criteria?.filters?.activeCount ?: 0
    val refreshHistory = visible && section == BrowseSection.History && !offline
}

// Both primary and nested pages use this assembly. The host supplies focus targets,
// position during a swipe, safe insets and optional native window buttons.
internal class ClientShelf(
    val page: ClientShelfPage,
    private val sections: List<BrowseSection>,
    private val targets: Map<BrowseSection, FocusRequester>,
    private val downloadCount: Int,
    private val select: (BrowseSection) -> Unit,
    private val enter: () -> Boolean,
    profile: UserProfile?,
    menu: (() -> Unit)?,
    settings: () -> Unit,
    account: () -> Unit,
    search: () -> Unit = {},
    filters: () -> Unit = {},
    private val clear: () -> Unit = {},
    refresh: (() -> Unit)? = null,
    refreshing: Boolean = false,
    settingsFocus: FocusRequester? = null,
    pageTools: ShelfPageTools? = null,
    private val nestedPrimaryPage: Boolean = false,
    private val position: () -> Float = { sections.indexOf(page.section).coerceAtLeast(0).toFloat() },
) {
    val actions = ClientToolbarActions(
        profile = profile, visible = page.visible, offline = page.offline,
        catalogEnabled = page.searchable, activeSearch = page.query.isNotEmpty(), filterCount = page.filters,
        onSearch = search, onFilters = filters,
        onShortcuts = menu.takeUnless { page.offline }, onSettings = settings, onProfile = account,
        onRefreshHistory = refresh.takeIf { page.refreshHistory }, historyRefreshing = refreshing,
        settingsFocus = settingsFocus, nestedPage = page.section == null, pageTools = pageTools,
    )

    @Composable
    private fun Tabs(modifier: Modifier, gap: SectionGap? = null, captionHeight: Dp = 0.dp) {
        ShelfSectionActions(
            sections, page.section, targets, downloadCount, modifier,
            onEnterContent = {
                val current = page.section
                if (nestedPrimaryPage && current != null) select(current) else enter()
            },
            onSelect = select,
            gap = gap, captionHeight = captionHeight, position = position,
        )
    }

    @Composable
    fun Header(
        layout: ClientToolbarLayout,
        title: String = page.section?.sectionTitle().orEmpty(),
        captionOverlay: @Composable BoxScope.() -> Unit = {},
        windowControls: @Composable (Modifier) -> Unit = {},
    ) {
        val edit = remember { FocusRequester() }
        val hasQuery = page.query.isNotEmpty()
        Column(Modifier.fillMaxWidth()) {
            ClientToolbar(
                layout, title, onExitDown = {
                    when {
                        !page.visible -> false
                        page.section == null -> enter()
                        else -> requestBrowseFocus(
                            section = page.section, editQuery = edit.takeIf { hasQuery },
                            request = FocusRequester::requestFocusSafely, content = enter,
                        )
                    }
                },
                sections = { modifier, gap -> Tabs(modifier, gap) },
                captionOverlay = captionOverlay, windowControls = windowControls,
            )
            if (hasQuery) SearchRow(layout.gutter, edit)
        }
    }

    @Composable
    private fun SearchRow(gutter: Dp, edit: FocusRequester) {
        val colors = MaterialTheme.colorScheme
        val query = page.query
        fun step(direction: Int): Boolean {
            val next = adjacentBrowseSection(sections, sections.indexOf(page.section), direction) ?: return true
            select(next)
            return true
        }
        Row(
            Modifier.fillMaxWidth().padding(horizontal = gutter).height(ToolbarTarget)
                .background(colors.surface.copy(alpha = 0.94f), RoundedCornerShape(20.dp)).padding(start = 16.dp)
                .browseTopBarExitDown(enter),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val description = uiText(R.string.ux_search_results, query)
            Text(query, Modifier.weight(1f).semantics { contentDescription = description },
                maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium)
            val editLabel = uiText(R.string.ux_edit_query)
            ActionHint(editLabel) {
                IconButton(onClick = actions.onSearch, shape = YummyRadii.actionShape,
                    modifier = Modifier.focusRequester(edit).tabEdge(right = false, onStep = ::step).focusRing(YummyRadii.actionShape)) {
                    Icon(Icons.Default.Edit, editLabel)
                }
            }
            val clearLabel = uiText(R.string.ux_clear_query)
            ActionHint(clearLabel) {
                IconButton(onClick = clear, shape = YummyRadii.actionShape,
                    modifier = Modifier.tabEdge(left = false, onStep = ::step).focusRing(YummyRadii.actionShape)) {
                    Icon(Icons.Default.Clear, clearLabel)
                }
            }
        }
    }

    @Composable
    fun Footer(layout: ClientToolbarLayout, modifier: Modifier = Modifier) {
        if (layout.topTabs || layout.sections == 0) return
        Box(modifier.fillMaxWidth().navigationKeyPolicy { event ->
            event.type == KeyEventType.KeyDown && event.key == Key.DirectionUp && enter()
        }, contentAlignment = Alignment.Center) {
            Tabs(Modifier.shelfBottomTabs().padding(vertical = SectionPadding), captionHeight = layout.captionHeight)
        }
    }
}
