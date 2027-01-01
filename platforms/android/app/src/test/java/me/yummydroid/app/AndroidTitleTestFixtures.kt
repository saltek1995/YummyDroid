package me.yummydroid.app

import me.yummydroid.app.data.Anime
import me.yummydroid.app.data.AnimeDetails
import me.yummydroid.app.data.PlaybackProgress
import me.yummydroid.app.data.RatingDetails
import me.yummydroid.app.data.VideoVariant

internal fun hostAnime(id: Long) = Anime(
    id = id,
    title = "Anime $id",
    year = 2026,
    description = "",
    type = "",
    status = "",
    genres = emptyList(),
    posterUrl = "",
    animeUrl = "",
    blockedIn = emptyList(),
    rating = null,
    views = 0,
)

internal fun hostAnimeDetails(id: Long = 10): AnimeDetails {
    val anime = hostAnime(id)
    return AnimeDetails(
        id = anime.id,
        title = anime.title,
        otherTitles = emptyList(),
        description = anime.description,
        posterUrl = anime.posterUrl,
        backdropUrl = null,
        year = anime.year,
        rating = anime.rating,
        ratingDetails = RatingDetails(),
        views = anime.views,
        status = anime.status,
        type = anime.type,
        minAge = "",
        genreTags = emptyList(),
        genres = anime.genres,
        blockedIn = anime.blockedIn,
        episodeSummary = "",
        episodeAired = anime.episodeAired,
        episodeCount = anime.episodeCount,
        nextEpisodeText = "",
        durationSeconds = 0,
        translations = emptyList(),
        studios = emptyList(),
        creators = emptyList(),
        original = "",
        relatedAnime = emptyList(),
        screenshots = emptyList(),
        commentsCount = 0,
        listsCount = 0,
    )
}

internal fun cachedTitleRoute(
    selectedVideoGroup: String?,
    progress: PlaybackProgress?,
    videos: List<VideoVariant>,
) = DetailsRouteCache(
    details = LoadState.Ready(hostAnimeDetails().copy(title = "Anime")),
    videos = LoadState.Ready(videos),
    detailsExtras = LoadState.Ready(AnimeDetailsExtras()),
    animeMark = LoadState.Ready(null),
    selectedVideoGroup = selectedVideoGroup,
    playbackProgress = progress,
    playbackHistory = progress?.let(::listOf).orEmpty(),
)
