package me.yummydroid.app.ui

import me.yummydroid.app.contentContext

import me.yummydroid.app.BrowseSection

import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import me.yummydroid.app.PersonalFeedStorage
import me.yummydroid.app.FullscreenBackHandler
import me.yummydroid.app.data.YummyAnimeRepository
import me.yummydroid.app.data.getSiteCatalogPage
import me.yummydroid.app.data.publicTitleLists
import me.yummydroid.app.R
import me.yummydroid.app.YummyDroidUiState

@Composable
internal fun rememberCatalogNavigation(
    state: YummyDroidUiState,
    modal: YummyDroidAppModalState,
    titleVisits: Map<Long, List<Int>>,
): CatalogNavigation = key(state.auth.profile?.id, state.contentSessionRevision, state.forcedOfflineMode) {
    val visits by rememberUpdatedState(titleVisits)
    rememberSaveable(saver = listSaver<CatalogNavigation, CatalogEntry>(
        save = { it.stack }, restore = { CatalogNavigation(modal, it) { visits } },
    )) { CatalogNavigation(modal) { visits } }
}

private class CatalogFrame(
    val state: YummyDroidUiState,
    val actions: YummyDroidAppActions,
    val navigation: CatalogNavigation,
    val owner: AppScreenKey,
    val runtime: YummyDroidAppLayerRuntime,
    val menu: (() -> Unit)?,
)

private val LocalCatalogFrame = compositionLocalOf<CatalogFrame?> { null }

@Composable
internal fun hasCatalogFrame(): Boolean = LocalCatalogFrame.current != null

@Composable
private fun CatalogBackHandler(navigation: CatalogNavigation?, onBack: () -> Unit) {
    val active = LocalUiControlEffectsEnabled.current
    val currentBack by rememberUpdatedState(onBack)
    if (active && navigation != null) {
        DisposableEffect(navigation) {
            val handler: () -> Unit = { currentBack() }
            navigation.backHandler = handler
            onDispose { if (navigation.backHandler === handler) navigation.backHandler = null }
        }
    }
    if (navigation == null) FullscreenBackHandler(LocalActivity.current?.window, enabled = active) { currentBack() }
}

@Composable
internal fun CatalogPage(
    title: String, onBack: () -> Unit, pageTools: ShelfPageTools? = null,
    content: @Composable (Dp) -> Unit,
) {
    val frame = LocalCatalogFrame.current
    CatalogBackHandler(frame?.navigation, onBack)
    Box(Modifier.fillMaxSize().semantics { paneTitle = title }) {
        if (frame == null) {
            Column(Modifier.fillMaxSize()) {
                if (pageTools == null) {
                    Text(title, Modifier.padding(12.dp), style = MaterialTheme.typography.titleMedium)
                } else Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
                    ShelfToolbarCaption(title, Modifier.weight(1f), pageTools.count)
                    ShelfPageButtons(pageTools, Modifier.width(ToolbarTarget))
                }
                BoxWithConstraints(Modifier.weight(1f).fillMaxSize()) { content(maxWidth) }
            }
        } else {
            CatalogPageChrome(
                title = title, state = frame.state, onMenu = frame.menu, pageTools = pageTools,
                owner = frame.owner, recoveryNonce = frame.runtime.activeLayerFocusRequestNonce,
                onSettings = frame.runtime.onOpenSettings,
                onProfile = if (frame.state.auth.profile != null || frame.state.forcedOfflineMode)
                    frame.runtime.onOpenProfile else frame.runtime.onOpenLogin,
                onSection = { section ->
                    frame.navigation.reset()
                    frame.actions.onBrowseSectionChange(section)
                },
                content = content,
            )
        }
    }
}

@Composable
internal fun CatalogDestination(
    entry: CatalogEntry,
    state: YummyDroidUiState,
    runtime: YummyDroidAppLayerRuntime,
    nav: CatalogNavigation,
    active: Boolean,
) {
    val repository = LocalCommunity.current?.repository
    val actions = runtime.actions
    val viewer = state.auth.profile?.id
    val returnToMenu = LocalSiteMenuReturn.current
    val open: (Long) -> Unit = { id ->
        if (nav.isCurrent(entry) && !nav.showOwner(entry, id)) actions.onOpenAnime(id)
    }
    val back: () -> Unit = {
        nav.close(entry) { item -> returnToMenu?.value = item }
    }
    val showMenu = if (repository != null && state.contentContext().canUseSite()) {
        rememberSiteMenu(
            active = active, repository = repository, viewer = viewer,
            revision = state.contentSessionRevision, navigation = nav, openAnime = open,
        )
    } else null
    val frame = CatalogFrame(
        state, actions, nav, entry.owner?.let { AppScreenKey.Details(it) } ?: AppScreenKey.Home, runtime,
        showMenu?.let { show -> { show(entry.menu ?: SiteMenuAction.Home) } },
    )
    CompositionLocalProvider(LocalCatalogFrame provides frame, LocalOpenCommunityAnime provides open) {
        frame.DestinationContent(entry, repository, open, back)
    }
}

@Composable
private fun CatalogFrame.DestinationContent(
    entry: CatalogEntry,
    repository: YummyAnimeRepository?,
    open: (Long) -> Unit,
    back: () -> Unit,
) {
    val context = LocalContext.current
    val viewer = state.auth.profile?.id
    val nav = navigation
    ClientCatalog(
        entry = entry, context = state.contentContext(), repositoryAvailable = repository != null, back = back,
        library = { profile -> LibraryPage(entry, repository, profile, open, back) },
        subscriptions = {
            ProfileSubscriptionsDialog(
                state.globalSubscriptions, open, actions.onUnsubscribeVideoSubscription,
                actions.onRefreshVideoSubscriptions, back,
            )
        },
        feed = {
            PersonalFeedDialog(
                state, checkNotNull(repository), remember(context) { PersonalFeedStorage(context) },
                actions.onLoadLibraryHistory, open, runtime.onOpenLogin, back,
                entry = entry, onOpenPrimary = actions.onBrowseSectionChange,
            )
        },
        recommendations = {
            val recent = remember(entry) {
                (state.historyProgress.values.asSequence() + listOfNotNull(state.shelfResume))
                    .recentRecommendationSource()
            }
            HomeRecommendationsDialog(checkNotNull(repository), viewer, recent, back, open)
        },
        collection = { id ->
            CollectionDialog(
                id = id, initialTitle = uiText(R.string.community_collections), repository = checkNotNull(repository),
                viewerId = viewer, onVoted = {}, onChanged = {}, onOpenAnime = open, onDismiss = back,
            )
        },
        userCollections = { id -> UserCollections(checkNotNull(repository), id, open, back) },
        collections = { id -> CommunityCollections(checkNotNull(repository), id, open, back) },
        community = { target, id ->
            CommunityCatalogPage(checkNotNull(repository), entry, nav, target, id, viewer, back)
        },
        selection = { target ->
            SiteCatalogDialog(target, { query ->
                checkNotNull(repository).getSiteCatalogPage(viewer, query.filters, query.offset, query.limit)
            }, open, back, session = nav.selection(entry))
        },
        userTitles = { UserTitlesPage(repository, entry, nav, viewer, open, back) },
    )
}

@Composable
private fun CatalogFrame.LibraryPage(
    entry: CatalogEntry,
    repository: YummyAnimeRepository?,
    profile: Long,
    open: (Long) -> Unit,
    back: () -> Unit,
) {
    LibraryDialog(
        state = state, onOpenAnime = open, onDismiss = back,
        initialSection = entry.initialLibrarySection,
        onOpenCatalog = {
            navigation.reset()
            actions.onBrowseSectionChange(BrowseSection.Catalog)
        },
        loadPage = if (repository == null || state.forcedOfflineMode) null else { filters, offset, limit ->
            repository.getLibraryPage(profile, filters, offset, limit)
        },
        onLibraryIndex = actions.onLibraryIndex,
        onLibraryMarkChanged = actions.onLibraryMarkChanged,
    )
}

@Composable
private fun CommunityCatalogPage(
    source: YummyAnimeRepository, entry: CatalogEntry, nav: CatalogNavigation,
    target: CatalogTarget, id: Long?, viewer: Long?, back: () -> Unit,
) {
    val session = remember(nav, entry) { nav.communitySession(entry) }
    when (target) {
        CatalogTarget.Videos -> CommunityBloggers(source, viewer, back, session)
        CatalogTarget.TitleVideos -> AnimeBloggerVideos(source, checkNotNull(id), viewer, back, session)
        CatalogTarget.News, CatalogTarget.Reviews -> ReadingBrowser(
            source, news = target == CatalogTarget.News, ownerId = id,
            session = session, onDismiss = back,
        )
        CatalogTarget.TitleNews, CatalogTarget.TitleReviews -> ReadingBrowser(
            source, news = target == CatalogTarget.TitleNews, animeId = checkNotNull(id),
            session = session, onDismiss = back,
        )
        else -> error("Not a community page: $target")
    }
}

@Composable
private fun UserTitlesPage(
    repository: YummyAnimeRepository?, entry: CatalogEntry, nav: CatalogNavigation,
    viewer: Long?, open: (Long) -> Unit, back: () -> Unit,
) {
    val owner = checkNotNull(entry.id)
    val lists = remember(repository, viewer) { checkNotNull(repository).publicTitleLists(viewer) }
    val library = PeopleLibrary(lists, open)
    val title = entry.userList?.localizedTitle() ?: cardFavoritesLabel()
    CatalogPage(title, back) {
        val selected = nav.userList(entry)
        if (selected == null) library.RestoreTitles(owner, entry.userList, title)
        else library.Titles(selected)
    }
}
