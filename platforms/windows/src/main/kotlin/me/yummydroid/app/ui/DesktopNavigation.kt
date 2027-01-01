package me.yummydroid.app.ui

import androidx.compose.animation.core.tween
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.focusGroup
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.onFocusEvent
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.key.*
import androidx.compose.ui.input.pointer.*
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalInputModeManager
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import me.yummydroid.app.BrowseSection
import me.yummydroid.app.LibrarySection

// Each Compose dialog has its own focus owner. Let the focused control (notably a
// text editor) handle an arrow first, then navigate within this particular owner.
internal fun Modifier.navigationFocusBoundary(enabled: Boolean = true): Modifier =
    if (enabled) desktopDirections() else this

internal fun Modifier.desktopDirections(): Modifier = composed {
    val focus = LocalFocusManager.current
    val input = LocalInputModeManager.current
    onKeyEvent { event ->
        if (event.type != KeyEventType.KeyDown || !event.unmodified()) return@onKeyEvent false
        val direction = when (event.key) {
            Key.DirectionLeft -> FocusDirection.Left
            Key.DirectionRight -> FocusDirection.Right
            Key.DirectionUp -> FocusDirection.Up
            Key.DirectionDown -> FocusDirection.Down
            else -> return@onKeyEvent false
        }
        input.requestInputMode(InputMode.Keyboard)
        focus.moveFocus(direction)
    }
}

internal fun KeyEvent.isDesktopBack() = key == Key.Escape || isAltPressed && key == Key.DirectionLeft

// Each modal gets the same gesture, but dispatches to its own Back action.
// Consume the press before a child can start a drag or show its context menu.
@OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
internal fun Modifier.secondaryClickBack(onBack: () -> Unit): Modifier = composed {
    val back by rememberUpdatedState(onBack)
    pointerInput(Unit) {
        awaitPointerEventScope {
            var pressed = false
            while (true) {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                if (event.button != PointerButton.Secondary) continue
                val trigger = pressed && event.type == PointerEventType.Release
                pressed = event.type == PointerEventType.Press
                event.changes.forEach { it.consume() }
                if (trigger) back()
            }
        }
    }
}

private val DesktopState.acceptsNavigation: Boolean
    get() = !initializing && !hasBlockingDialog

private fun DesktopState.hasHomeItems(): Boolean = when (section) {
    BrowseSection.Downloads -> downloads.tasks.isNotEmpty() || !downloads.recordings.isNullOrEmpty()
    BrowseSection.Schedule -> !scheduleDay?.items.isNullOrEmpty()
    else -> items.isNotEmpty()
}

// Key, mouse and toolbar Back all use the same mounted viewport. Route changes cancel
// the animation, and moving focus outside the scroller prevents bring-into-view from undoing it.
@Composable
internal fun rememberDesktopBack(
    state: DesktopState, navigation: DesktopNavigation, detailsScroll: ScrollState, pager: BrowsePagerRuntime,
): () -> Unit = key(state.recommendations?.grid ?: state.grid, state.selected, state.mainPage) {
    val scope = rememberCoroutineScope()
    val grid = if (state.section == BrowseSection.Downloads) navigation.downloadsGrid else state.grid
    remember(scope, navigation, detailsScroll, grid, pager) {
        var returning: Job? = null
        val back: () -> Unit = {
            if (state.acceptsNavigation && returning?.isActive != true) {
                state.back(
                    viewport = pager.backState,
                    scrollTitle = {
                        if (state.details == null || detailsScroll.value == 0) false else {
                            returning = scope.launch {
                                detailsScroll.animateScrollTo(0, tween(240))
                                if (state.detailsScroll === detailsScroll) navigation.titleHeading.requestFocusSafely()
                            }
                            true
                        }
                    },
                    scrollHome = rootHomeScroll(
                        state.section, grid,
                        populated = state.hasHomeItems(),
                    ) {
                        navigation.toolbarEntry(state).requestFocus()
                        returning = scope.launch { grid.animateScrollToItem(0) }
                        true
                    },
                )
            }
        }
        back
    }
}

internal val DesktopState.shelfPage: ClientShelfPage
    get() = ClientShelfPage(
        section.takeUnless { onListPage && currentPage?.primarySection == null },
        browseControls, offline = context.offline, visible = !initializing && visibleTitle == null,
    )

internal fun Modifier.desktopShortcuts(state: DesktopState, back: () -> Unit): Modifier = onKeyEvent { event ->
    when {
        !state.acceptsNavigation -> false
        event.isDesktopBack() -> {
            if (event.type == KeyEventType.KeyUp) back()
            true
        }
        event.type != KeyEventType.KeyDown -> false
        else -> state.handleShelfShortcut(event)
    }
}

private fun DesktopState.handleShelfShortcut(event: KeyEvent): Boolean {
    when (event.key) {
        Key.F -> {
            if (!event.isCtrlPressed || !shelfPage.searchable) return false
            panel = DesktopPanel.Search
        }
        Key.F5 -> reload()
        else -> return false
    }
    return true
}

// Changing the layout can remove the focused control while leaving the route intact.
// Only recover after this route had focus, so initial focus and dialogs keep their own targets.
internal fun Modifier.recoverDesktopFocus(state: DesktopState, navigation: DesktopNavigation): Modifier = composed {
    var focused by remember(navigation, state.selected, state.mainPage) { mutableStateOf<Boolean?>(null) }
    if (focused == false && state.acceptsNavigation) {
        LaunchedEffect(navigation, state.selected) {
            withFrameNanos { }
            if (focused == false) navigation.recoverRouteFocus(state)
        }
    }
    onFocusEvent {
        if (it.hasFocus || focused != null) focused = it.hasFocus
    }.focusGroup()
}

private fun DesktopNavigation.recoverRouteFocus(state: DesktopState) {
    if (gridTabs.hasPending || selectionFor(state).opened != null) return
    if (state.visibleTitle != null) {
        if (state.detailsScroll.value == 0) titleHeading.requestFocusSafely()
    } else if (state.mainPage != null || !focusCard(state)) {
        toolbarEntry(state).requestFocusSafely()
    }
}

// Survives details and dialogs, resets when the viewer changes or a new list is selected.
internal class DesktopNavigation(
    val gridTabs: GridTabFocus = GridTabFocus(),
    val selection: BrowseGridSelection = BrowseGridSelection(),
) {
    val tabs = BrowseSection.entries.associateWith { FocusRequester() }
    val libraryTabs = LibrarySection.lists.associateWith { FocusRequester() }
    val titleHeading = FocusRequester()
    val content = FocusRequester()
    val resume = FocusRequester()
    val schedule = FocusRequester()
    val downloadsRefresh = FocusRequester()
    val settings = FocusRequester()
    val downloadsGrid = LazyGridState()
    val savedDownload = FocusRequester()
    var returningDownload by mutableStateOf<Long?>(null)
    val cards = GridFocusRequesters()
    var fromResume = false

    fun selectionFor(state: DesktopState) = state.libraryViewport?.selection ?: selection

    fun toolbarEntry(state: DesktopState) = when {
        state.context.offline -> settings
        state.onListPage && state.currentPage?.primarySection == null -> tabs.getValue(state.sections.first())
        else -> tabs.getValue(state.section)
    }

    fun focusCard(state: DesktopState, entering: Boolean = false): Boolean {
        val visible = state.grid.layoutInfo.visibleItemsInfo.filter { it.offset.y + it.size.height > 0 }
        fun mounted(key: Any) = visible.any { it.key == key }
        return requestBrowseFocus(
            section = state.section,
            schedule = schedule.takeIf { entering && mounted("schedule") },
            downloadsRefresh = downloadsRefresh.takeIf { entering && state.shelfPage.section == BrowseSection.Downloads },
            savedCard = selectionFor(state).last?.takeIf { mounted(it) }?.let(cards::get),
            fromResume = fromResume,
            resume = resume.takeIf { mounted("resume") },
            firstCard = visible.firstNotNullOfOrNull { cards[it.key] },
            request = FocusRequester::requestFocusSafely,
            content = { entering && content.requestFocus() },
        )
    }

    fun enter(state: DesktopState): Boolean {
        if (state.mainPage != null) return content.requestFocus()
        state.recommendations?.let { it.enter(); return true }
        if (state.list == CatalogTarget.Library) return libraryTabs.getValue(state.library.section).requestFocusSafely()
        return focusCard(state, entering = true)
    }
}

@Composable
internal fun DesktopNavigationEffect(navigation: DesktopNavigation, state: DesktopState) {
    val input = LocalInputModeManager.current
    LaunchedEffect(navigation, state.initializing, state.selected, state.mainPage, state.visibleTitle != null && !state.loading) {
        if (state.initializing) return@LaunchedEffect
        input.requestInputMode(InputMode.Keyboard)
        if (!navigation.prepareRouteFocus(state)) return@LaunchedEffect
        withFrameNanos { }
        if (state.selected != null) {
            // Loaded details give their primary action focus themselves.
            if (state.details?.videos.isNullOrEmpty()) navigation.titleHeading.requestFocusSafely()
        } else {
            navigation.restoreListFocus(state)
        }
    }
}

private fun DesktopNavigation.prepareRouteFocus(state: DesktopState): Boolean {
    // An explicit return belongs to the mounted grid. A remembered selection alone
    // does not imply a return when the user selected a tab on the toolbar.
    if (state.selected == null) {
        if (gridTabs.hasPending) return false
        if (selectionFor(state).opened != null && state.items.isNotEmpty()) return false
    }
    if (state.mainPage != null) {
        // Lists restore the selected card after layout. Give loading and error states a safe target now.
        toolbarEntry(state).requestFocusSafely()
        return false
    }
    // A restored row can claim focus without pulling the heading back into view.
    if (state.selected != null) return state.detailsScroll.value <= 0
    return state.recommendations?.focus == null && state.list != CatalogTarget.Feed
}

private suspend fun DesktopNavigation.restoreDownloadFocus(state: DesktopState): Boolean {
    if (returningDownload == null) return false
    val restored = state.section == BrowseSection.Downloads &&
        restoreBrowseFocusAfterLayout(attempts = 4) { savedDownload.requestFocusSafely() }
    returningDownload = null
    return restored
}

private suspend fun DesktopNavigation.restoreListFocus(state: DesktopState) {
    if (restoreDownloadFocus(state)) return
    if (fromResume && restoreBrowseFocusAfterLayout(attempts = 4) { focusCard(state) }) return
    if (state.list == CatalogTarget.Library && state.panel == null && enter(state)) return
    toolbarEntry(state).requestFocusSafely()
}

// Compose Desktop registers the focus target of the control itself.
@Suppress("UNUSED_PARAMETER")
internal fun Modifier.navigationFocusTarget(
    enabled: Boolean = true, textInput: Boolean = false, onHorizontalExit: (() -> Boolean)? = null,
): Modifier = this

internal fun Modifier.navigationKeyPolicy(policy: (KeyEvent) -> Boolean): Modifier =
    onPreviewKeyEvent { it.unmodified() && policy(it) }
