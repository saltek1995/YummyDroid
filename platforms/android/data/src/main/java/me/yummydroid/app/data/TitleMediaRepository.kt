package me.yummydroid.app.data

suspend fun YummyAnimeRepository.getAnimeTrailers(animeId: Long): List<AnimeTrailer> =
    api.getAnimeTrailers(animeId)

suspend fun YummyAnimeRepository.getAnimeListStatistics(animeId: Long): AnimeListStatistics =
    api.getAnimeListStatistics(animeId)
