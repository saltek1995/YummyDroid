package me.yummydroid.app.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import me.yummydroid.app.data.YummyAnimeRepository
import me.yummydroid.app.data.getAnimeTrailers

@Composable
internal fun AnimeTrailers(repository: YummyAnimeRepository, animeId: Long, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val error = uiText(UiStringKey.CouldNotOpenTheSite)
    TitleTrailersDialog(
        animeId, repository::getAnimeTrailers,
        onOpen = { openExternalUrl(context, it, error) },
        onDismiss = onDismiss,
    )
}
