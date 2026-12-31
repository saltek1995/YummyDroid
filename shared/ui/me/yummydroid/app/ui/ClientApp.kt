package me.yummydroid.app.ui

import androidx.compose.runtime.staticCompositionLocalOf
import me.yummydroid.app.CaptchaRetry

import me.yummydroid.app.data.AnimeDetails
import me.yummydroid.app.data.VideoVariant
import me.yummydroid.app.data.SiteHistoryMode
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.key
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.SaveableStateHolder
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusProperties
import me.yummydroid.app.BrowseSection
import me.yummydroid.app.ClientHistoryCommands
import me.yummydroid.app.ContentContext
import me.yummydroid.app.data.AppSettings
import me.yummydroid.app.data.UserAnimeMark

internal val LocalViewerId = compositionLocalOf<Long?> { null }
internal val LocalEpisodeAnime = compositionLocalOf<AnimeDetails?> { null }
internal val LocalTitleHistoryActions = compositionLocalOf<TitleHistoryActions?> { null }
internal val LocalImageNetworkAllowed = compositionLocalOf { true }

// A saved library can restrict an online session, but no nested page can enable an offline one.
@Composable
internal fun imageNetworkAccess(offline: Boolean) =
    LocalImageNetworkAllowed provides (!offline && LocalImageNetworkAllowed.current)

@Composable
internal fun ClientApp(
    settings: AppSettings,
    context: ContentContext,
    marks: Map<Long, UserAnimeMark>,
    title: AnimeDetails?,
    historyMode: SiteHistoryMode,
    onSetEpisodesWatched: (List<VideoVariant>, Boolean) -> Unit,
    content: @Composable () -> Unit,
) {
    val viewer = context.profileId
    val titleHistory = remember(context, title, historyMode, onSetEpisodesWatched) {
        if (title != null && ClientHistoryCommands(context, historyMode).account != null) {
            TitleHistoryActions(title, onSetEpisodesWatched)
        } else null
    }
    AppAppearanceTheme(settings.appearance) {
        CompositionLocalProvider(
            LocalUiLanguage provides settings.clientLanguage,
            LocalContentLanguage provides settings.contentLanguage,
            imageNetworkAccess(context.offline),
            LocalViewerId provides viewer,
            LocalReadingUpdates provides remember(viewer) { ReadingUpdates(viewer) },
            LocalEpisodeAnime provides title,
            LocalInterfaceMode provides settings.interfaceMode,
            LocalEpisodeKindsEnabled provides settings.showEpisodeKinds,
            LocalTitleHistoryActions provides titleHistory,
            LocalPosterCardSize provides settings.posterCardSize,
            LocalWatchedPolicy provides settings.watchedPolicy,
            LocalAnimeCardMarks provides if (viewer == null) emptyMap() else marks,
            content = content,
        )
    }
}

private val AppScreenKey.slot get() = ownerId()?.let { "title:$it" } ?: "home"

private val CatalogEntry.slot get() = "$owner:$ownerVisit:${target.name}:$id:$userList:$primarySection"

// Routes compare by destination for saved state. Input handlers belong to a
// particular mounted instance, even when two visits have equal route metadata.
private class CatalogVisitKey(private val entry: CatalogEntry) {
    override fun equals(other: Any?) = other is CatalogVisitKey && entry === other.entry
    // Compose derives saveable state keys from this hash across activity recreation.
    override fun hashCode() = entry.slot.hashCode()
}

internal fun AppScreenKey.contentRoute(navigation: CatalogNavigation?, active: Boolean): ClientRoute =
    route(if (active) navigation?.activePageFor(this) else navigation?.pageFor(this))

internal class ClientPageState(val holder: SaveableStateHolder) {
    val slots = mutableSetOf<String>()
}

// This store outlives each individual composition, including the native player.
// Evict a saved page only after its parent and exit animation have both gone.
@Composable
internal fun rememberClientPageState(screens: Set<AppScreenKey>, entries: List<CatalogEntry>): ClientPageState {
    val holder = rememberSaveableStateHolder()
    val pages = remember(holder) { ClientPageState(holder) }
    SideEffect {
        pages.slots.removeAll { old ->
            val expired = entries.none { it.slot == old } && screens.none { it.slot == old }
            if (expired) holder.removeState(old)
            expired
        }
    }
    return pages
}

@Composable
internal fun ClientPage(
    screen: AppScreenKey,
    route: ClientRoute,
    pages: ClientPageState,
    home: @Composable () -> Unit,
    details: @Composable () -> Unit,
    catalog: @Composable (CatalogEntry) -> Unit,
) {
    val slot = (route as? ClientRoute.Page)?.entry?.slot ?: screen.slot
    SideEffect { pages.slots.add(slot) }
    pages.holder.SaveableStateProvider(slot) {
        when (route) {
            is ClientRoute.Page -> key(CatalogVisitKey(route.entry)) {
                if (route.entry.primarySection != null) home() else catalog(route.entry)
            }
            ClientRoute.Home -> home()
            is ClientRoute.Title -> details()
            ClientRoute.Player -> error("Player is outside the saved page stack")
        }
    }
}

@Composable
internal fun ClientHomePage(
    section: BrowseSection,
    enabled: Boolean,
    titles: @Composable (BrowseSection) -> Unit,
    schedule: @Composable () -> Unit,
    downloads: @Composable () -> Unit,
) {
    // A group routes focus to its children. Making the group focusable traps
    // keyboard entry before the action on an empty page.
    Box(Modifier.fillMaxSize().focusGroup().focusProperties { if (!enabled) canFocus = false }) {
        when (section) {
            BrowseSection.Catalog, BrowseSection.History -> titles(section)
            BrowseSection.Schedule -> schedule()
            BrowseSection.Downloads -> downloads()
        }
    }
}

// A single destination registry. Account and repository requirements are enforced
// here before any binding can launch a request or display an account screen.
@Composable
internal fun ClientCatalog(
    entry: CatalogEntry,
    context: ContentContext,
    repositoryAvailable: Boolean = true,
    back: () -> Unit,
    library: @Composable (Long) -> Unit,
    subscriptions: @Composable (Long) -> Unit,
    recommendations: @Composable () -> Unit,
    selection: @Composable (CatalogTarget) -> Unit,
    community: @Composable (CatalogTarget, Long?) -> Unit,
    collections: @Composable (Long?) -> Unit,
    userCollections: @Composable (Long) -> Unit,
    collection: @Composable (Long) -> Unit,
    feed: @Composable () -> Unit,
    userTitles: @Composable () -> Unit,
) {
    val viewer = context.profileId
    if (!entry.accessible(context, repositoryAvailable)) {
        LaunchedEffect(entry) { back() }
        return
    }
    val id = entry.id
    when (entry.target) {
        CatalogTarget.Library -> return library(checkNotNull(viewer))
        CatalogTarget.Subscriptions -> return subscriptions(checkNotNull(viewer))
        CatalogTarget.Recommendations -> return recommendations()
        CatalogTarget.Ongoing, CatalogTarget.Announcements, CatalogTarget.Top, CatalogTarget.Latest ->
            return selection(entry.target)
        CatalogTarget.News, CatalogTarget.Reviews, CatalogTarget.Videos ->
            return community(entry.target, id)
        CatalogTarget.TitleNews, CatalogTarget.TitleReviews, CatalogTarget.TitleVideos ->
            if (id != null) return community(entry.target, id)
        CatalogTarget.Collections -> return collections(null)
        CatalogTarget.TitleCollections -> if (id != null) return collections(id)
        CatalogTarget.UserCollections -> if (id != null) return userCollections(id)
        CatalogTarget.Collection -> if (id != null) return collection(id)
        CatalogTarget.Feed -> return feed()
        CatalogTarget.UserTitles -> return userTitles()
        CatalogTarget.All -> Unit
    }
    LaunchedEffect(entry) { back() }
}

internal val LocalCaptchaRetry = staticCompositionLocalOf<CaptchaRetry?> { null }
