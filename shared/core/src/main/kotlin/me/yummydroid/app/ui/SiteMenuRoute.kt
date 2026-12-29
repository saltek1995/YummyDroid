package me.yummydroid.app.ui

import me.yummydroid.app.BrowseSection
import me.yummydroid.app.data.Anime
import me.yummydroid.app.data.AnimeSort
import me.yummydroid.app.data.BrowseFilters
import me.yummydroid.app.data.PlaybackProgress
import me.yummydroid.app.data.YummyAnimeApi

sealed interface SiteMenuRoute {
    data object Feed : SiteMenuRoute
    data object Recommendations : SiteMenuRoute
    data class Titles(val filters: BrowseFilters, val maximum: Int? = null) : SiteMenuRoute
    data object Random : SiteMenuRoute
    data object Browser : SiteMenuRoute
    data class Community(val area: ProfileArea) : SiteMenuRoute
}

enum class CatalogTarget {
    All, Library, Subscriptions, Recommendations, Ongoing, Announcements, Top, Latest,
    Collections, UserCollections, TitleCollections, Collection, UserTitles, Feed,
    News, Reviews, Videos, TitleNews, TitleReviews, TitleVideos;

    val menu: SiteMenuAction? get() = SiteMenuAction.entries.singleOrNull { it.catalogTarget == this }
    val siteAction: SiteMenuAction? get() = menu?.takeIf {
        it.route is SiteMenuRoute.Titles || it.route == SiteMenuRoute.Recommendations
    }

    // Recently added is a sorted catalog reached only from the feed.
    val selection: SiteMenuRoute.Titles? get() = when (this) {
        Latest -> SiteMenuRoute.Titles(BrowseFilters(sort = AnimeSort.Id))
        else -> menu?.route as? SiteMenuRoute.Titles
    }
}

// Public destinations only. Catalog and schedule are already primary tabs on both platforms.
enum class SiteMenuAction(
    val path: String,
    val route: SiteMenuRoute,
    val catalogTarget: CatalogTarget? = null,
) {
    Home("/", SiteMenuRoute.Feed, CatalogTarget.Feed),
    Recommendations("/catalog/recommendations", SiteMenuRoute.Recommendations, CatalogTarget.Recommendations),
    Ongoing("/catalog/ongoing", SiteMenuRoute.Titles(BrowseFilters(statuses = setOf("ongoing"))), CatalogTarget.Ongoing),
    Announcements(
        "/catalog/announces", SiteMenuRoute.Titles(BrowseFilters(statuses = setOf("announcement"))),
        CatalogTarget.Announcements,
    ),
    Top("/catalog/top", SiteMenuRoute.Titles(BrowseFilters(sort = AnimeSort.Top), maximum = 100), CatalogTarget.Top),
    Random("/catalog/random", SiteMenuRoute.Random),
    About("/pages/about-yummy", SiteMenuRoute.Browser),
    Videos("/bloggers/videos", SiteMenuRoute.Community(ProfileArea.Bloggers), CatalogTarget.Videos),
    Users("/users", SiteMenuRoute.Community(ProfileArea.People)),
    News("/posts", SiteMenuRoute.Community(ProfileArea.News), CatalogTarget.News),
    Reviews("/reviews", SiteMenuRoute.Community(ProfileArea.Reviews), CatalogTarget.Reviews),
    Collections("/catalog/collection", SiteMenuRoute.Community(ProfileArea.Collections), CatalogTarget.Collections);

    val publicArea get() = (route as? SiteMenuRoute.Community)?.area
    val community get() = route is SiteMenuRoute.Community || route == SiteMenuRoute.Browser

}

data class SiteMenuQuery(val filters: BrowseFilters, val offset: Int, val limit: Int)

const val SitePageSize = 24

fun SiteMenuAction.pageLimit(offset: Int): Int = query(offset, SitePageSize).limit

data class SiteTitlesPage(val titles: List<Anime> = emptyList(), val nextOffset: Int? = null) {
    fun withBatch(action: SiteMenuAction, offset: Int, batch: List<Anime>): SiteTitlesPage =
        withBatch(offset, batch, action::pageLimit)

    internal fun withBatch(offset: Int, batch: List<Anime>, pageLimit: (Int) -> Int): SiteTitlesPage {
        val existing = if (offset == 0) emptyList() else titles
        val limit = pageLimit(offset)
        val merged = (existing + batch.take(limit).filter { it.id > 0 }).distinctBy(Anime::id)
        // Offsets count server rows, even when titles repeat across a page boundary.
        val next = offset + limit
        val more = batch.size >= limit && merged.size > existing.size && pageLimit(next) > 0
        return SiteTitlesPage(merged, next.takeIf { more })
    }
}

suspend fun CatalogTarget.loadSelectionPage(
    previous: List<Anime>, offset: Int, load: suspend (SiteMenuQuery) -> List<Anime>,
): SiteTitlesPage {
    val titles = checkNotNull(selection)
    val query = titles.query(offset, SitePageSize)
    if (query.limit == 0) return SiteTitlesPage(previous)
    return SiteTitlesPage(previous).withBatch(offset, load(query)) { titles.query(it, SitePageSize).limit }
}

fun SiteMenuAction.query(offset: Int, limit: Int): SiteMenuQuery {
    val selection = when (val target = route) {
        is SiteMenuRoute.Titles -> target
        SiteMenuRoute.Random -> SiteMenuRoute.Titles(BrowseFilters(sort = AnimeSort.Random), maximum = 1)
        else -> error("Not a catalog selection: $name")
    }
    return selection.query(offset, limit)
}

private fun SiteMenuRoute.Titles.query(offset: Int, limit: Int): SiteMenuQuery {
    require(offset >= 0 && limit > 0)
    val remaining = maximum?.let { (it - offset).coerceAtLeast(0) } ?: limit
    return SiteMenuQuery(filters, offset, minOf(limit, remaining))
}

suspend fun YummyAnimeApi.siteMenuTitles(
    action: SiteMenuAction, token: String?, offset: Int = 0, limit: Int = SitePageSize,
): List<Anime> {
    return action.loadSitePage(offset, limit) { page ->
        featuredAnime(page.limit, page.offset, page.filters, token)
    }
}

val ProfileArea.siteEntry: SiteMenuAction?
    get() = SiteMenuAction.entries.singleOrNull { it.publicArea == this }

// Only the public menu and sign-in actions may survive a change to guest.
fun ProfileArea.availableFor(viewerId: Long?): Boolean =
    viewerId != null && viewerId > 0L || this == ProfileArea.Accounts || this == ProfileArea.Pairing || siteEntry != null

class SiteMenuCatalog(
    route: ClientRoute,
    section: BrowseSection,
    val loading: Boolean,
    val refresh: () -> Unit,
) {
    val showRefresh = route == ClientRoute.Home && section == BrowseSection.Catalog
}

class SiteMenuNavigation(
    private val openCatalog: (CatalogTarget) -> Unit,
    private val openCommunity: (ProfileArea) -> Unit,
    private val openBrowser: (String) -> Unit,
) {
    fun select(action: SiteMenuAction, random: () -> Unit) {
        // A public feed belongs to the Community group and opens in the main area.
        val target = action.catalogTarget
        val route = action.route
        when {
            target != null -> openCatalog(target)
            route is SiteMenuRoute.Community -> openCommunity(route.area)
            action.route == SiteMenuRoute.Browser -> openBrowser(action.path)
            action.route == SiteMenuRoute.Random -> random()
            else -> error("Unbound site menu action: ${action.name}")
        }
    }
}

fun Sequence<PlaybackProgress>.recentRecommendationSource(): PlaybackProgress? =
    filter { it.animeId > 0 && it.animeTitle.isNotBlank() }.maxByOrNull { it.updatedAtMs }

suspend fun SiteMenuAction.loadSitePage(
    offset: Int, limit: Int, load: suspend (SiteMenuQuery) -> List<Anime>,
): List<Anime> {
    val page = query(offset, limit)
    if (page.limit == 0) return emptyList()
    return load(page).take(page.limit)
}
