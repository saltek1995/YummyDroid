package me.yummydroid.app.ui

import androidx.compose.runtime.Composable
import me.yummydroid.app.YummyDroidUiState
import me.yummydroid.app.data.Anime
import me.yummydroid.app.data.offlineDetails

internal fun focusTestAnime(id: Long, title: String) = Anime(
    id = id, title = title, description = "", posterUrl = "",
    animeUrl = "", year = null, rating = null, views = 0, status = "", type = "",
    genres = emptyList(), blockedIn = emptyList(),
)

internal fun focusTestDetails(id: Long) = focusTestAnime(id, "Anime $id").offlineDetails()

private val unusedDetailsActions = noOpActions()

@Composable
internal fun TestDetailsScreen(
    state: YummyDroidUiState,
    screenUiState: DetailsScreenUiState,
    retainedFocusRequestNonce: Long = 0L,
    onRefresh: () -> Unit = {},
    onRetrySimilar: () -> Unit = {},
    onOpenAnime: (Long) -> Unit = {},
) {
    DetailsScreenModern(
        state = state,
        screenUiState = screenUiState,
        interactive = true,
        activeFocusRequestNonce = 0L,
        retainedFocusRequestNonce = retainedFocusRequestNonce,
        onRefresh = onRefresh,
        onRetrySimilar = onRetrySimilar,
        onOpenAnime = onOpenAnime,
        onOpenLogin = {},
        onTitleCatalog = { _, _ -> },
        onSelectVideoGroup = unusedDetailsActions.onSelectVideoGroup,
        onPlayVideo = unusedDetailsActions.onPlayVideo,
        onPlayVideoAt = unusedDetailsActions.onPlayVideoAt,
        onSelectAnimeListMark = unusedDetailsActions.onSelectAnimeListMark,
        onToggleFavorite = unusedDetailsActions.onToggleFavorite,
        onSetAnimeRating = unusedDetailsActions.onSetAnimeRating,
        onAddAnimeComment = unusedDetailsActions.onAddAnimeComment,
        onToggleVideoSubscription = unusedDetailsActions.onToggleVideoSubscription,
        onResolveSampledDownloadQualities = unusedDetailsActions.onResolveSampledDownloadQualities,
        onDownloadAllVideos = unusedDetailsActions.onDownloadAllVideos,
        onResetAnimeWatchProgress = unusedDetailsActions.onResetAnimeWatchProgress,
        onRegisterModalInputActionHandler = {},
    )
}
