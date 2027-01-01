package me.yummydroid.app.ui

import me.yummydroid.app.data.CollectionAccess
import me.yummydroid.app.data.PageWindow
import me.yummydroid.app.data.YummyAnimeApi
import me.yummydroid.app.data.ownerCollections

internal typealias DesktopSelectedCollection = ClientSelectedCollection
internal typealias DesktopCollectionListState = ClientCollectionListState

internal fun YummyAnimeApi.desktopCollectionFeed(
    ownerId: Long?, access: CollectionAccess, animeId: Long? = null,
) = ClientCollectionFeed { offset, limit ->
    loadCollectionsPage(
        CollectionFeedScope(ownerId, animeId), offset, limit,
        byOwner = { id, start, size -> ownerCollections(id, access.viewerId, access.token, PageWindow(start, size)) },
        byAnime = this::getAnimeCollections, all = this::getCollections,
    )
}
