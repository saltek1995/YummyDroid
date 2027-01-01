package me.yummydroid.app.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import me.yummydroid.app.BrowseSection

@Composable
internal fun DesktopPanels(state: DesktopState, frame: DesktopFrame) {
    val account = state.accountNavigation ?: return
    // Nothing below a full-window page should mount a second focus owner or a backdrop.
    if (account.mainPage != null) {
        ClientAccountDialogs(account) { page, _, _ -> DesktopAccountContent(state, account, page) }
        return
    }
    val close = { if (state.accountNavigation === account) state.closePanel() }
    when (account.panel) {
        DesktopPanel.Search -> CompositionLocalProvider(LocalEditSearchHistory provides state::editSearchHistory) {
            DesktopSearch(
                state.browseControls.criteria.query, state::applySearch, close,
                history = state.browsingHistory,
                searchHistory = state.searchHistory,
            )
        }
        DesktopPanel.Filters -> DesktopFilters(
            state.catalog.api, state.initialFilters, state::applyFilters, close,
            genreTags = state.details?.info?.genreTags.orEmpty(), history = state.browsingHistory,
            saved = state::savedCatalogEntries,
        )
        DesktopPanel.Shortcuts -> if (account.pages.isEmpty()) DesktopSiteMenu(state, account, close = close)
        DesktopPanel.Profile -> if (account.pages.isEmpty()) {
            val revision = state.sessionRevision
            DesktopProfile(
                state.profile, state.signInNotice ?: state.accountNotice,
                { state.logout(revision) }, account::show, close, account.preferredProfileEntry,
                onSiteReturn = { state.recheckSiteSession(revision) },
                menuScroll = account.menuScroll,
            )
        }
        DesktopPanel.Comments -> state.selected?.let { animeId ->
            AnimeDiscussion(state.catalog.api, animeId, state.token, state.profile?.id, account::person, close)
        }
        DesktopPanel.Settings -> DesktopSettings(state, frame, onDismiss = close)
    }
    ClientAccountDialogs(account) { page, _, _ -> DesktopAccountContent(state, account, page) }
}
