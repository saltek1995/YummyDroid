package me.yummydroid.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.AccountCircle
import androidx.compose.material.icons.filled.CalendarMonth
import androidx.compose.material.icons.filled.FileDownload
import androidx.compose.material.icons.filled.FilterList
import androidx.compose.material.icons.filled.GridView
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.MoreHoriz
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Badge
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import me.yummydroid.app.BrowseSection
import me.yummydroid.app.R
import me.yummydroid.app.ui.components.focusRing
import me.yummydroid.app.ui.theme.YummyRadii

private fun Modifier.toolbarSlot(pitch: Dp) = width(pitch).wrapContentWidth().width(ToolbarTarget)

@Composable
internal fun ClientToolbar(
    layout: ClientToolbarLayout,
    title: String,
    onExitDown: () -> Boolean,
    sections: @Composable (Modifier, SectionGap?) -> Unit,
    captionOverlay: @Composable BoxScope.() -> Unit = {},
    windowControls: @Composable (Modifier) -> Unit = {},
) {
    val actions = layout.actions
    val split = layout.split
    val slot = Modifier.toolbarSlot(layout.pitch)

    @Composable
    fun RowScope.Caption() {
        val safeWidth = split?.captionWidth
        val alignment = when {
            safeWidth == null -> Alignment.Center
            split.captionAtEnd -> Alignment.CenterEnd
            else -> Alignment.CenterStart
        }
        Box(Modifier.weight(1f).height(ToolbarTarget), contentAlignment = alignment) {
            if (actions.visible && (safeWidth == null || safeWidth >= 36.dp)) {
                ShelfToolbarCaption(
                    title,
                    if (safeWidth == null) Modifier.fillMaxWidth() else Modifier.width(safeWidth),
                    count = actions.pageTools?.count,
                )
            }
            captionOverlay()
        }
    }

    Column(Modifier.fillMaxWidth()) {
        if (layout.separateControls) {
            Row(
                Modifier.fillMaxWidth().padding(start = layout.gutter, end = layout.controlEnd, top = 5.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Caption()
                windowControls(Modifier.toolbarSlot(layout.controlPitch))
            }
        }
        val scroll = if (layout.scrollWidth != null) {
            val scrolling = Modifier.horizontalScroll(rememberScrollState())
            if (actions.onBack != null) scrolling.width(layout.scrollWidth) else scrolling
        } else Modifier
        Row(
            Modifier.fillMaxWidth()
                .padding(start = split?.start ?: 0.dp, end = split?.end ?: 0.dp)
                .padding(start = layout.start, end = layout.end, top = layout.vertical, bottom = layout.bottomPadding)
                .then(scroll).browseTopBarExitDown(onExitDown),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(layout.spacing),
        ) {
            CompositionLocalProvider(LocalDensity provides layout.rowDensity) {
                if (actions.onBack != null) {
                    val back = if (actions.visible) slot else Modifier.width(ToolbarTarget)
                    ToolbarButton(
                        Icons.AutoMirrored.Filled.ArrowBack, uiText(R.string.ui_back),
                        actions.backFocus?.let { back.focusRequester(it) } ?: back, onClick = actions.onBack,
                    )
                }
                if (actions.visible && layout.topTabs && layout.sections > 0) {
                    val gap = split?.sectionGap
                    sections(Modifier.width(layout.pitch * layout.sections + (gap?.width ?: 0.dp)), gap)
                }
                if (layout.separateControls) Spacer(Modifier.weight(1f))
                else if (layout.showCaption && !layout.captionAfterFirst) Caption()
                if (actions.visible) {
                    ShelfToolbarActions(
                        actions, slot, layout.hideSearch,
                        searchSlot = if (layout.expandedSearch) Modifier.weight(1f) else null,
                    ) { index ->
                        when {
                            layout.captionAfterFirst && index == 1 -> Caption()
                            split?.beforeCamera == index && split.toolGap > 0.dp ->
                                Spacer(Modifier.width(split.toolGap))
                            index == layout.spacerBefore -> Spacer(Modifier.weight(1f))
                        }
                    }
                }
                if (!layout.separateControls) windowControls(slot)
            }
        }
    }
}

internal fun BrowseSection.sectionIcon() = when (this) {
    BrowseSection.Catalog -> Icons.Default.GridView
    BrowseSection.History -> Icons.Default.History
    BrowseSection.Schedule -> Icons.Default.CalendarMonth
    BrowseSection.Downloads -> Icons.Default.FileDownload
}

@Composable
internal fun ShelfSectionActions(
    sections: List<BrowseSection>,
    activeSection: BrowseSection?,
    requesters: Map<BrowseSection, FocusRequester>,
    downloadCount: Int,
    modifier: Modifier,
    onEnterContent: () -> Unit,
    onSelect: (BrowseSection) -> Unit,
    gap: SectionGap? = null,
    captionHeight: Dp = 0.dp,
    position: () -> Float = { activeSection?.let { sections.indexOf(it).toFloat() } ?: 0f },
) {
    if (sections.isEmpty()) return
    val labeled = captionHeight > 0.dp
    Box(modifier.height(ToolbarTarget + captionHeight)) {
        val track = Modifier.matchParentSize()
        Row(track.sectionBackdrop(position, sections.size, MaterialTheme.colorScheme, gap, labeled, highlight = activeSection != null)) {
            sections.forEachIndexed { index, section ->
                if (gap != null && gap.before == index) Spacer(Modifier.width(gap.width))
                val isCurrent = section == activeSection
                val requester = requesters[section]
                Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                    val target = if (labeled) Modifier.fillMaxWidth() else Modifier.width(ToolbarTarget)
                    ToolbarButton(
                        section.sectionIcon(), section.sectionTitle(),
                        if (requester != null) target.focusRequester(requester) else target,
                        sectionButton = true, selected = isCurrent, captionHeight = captionHeight,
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

@Composable
internal fun ShelfToolbarCaption(label: String?, modifier: Modifier, count: Int? = null) {
    Row(
        modifier.height(ToolbarTarget).padding(horizontal = 3.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (label != null) {
            Text(label, Modifier.weight(1f, fill = false), color = MaterialTheme.colorScheme.primary, maxLines = 1,
                overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleMedium,
                autoSize = TextAutoSize.StepBased(12.sp, 17.sp))
        }
        if (count != null) ShelfListCount(count)
    }
}

@Composable
internal fun BrowseSection.sectionTitle(forOrder: Boolean = false): String = uiText(
    when (this) {
        BrowseSection.Catalog -> if (forOrder) R.string.ui_browse_catalog else R.string.preview_catalog
        BrowseSection.History -> if (forOrder) R.string.ui_browse_history else R.string.preview_history
        BrowseSection.Schedule -> if (forOrder) R.string.ui_browse_schedule else R.string.preview_schedule
        BrowseSection.Downloads -> if (forOrder) R.string.ui_browse_downloads else R.string.ui_downloads
    },
)

@Composable
internal fun featuredContinueLabel(): String = uiText(R.string.preview_continue)

@Composable
internal fun featuredEpisodeLabel(episode: String): String = uiText(R.string.preview_episode, episode)

@Composable
internal fun featuredResumeHint(): String = uiText(R.string.preview_resume_hint)

@Composable
private fun RowScope.ShelfToolbarActions(
    actions: ClientToolbarActions, modifier: Modifier, hideSearch: Boolean, searchSlot: Modifier?,
    beforeTool: @Composable RowScope.(Int) -> Unit,
) = with(actions) {
    val settingsSlot = settingsFocus?.let { modifier.focusRequester(it) } ?: modifier
    var index = 0
    if (!offline && !hideSearch) {
        beforeTool(index++)
        ToolbarButton(Icons.Default.Search, uiText(R.string.ui_search), searchSlot ?: modifier, activeSearch, catalogEnabled,
            expanded = searchSlot != null, onClick = onSearch)
        beforeTool(index++)
        ToolbarButton(Icons.Default.FilterList, uiText(R.string.ui_filters), modifier,
            filterCount > 0, catalogEnabled, filterCount, onClick = onFilters)
    }
    pageTools?.let { tools ->
        val first = index
        ShelfPageButtons(tools, modifier) { offset -> beforeTool(first + offset) }
        index += tools.slots
    }
    if (onShortcuts != null) {
        beforeTool(index++)
        ToolbarButton(Icons.Default.MoreHoriz, uiText(R.string.home_shortcuts), modifier, onClick = onShortcuts)
    }
    if (onRefreshHistory != null) {
        beforeTool(index++)
        ToolbarButton(Icons.Default.Refresh, uiText(R.string.ui_refresh_history), modifier, busy = historyRefreshing) {
            if (!historyRefreshing) onRefreshHistory()
        }
    }
    beforeTool(index++)
    ToolbarButton(Icons.Default.Settings, uiText(R.string.ui_settings), settingsSlot, onClick = onSettings)
    beforeTool(index)
    val accountLabel = when {
        offline -> uiText(R.string.ui_available_offline)
        profile != null -> uiText(R.string.ui_profile)
        else -> uiText(R.string.ui_account)
    }
    ToolbarButton(Icons.Default.AccountCircle, accountLabel, modifier,
        count = if (offline) 0 else profile?.toolbarUnreadCount ?: 0, onClick = onProfile)
}

@Composable
internal fun ShelfPageButtons(
    tools: ShelfPageTools, modifier: Modifier, beforeButton: (@Composable (Int) -> Unit)? = null,
) {
    @Composable
    fun Button(item: ShelfPageAction, initial: Boolean) {
        val slot = item.focus?.let { modifier.focusRequester(it) } ?: modifier
        ToolbarButton(item.icon, uiText(item.label), slot.navigationEntryFocus(initial), busy = item.busy) {
            if (!item.busy) item.onClick()
        }
    }
    beforeButton?.invoke(0)
    tools.leading?.let {
        Button(it, tools.focusOnEntry)
        beforeButton?.invoke(1)
    }
    Button(tools.action, tools.focusOnEntry && tools.leading == null)
}

@Composable
internal fun ToolbarButton(
    icon: ImageVector, label: String, modifier: Modifier,
    selected: Boolean = false, enabled: Boolean = true, count: Int = 0,
    sectionButton: Boolean = false, captionHeight: Dp = 0.dp, expanded: Boolean = false, busy: Boolean = false, onClick: () -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    val focusVisible = focused && showsKeyboardFocus()
    val colors = MaterialTheme.colorScheme
    val shape = YummyRadii.actionShape
    ActionHint(label, modifier.height(ToolbarTarget + captionHeight), enabled = !expanded && captionHeight == 0.dp) {
        Box(Modifier.fillMaxSize().onFocusChanged { focused = it.hasFocus }) {
            val interaction = remember { MutableInteractionSource() }
            val hovered by interaction.collectIsHoveredAsState()
            val pressed by interaction.collectIsPressedAsState()
            Surface(
                shape = shape,
                modifier = Modifier.matchParentSize().focusRing(shape, enabled)
                    .then(if (sectionButton) Modifier.semantics { this.selected = selected } else Modifier)
                    .clickable(
                        interactionSource = interaction, indication = null, enabled = enabled,
                        role = if (sectionButton) Role.Tab else Role.Button, onClick = onClick,
                    ),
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
                        val plate = if (expanded) Modifier.fillMaxWidth().height(SectionButtonSize) else Modifier.size(SectionButtonSize)
                        Box(plate
                            .background(if (selected || focusVisible) colors.primary else colors.surface.copy(alpha = 0.87f), shape)
                            .border(1.dp, colors.onSurface.copy(alpha = 0.1f), shape))
                    }
                    if (focusVisible) Box(Modifier.matchParentSize().border(2.dp, colors.onSurface, shape))
                    if (enabled && (pressed || hovered)) {
                        val plate = if (expanded) Modifier.fillMaxWidth().height(SectionButtonSize) else Modifier.size(SectionButtonSize)
                        Box(plate.background(colors.onSurface.copy(alpha = if (pressed) .16f else .08f), shape))
                    }
                    when {
                        captionHeight > 0.dp -> Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Box(Modifier.height(ToolbarTarget), contentAlignment = Alignment.Center) {
                                Icon(icon, label, Modifier.size(24.dp))
                            }
                            Text(
                                label, Modifier.height(captionHeight).clearAndSetSemantics { },
                                color = if (selected) colors.primary else colors.onSurfaceVariant,
                                style = MaterialTheme.typography.labelMedium, lineHeight = 16.sp,
                                maxLines = 1, overflow = TextOverflow.Ellipsis,
                                autoSize = TextAutoSize.StepBased(10.sp, 12.sp),
                            )
                        }
                        expanded -> Row(
                            Modifier.fillMaxWidth().padding(horizontal = 12.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(icon, label, Modifier.size(22.dp))
                            Text(label, Modifier.clearAndSetSemantics { }, style = MaterialTheme.typography.labelLarge,
                                color = if (focusVisible || selected) colors.onPrimary else colors.onSurfaceVariant,
                                maxLines = 1, overflow = TextOverflow.Ellipsis, autoSize = TextAutoSize.StepBased(11.sp, 14.sp))
                        }
                        busy -> CircularProgressIndicator(
                            Modifier.size(20.dp).semantics { contentDescription = label },
                            color = LocalContentColor.current, strokeWidth = 2.dp,
                        )
                        else -> Icon(icon, label, Modifier.size(24.dp))
                    }
                }
            }
            count.notificationBadgeText()?.let { text ->
                Badge(Modifier.align(Alignment.TopEnd)) { Text(text) }
            }
        }
    }
}

internal fun Int.notificationBadgeText(): String? {
    return takeIf { it > 0 }?.let { count ->
        if (count > 99) "99+" else count.toString()
    }
}
