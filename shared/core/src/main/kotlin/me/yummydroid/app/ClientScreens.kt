package me.yummydroid.app

import me.yummydroid.app.data.AppSettings
import me.yummydroid.app.data.BrowseFilters
import me.yummydroid.app.data.ContentLanguage
import me.yummydroid.app.data.PreferredQuality
import me.yummydroid.app.data.VideoVariant
import me.yummydroid.app.ui.APP_LAYER_STACK_LIMIT
import me.yummydroid.app.ui.AppScreenKey
import me.yummydroid.app.ui.CatalogEntry
import me.yummydroid.app.ui.CatalogTarget
import me.yummydroid.app.ui.ownerId

data class ContentContext(
    val profileId: Long? = null,
    val sessionRevision: Long = 0L,
    val language: ContentLanguage = AppSettings().contentLanguage,
    val offline: Boolean = false,
) {
    fun canUseSite(repositoryAvailable: Boolean = true) = repositoryAvailable && !offline
}

sealed interface AppRoute {
    data object Home : AppRoute
    data class Details(val animeId: Long) : AppRoute
    data class Player(
        val video: VideoVariant,
        val animeTitle: String,
        val startPositionMs: Long = 0L,
        val preferredQuality: PreferredQuality = PreferredQuality.Auto,
        val resumeChoicePositionMs: Long? = null,
        val playWhenReady: Boolean = true,
        val episodeResumeChoice: PlayerEpisodeResumeChoice? = null,
    ) : AppRoute
}

fun AppRoute.showsTitle(id: Long?): Boolean = id != null && when (this) {
    is AppRoute.Details -> animeId == id
    is AppRoute.Player -> video.animeId == id
    AppRoute.Home -> false
}

data class SiteRecovery(val reload: AppRoute?, val syncHistory: Boolean)

/** Re-entering History already synchronizes it. An explicit local visit stays local. */
fun AppRoute.siteRecovery(homeSection: BrowseSection?, savedTitleId: Long?): SiteRecovery = SiteRecovery(
    reload = takeUnless { it is AppRoute.Player || it.showsTitle(savedTitleId) },
    syncHistory = this != AppRoute.Home || homeSection != BrowseSection.History,
)

data class PlayerEpisodeResumeChoice(
    val video: VideoVariant,
    val positionMs: Long,
    val preferredQuality: PreferredQuality,
)

data class NavigationEntry(
    val route: AppRoute,
    val homeSection: BrowseSection,
    val filters: BrowseFilters,
    val searchQuery: String,
    val selectedVideoGroup: String?,
    // Occurrence within this title's current branch. Keep it on the visit so
    // trimming the oldest parents never renumbers the remaining viewports.
    val titleVisit: Int = 0,
    // A cached episode can also play during an online visit. Only an explicit local visit stays local.
    val savedTitleId: Long? = null,
)

val AppRoute.screenKey: AppScreenKey
    get() = when (this) {
        AppRoute.Home -> AppScreenKey.Home
        is AppRoute.Details -> AppScreenKey.Details(animeId)
        is AppRoute.Player -> AppScreenKey.Player
    }

/**
 * The back dispatcher and composition read the same visits. Multiple visits can
 * point at one mounted title (A → B → A). Only the latest occurrence determines
 * its z-order, while Back still has both visits and their original criteria.
 */
class ClientScreenPath(val current: NavigationEntry, parents: List<NavigationEntry> = emptyList()) {
    val parents = parents.limitParents()
    val hasParent get() = current.route != AppRoute.Home || parents.isNotEmpty()

    val titleVisits: Map<Long, List<Int>>
        get() = (parents + current).filter { it.route is AppRoute.Details }
            .groupBy({ (it.route as AppRoute.Details).animeId }, { it.titleVisit })

    val keys: List<AppScreenKey>
        get() {
            val front = current.route.screenKey
            val order = linkedSetOf(front)
            for (index in parents.indices.reversed()) {
                val key = parents[index].route.screenKey
                if (key != AppScreenKey.Player) order.add(key)
            }
            // A title from a link can have no preceding Home visit. Launching
            // just a player must not start a catalog request underneath it.
            if (front is AppScreenKey.Details && AppScreenKey.Home !in order) {
                if (order.size == APP_LAYER_STACK_LIMIT) order.remove(order.last())
                order.add(AppScreenKey.Home)
            }
            return order.toList().asReversed()
        }

    fun push(remember: Boolean): List<NavigationEntry> =
        if (!remember || parents.lastOrNull() == current) parents else (parents + current).limitParents()

    fun openTitle(id: Long, remember: Boolean = true): ClientScreenPath {
        val target = AppRoute.Details(id)
        val route = current.route
        if (target == route) return this
        // An unresolved link is a placeholder, never a destination for Back.
        val next = push(remember && route != AppRoute.Details(0L))
        val visit = next.nextTitleVisit(id)
        return ClientScreenPath(current.copy(route = target, selectedVideoGroup = null, titleVisit = visit, savedTitleId = null), next)
    }

    fun play(route: AppRoute.Player): ClientScreenPath =
        ClientScreenPath(
            current.copy(route = route, titleVisit = 0, savedTitleId = current.savedTitleId?.takeIf(route::showsTitle)),
            push(current.route !is AppRoute.Player),
        )

    fun select(section: BrowseSection, reset: Boolean): ClientScreenPath {
        val atHome = current.route == AppRoute.Home
        val next = if (reset && atHome) emptyList() else push(!atHome)
        return ClientScreenPath(current.copy(route = AppRoute.Home, homeSection = section, titleVisit = 0, savedTitleId = null), next)
    }

    fun enterCatalog(transition: TitleCatalogTransition): ClientScreenPath =
        ClientScreenPath(transition.destination, ClientScreenPath(transition.source, parents).push(true))

    // A standalone page may temporarily own a different title branch. Its
    // session supplies the covered visits, never a second inferred UI history.
    fun above(covered: List<ClientScreenPath>): ClientScreenPath {
        if (covered.isEmpty()) return this
        val previous = buildList {
            // The first Home of a nested branch represents the covering
            // page. Its real owner is already present in the outer path.
            for (path in covered) {
                if (isEmpty()) addAll(path.parents)
                else addAll(path.parents.dropWhile { it.route == AppRoute.Home })
                add(path.current)
            }
            addAll(parents.dropWhile { it.route == AppRoute.Home })
        }
        return ClientScreenPath(current, previous)
    }
}

fun List<NavigationEntry>.nextTitleVisit(id: Long): Int =
    lastOrNull { (it.route as? AppRoute.Details)?.animeId == id }?.let { it.titleVisit + 1 } ?: 0

private fun List<NavigationEntry>.limitParents(): List<NavigationEntry> {
    val limit = APP_LAYER_STACK_LIMIT - 1
    if (size <= limit) return this
    val root = firstOrNull { it.route == AppRoute.Home } ?: return takeLast(limit)
    val tail = takeLast(limit - 1)
    return if (tail.any { it === root }) takeLast(limit) else listOf(root) + tail
}

/** A title link starts a new query without mutating its parent list or history criteria. */
data class TitleCatalogTransition(
    val source: NavigationEntry,
    val destination: NavigationEntry,
) {
    fun pageFor(layer: AppScreenKey): CatalogEntry {
        val title = (source.route as AppRoute.Details).animeId
        require(layer == AppScreenKey.Home || layer == AppScreenKey.Details(title))
        return CatalogEntry(
            owner = layer.ownerId(),
            id = title,
            target = CatalogTarget.All,
            primarySection = destination.homeSection,
            returnSection = source.homeSection,
        )
    }
}

fun NavigationEntry.enterTitleCatalog(
    animeId: Long,
    filters: BrowseFilters,
    context: ContentContext,
): TitleCatalogTransition? {
    if (context.offline || animeId <= 0) return null
    // A delayed press from a title that has already been replaced cannot mutate its successor.
    if (route is AppRoute.Details && route.animeId != animeId) return null
    if (route is AppRoute.Player && route.video.animeId != animeId) return null
    return TitleCatalogTransition(
        source = copy(route = AppRoute.Details(animeId)),
        destination = NavigationEntry(AppRoute.Home, BrowseSection.Catalog, filters, "", null),
    )
}
