package me.yummydroid.app

// The stack owns destinations. A frame can also hold a mounted viewport, but
// neither the viewport nor a successful load is required to navigate back.
data class ScreenRestore(
    val entry: NavigationEntry,
    val parents: List<NavigationEntry>,
    val source: NavigationEntry,
)

interface ClientScreenHost<R> {
    fun stay(route: AppRoute): R
    fun clearSearch(section: BrowseSection): R
    fun selectCatalog(): R
    fun returnHome(section: BrowseSection): R
    fun restoreHome(target: ScreenRestore, plan: HomeRouteRestorePlan): R
    fun restoreTitle(target: ScreenRestore, route: AppRoute.Details, reuseSnapshot: Boolean): R
    fun restorePlayer(target: ScreenRestore, route: AppRoute.Player): R
    fun openTitle(animeId: Long): R
}

fun NavigationEntry.restoredSection(context: ContentContext, preserve: Boolean): BrowseSection =
    if (!preserve && context.offline) BrowseSection.Downloads else homeSection

class ClientScreenNavigator<R>(
    private val host: ClientScreenHost<R>,
    private val browse: ClientCatalogView,
    private val cachedCatalog: (BrowseCriteria) -> CatalogRouteCache?,
    private val snapshotContext: (NavigationEntry) -> ContentContext?,
    private val offlineTitleRemoved: (Long) -> Boolean = { false },
) {
    private val context get() = browse.context

    fun back(path: ClientScreenPath, historyQuery: String): R {
        val current = path.current
        val parents = path.parents
        val route = current.route
        if (route is AppRoute.Player && route.episodeResumeChoice != null) {
            return host.stay(route.copy(episodeResumeChoice = null))
        }
        val parent = parents.lastOrNull()
        if (parent != null) return restore(parent, parents.dropLast(1))
        return when (route) {
            AppRoute.Home -> when (homeBackAction(current.homeSection, current.searchQuery, historyQuery, context.offline)) {
                HomeBackAction.ClearHistorySearch -> host.clearSearch(BrowseSection.History)
                HomeBackAction.ClearCatalogSearch -> host.clearSearch(BrowseSection.Catalog)
                HomeBackAction.ReturnToCatalog -> host.selectCatalog()
                HomeBackAction.None -> host.stay(route)
            }
            is AppRoute.Details -> host.returnHome(current.restoredSection(context, preserve = false))
            is AppRoute.Player -> host.openTitle(route.video.animeId)
        }
    }

    fun restore(source: NavigationEntry, remaining: List<NavigationEntry>, preserveSection: Boolean = false): R {
        val entry = source.copy(homeSection = source.restoredSection(context, preserveSection))
        val target = ScreenRestore(entry, remaining, source)
        return when (val route = entry.route) {
            AppRoute.Home -> {
                val cached = if (entry.homeSection == BrowseSection.Catalog) cachedCatalog(entry.catalogCriteria) else null
                host.restoreHome(target, browse.restoreHome(entry, cached, preserveSection))
            }
            is AppRoute.Details -> {
                val reusable = snapshotContext(source) == context &&
                    (!context.offline || !offlineTitleRemoved(route.animeId))
                host.restoreTitle(target, route, reusable)
            }
            is AppRoute.Player -> host.restorePlayer(target, route)
        }
    }
}
