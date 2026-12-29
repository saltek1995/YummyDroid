package me.yummydroid.app.ui

import androidx.compose.runtime.Composable
import me.yummydroid.app.data.YummyAnimeApi
import me.yummydroid.app.data.getAnimeListStatistics
import me.yummydroid.app.data.getAnimeTrailers

@Composable
internal fun DesktopAnimeTrailers(
    api: YummyAnimeApi,
    animeId: Long,
    onSite: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    TitleTrailersDialog(animeId, api::getAnimeTrailers, onSite, onDismiss)
}

@Composable
internal fun DesktopAnimeListStatistics(api: YummyAnimeApi, animeId: Long, onDismiss: () -> Unit) {
    TitleListStatisticsDialog(animeId, api::getAnimeListStatistics, onDismiss)
}
