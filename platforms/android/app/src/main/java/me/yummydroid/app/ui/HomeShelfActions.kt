package me.yummydroid.app.ui

import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.rememberCoroutineScope
import me.yummydroid.app.CatalogLoad
import me.yummydroid.app.LoadState
import me.yummydroid.app.R
import me.yummydroid.app.data.Anime
import me.yummydroid.app.data.YummyAnimeRepository

internal class HomeShelfShortcuts(val more: () -> Unit)

internal val LocalSiteMenuReturn = compositionLocalOf<MutableState<SiteMenuAction?>?> { null }

@Composable
internal fun homeShelfShortcuts(
    model: BrowseHomeContentModel,
    callbacks: BrowseHomeContentActions,
): HomeShelfShortcuts? {
    val recommendations = homeRecommendationsAction(model, callbacks.onOpenAnime) ?: return null
    val repository = LocalCommunity.current?.repository ?: return null
    val viewer = LocalViewerId.current
    val feed = LocalPersonalFeedOpen.current
    val navigation = LocalCatalogNavigation.current
    val paging = if (model.isSearching) model.state.searchPaging else model.state.featuredPaging
    var catalog by rememberSaveable(viewer, model.state.contentSessionRevision) { mutableStateOf<SiteMenuAction?>(null) }
    val showMenu = rememberSiteMenu(
        active = model.active, repository = repository, viewer = viewer,
        revision = model.state.contentSessionRevision, navigation = navigation,
        catalog = SiteMenuCatalog(
            route = AppScreenKey.Home.route(navigation?.activePageFor(AppScreenKey.Home)),
            section = model.effectiveSection,
            loading = model.state.catalogItems == LoadState.Loading || paging.isLoadingMore ||
                (paging.retainedRefresh && paging.error == null),
            refresh = callbacks.onRefresh,
        ),
        openAnime = callbacks.onOpenAnime,
        fallback = { target ->
            when (target) {
                CatalogTarget.Feed -> feed?.value = true
                CatalogTarget.Recommendations -> recommendations()
                else -> catalog = target.siteAction
            }
        },
    )
    if (model.active) catalog?.let { action ->
        key(viewer, model.state.contentSessionRevision, action) {
            SiteCatalogDialog(
                action = action,
                load = { offset, limit -> repository.siteMenuTitles(action, viewer, offset, limit) },
                open = { id ->
                    catalog = null
                    callbacks.onOpenAnime(id)
                },
                dismiss = {
                    catalog = null
                    showMenu(action)
                },
            )
        }
    }
    return HomeShelfShortcuts { showMenu(SiteMenuAction.entries.first()) }
}

@Composable
internal fun rememberSiteMenu(
    active: Boolean,
    repository: YummyAnimeRepository,
    viewer: Long?,
    revision: Long,
    navigation: CatalogNavigation?,
    openAnime: (Long) -> Unit,
    catalog: SiteMenuCatalog? = null,
    fallback: (CatalogTarget) -> Unit = {},
): (SiteMenuAction) -> Unit = key(viewer, revision) {
    val site = LocalOpenSiteArea.current
    val returnToMenu = LocalSiteMenuReturn.current
    val scroll = rememberScrollState()
    var menu by rememberSaveable { mutableStateOf<SiteMenuAction?>(null) }
    if (active) {
        returnToMenu?.value?.let { item ->
            LaunchedEffect(returnToMenu, item) {
                if (returnToMenu.value != item) return@LaunchedEffect
                menu = item
                returnToMenu.value = null
            }
        }
        menu?.let { preferred ->
            val source = remember(navigation) { navigation?.stack?.lastOrNull() }
            ClientSiteMenu(
                preferred = preferred, scroll = scroll,
                rememberSelection = { menu = it },
                isCurrent = { menu != null && navigation?.stack?.lastOrNull() === source },
                catalog = catalog,
                navigation = SiteMenuNavigation(
                    openCatalog = { target ->
                        menu = null
                        val area = target.menu?.publicArea
                        when {
                            navigation != null -> navigation.open(target, origin = CatalogOrigin.Menu)
                            area != null -> site?.community?.invoke(area)
                            else -> fallback(target)
                        }
                    },
                    openCommunity = { route ->
                        menu = null
                        site?.community?.invoke(route)
                    },
                    openBrowser = { path ->
                        menu = null
                        site?.browser?.invoke(path)
                    },
                ),
                loadRandom = { offset, limit -> repository.siteMenuTitles(SiteMenuAction.Random, viewer, offset, limit) },
                // The selected row belongs to this page. Its menu resumes when the title uncovers it.
                openAnime = openAnime,
                dismiss = { menu = null },
            )
        }
    }
    val show: (SiteMenuAction) -> Unit = { menu = it }
    show
}

@Composable
internal fun SiteCatalogDialog(
    action: SiteMenuAction,
    load: suspend (offset: Int, limit: Int) -> List<Anime>,
    open: (Long) -> Unit,
    dismiss: () -> Unit,
) {
    if (action == SiteMenuAction.Random) {
        RandomTitleDialog(load, open, dismiss)
        return
    }
    SiteCatalogDialog(checkNotNull(action.catalogTarget), { load(it.offset, it.limit) }, open, dismiss)
}

@Composable
internal fun SiteCatalogDialog(
    target: CatalogTarget,
    load: suspend (SiteMenuQuery) -> List<Anime>,
    open: (Long) -> Unit,
    dismiss: () -> Unit,
    session: SiteSelectionSession = remember(target) { SiteSelectionSession(target) },
) {
    val title = uiText(if (target == CatalogTarget.Latest) R.string.personal_feed_latest else checkNotNull(target.menu).labelResource())
    val grid = rememberLazyGridState()
    val scope = rememberCoroutineScope()
    val active = LocalUiControlEffectsEnabled.current
    fun request(action: CatalogLoad) {
        if (active) session.load(scope, action, load)
    }
    LaunchedEffect(session, active) { request(CatalogLoad.Enter) }
    CatalogPage(title, dismiss, session.toolbarTools(::request)) { pageWidth ->
        ClientSiteCatalog(session, pageWidth, grid, active, ::request, open)
    }
}
