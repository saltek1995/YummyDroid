package me.yummydroid.app.ui

import androidx.compose.runtime.Composable
import me.yummydroid.app.R
import me.yummydroid.app.data.UserAnimeListMark

@Composable
internal fun cardFilmLabel(): String = uiText(R.string.ux_film)

@Composable
internal fun cardHistoryPositionLabel(episode: String, time: String): String =
    uiText(R.string.ux_history_position, episode, time)

@Composable
internal fun cardHistoryProgressLabel(percent: Int): String = uiText(R.string.ux_history_progress, percent)

@Composable
internal fun cardViewsLabel(): String = uiText(R.string.ui_sort_views)

@Composable
internal fun cardFavoritesLabel(): String = uiText(R.string.ui_favorites)

internal fun UserAnimeListMark.localizedTitleKey() = when (this) {
    UserAnimeListMark.Watching -> R.string.ui_watching
    UserAnimeListMark.Planned -> R.string.ui_planned
    UserAnimeListMark.Watched -> R.string.ui_watched
    UserAnimeListMark.Postponed -> R.string.ui_postponed
    UserAnimeListMark.Dropped -> R.string.ui_dropped
}

@Composable
internal fun UserAnimeListMark.localizedTitle(): String = uiText(localizedTitleKey())
