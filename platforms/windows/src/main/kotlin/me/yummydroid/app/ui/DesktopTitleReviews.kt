package me.yummydroid.app.ui

import androidx.compose.runtime.*
import me.yummydroid.app.data.*

@Composable
internal fun ReadingBrowserState.Reviews(
    api: YummyAnimeApi, animeId: Long?, ownerId: Long?, token: String?, viewerId: Long?,
    onAnime: ((Long) -> Unit)?, onUser: (Long) -> Unit, onDismiss: () -> Unit,
) = WindowReader(api, false, animeId, ownerId, token, viewerId, onAnime, onUser, onDismiss)
