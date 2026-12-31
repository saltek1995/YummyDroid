package me.yummydroid.app.ui

import java.io.Serializable
import me.yummydroid.app.BrowseSection
import me.yummydroid.app.ContentContext
import me.yummydroid.app.LibrarySection
import me.yummydroid.app.data.UserAnimeListMark

sealed interface AppScreenKey {
    data object Home : AppScreenKey
    data class Details(val animeId: Long) : AppScreenKey
    data object Player : AppScreenKey
}

const val APP_LAYER_STACK_LIMIT = 40

enum class ProfileArea {
    Library, Collections, People, Me, Friends, News, Bloggers, Messages, Edit, Password, Accounts, Pairing,
    Reviews, YummyId,
}

enum class CatalogOrigin { Parent, Menu, Profile, User }

// An entry belongs to a particular navigation layer. Details opened from a page
// cover it normally, keeping the page's paging cursor, focus and grid in memory.
data class CatalogEntry(
    val owner: Long?, val target: CatalogTarget, val id: Long? = null,
    val origin: CatalogOrigin = CatalogOrigin.Parent,
    val showingOwner: Boolean = false,
    val sourceArea: ProfileArea? = null,
    val sourceVisit: String? = null,
    val userList: UserAnimeListMark? = null,
    val primarySection: BrowseSection? = null,
    val returnSection: BrowseSection? = null,
    val ownerVisit: Int = 0,
) : Serializable {
    val menu: SiteMenuAction? get() = target.menu

    fun accessible(context: ContentContext, repositoryAvailable: Boolean = true): Boolean = when (target) {
        CatalogTarget.Library -> canOpenLibrary(context.profileId)
        CatalogTarget.Subscriptions -> context.profileId != null
        else -> context.canUseSite(repositoryAvailable)
    }

    fun canOpenLibrary(viewer: Long?): Boolean =
        target == CatalogTarget.Library && viewer != null && viewer > 0 && (id == null || viewer == id)

    // A null list on an owner's selection means Favorites. The ordinary Library shortcut
    // carries no owner and should still use that viewer's saved tab preference.
    val initialLibrarySection: LibrarySection?
        get() = when {
            target != CatalogTarget.Library || id == null -> null
            userList == null -> LibrarySection.Favorites
            else -> LibrarySection.lists.single { it.mark == userList }
        }
}

fun AppScreenKey?.ownerId() = (this as? AppScreenKey.Details)?.animeId

// Source and transient selections are not part of a page's identity.
fun CatalogEntry.matches(other: CatalogEntry): Boolean =
    owner == other.owner && ownerVisit == other.ownerVisit &&
        target == other.target && id == other.id && userList == other.userList &&
        primarySection == other.primarySection

inline fun <T> List<T>.openClientPage(
    next: T,
    route: (T) -> CatalogEntry?,
    restore: (T) -> T = { it },
): List<T> {
    val page = route(next)
    val existing = if (page == null) -1 else indexOfLast { route(it)?.matches(page) == true }
    return if (existing >= 0) take(existing) + restore(get(existing))
    else (this + next).takeLast(APP_LAYER_STACK_LIMIT)
}

fun List<CatalogEntry>.currentPage(layer: AppScreenKey, ownerVisit: Int = 0): CatalogEntry? {
    if (layer == AppScreenKey.Player) return null
    return lastOrNull { it.owner == layer.ownerId() && it.ownerVisit == ownerVisit }?.takeUnless { it.showingOwner }
}

sealed interface ClientRoute {
    data object Home : ClientRoute
    data class Title(val id: Long) : ClientRoute
    data object Player : ClientRoute
    data class Page(val entry: CatalogEntry) : ClientRoute
}

fun AppScreenKey.route(page: CatalogEntry?): ClientRoute = when {
    this == AppScreenKey.Player -> ClientRoute.Player
    page != null && page.owner == ownerId() && !page.showingOwner -> ClientRoute.Page(page)
    this is AppScreenKey.Details -> ClientRoute.Title(animeId)
    else -> ClientRoute.Home
}
