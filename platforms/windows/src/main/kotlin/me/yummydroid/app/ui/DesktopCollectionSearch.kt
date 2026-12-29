package me.yummydroid.app.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import me.yummydroid.app.data.RepositoryContent
import me.yummydroid.app.data.YummyAnimeApi

@Composable
internal fun collectionLookup(api: YummyAnimeApi, token: String?): CollectionLookup =
    remember(api, token) { desktopCollectionLookup(api, token) }

internal fun desktopCollectionLookup(api: YummyAnimeApi, token: String?) = CollectionLookup { request ->
    RepositoryContent(request.load(api, token))
}
