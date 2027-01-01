package me.yummydroid.app.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ViewList
import androidx.compose.material.icons.filled.ImportExport
import androidx.compose.material.icons.filled.MoreHoriz
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Tune
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import me.yummydroid.app.ContentContext
import me.yummydroid.app.LibraryPreferences
import me.yummydroid.app.LibrarySection
import me.yummydroid.app.R
import me.yummydroid.app.ui.components.HorizontalScrollEdgeVisibility
import me.yummydroid.app.ui.components.horizontalScrollEdgeContentFade

internal class LibraryTransferAccess(
    val context: ContentContext,
    val pages: LibraryTabPages,
    val dialog: @Composable (dismiss: (Boolean) -> Unit) -> Unit,
)

// One route owns the tab strip, actions, settings, and transitions. The host supplies the
// grid and data source so Android can also show offline entries without a second library UI.
@Composable
internal fun LibraryScreen(
    modifier: Modifier,
    settings: LibraryPreferences,
    section: LibrarySection,
    order: List<LibrarySection>,
    tabs: Map<LibrarySection, FocusRequester>,
    focusTabs: Boolean,
    onRefresh: () -> Unit,
    onSelect: (LibrarySection) -> Unit,
    onEnterGrid: () -> Unit,
    onApply: (LibraryPreferences) -> Unit,
    unfinishedOnly: Boolean = false,
    onUnfinishedChange: (Boolean) -> Unit = {},
    transfer: LibraryTransferAccess? = null,
    content: @Composable (settled: Boolean, enterAdjacent: (Int) -> Boolean) -> Unit,
) {
    var optionsOpen by rememberSaveable { mutableStateOf(false) }
    val access = transfer?.takeIf { it.context.profileId != null && !it.context.offline }
    var transferOpen by rememberSaveable(access?.context) { mutableStateOf(false) }
    val index = order.indexOf(section)
    val motion = rememberTabMotion(index, order.size)
    val settled by remember(motion, index) { derivedStateOf { motion.isSettledAt(index) } }
    fun step(delta: Int, enterGrid: Boolean): Boolean {
        val target = order.getOrNull(index + delta) ?: return false
        onSelect(target)
        if (enterGrid) onEnterGrid()
        return true
    }
    ShelfOverlay(header = {
        LibraryTabs(modifier, motion, section, order, tabs, focusTabs, { optionsOpen = true },
            unfinishedOnly, onUnfinishedChange, if (access != null) ({ transferOpen = true }) else null,
            onRefresh, onSelect, onEnterGrid)
    }) {
        Column(
            Modifier.fillMaxSize()
                .tabSwipe(motion) { step(it, enterGrid = false) }
                .tabPage(motion)
                .tabEdge { step(it, enterGrid = true) },
        ) {
            content(settled) { step(it, enterGrid = true) }
        }
    }
    if (transferOpen && access != null) {
        LibraryTransfer(access, onRefresh) { transferOpen = false }
    }
    if (optionsOpen && section in settings.order) LibraryOptionsDialog(
        settings, section, { onApply(it); optionsOpen = false }, { optionsOpen = false },
    )
}

@Composable
private fun LibraryTransfer(access: LibraryTransferAccess, onRefresh: () -> Unit, close: () -> Unit) {
    access.dialog { imported ->
        close()
        if (imported) {
            access.pages.clear()
            onRefresh()
        }
    }
}

private fun TabMotion.isSettledAt(index: Int) = this.index == index && frame.left == index && frame.right == index

private enum class LibraryMenu { Actions, Sections }

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun LibraryTabs(
    modifier: Modifier,
    motion: TabMotion,
    section: LibrarySection,
    order: List<LibrarySection>,
    tabs: Map<LibrarySection, FocusRequester>,
    focusTabs: Boolean,
    onOptions: () -> Unit,
    unfinishedOnly: Boolean,
    onUnfinishedChange: (Boolean) -> Unit,
    onTransfer: (() -> Unit)?,
    onRefresh: () -> Unit,
    onSelect: (LibrarySection) -> Unit,
    onEnterGrid: () -> Unit,
) {
    val activeTab = remember { BringIntoViewRequester() }
    val actions = remember { FocusRequester() }
    val endKey = if (LocalLayoutDirection.current == LayoutDirection.Rtl) Key.DirectionLeft else Key.DirectionRight
    val scroll = rememberScrollState()
    var menu by rememberSaveable { mutableStateOf<LibraryMenu?>(null) }
    LaunchedEffect(order, section, scroll.viewportSize) {
        withFrameNanos { }
        activeTab.bringIntoView()
    }
    Row(
        modifier,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        LibraryTabStrip(
            motion, order, section, tabs, activeTab, focusTabs, onSelect, onEnterGrid, endKey, actions,
            Modifier.weight(1f)
                .horizontalScrollEdgeContentFade(
                    HorizontalScrollEdgeVisibility(scroll.canScrollBackward, scroll.canScrollForward),
                    edgeWidth = 12.dp,
                )
                .horizontalScroll(scroll).focusGroup(),
        )
        CatalogListAction(
            Icons.Default.MoreHoriz, uiText(R.string.library_actions), { menu = LibraryMenu.Actions },
            Modifier.focusRequester(actions).navigationKeyPolicy { event ->
                event.type == KeyEventType.KeyDown &&
                    (event.key == Key.DirectionDown || (event.key.isHorizontalNavigationKey() && event.key != endKey)) &&
                    tabs.getValue(section).requestFocusSafely()
            },
        )
    }
    LibraryMenuDialog(
        menu, section, order, unfinishedOnly, onUnfinishedChange, onOptions, onTransfer, onRefresh, onSelect,
        show = { menu = it },
    )
}

@Composable
private fun LibraryMenuDialog(
    menu: LibraryMenu?, section: LibrarySection, order: List<LibrarySection>,
    unfinishedOnly: Boolean, onUnfinishedChange: (Boolean) -> Unit, onOptions: () -> Unit,
    onTransfer: (() -> Unit)?, onRefresh: () -> Unit, onSelect: (LibrarySection) -> Unit,
    show: (LibraryMenu?) -> Unit,
) {
    when (menu) {
        LibraryMenu.Actions -> ShelfDialog(
            maxPanelWidth = 360.dp,
            paneTitle = uiText(R.string.library_actions),
            onDismissRequest = { show(null) },
            scrollBody = true,
            confirmButton = null,
            text = {
                Column {
                    DialogMenuRow(Icons.AutoMirrored.Filled.ViewList, uiText(R.string.library_sections), preferred = true) {
                        show(LibraryMenu.Sections)
                    }
                    DialogMenuRow(Icons.Default.Refresh, uiText(R.string.ui_refresh)) {
                        show(null)
                        onRefresh()
                    }
                    if (section == LibrarySection.OfflineHistory) {
                        SettingsSwitchRow(uiText(R.string.history_unfinished), unfinishedOnly, onUnfinishedChange)
                    } else {
                        DialogMenuRow(Icons.Default.Tune, uiText(R.string.library_options)) {
                            show(null)
                            onOptions()
                        }
                    }
                    if (onTransfer != null) {
                        DialogMenuRow(Icons.Default.ImportExport, uiText(R.string.library_transfer)) {
                            show(null)
                            onTransfer()
                        }
                    }
                }
            },
        )
        LibraryMenu.Sections -> SettingsPickerDialog(
            title = uiText(R.string.library_sections),
            options = order,
            selected = section,
            optionTitle = { it.title() },
            onSelected = onSelect,
            onDismiss = { show(null) },
            compact = true,
        )
        null -> Unit
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun LibraryTabStrip(
    motion: TabMotion,
    order: List<LibrarySection>,
    section: LibrarySection,
    tabs: Map<LibrarySection, FocusRequester>,
    activeTab: BringIntoViewRequester,
    focusTabs: Boolean,
    onSelect: (LibrarySection) -> Unit,
    onEnterGrid: () -> Unit,
    endKey: Key,
    actions: FocusRequester,
    modifier: Modifier,
) {
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        order.forEachIndexed { index, tab -> key(tab) {
            val active = tab == section
            CatalogListTab(
                text = tab.title(),
                motion = motion,
                index = index,
                onClick = { onSelect(tab) },
                selected = active,
                modifier = Modifier
                    .then(if (active) Modifier.bringIntoViewRequester(activeTab) else Modifier)
                    .focusRequester(tabs.getValue(tab))
                    .navigationEntryFocus(active && focusTabs, order)
                    .navigationKeyPolicy { event ->
                        if (event.type != KeyEventType.KeyDown) return@navigationKeyPolicy false
                        when (event.key) {
                            Key.DirectionLeft, Key.DirectionRight -> {
                                val next = index + if (event.key == endKey) 1 else -1
                                if (next == order.size) return@navigationKeyPolicy actions.requestFocusSafely()
                                order.getOrNull(next)?.let { target ->
                                    onSelect(target)
                                    tabs.getValue(target).requestFocusSafely()
                                    true
                                } ?: false
                            }
                            Key.DirectionDown -> {
                                onSelect(tab)
                                onEnterGrid()
                                true
                            }
                            else -> false
                        }
                    },
            )
        } }
    }
}

@Composable
internal fun LibrarySection.title(): String = when (this) {
    LibrarySection.All -> uiText(R.string.ui_all)
    LibrarySection.Favorites -> uiText(R.string.ui_favorites)
    LibrarySection.OfflineHistory -> uiText(R.string.ui_browse_history)
    else -> checkNotNull(mark).localizedTitle()
}

@Composable
internal fun LibrarySection.emptyMessage(): String = when (this) {
    LibrarySection.All -> uiText(R.string.library_empty)
    LibrarySection.Favorites -> uiText(R.string.library_favorites_empty)
    else -> uiText(R.string.library_list_empty)
}
