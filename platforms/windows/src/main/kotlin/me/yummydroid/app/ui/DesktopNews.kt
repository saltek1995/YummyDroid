package me.yummydroid.app.ui

import androidx.compose.runtime.*
import me.yummydroid.app.data.*

@Composable
internal fun ReadingBrowserState.News(
    api: YummyAnimeApi, token: String?, viewerId: Long?, onAnime: (Long) -> Unit, onUser: (Long) -> Unit,
    onDismiss: () -> Unit, ownerId: Long? = null, anime: ReadingAnime? = null,
) = WindowReader(api, true, anime?.id, ownerId, token, viewerId, onAnime, onUser, onDismiss, anime?.title.orEmpty())
