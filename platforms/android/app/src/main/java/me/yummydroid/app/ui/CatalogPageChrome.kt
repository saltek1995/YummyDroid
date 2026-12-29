package me.yummydroid.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.withFrameNanos
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import me.yummydroid.app.BrowseSection
import me.yummydroid.app.YummyDroidUiState

@Composable
internal fun CatalogPageChrome(
    title: String,
    owner: AppScreenKey,
    recoveryNonce: Long,
    state: YummyDroidUiState,
    onSection: (BrowseSection) -> Unit,
    onMenu: (() -> Unit)?,
    onSettings: () -> Unit,
    onProfile: () -> Unit,
    onBack: () -> Unit,
    pageTools: ShelfPageTools?,
    content: @Composable (Dp) -> Unit,
) {
    val offline = state.forcedOfflineMode
    val profile = state.auth.profile
    val order = state.settings.savedHomeSectionOrder(profile?.id)
    val sections = remember(profile?.id, offline, order) {
        homeSectionOrder(order, offline).takeIf { it.size > 1 }.orEmpty()
    }
    val downloads = rememberActiveDownloadCount(state)
    val body = remember { FocusRequester() }
    val back = remember { FocusRequester() }
    val controls = LocalAppNavigationController.current
    val enabled = LocalUiControlEffectsEnabled.current
    val input = LocalInputModeManager.current
    val window = LocalView.current
    if (enabled) {
        fun recover() = body.requestFocusSafely() || back.requestFocusSafely()
        DisposableEffect(controls, owner) {
            controls.registerDpadFocusRecoveryHandler(owner, ::recover)
            onDispose { controls.registerDpadFocusRecoveryHandler(owner, null) }
        }
        // Give the selected tab or remembered poster first choice. Empty/loading
        // screens still need a persistent target for the remote.
        LaunchedEffect(controls, owner, recoveryNonce) {
            repeat(2) { withFrameNanos { } }
            if (input.inputMode != InputMode.Touch && controls.ownsFocus(window) && !controls.contentHasFocus) recover()
        }
    }
    val mode = state.settings.interfaceMode
    val phone = usePhoneLayout(mode)
    val density = LocalDensity.current
    val camera = currentTopCutout(rowBottom = ToolbarTarget + 16.dp)
    val safeInsets = WindowInsets.displayCutout.union(WindowInsets(top = camera?.bottom ?: 0.dp))
    BoxWithConstraints(
        Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)
            .windowInsetsPadding(safeInsets)
            .then(if (phone) Modifier.navigationBarsPadding().imePadding() else Modifier),
    ) {
        val pageWidth = maxWidth
        val firstTab = remember { FocusRequester() }
        val targets = remember(sections) { sections.firstOrNull()?.let { mapOf(it to firstTab) }.orEmpty() }
        val shelf = ClientShelf(
            page = ClientShelfPage(null, offline = offline), sections = sections, targets = targets,
            downloadCount = downloads, select = onSection, enter = { body.requestFocusSafely() },
            profile = profile, menu = onMenu, settings = onSettings, account = onProfile,
            back = onBack, backFocus = back, pageTools = pageTools,
        )
        val toolbar = ClientToolbarLayout(
            width = maxWidth, height = maxHeight, density = density, sectionCount = sections.size,
            preferTopTabs = useShelfTopTabs(maxWidth, maxHeight, mode), actions = shelf.actions,
        )
        val bottom = !toolbar.topTabs && sections.isNotEmpty()
        ShelfOverlay(
            modifier = Modifier.fillMaxSize(),
            header = { shelf.Header(toolbar, title) },
            footer = { shelf.Footer(toolbar) },
        ) {
            Box(Modifier.fillMaxSize().focusRequester(body).focusRestorer().focusGroup()) {
                val exitDown: (() -> Boolean)? = if (bottom) firstTab::requestFocusSafely else null
                // The toolbar already measured the usable width inside the safe insets.
                // Only the grids need another measure for their height below the page controls.
                CompositionLocalProvider(LocalCatalogExitDown provides exitDown) { content(pageWidth) }
            }
        }
    }
}
