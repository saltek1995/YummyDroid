package me.yummydroid.app.ui

import androidx.compose.runtime.*
import java.awt.Desktop
import java.net.URI
import me.yummydroid.app.data.DEFAULT_SITE_BASE_URL

@Composable
internal fun DesktopSiteMenu(
    state: DesktopState,
    navigation: DesktopAccountNavigation,
    openExternal: (URI) -> Unit = { Desktop.getDesktop().browse(it) },
    close: () -> Unit,
) = key(navigation, state.sessionRevision) {
    val revision = state.sessionRevision
    var browserFailed by remember { mutableStateOf(false) }
    ClientSiteMenu(
        dismiss = close,
        preferred = navigation.preferredMenuAction, scroll = navigation.menuScroll,
        isCurrent = {
            state.accountNavigation === navigation && navigation.pages.isEmpty() && state.sessionRevision == revision
        },
        catalog = SiteMenuCatalog(state.screen.route(state.currentPage), state.section, state.loading, state::reload),
        browserFailed = browserFailed,
        rememberSelection = {
            navigation.preferredMenuAction = it
            browserFailed = false
        },
        navigation = SiteMenuNavigation(
            openCatalog = { state.openSiteList(navigation, it) },
            openCommunity = { navigation.show(it.accountPage()) },
            openBrowser = { path ->
                browserFailed = runCatching {
                    openExternal(URI(sitePageUrl(DEFAULT_SITE_BASE_URL, path)))
                }.isFailure
            },
        ),
        loadRandom = { offset, limit -> state.catalog.siteTitles(SiteMenuAction.Random, state.token, offset, limit) },
        openAnime = { state.openFromAccount(it, navigation) },
    )
}
