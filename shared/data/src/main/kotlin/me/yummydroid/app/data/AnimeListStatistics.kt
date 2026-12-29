package me.yummydroid.app.data

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** Favorites and subscriptions can overlap the viewing statuses. Missing counts remain unknown. */
data class AnimeListStatistics(
    val statuses: Map<UserAnimeListMark, Long> = emptyMap(),
    val favorites: Long? = null,
    val subscriptions: Long? = null,
) {
    val isEmpty: Boolean get() = statuses.isEmpty() && favorites == null && subscriptions == null
}

@Serializable
private data class AnimeListCountDto(
    @SerialName("list_id") val listId: Int? = null,
    val count: Long? = null,
)

private const val SUBSCRIPTIONS_LIST_ID = 6

suspend fun YummyAnimeApi.getAnimeListStatistics(animeId: Long): AnimeListStatistics {
    if (animeId <= 0) return AnimeListStatistics()
    val rows = transport.get<List<AnimeListCountDto>>("/anime/$animeId/lists")
    val counts = buildMap {
        for (row in rows) {
            val id = row.listId ?: continue
            val count = row.count ?: continue
            if (count >= 0) put(id, count)
        }
    }
    return AnimeListStatistics(
        statuses = buildMap {
            for (status in UserAnimeListMark.displayOrder) counts[status.id]?.let { put(status, it) }
        },
        favorites = counts[FAVORITES_FILTER_ID],
        subscriptions = counts[SUBSCRIPTIONS_LIST_ID],
    )
}
