package me.yummydroid.app.ui

import me.yummydroid.app.data.UserAnimeListMark

enum class UserWork { Collections, Reviews, News }

// Account hosts supply the object being opened. Only a catalog destination
// receives a page in the main window. Other actions stay in their dialog.
class ClientCatalogRoute private constructor(
    val target: CatalogTarget,
    private val id: Long? = null,
    private val list: UserAnimeListMark? = null,
) {
    fun entry(owner: Long? = null, origin: CatalogOrigin = CatalogOrigin.Parent): CatalogEntry {
        val source = when (target) {
            CatalogTarget.UserTitles, CatalogTarget.UserCollections -> CatalogOrigin.User
            CatalogTarget.Library, CatalogTarget.News, CatalogTarget.Reviews ->
                if (id != null) CatalogOrigin.User else origin
            else -> origin
        }
        return CatalogEntry(owner, target, id, source, userList = list)
    }

    companion object {
        val subscriptions = ClientCatalogRoute(CatalogTarget.Subscriptions)

        fun profile(area: ProfileArea?): ClientCatalogRoute? = when (area) {
            ProfileArea.Library -> ClientCatalogRoute(CatalogTarget.Library)
            else -> area?.siteEntry?.catalogTarget?.let { ClientCatalogRoute(it) }
        }

        fun collections(animeId: Long? = null) = if (animeId == null) ClientCatalogRoute(CatalogTarget.Collections)
            else ClientCatalogRoute(CatalogTarget.TitleCollections, animeId)

        fun collection(id: Long) = ClientCatalogRoute(CatalogTarget.Collection, id)

        fun userWork(userId: Long?, work: UserWork): ClientCatalogRoute? {
            if (userId == null || userId <= 0) return null
            val target = when (work) {
                UserWork.Collections -> CatalogTarget.UserCollections
                UserWork.News -> CatalogTarget.News
                UserWork.Reviews -> CatalogTarget.Reviews
            }
            return ClientCatalogRoute(target, userId)
        }

        fun titleMaterials(animeId: Long, target: CatalogTarget): ClientCatalogRoute {
            require(target == CatalogTarget.TitleNews || target == CatalogTarget.TitleReviews ||
                target == CatalogTarget.TitleVideos)
            return ClientCatalogRoute(target, animeId)
        }

        fun userTitles(userId: Long, list: UserAnimeListMark?) = ClientCatalogRoute(CatalogTarget.UserTitles, userId, list)

        // A public profile is only a shortcut to private library tabs for its authenticated owner.
        fun profileLibrary(viewerId: Long?, userId: Long, list: UserAnimeListMark?): ClientCatalogRoute? =
            if (userId > 0 && viewerId == userId) ClientCatalogRoute(CatalogTarget.Library, userId, list) else null
    }
}
