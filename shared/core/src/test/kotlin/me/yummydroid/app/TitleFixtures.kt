package me.yummydroid.app

import me.yummydroid.app.data.Anime
import me.yummydroid.app.data.VideoVariant

internal fun titleFixture(id: Long, title: String, year: Int? = null) = Anime(
    id = id, title = title, year = year,
    description = "", posterUrl = "", animeUrl = "",
    rating = null, views = 0, status = "", type = "",
    genres = emptyList(), blockedIn = emptyList(),
)

internal fun episodeFixture(episode: Long, animeId: Long, player: String, dubbing: String) = VideoVariant(
    id = episode, animeId = animeId,
    player = player, dubbing = dubbing,
    episode = episode.toString(), index = episode.toInt(),
    url = "", durationSeconds = null, views = 0,
)
