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
            if (!state.initializing && !state.hasBlockingDialog && returning?.isActive != true) {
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
                        populated = when (state.section) {
                            BrowseSection.Downloads -> state.downloads.tasks.isNotEmpty() || !state.downloads.recordings.isNullOrEmpty()
                            BrowseSection.Schedule -> !state.scheduleDay?.items.isNullOrEmpty()
                            else -> state.items.isNotEmpty()
                        },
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
        state.initializing || state.hasBlockingDialog -> false
        event.isDesktopBack() -> {
            if (event.type == KeyEventType.KeyUp) back()
            true
        }
        event.type != KeyEventType.KeyDown -> false
        event.isCtrlPressed && event.key == Key.F && state.shelfPage.searchable -> {
            state.panel = DesktopPanel.Search
            true
        }
        event.key == Key.F5 -> { state.reload(); true }
        else -> false
    }
}

// Changing the layout can remove the focused control while leaving the route intact.
// Only recover after this route had focus, so initial focus and dialogs keep their own targets.
internal fun Modifier.recoverDesktopFocus(state: DesktopState, navigation: DesktopNavigation): Modifier = composed {
    var focused by remember(navigation, state.selected, state.mainPage) { mutableStateOf<Boolean?>(null) }
    if (focused == false && !state.initializing && !state.hasBlockingDialog) {
        LaunchedEffect(navigation, state.selected) {
            withFrameNanos { }
            if (focused != false || navigation.gridTabs.hasPending || navigation.selectionFor(state).opened != null) return@LaunchedEffect
            if (state.visibleTitle != null) {
                if (state.detailsScroll.value == 0) navigation.titleHeading.requestFocusSafely()
            } else if (state.mainPage != null || !navigation.focusCard(state)) navigation.toolbarEntry(state).requestFocusSafely()
        }
    }
    onFocusEvent {
        if (it.hasFocus || focused != null) focused = it.hasFocus
    }.focusGroup()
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
        // An explicit return belongs to the mounted grid. A remembered selection alone
        // does not imply a return when the user selected a tab on the toolbar.
        if (state.selected == null && (navigation.gridTabs.hasPending ||
            navigation.selectionFor(state).opened != null && state.items.isNotEmpty())) return@LaunchedEffect
        if (state.mainPage != null) {
            // Lists restore the selected card after layout. Give loading and error states a safe target now.
            navigation.toolbarEntry(state).requestFocusSafely()
            return@LaunchedEffect
        }
        if (state.selected == null && state.recommendations?.focus != null) return@LaunchedEffect
        if (state.selected == null && state.list == CatalogTarget.Feed) return@LaunchedEffect
        if (state.selected != null && state.detailsScroll.value > 0) {
            // A restored row can claim focus without pulling the heading back into view.
            return@LaunchedEffect
        }
        withFrameNanos { }
        if (state.selected != null) {
            // Loaded details give their primary action focus themselves.
            if (state.details?.videos.isNullOrEmpty()) navigation.titleHeading.requestFocusSafely()
        } else {
            if (navigation.returningDownload != null) {
                val restored = state.section == BrowseSection.Downloads &&
                    restoreBrowseFocusAfterLayout(attempts = 4) { navigation.savedDownload.requestFocusSafely() }
                navigation.returningDownload = null
                if (restored) return@LaunchedEffect
            }
            if (navigation.fromResume) {
                if (restoreBrowseFocusAfterLayout(attempts = 4) { navigation.focusCard(state) }) return@LaunchedEffect
            }
            if (state.list == CatalogTarget.Library && state.panel == null && navigation.enter(state)) return@LaunchedEffect
            navigation.toolbarEntry(state).requestFocusSafely()
        }
    }
}

// Compose Desktop registers the focus target of the control itself.
@Suppress("UNUSED_PARAMETER")
internal fun Modifier.navigationFocusTarget(
    enabled: Boolean = true, textInput: Boolean = false, onHorizontalExit: (() -> Boolean)? = null,
): Modifier = this

internal fun Modifier.navigationKeyPolicy(policy: (KeyEvent) -> Boolean): Modifier =
    onPreviewKeyEvent { it.unmodified() && policy(it) }
