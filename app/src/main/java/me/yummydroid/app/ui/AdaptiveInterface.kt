package me.yummydroid.app.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.res.colorResource
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import me.yummydroid.app.BrowseSection
import me.yummydroid.app.R
import me.yummydroid.app.readyListOrEmpty
import me.yummydroid.app.ui.components.focusRing

@Composable
internal fun ShelfTheme(content: @Composable () -> Unit) {
    val accent = colorResource(R.color.shelf_accent)
    val base = colorResource(R.color.shelf_base)
    val panel = colorResource(R.color.shelf_panel)
    MaterialTheme(
        colorScheme = MaterialTheme.colorScheme.copy(
            primary = accent, onPrimary = base, surfaceTint = accent,
            secondary = accent, onSecondary = base,
            secondaryContainer = Color(0xFF353741), onSecondaryContainer = colorResource(R.color.shelf_text),
            outline = Color(0xFF818693), outlineVariant = Color(0xFF3A3D49),
            primaryContainer = accent.copy(alpha = 0.18f), onPrimaryContainer = accent,
            background = base, onBackground = colorResource(R.color.shelf_text),
            surface = panel, surfaceVariant = panel, surfaceContainerHigh = panel,
            onSurface = colorResource(R.color.shelf_text), onSurfaceVariant = colorResource(R.color.shelf_secondary_text),
        ),
        content = content,
    )
}

internal class ShelfHeader(
    val focus: FocusRequester,
    val content: @Composable () -> Unit,
)

internal val LocalShelfHeader = compositionLocalOf<ShelfHeader?> { null }

@Composable
internal fun AdaptiveBrowseHome(
    model: BrowseHomeContentModel,
    callbacks: BrowseHomeContentActions,
    state: BrowseHomeLayoutState,
    actions: BrowseHomeLayoutActions,
) {
    val colors = MaterialTheme.colorScheme
    val resumeFocus = remember { FocusRequester() }
    BoxWithConstraints(
        Modifier.fillMaxSize().background(colors.background)
            .onFocusChanged { actions.onLayerFocusChanged(it.hasFocus) }.focusGroup(),
    ) {
        val topTabs = maxWidth >= 800.dp
        val rail = !topTabs && (maxWidth >= 600.dp || (maxHeight < 420.dp && maxWidth >= 360.dp))
        val progress = model.state.shelfResume
        val header = if (progress != null && !model.isSearching && state.homeChromeState.activeFilters == 0) {
            ShelfHeader(resumeFocus) {
                FeaturedTitle(
                    title = progress.animeTitle,
                    poster = progress.posterUrl,
                    subtitle = uiText(R.string.preview_episode, progress.episode),
                    fraction = progress.takeIf { it.durationMs > 0 }?.let { it.positionMs.toFloat() / it.durationMs },
                    modifier = Modifier.fillMaxWidth().heightIn(min = 104.dp).focusRequester(resumeFocus)
                        .browseTopBarExitDown(actions.onRequestContentFocus)
                        .navigationKeyPolicy { event ->
                            event.type == KeyEventType.KeyDown && event.key == Key.DirectionUp &&
                                (if (topTabs) actions.onRequestSectionTabsFocus(BrowseSection.Catalog, false)
                                else actions.onRequestTopActionsFocus())
                        },
                    onOpen = { callbacks.onResumeFromShelf(progress.animeId) },
                )
            }
        } else null
        Row(Modifier.fillMaxSize()) {
            if (rail) {
                Column(
                    Modifier.width(60.dp).fillMaxHeight().verticalScroll(rememberScrollState()).padding(6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    SectionActions(state, actions, Modifier.fillMaxWidth())
                }
            }
            Column(Modifier.weight(1f)) {
                val query = when (state.effectiveSection) {
                    BrowseSection.Catalog -> model.state.searchQuery
                    BrowseSection.History -> model.state.historySearchQuery
                    else -> ""
                }
                val editFocus = remember { FocusRequester() }
                ShelfToolbar(state, actions, topTabs) {
                    val resumeVisible = state.effectiveSection == BrowseSection.Catalog && header != null &&
                        (model.state.catalogItems.readyListOrEmpty().isEmpty() ||
                            model.browseCoordinator.catalogGridState.firstVisibleItemIndex == 0)
                    (query.isNotBlank() && editFocus.requestFocusSafely()) ||
                        (resumeVisible && resumeFocus.requestFocusSafely()) || actions.onRequestContentFocus()
                }
                if (query.isNotBlank()) {
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 12.dp)
                            .browseTopBarExitDown(actions.onRequestContentFocus),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        val description = uiText(R.string.ux_search_results, query)
                        Text(query, Modifier.weight(1f).semantics { contentDescription = description },
                            maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium)
                        IconButton(onClick = actions.onOpenSearch, modifier = Modifier.focusRequester(editFocus).focusRing(RoundedCornerShape(12.dp))) {
                            Icon(Icons.Default.Edit, uiText(R.string.ux_edit_query))
                        }
                        IconButton(onClick = { callbacks.onQueryChange("") }, modifier = Modifier.focusRing(RoundedCornerShape(12.dp))) {
                            Icon(Icons.Default.Clear, uiText(R.string.ux_clear_query))
                        }
                    }
                }
                Box(Modifier.weight(1f)) {
                    CompositionLocalProvider(LocalShelfHeader provides header) { BrowsePageHost(state, actions) }
                }
                if (!rail && !topTabs) {
                    Row(Modifier.fillMaxWidth().background(colors.surface).padding(6.dp)
                        .navigationKeyPolicy { event ->
                            event.type == KeyEventType.KeyDown && event.key == Key.DirectionUp && actions.onRequestContentFocus()
                        }, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        SectionActions(state, actions, Modifier.weight(1f))
                    }
                }
            }
        }
    }
}

@Composable
private fun ShelfToolbar(
    state: BrowseHomeLayoutState, actions: BrowseHomeLayoutActions, topTabs: Boolean,
    onEnterContent: () -> Boolean,
) {
    val chrome = state.homeChromeState
    val loggedIn = chrome.auth.profile != null
    BoxWithConstraints(Modifier.fillMaxWidth().padding(horizontal = if (topTabs) 16.dp else 12.dp, vertical = if (topTabs) 8.dp else 4.dp)) {
        val width = maxWidth
        val focusLabel = remember { mutableStateOf<String?>(null) }
        val spacing = if (topTabs) 10.dp else 4.dp
        // Explicit DOWN releases page focus suppression after changing tabs.
        CompositionLocalProvider(LocalToolbarFocusLabel provides focusLabel) {
            Row(Modifier.fillMaxWidth().browseTopBarExitDown(onEnterContent), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(spacing)) {
                if (width >= 272.dp) {
                    Image(painterResource(R.drawable.app_wordmark), null,
                        (if (topTabs) Modifier.width((width * 0.165f).coerceAtMost(190.dp)) else Modifier.weight(1f))
                            .height(32.dp).padding(end = 4.dp), alignment = Alignment.CenterStart)
                } else Spacer(Modifier.weight(1f))
                val tools: @Composable RowScope.() -> Unit = {
                    val slot = Modifier.width(if (topTabs) 52.dp else 48.dp)
                    if (topTabs) {
                        SectionActions(state, actions, slot)
                        Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                            focusLabel.value?.let {
                                Text(it, color = MaterialTheme.colorScheme.primary, maxLines = 1,
                                    overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.labelLarge)
                            }
                        }
                    }
                    if (!chrome.forcedOfflineMode) {
                        ToolbarButton(Icons.Default.Search, uiText(UiStringKey.Search), slot,
                            chrome.activeSearch, chrome.catalogActionsEnabled, onClick = actions.onOpenSearch)
                        ToolbarButton(Icons.Default.FilterList, uiText(UiStringKey.Filters), slot,
                            chrome.activeFilters > 0, chrome.catalogActionsEnabled, chrome.activeFilters, actions.onOpenFilters)
                    }
                    ToolbarButton(Icons.Default.Settings, uiText(UiStringKey.Settings),
                        slot.focusRequester(state.topActionsFocusRequester), onClick = actions.onOpenSettings)
                    if (!chrome.forcedOfflineMode) {
                        ToolbarButton(Icons.Default.AccountCircle, uiText(if (loggedIn) UiStringKey.Profile else UiStringKey.SignIn),
                            slot, count = chrome.auth.profile?.unreadNotifications ?: 0,
                            onClick = if (loggedIn) actions.onOpenProfile else actions.onOpenLogin)
                    }
                }
                if (topTabs) tools() else {
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(spacing), content = tools)
                }
            }
        }
    }
}

@Composable
private fun SectionActions(state: BrowseHomeLayoutState, actions: BrowseHomeLayoutActions, modifier: Modifier) {
    val sections = if (state.forcedOfflineMode) listOf(BrowseSection.Downloads)
        else (state.pagerSections + BrowseSection.Downloads).distinct()
    ShelfSectionActions(
        sections, state.effectiveSection, state.sectionTabFocusRequesters, state.homeChromeState.activeDownloadCount,
        modifier, { actions.onRequestContentFocus() }, actions.onSectionSelected,
    )
}

@Composable
internal fun ShelfSectionActions(
    sections: List<BrowseSection>,
    activeSection: BrowseSection,
    requesters: Map<BrowseSection, FocusRequester>,
    downloadCount: Int,
    modifier: Modifier,
    onEnterContent: () -> Unit,
    onSelect: (BrowseSection) -> Unit,
) {
    for (section in sections) {
        val (icon, text) = when (section) {
            BrowseSection.Catalog -> Icons.Default.GridView to R.string.preview_catalog
            BrowseSection.History -> Icons.Default.History to R.string.preview_history
            BrowseSection.Schedule -> Icons.Default.CalendarMonth to R.string.preview_schedule
            BrowseSection.Downloads -> Icons.Default.FileDownload to R.string.ui_downloads
        }
        val selected = section == activeSection
        val requester = requesters[section]
        ToolbarButton(
            icon, uiText(text),
            if (requester != null) modifier.focusRequester(requester) else modifier,
            selected = selected,
            count = if (section == BrowseSection.Downloads) downloadCount else 0,
        ) {
            if (selected) onEnterContent()
            else onSelect(section)
        }
    }
}

private val LocalToolbarFocusLabel = staticCompositionLocalOf<MutableState<String?>?> { null }

@Composable
private fun ToolbarButton(
    icon: ImageVector, label: String, modifier: Modifier,
    selected: Boolean = false, enabled: Boolean = true, count: Int = 0, onClick: () -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    val focusVisible = focused && LocalInputModeManager.current.inputMode != InputMode.Touch
    val current = LocalToolbarFocusLabel.current
    DisposableEffect(current, focusVisible, label) {
        if (focusVisible) current?.value = label
        onDispose { if (focusVisible && current?.value == label) current.value = null }
    }
    val colors = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(12.dp)
    Surface(
        onClick = onClick, enabled = enabled, shape = shape,
        modifier = modifier.height(48.dp)
            .onFocusChanged { focused = it.hasFocus }.focusRing(shape, enabled),
        color = when {
            focusVisible -> colors.primary
            selected -> colors.primary.copy(alpha = 0.18f)
            else -> Color.Transparent
        },
        contentColor = when {
            !enabled -> colors.onSurfaceVariant.copy(alpha = 0.4f)
            focusVisible -> colors.onPrimary
            selected -> colors.primary
            else -> colors.onSurface
        },
    ) {
        Box(contentAlignment = Alignment.Center) {
            BadgedBox(badge = { if (count > 0) Badge { Text(count.notificationBadgeText() ?: "") } }) {
                Icon(icon, label, Modifier.size(24.dp))
            }
        }
    }
}

@Composable
private fun FeaturedTitle(
    title: String, poster: String, subtitle: String, fraction: Float?,
    modifier: Modifier, onOpen: () -> Unit,
) {
    val shape = RoundedCornerShape(18.dp)
    Surface(onClick = onOpen, modifier = modifier.focusRing(shape), shape = shape, color = MaterialTheme.colorScheme.surface) {
        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            Row(Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                PosterImage(poster, null, Modifier.size(60.dp, 80.dp), true, 10.dp)
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text(uiText(R.string.preview_continue), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                    Text(title, fontSize = 16.sp, lineHeight = 20.sp,
                        fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(subtitle, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (fraction != null) LinearProgressIndicator(progress = { fraction.coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth())
                }
                Icon(Icons.Default.PlayArrow, uiText(R.string.preview_resume_hint),
                    Modifier.background(MaterialTheme.colorScheme.primary, RoundedCornerShape(50)).padding(8.dp),
                    tint = MaterialTheme.colorScheme.onPrimary)
            }
        }
    }
}
