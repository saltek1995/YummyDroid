package me.yummydroid.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpRect
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import me.yummydroid.app.BrowseSection
import me.yummydroid.app.browseControls
import me.yummydroid.app.readyListOrEmpty

// Keep the same composition and player instance when the system's night mode changes.
@Composable
internal fun MediaAppearanceTheme(content: @Composable () -> Unit) {
    val colors = if (isLightAppearance()) shelfColors(me.yummydroid.app.ui.theme.YummyDarkColors)
        else MaterialTheme.colorScheme
    MaterialTheme(colorScheme = colors) {
        CompositionLocalProvider(LocalContentColor provides colors.onSurface, content = content)
    }
}

internal class ShelfHeader(
    val focus: FocusRequester,
    val content: @Composable () -> Unit,
)

internal val LocalShelfHeader = compositionLocalOf<ShelfHeader?> { null }

private val EdgeFade = 28.dp

// Keep the full viewport scrollable. Only the start and end of the list reserve
// space for controls, including when a search adds a second row.
internal val LocalShelfInsets = compositionLocalOf { PaddingValues(0.dp) }

@Composable
internal fun ShelfWindow(
    modifier: Modifier,
    content: @Composable BoxWithConstraintsScope.(start: Dp, end: Dp, obstacles: List<DpRect>) -> Unit,
) {
    val cutouts = windowCutouts()
    var origin by remember { mutableStateOf(Offset.Zero) }
    BoxWithConstraints(modifier.onGloballyPositioned { origin = it.positionInWindow() }) {
        val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
        val density = LocalDensity.current
        val x = with(density) { origin.x.toDp() }
        val y = with(density) { origin.y.toDp() }
        val local = cutouts.map { rect ->
            DpRect(if (rtl) maxWidth - rect.right + x else rect.left - x, rect.top - y,
                if (rtl) maxWidth - rect.left + x else rect.right - x, rect.bottom - y)
        }.filter { it.right > 0.dp && it.left < maxWidth && it.bottom > 0.dp && it.top < maxHeight }
        // A system-provided side inset has no vertical position. It cannot be used as a top offset.
        val sides = local.filter { it.top <= 0.dp && it.bottom >= maxHeight }
        val start = sides.filter { it.left <= 0.dp }.maxOfOrNull { it.right } ?: 0.dp
        val end = sides.filter { it.right >= maxWidth }.maxOfOrNull { maxWidth - it.left } ?: 0.dp
        content(start, end, local.filterNot { it in sides })
    }
}

@Composable
internal fun AdaptiveBrowseHome(
    model: BrowseHomeContentModel,
    callbacks: BrowseHomeContentActions,
    state: BrowseHomeLayoutState,
    actions: BrowseHomeLayoutActions,
) {
    val colors = MaterialTheme.colorScheme
    val phone = usePhoneLayout()
    val resumeFocus = remember { FocusRequester() }
    ShelfWindow(
        Modifier.fillMaxSize().background(colors.background)
            .then(if (phone) Modifier.navigationBarsPadding().imePadding() else Modifier)
            .onFocusChanged { actions.onLayerFocusChanged(it.hasFocus) }.focusGroup(),
    ) { start, end, obstacles ->
        val width = maxWidth - start - end
        val progress = model.state.shelfResume.takeIf { model.state.settings.showResumeBanner(model.isSearching) }
        val pager = state.pager
        val shelf = ClientShelf(
            page = ClientShelfPage(pager.effectiveSection, model.state.browseControls(pager.effectiveSection), model.forcedOfflineMode),
            sections = pager.pagerSections, targets = state.sectionTabFocusRequesters,
            downloadCount = rememberActiveDownloadCount(model.state), select = actions.onSectionSelected,
            nestedPrimaryPage = LocalCatalogNavigation.current?.activePageFor(AppScreenKey.Home)?.primarySection != null,
            enter = {
                val resumeVisible = pager.effectiveSection == BrowseSection.Catalog && progress != null &&
                    (model.state.catalogItems.readyListOrEmpty().isEmpty() ||
                        model.browseCoordinator.catalogGridState.firstVisibleItemIndex == 0)
                requestBrowseFocus(
                    section = pager.effectiveSection, resume = resumeFocus.takeIf { resumeVisible },
                    request = FocusRequester::requestFocusSafely, content = actions.onRequestContentFocus,
                )
            },
            profile = model.state.auth.profile, menu = homeShelfShortcuts(model, callbacks)?.more,
            settings = actions.onOpenSettings, account = actions.onOpenProfile,
            search = actions.onOpenSearch, filters = actions.onOpenFilters, clear = { callbacks.onQueryChange("") },
            refresh = callbacks.onRefresh, refreshing = model.state.historyRefreshing,
            settingsFocus = state.topActionsFocusRequester,
            position = { pager.position },
        )
        val toolbar = ClientToolbarLayout(
            width = width, height = maxHeight, density = LocalDensity.current, sectionCount = pager.pagerSections.size,
            preferTopTabs = useShelfTopTabs(width, maxHeight, model.state.settings.interfaceMode),
            obstacles = obstacles, contentStart = start, windowWidth = maxWidth,
            actions = shelf.actions,
        )
        val topTabs = toolbar.topTabs
        val topInset = toolbar.topInset
        val captionHeight = toolbar.captionHeight
        val bottomInset = toolbar.bottomInset
        val shortLandscape = maxWidth > maxHeight && maxHeight < 420.dp
        val showSections = toolbar.sections > 0
        // The catalog grid remains mounted while another tab is selected. Removing
        // its leading item here would shift every card and invalidate its scroll anchor.
        val latestActions by rememberUpdatedState(actions)
        val latestResume by rememberUpdatedState(callbacks.onResumeFromShelf)
        val header = if (progress != null) {
            remember(resumeFocus, progress, shortLandscape, topTabs) {
                ShelfHeader(resumeFocus) {
                    HomeShelfHeader(
                        progress = progress,
                        compact = shortLandscape,
                        entryFocus = resumeFocus,
                        onExitUp = {
                            if (topTabs) latestActions.onRequestSectionTabsFocus(BrowseSection.Catalog, false)
                            else latestActions.onRequestTopActionsFocus()
                        },
                        onExitDown = { latestActions.onRequestContentFocus() },
                        onOpen = { latestResume(progress.animeId) },
                    )
                }
            }
        } else null
        val insets = shelfInsets(topTabs, showSections, false, topInset, bottomInset, captionHeight)
        Column(
            Modifier.fillMaxWidth().zIndex(1f)
                .shelfShade(top = true)
                .padding(start = start, end = end, top = topInset, bottom = EdgeFade),
        ) {
            shelf.Header(toolbar)
        }
        CompositionLocalProvider(LocalShelfHeader provides header, LocalShelfInsets provides insets) {
            Box(Modifier.fillMaxSize().padding(start = start, end = end)) {
                ClientHomePager(pager, actions.sectionPage)
            }
        }
        shelf.Footer(
            toolbar, Modifier.align(Alignment.BottomCenter).shelfShade(top = false)
                .padding(start = start, end = end, top = EdgeFade, bottom = bottomInset),
        )
    }
}
