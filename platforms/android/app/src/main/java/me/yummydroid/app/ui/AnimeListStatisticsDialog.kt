package me.yummydroid.app.ui

import androidx.compose.runtime.Composable
import me.yummydroid.app.data.YummyAnimeRepository
import me.yummydroid.app.data.getAnimeListStatistics

@Composable
internal fun AnimeListStatisticsDialog(repository: YummyAnimeRepository, animeId: Long, onDismiss: () -> Unit) {
    TitleListStatisticsDialog(animeId, repository::getAnimeListStatistics, onDismiss)
}
