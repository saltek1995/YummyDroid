package me.yummydroid.app.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import me.yummydroid.app.ui.theme.YummyRadii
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.DpRect
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.res.colorResource
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import me.yummydroid.app.BrowseSection
import me.yummydroid.app.R
import me.yummydroid.app.readyListOrEmpty
import me.yummydroid.app.ui.components.focusRing
import me.yummydroid.app.ui.theme.YummySizes

@Composable
internal fun ShelfTheme(content: @Composable () -> Unit) {
    val accent = colorResource(R.color.shelf_accent)
    val base = colorResource(R.color.shelf_base)
    val panel = colorResource(R.color.shelf_panel)
    val text = colorResource(R.color.shelf_text)
    val secondaryText = colorResource(R.color.shelf_secondary_text)
    val parent = MaterialTheme.colorScheme
    val scheme = remember(parent, accent, base, panel, text, secondaryText) {
        parent.copy(
            primary = accent, onPrimary = base, surfaceTint = accent,
            secondary = accent, onSecondary = base,
            secondaryContainer = Color(0xFF353741), onSecondaryContainer = text,
            outline = Color(0xFF818693), outlineVariant = Color(0xFF3A3D49),
            primaryContainer = accent.copy(alpha = 0.18f), onPrimaryContainer = accent,
            background = base, onBackground = text,
            surface = panel, surfaceVariant = panel, surfaceContainerHigh = panel,
            onSurface = text, onSurfaceVariant = secondaryText,
        )
    }
    MaterialTheme(colorScheme = scheme, content = content)
}

internal class ShelfHeader(
    val focus: FocusRequester,
    val content: @Composable () -> Unit,
)

internal val LocalShelfHeader = compositionLocalOf<ShelfHeader?> { null }

private val ToolbarTarget = YummySizes.actionSize
private val SectionPadding = 10.dp
private val EdgeFade = 28.dp
private fun toolbarPadding(topTabs: Boolean) = if (topTabs) 8.dp else 4.dp

// Keep the full viewport scrollable. Only the start and end of the list reserve
// space for controls, including when a search adds a second row.
internal val LocalShelfInsets = compositionLocalOf { PaddingValues(0.dp) }

internal fun shelfInsets(
    topTabs: Boolean, showSections: Boolean, hasQuery: Boolean, topInset: Dp = 0.dp, bottomInset: Dp = 0.dp,
): PaddingValues =
    PaddingValues(
        top = topInset + ToolbarTarget + toolbarPadding(topTabs) * 2 + if (hasQuery) ToolbarTarget else 0.dp,
        bottom = if (showSections && !topTabs) ToolbarTarget + SectionPadding * 2 + bottomInset else 0.dp,
    )

@Composable
internal fun AdaptiveBrowseHome(
    model: BrowseHomeContentModel,
    callbacks: BrowseHomeContentActions,
    state: BrowseHomeLayoutState,
    actions: BrowseHomeLayoutActions,
) {
    val colors = MaterialTheme.colorScheme
    val resumeFocus = remember { FocusRequester() }
    val cutouts = windowCutouts()
    var origin by remember { mutableStateOf(Offset.Zero) }
    BoxWithConstraints(
        Modifier.fillMaxSize().background(colors.background)
            .onGloballyPositioned { origin = it.positionInWindow() }
            .onFocusChanged { actions.onLayerFocusChanged(it.hasFocus) }.focusGroup(),
    ) {
        val gutter = shelfHorizontalPadding(maxWidth)
        val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
        val density = LocalDensity.current
        val x = with(density) { origin.x.toDp() }
        val y = with(density) { origin.y.toDp() }
        val local = cutouts.map { rect ->
            DpRect(if (rtl) maxWidth - rect.right + x else rect.left - x, rect.top - y,
                if (rtl) maxWidth - rect.left + x else rect.right - x, rect.bottom - y)
        }
        // A system-provided side inset has no vertical position. It cannot be used as a top offset.
        val sides = local.filter { it.top <= 0.dp && it.bottom >= maxHeight }
        val start = sides.filter { it.left <= 0.dp }.maxOfOrNull { it.right } ?: 0.dp
        val end = sides.filter { it.right >= maxWidth }.maxOfOrNull { maxWidth - it.left } ?: 0.dp
        val width = maxWidth - start - end
        val preferTopTabs = useShelfTopTabs(width, maxHeight)
        val rows = local.filterNot { it in sides }
        val obstacles = rows.filter { it.right > start + gutter && it.left < maxWidth - end - gutter }
        fun camera(top: Boolean) = obstacles.forRow(toolbarPadding(top), toolbarPadding(top) + ToolbarTarget)
            ?.let { it.copy(left = it.left - start, right = it.right - start) }
        val sections = state.pagerSections.size.takeIf { preferTopTabs && it > 1 } ?: 0
        val pitch = with(density) { toolbarPitch(width - gutter * 2).roundToPx().toDp() }
        val offline = state.homeChromeState.forcedOfflineMode
        val first = camera(preferTopTabs)
        val plan = first?.splitToolbar(width, gutter, offline, sections, preferTopTabs, pitch)
        // If even tightly spaced 48dp buttons don't fit, use the existing bottom
        // navigation before considering a vertical offset for a real broad notch.
        val topTabs = preferTopTabs && (first == null || plan != null || sections == 0)
        val cutout = if (topTabs == preferTopTabs) first else camera(false)
        val split = if (topTabs == preferTopTabs) plan else cutout?.splitToolbar(width, gutter, offline)
        val topInset = if (split == null) cutout?.bottom ?: 0.dp else 0.dp
        val bottomInset = rows.filter {
            it.top < maxHeight - SectionPadding && it.bottom > maxHeight - SectionPadding - ToolbarTarget &&
                it.right > maxWidth * 0.05f && it.left < maxWidth * 0.95f
        }.maxOfOrNull { maxHeight - it.top } ?: 0.dp
        val shortLandscape = maxWidth > maxHeight && maxHeight < 420.dp
        val showSections = state.pagerSections.size > 1
        val progress = model.state.shelfResume
        val header = if (progress != null && !model.isSearching) {
            ShelfHeader(resumeFocus) {
                FeaturedTitle(
                    title = progress.animeTitle,
                    poster = progress.posterUrl,
                    subtitle = uiText(R.string.preview_episode, progress.episode),
                    fraction = progress.takeIf { it.durationMs > 0 }?.let { it.positionMs.toFloat() / it.durationMs },
                    compact = shortLandscape,
                    modifier = Modifier.fillMaxWidth().focusRequester(resumeFocus)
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
        val query = when (state.effectiveSection) {
            BrowseSection.Catalog -> model.state.searchQuery
            BrowseSection.History -> model.state.historySearchQuery
            else -> ""
        }
        val insets = shelfInsets(topTabs, showSections, query.isNotBlank(), topInset, bottomInset)
        val backdrop = colors.background
        Column(
            Modifier.fillMaxWidth().zIndex(1f)
                .background(Brush.verticalGradient(
                    0f to backdrop, 0.45f to backdrop.copy(alpha = 0.78f), 1f to Color.Transparent,
                ))
                .padding(start = gutter + start, end = gutter + end, top = topInset, bottom = EdgeFade),
        ) {
            val editFocus = remember { FocusRequester() }
            ShelfToolbar(state, actions, topTabs, split) {
                val resumeVisible = state.effectiveSection == BrowseSection.Catalog && header != null &&
                    (model.state.catalogItems.readyListOrEmpty().isEmpty() ||
                        model.browseCoordinator.catalogGridState.firstVisibleItemIndex == 0)
                (query.isNotBlank() && editFocus.requestFocusSafely()) ||
                    (resumeVisible && resumeFocus.requestFocusSafely()) || actions.onRequestContentFocus()
            }
            if (query.isNotBlank()) {
                Row(
                    Modifier.fillMaxWidth().height(ToolbarTarget)
                        .background(colors.surface.copy(alpha = 0.94f), RoundedCornerShape(20.dp)).padding(start = 16.dp)
                        .browseTopBarExitDown(actions.onRequestContentFocus),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    val description = uiText(R.string.ux_search_results, query)
                    Text(query, Modifier.weight(1f).semantics { contentDescription = description },
                        maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium)
                    IconButton(onClick = actions.onOpenSearch, shape = YummyRadii.actionShape,
                        modifier = Modifier.focusRequester(editFocus).focusRing(YummyRadii.actionShape)) {
                        Icon(Icons.Default.Edit, uiText(R.string.ux_edit_query))
                    }
                    IconButton(onClick = { callbacks.onQueryChange("") }, shape = YummyRadii.actionShape,
                        modifier = Modifier.focusRing(YummyRadii.actionShape)) {
                        Icon(Icons.Default.Clear, uiText(R.string.ux_clear_query))
                    }
                }
            }
        }
        CompositionLocalProvider(LocalShelfHeader provides header, LocalShelfInsets provides insets) {
            BrowsePageHost(state, actions)
        }
        if (showSections && !topTabs) {
            Box(
                Modifier.align(Alignment.BottomCenter).fillMaxWidth()
                    .background(Brush.verticalGradient(
                        0f to Color.Transparent, 0.64f to backdrop.copy(alpha = 0.62f), 1f to backdrop,
                    ))
                    .padding(start = start, end = end, top = EdgeFade + SectionPadding, bottom = SectionPadding + bottomInset)
                    .navigationKeyPolicy { event ->
                        event.type == KeyEventType.KeyDown && event.key == Key.DirectionUp && actions.onRequestContentFocus()
                    },
                contentAlignment = Alignment.Center,
            ) {
                SectionActions(state, actions, Modifier.fillMaxWidth(0.9f))
            }
        }
    }
}

// Eight 48dp targets, compact spacing and side insets fit in one row here.
// Keeping the pager edge-to-edge also keeps back-swipes out of a side rail.
internal fun useShelfTopTabs(width: androidx.compose.ui.unit.Dp, height: androidx.compose.ui.unit.Dp) =
    width >= 600.dp || (width >= 456.dp && height < 420.dp)

@Composable
private fun ShelfToolbar(
    state: BrowseHomeLayoutState, actions: BrowseHomeLayoutActions, topTabs: Boolean, split: ToolbarSplit?,
    onEnterContent: () -> Boolean,
) {
    val chrome = state.homeChromeState
    val loggedIn = chrome.auth.profile != null
    BoxWithConstraints(Modifier.fillMaxWidth()
        .padding(start = split?.start ?: 0.dp, end = split?.end ?: 0.dp)
        .padding(vertical = toolbarPadding(topTabs))) {
        val width = maxWidth
        val focusLabel = remember { mutableStateOf<String?>(null) }
        // One slot per button, including the four animated tabs. Round once so their centres
        // match the neighbouring buttons even at fractional display densities.
        val pitch = with(LocalDensity.current) { (split?.compactPitch ?: toolbarPitch(width)).roundToPx().toDp() }
        val spacing = 4.dp
        // Explicit DOWN releases page focus suppression after changing tabs.
        CompositionLocalProvider(LocalToolbarFocusLabel provides focusLabel) {
            Row(Modifier.fillMaxWidth().browseTopBarExitDown(onEnterContent), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = if (topTabs) Arrangement.Start else Arrangement.spacedBy(spacing)) {
                val fixedLogo = split?.logoWidth ?: if (topTabs) toolbarLogoWidth(width) else null
                val showLogo = fixedLogo?.let { it > 0.dp } ?: (chrome.forcedOfflineMode || width >= 272.dp)
                if (showLogo) {
                    val space = if (fixedLogo != null) Modifier.width(fixedLogo) else Modifier.weight(1f)
                    Box(space.height(32.dp).padding(end = 4.dp), contentAlignment = Alignment.CenterStart) {
                        val label = focusLabel.value
                        if (topTabs && label != null) {
                            Text(label, color = MaterialTheme.colorScheme.primary, maxLines = 1,
                                overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.labelLarge)
                        } else {
                            Image(painterResource(R.drawable.app_wordmark), null,
                                Modifier.fillMaxSize(), alignment = Alignment.CenterStart)
                        }
                    }
                }
                val cameraGap: @Composable RowScope.(Int) -> Unit = { index ->
                    if (split?.beforeCamera == index) {
                        Spacer(if (split.toolGap > 0.dp) Modifier.width(split.toolGap) else Modifier.weight(1f))
                    }
                }
                val tools: @Composable RowScope.() -> Unit = {
                    val slot = if (topTabs) Modifier.width(pitch).wrapContentWidth().width(ToolbarTarget)
                        else Modifier.width(ToolbarTarget)
                    if (topTabs) {
                        if (state.pagerSections.size > 1) {
                            val gap = split?.sectionGap
                            SectionActions(state, actions, Modifier.width(pitch * state.pagerSections.size + (gap?.width ?: 0.dp)), gap)
                        }
                        Spacer(Modifier.weight(1f))
                    }
                    if (!chrome.forcedOfflineMode) {
                        cameraGap(0)
                        ToolbarButton(Icons.Default.Search, uiText(UiStringKey.Search), slot,
                            chrome.activeSearch, chrome.catalogActionsEnabled, onClick = actions.onOpenSearch)
                        cameraGap(1)
                        ToolbarButton(Icons.Default.FilterList, uiText(UiStringKey.Filters), slot,
                            chrome.activeFilters > 0, chrome.catalogActionsEnabled, chrome.activeFilters, onClick = actions.onOpenFilters)
                    }
                    cameraGap(if (chrome.forcedOfflineMode) 0 else 2)
                    ToolbarButton(Icons.Default.Settings, uiText(UiStringKey.Settings),
                        slot.focusRequester(state.topActionsFocusRequester), onClick = actions.onOpenSettings)
                    if (!chrome.forcedOfflineMode) {
                        cameraGap(3)
                        ToolbarButton(Icons.Default.AccountCircle, uiText(if (loggedIn) UiStringKey.Profile else UiStringKey.SignIn),
                            slot, count = chrome.auth.profile?.unreadNotifications ?: 0,
                            onClick = if (loggedIn) actions.onOpenProfile else actions.onOpenLogin)
                    }
                }
                if (topTabs || split?.beforeCamera != null) tools() else {
                    val group = if (showLogo) Modifier else Modifier.fillMaxWidth()
                    Row(
                        group.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = if (showLogo) Arrangement.spacedBy(spacing) else Arrangement.SpaceEvenly,
                        content = tools,
                    )
                }
            }
        }
    }
}

@Composable
private fun SectionActions(
    state: BrowseHomeLayoutState, actions: BrowseHomeLayoutActions, modifier: Modifier, gap: SectionGap? = null,
) {
    val pager = state.pagerState
    ShelfSectionActions(
        state.pagerSections, state.effectiveSection, state.sectionTabFocusRequesters, state.homeChromeState.activeDownloadCount,
        modifier, { actions.onRequestContentFocus() }, actions.onSectionSelected,
        gap = gap,
        position = { if (state.usePager) pager.currentPage + pager.currentPageOffsetFraction else state.pagerPage.toFloat() },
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
    gap: SectionGap? = null,
    position: () -> Float = { sections.indexOf(activeSection).toFloat() },
) {
    if (sections.isEmpty()) return
    Box(modifier.height(ToolbarTarget)) {
        Row(Modifier.matchParentSize().sectionBackdrop(position, sections.size, MaterialTheme.colorScheme, gap)) {
            sections.forEachIndexed { index, section ->
                if (gap != null && gap.before == index) Spacer(Modifier.width(gap.width))
                val (icon, text) = when (section) {
                    BrowseSection.Catalog -> Icons.Default.GridView to R.string.preview_catalog
                    BrowseSection.History -> Icons.Default.History to R.string.preview_history
                    BrowseSection.Schedule -> Icons.Default.CalendarMonth to R.string.preview_schedule
                    BrowseSection.Downloads -> Icons.Default.FileDownload to R.string.ui_downloads
                }
                val isCurrent = section == activeSection
                val requester = requesters[section]
                Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                    val target = Modifier.width(ToolbarTarget).semantics { selected = isCurrent }
                    ToolbarButton(
                        icon, uiText(text),
                        if (requester != null) target.focusRequester(requester) else target,
                        sectionButton = true,
                    ) {
                        if (isCurrent) onEnterContent() else onSelect(section)
                    }
                }
            }
        }
        // Keep the notification outside the indicator's icon tint layer.
        downloadCount.notificationBadgeText()?.let { text ->
            Row(Modifier.matchParentSize()) {
                sections.forEachIndexed { index, section ->
                    if (gap != null && gap.before == index) Spacer(Modifier.width(gap.width))
                    Box(Modifier.weight(1f), contentAlignment = Alignment.TopCenter) {
                        if (section == BrowseSection.Downloads) {
                            Box(Modifier.width(ToolbarTarget)) {
                                Badge(Modifier.align(Alignment.TopEnd)) { Text(text) }
                            }
                        }
                    }
                }
            }
        }
    }
}

private val LocalToolbarFocusLabel = staticCompositionLocalOf<MutableState<String?>?> { null }

@Composable
private fun ToolbarButton(
    icon: ImageVector, label: String, modifier: Modifier,
    selected: Boolean = false, enabled: Boolean = true, count: Int = 0,
    sectionButton: Boolean = false, onClick: () -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    val focusVisible = focused && LocalInputModeManager.current.inputMode != InputMode.Touch
    val current = LocalToolbarFocusLabel.current
    DisposableEffect(current, focusVisible, label) {
        if (focusVisible) current?.value = label
        onDispose { if (focusVisible && current?.value == label) current.value = null }
    }
    val colors = MaterialTheme.colorScheme
    val shape = YummyRadii.actionShape
    Box(modifier.height(ToolbarTarget).onFocusChanged { focused = it.hasFocus }) {
        Surface(
            onClick = onClick, enabled = enabled, shape = shape,
            modifier = Modifier.matchParentSize().focusRing(shape, enabled),
            color = Color.Transparent,
            contentColor = when {
                !enabled -> colors.onSurfaceVariant.copy(alpha = 0.4f)
                sectionButton -> colors.onSurface
                selected || focusVisible -> colors.onPrimary
                else -> colors.onSurface
            },
        ) {
            Box(contentAlignment = Alignment.Center) {
                if (!sectionButton) {
                    Box(Modifier.size(SectionButtonSize)
                        .background(if (selected || focusVisible) colors.primary else colors.surface.copy(alpha = 0.87f), shape)
                        .border(1.dp, colors.onSurface.copy(alpha = 0.1f), shape))
                }
                if (focusVisible) Box(Modifier.matchParentSize().border(2.dp, colors.onSurface, shape))
                Icon(icon, label, Modifier.size(24.dp))
            }
        }
        count.notificationBadgeText()?.let { text ->
            Badge(Modifier.align(Alignment.TopEnd)) { Text(text) }
        }
    }
}

@Composable
private fun FeaturedTitle(
    title: String, poster: String, subtitle: String, fraction: Float?,
    compact: Boolean, modifier: Modifier, onOpen: () -> Unit,
) {
    val shape = RoundedCornerShape(if (compact) 14.dp else 18.dp)
    Surface(onClick = onOpen, modifier = modifier.focusRing(shape), shape = shape, color = MaterialTheme.colorScheme.surface) {
        BoxWithConstraints(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            val narrow = maxWidth < 156.dp + 130.dp * LocalDensity.current.fontScale
            Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = if (compact) 6.dp else 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                if (!narrow) {
                    val posterSize = if (compact) Modifier.size(39.dp, 52.dp) else Modifier.size(60.dp, 80.dp)
                    PosterImage(poster, null, posterSize, cornerRadius = if (compact) 6.dp else 10.dp)
                }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    val label = uiText(R.string.preview_continue)
                    Text(
                        if (compact) "$label · $subtitle" else label,
                        style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary,
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                    Text(title, fontSize = 16.sp, lineHeight = 20.sp,
                        fontWeight = FontWeight.Bold, maxLines = if (narrow && !compact) 2 else 1, overflow = TextOverflow.Ellipsis)
                    if (!compact) {
                        Text(subtitle, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    if (fraction != null) LinearProgressIndicator(progress = { fraction.coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth())
                }
                Icon(Icons.Default.PlayArrow, uiText(R.string.preview_resume_hint),
                    Modifier.background(MaterialTheme.colorScheme.primary, YummyRadii.actionShape).padding(8.dp),
                    tint = MaterialTheme.colorScheme.onPrimary)
            }
        }
    }
}
