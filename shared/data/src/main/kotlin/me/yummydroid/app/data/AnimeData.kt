package me.yummydroid.app.data

import java.util.Locale
import kotlinx.serialization.Serializable

// AnimeCollectionSummary
data class AnimeCollectionSummary(
    val id: Long,
    val title: String,
    val description: String,
    val ownerName: String,
    val posterUrl: String,
    /** Null when the server omitted the total and the collection contents are unknown. */
    val animeCount: Int?,
    val views: Long,
    val likes: Long?,
    val dislikes: Long?,
    val createdAtSeconds: Long,
    val animes: List<Anime> = emptyList(),
    val ownerId: Long = 0,
    val isPublic: Boolean? = null,
)

// AnimeComment
data class AnimeComment(
    val id: Long,
    val userId: Long,
    val userName: String,
    val avatarUrl: String,
    val text: String,
    val createdAtSeconds: Long,
    val likes: Long,
    val dislikes: Long,
    val childrenCount: Int,
    val vote: Int = 0,
    val deleted: Boolean = false,
    val rawText: String = text,
    val spoiler: Boolean = false,
) {
    val voteRevision = nextVoteRevision()
}

enum class CommentSort(val value: String) { New("new"), Popular("nice"), Old("old") }

// AnimeModels
@Serializable
data class Anime(
    val id: Long,
    val title: String,
    val description: String,
    val posterUrl: String,
    val animeUrl: String,
    val year: Int?,
    val rating: Double?,
    val userRating: Int? = null,
    val views: Long,
    val status: String,
    val type: String,
    val genres: List<String>,
    val blockedIn: List<String>,
    val episodeAired: Int = 0,
    val episodeCount: Int = 0,
) {
    val meta: String
        get() = animeMetadata(year?.takeIf { it > 0 }?.toString(), type, status)
}

@Serializable
data class AnimeDetails(
    val id: Long,
    val title: String,
    val otherTitles: List<String>,
    val description: String,
    val posterUrl: String,
    val backdropUrl: String?,
    val year: Int?,
    val rating: Double?,
    val userRating: Int? = null,
    val views: Long,
    val status: String,
    val type: String,
    val minAge: String,
    val genreTags: List<FilterOption>,
    val genres: List<String>,
    val episodeSummary: String,
    val episodeAired: Int,
    val episodeCount: Int,
    val nextEpisodeText: String,
    val durationSeconds: Int,
    val ratingDetails: RatingDetails,
    val studios: List<FilterOption>,
    val creators: List<FilterOption>,
    val original: String,
    val commentsCount: Long,
    val listsCount: Long,
    val translations: List<String>,
    val relatedAnime: List<RelatedAnime>,
    val screenshots: List<String>,
    val blockedIn: List<String>,
    val nextEpisodeAtSeconds: Long = 0,
    val myAnimeListId: Long? = null,
    // Alternate CDN links may be signed. Keep them within this title load.
    @kotlinx.serialization.Transient val screenshotFallbacks: Map<String, String> = emptyMap(),
) {
    val meta: String
        get() = animeMetadata(year?.takeIf { it > 0 }?.toString(), type, status, minAge)
}

@Serializable
data class RelatedAnime(
    val id: Long,
    val title: String,
    val posterUrl: String,
    val year: Int?,
    val rating: Double?,
    val type: String,
    val status: String,
    val relation: String,
    val isCurrent: Boolean,
) {
    val meta: String
        get() = animeMetadata(relation, year?.takeIf { it > 0 }?.toString(), type, status)
}

@Serializable
data class ScheduleAnime(
    val anime: Anime,
    val airedEpisodes: Int?,
    val totalEpisodes: Int,
    val previousEpisodeAtSeconds: Long,
    val nextEpisodeAtSeconds: Long,
)

@Serializable
data class RatingDetails(
    val average: Double? = null,
    val counters: Long = 0,
    val kinopoisk: Double? = null,
    val shikimori: Double? = null,
    val myAnimeList: Double? = null,
    val worldArt: Double? = null,
    val aniDub: Double? = null,
)

private fun animeMetadata(vararg values: String?): String {
    return values.filterNotNull().filter(String::isNotBlank).joinToString(" \u2022 ")
}

// AnimeRatingSummary
data class AnimeRatingBucket(
    val rating: Int,
    val count: Long,
)

data class AnimeRatingSummary(
    val buckets: List<AnimeRatingBucket> = emptyList(),
    val userRating: Int? = null,
) {
    val votes: Long
        get() = buckets.sumOf { it.count }

    val average: Double?
        get() {
            val total = votes.takeIf { it > 0 } ?: return null
            return buckets.sumOf { it.rating.toDouble() * it.count.toDouble() } / total.toDouble()
        }
}

// AnimeSort
enum class AnimeSort(
    val title: String,
    val apiValue: String,
    val forward: Boolean,
) {
    Rating("Rating", "rating", false),
    RatingCounters("Votes", "rating_counters", false),
    Views("Views", "views", false),
    Year("Release year", "year", false),
    Top("Top formula", "top", true),
    Title("Title", "title", false),
    Id("New", "id", false),
    Random("Random", "random", true),
}

// AnimeStatus
private val videoSubscriptionStatusTokens = listOf(
    "\u043e\u043d\u0433\u043e",
    "ongoing",
)

private val unreleasedStatusTokens = listOf(
    "\u0430\u043d\u043e\u043d\u0441",
    "announcement",
    "\u043d\u0435 \u0432\u044b\u0448",
)

private val releasedStatusTokens = listOf(
    "\u0432\u044b\u0448\u0435\u043b",
    "\u0432\u044b\u0448\u043b\u043e",
    "\u0437\u0430\u0432\u0435\u0440\u0448",
    "released",
    "completed",
    "complete",
    "finished",
)

fun AnimeDetails.isFullyReleased(): Boolean {
    val normalizedStatus = status.normalizedAnimeStatus()

    if (videoSubscriptionStatusTokens.any(normalizedStatus::contains)) return false
    if (unreleasedStatusTokens.any(normalizedStatus::contains)) return false
    return releasedStatusTokens.any(normalizedStatus::contains)
}

fun AnimeDetails.canShowVideoSubscriptions(): Boolean {
    if (id <= 0L) return false
    val normalizedStatus = status.normalizedAnimeStatus()
    if (unreleasedStatusTokens.any(normalizedStatus::contains)) return false
    if (releasedStatusTokens.any(normalizedStatus::contains)) return false
    return videoSubscriptionStatusTokens.any(normalizedStatus::contains)
}

fun AnimeDetails.canShowPlayerVideoSubscription(): Boolean = canShowVideoSubscriptions()

private fun String.normalizedAnimeStatus(): String =
    lowercase(Locale.ROOT).replace('\u0451', '\u0435')

// AnimeSummaryMapping
fun AnimeDetails.toAnimeSummary(): Anime {
    return Anime(
        id = id,
        title = title,
        description = description,
        posterUrl = posterUrl,
        animeUrl = "",
        year = year,
        rating = rating,
        userRating = userRating,
        views = views,
        status = status,
        type = type,
        genres = genres,
        blockedIn = blockedIn,
        episodeAired = episodeAired,
        episodeCount = episodeCount,
    )
}

/** A title known only from a subscription, a download or playback history. */
fun animeReference(id: Long, title: String, posterUrl: String = ""): Anime = Anime(
    id = id,
    title = title,
    description = "",
    posterUrl = posterUrl,
    animeUrl = "",
    year = null,
    rating = null,
    views = 0L,
    status = "",
    type = "",
    genres = emptyList(),
    blockedIn = emptyList(),
)

fun PlaybackProgress.toAnimeSummary(): Anime =
    animeReference(animeId, animeTitle.ifBlank { "Anime #$animeId" }, posterUrl)

// CachedAnimeWithVideos
@Serializable
data class CachedAnimeWithVideos(
    val details: AnimeDetails,
    val videos: List<VideoVariant>,
)

// UserAnimeMark
@Serializable
enum class UserAnimeListMark(
    val id: Int,
) {
    Watching(0),
    Planned(1),
    Watched(2),
    Dropped(3),
    Postponed(5);

    companion object {
        fun fromId(id: Int?): UserAnimeListMark? = entries.firstOrNull { it.id == id }

        val displayOrder: List<UserAnimeListMark> = listOf(
            Watching,
            Planned,
            Watched,
            Postponed,
            Dropped,
        )
    }
}

@Serializable
data class UserAnimeMark(
    val list: UserAnimeListMark? = null,
    val isFavorite: Boolean = false,
)

// UserProfile
data class UserProfile(
    val id: Long,
    val nickname: String,
    val avatarUrl: String,
    val about: String = "",
    val banned: Boolean = false,
    val roles: List<String> = emptyList(),
    val unreadNotifications: Int = 0,
    val unreadMessages: Int = 0,
)

// VideoAvailability
fun Iterable<VideoVariant>.availableEpisodeCount(): Int {
    return map { it.matchingEpisodeKey }
        .filter { it.isNotBlank() }
        .distinct()
        .size
}

fun Iterable<VideoVariant>.availableVoiceEpisodeCount(): Int {
    return availableEpisodeCount()
}
