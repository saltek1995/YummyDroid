package me.yummydroid.app.data

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable

private const val RECOMMENDATION_BATCH_SIZE = 100
private const val RECOMMENDATION_METADATA_TIMEOUT_MS = 2_000L

suspend fun YummyAnimeApi.getHomeRecommendations(
    token: String?,
    similarTo: Long? = null,
    onPreview: ((List<Anime>) -> Unit)? = null,
): List<Anime> {
    val titles = getRecommendationPreview(token, similarTo)
    val ids = titles.asSequence().filter { it.needsCardMetadata() }.map { it.id }
        .take(RECOMMENDATION_BATCH_SIZE).toSet()
    // An empty ids parameter would request the entire catalog.
    if (ids.isEmpty()) return titles
    onPreview?.invoke(titles)
    val details = try {
        withTimeoutOrNull(RECOMMENDATION_METADATA_TIMEOUT_MS) {
            featuredAnime(ids.size, 0, BrowseFilters(), token, ids)
        }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        null
    } ?: return titles
    val byId = details.filter { it.id in ids }.associateBy { it.id }
    return titles.map { title -> byId[title.id]?.let { title.withCardMetadata(it) } ?: title }
}

// Embedded title rows only need the first response. Full list pages can
// request additional catalog metadata without holding up their first draw.
suspend fun YummyAnimeApi.getRecommendationPreview(token: String?, similarTo: Long?): List<Anime> {
    val candidates = if (similarTo != null) {
        require(similarTo > 0)
        getAnimeRecommendations(similarTo)
    } else {
        transport.get<PersonalFeedDto>(path = "/feed", authToken = token)
            .recommends.map { it.toAnime() }
    }
    return candidates.availableRecommendations(similarTo)
}

private fun List<Anime>.availableRecommendations(exclude: Long?) =
    filter { it.id > 0 && it.id != exclude && it.title.isNotBlank() }.distinctBy { it.id }

data class SimilarTitlesResult(val titles: List<Anime> = emptyList(), val failed: Boolean = false)

/** A failed request and a successful empty list require different navigation and retry actions. */
suspend fun loadSimilarTitles(animeId: Long, fetch: suspend (Long) -> List<Anime>): SimilarTitlesResult {
    require(animeId > 0)
    return try {
        SimilarTitlesResult(fetch(animeId).availableRecommendations(animeId))
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        SimilarTitlesResult(failed = true)
    }
}

private fun Anime.needsCardMetadata(): Boolean =
    posterUrl.isBlank() || year == null || type.isBlank() || status.isBlank() || rating == null || views <= 0

private fun Anime.withCardMetadata(details: Anime): Anime = copy(
    posterUrl = posterUrl.ifBlank { details.posterUrl },
    year = year ?: details.year,
    type = type.ifBlank { details.type },
    status = status.ifBlank { details.status },
    rating = rating ?: details.rating,
    userRating = userRating ?: details.userRating,
    views = if (views > 0) views else details.views,
)

data class PersonalFeedPicks(val recommendations: List<Anime>, val upcoming: List<Anime>)

/** Both sections belong to a single, viewer-specific response. */
suspend fun YummyAnimeApi.getPersonalFeedPicks(token: String?): PersonalFeedPicks {
    val response = transport.get<PersonalFeedDto>("/feed", authToken = token)
    fun List<AnimeDto>.titles() = filter { it.animeId > 0 && it.title.isNotBlank() }
        .distinctBy { it.animeId }.map { it.toAnime() }
    return PersonalFeedPicks(response.recommends.titles(), response.announcements.titles())
}

@Serializable
private data class PersonalFeedDto(
    val recommends: List<AnimeDto> = emptyList(),
    val announcements: List<AnimeDto> = emptyList(),
)
