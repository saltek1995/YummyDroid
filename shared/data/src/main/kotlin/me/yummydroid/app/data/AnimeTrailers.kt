package me.yummydroid.app.data

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

data class AnimeTrailer(
    val number: String,
    val dubbing: String,
    val service: String,
    val watchUrl: String,
)

@Serializable
private data class TrailerDto(
    @SerialName("anime_id") val animeId: Long = 0,
    @SerialName("iframe_url") val iframeUrl: String = "",
    val number: String = "",
    val dubbing: String = "",
)

suspend fun YummyAnimeApi.getAnimeTrailers(animeId: Long): List<AnimeTrailer> {
    if (animeId <= 0L) return emptyList()
    return transport.get<List<TrailerDto>>(path = "/anime/$animeId/trailers")
        .mapNotNull { item ->
            if (item.animeId != 0L && item.animeId != animeId) return@mapNotNull null
            val (service, url) = item.iframeUrl.publicVideoLink() ?: return@mapNotNull null
            AnimeTrailer(item.number.cleanApiText(), item.dubbing.cleanApiText(), service, url)
        }
        .distinctBy(AnimeTrailer::watchUrl)
}
