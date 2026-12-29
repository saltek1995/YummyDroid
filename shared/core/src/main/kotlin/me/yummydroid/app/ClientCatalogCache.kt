package me.yummydroid.app

import me.yummydroid.app.data.Anime

data class CatalogRouteCache(
    val animes: List<Anime>,
    val paging: PagingUiState,
    val context: ContentContext = ContentContext(),
)

data class MountedCatalog<V>(val page: CatalogRouteCache, val viewport: V)

/** A failed append or retained refresh commits no new rows, but its retry
 * cursor belongs to the mounted list and must survive a round trip. */
internal fun CatalogPageUpdate.snapshot(context: ContentContext): CatalogRouteCache? {
    cache?.let { return it }
    val rows = page.items as? LoadState.Ready ?: return null
    if (page.paging.error == null) return null
    return CatalogRouteCache(rows.data, page.paging, context)
}

// One bounded working set for the active viewer. Keep the concrete viewport
// outside the page, so platform scroll handles never become part of its key.
class ClientCatalogCache<V> {
    private val pages = LinkedHashMap<BrowseCriteria, MountedCatalog<V>>(8, .75f, true)
    private var owner: ContentContext? = null

    fun save(criteria: BrowseCriteria, page: CatalogRouteCache, viewport: V) {
        if (owner != page.context) clear()
        owner = page.context
        pages[criteria] = MountedCatalog(page, viewport)
        if (pages.size > 4) pages.remove(pages.keys.first())
    }

    fun find(criteria: BrowseCriteria, context: ContentContext): MountedCatalog<V>? =
        if (context == owner) pages[criteria] else null

    fun invalidateMarks() {
        pages.keys.removeAll { it.filters.dependsOnUserMarks }
    }

    fun updateRating(id: Long, rating: Int?, average: Double?) {
        pages.replaceAll { _, snapshot ->
            val rows = snapshot.page.animes
            if (rows.none { it.id == id }) snapshot else {
                val updated = rows.map { if (it.id == id) it.copy(userRating = rating, rating = average) else it }
                snapshot.copy(page = snapshot.page.copy(animes = updated))
            }
        }
    }

    fun clear() {
        owner = null
        pages.clear()
    }
}

val NavigationEntry.catalogCriteria: BrowseCriteria get() = BrowseCriteria(searchQuery, filters)

data class HomeRouteRestorePlan(
    val restoredHomeSection: BrowseSection,
    val criteria: BrowseCriteria,
    private val preserveSection: Boolean,
    val cachedCatalog: CatalogRouteCache?,
    val cachedSearch: CatalogRouteCache?,
    val canReuseCatalog: Boolean,
    val canReuseSearch: Boolean,
) {
    val restoredSearchQuery get() = criteria.query
    val pageToRestore get() = when {
        canReuseCatalog || canReuseSearch -> null
        else -> cachedSearch ?: cachedCatalog
    }

    val sectionToLoad get() = restoredHomeSection.takeIf {
        !preserveSection && (it != BrowseSection.Catalog || shouldLoadCatalog || shouldSearchNow)
    }

    val shouldLoadCatalog get() = restoredHomeSection == BrowseSection.Catalog &&
        restoredSearchQuery.isBlank() && !canReuseCatalog && cachedCatalog == null

    val shouldSearchNow get() = restoredHomeSection == BrowseSection.Catalog &&
        restoredSearchQuery.isNotBlank() && !canReuseSearch && cachedSearch == null
}

fun NavigationEntry.restoreBrowse(
    context: ContentContext,
    active: BrowseCriteria,
    catalogReady: Boolean,
    searchReady: Boolean,
    cached: CatalogRouteCache?,
    preserveSection: Boolean = false,
): HomeRouteRestorePlan {
    val section = restoredSection(context, preserveSection)
    val catalog = section == BrowseSection.Catalog
    val hasQuery = searchQuery.isNotBlank()
    val snapshot = cached?.takeIf { catalog && it.context == context }
    return HomeRouteRestorePlan(
        restoredHomeSection = section,
        criteria = if (catalog) catalogCriteria else active,
        preserveSection = preserveSection,
        cachedCatalog = snapshot.takeUnless { hasQuery },
        cachedSearch = snapshot.takeIf { hasQuery },
        canReuseCatalog = catalog && !hasQuery && active.filters == filters && catalogReady,
        canReuseSearch = catalog && hasQuery && active == catalogCriteria && searchReady,
    )
}
