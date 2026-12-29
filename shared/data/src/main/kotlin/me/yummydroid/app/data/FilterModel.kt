package me.yummydroid.app.data

import java.util.Locale
import kotlinx.serialization.Serializable

@Serializable
data class BrowseFilters(
    val sort: AnimeSort = AnimeSort.Top,
    val sortForward: Boolean? = null,
    val fromYear: Int? = null,
    val toYear: Int? = null,
    val minRating: Double? = null,
    val maxRating: Double? = null,
    val episodeFrom: Int? = null,
    val episodeTo: Int? = null,
    val statuses: Set<String> = emptySet(),
    val genres: Set<String> = emptySet(),
    val excludedGenres: Set<String> = emptySet(),
    val seasons: Set<String> = emptySet(),
    val types: Set<String> = emptySet(),
    val studios: Set<String> = emptySet(),
    val studioTitles: Map<String, String> = emptyMap(),
    val creators: Set<String> = emptySet(),
    val creatorTitles: Map<String, String> = emptyMap(),
    val translates: Set<String> = emptySet(),
    val ageRatings: Set<String> = emptySet(),
    val userMarks: Set<String> = emptySet(),
    val excludedUserMarks: Set<String> = emptySet(),
    val offlineOnly: Boolean = false,
    // History has its own chronological order until the user chooses a catalog sort.
    val sortExplicitlySelected: Boolean = false,
    val unfinishedOnly: Boolean = false,
) {
    val effectiveSortForward: Boolean
        get() = sortForward ?: sort.forward

    val dependsOnUserMarks: Boolean
        get() = userMarks.isNotEmpty() || excludedUserMarks.isNotEmpty()

    val activeCount: Int
        get() = statuses.size +
            genres.size +
            excludedGenres.size +
            seasons.size +
            types.size +
            studios.size +
            creators.size +
            translates.size +
            ageRatings.size +
            userMarks.size +
            excludedUserMarks.size +
            listOfNotNull(fromYear, toYear, minRating, maxRating, episodeFrom, episodeTo).size +
            (if (offlineOnly) 1 else 0) +
            (if (unfinishedOnly) 1 else 0) +
            if (!sortExplicitlySelected && sort == AnimeSort.Top && effectiveSortForward == AnimeSort.Top.forward) 0 else 1

    val status: AnimeStatusFilter
        get() = AnimeStatusFilter.All

    val genre: AnimeGenreFilter
        get() = AnimeGenreFilter.All
}

/** Year remains readable for old settings but is not a sort on the modern site. */
val catalogSortOptions = listOf(AnimeSort.Top, AnimeSort.Rating, AnimeSort.Id, AnimeSort.Title,
    AnimeSort.Views, AnimeSort.RatingCounters, AnimeSort.Random)

/** Catalog sorts always use the website's standard order. */
fun BrowseFilters.withCatalogSort(newSort: AnimeSort): BrowseFilters =
    copy(sort = newSort, sortForward = null)

fun BrowseFilters.normalizedForCatalog(): BrowseFilters = copy(
    unfinishedOnly = false,
    sort = if (sort == AnimeSort.Year) AnimeSort.Id else sort,
    sortForward = null,
    statuses = statuses.take(1).toSet(),
    seasons = seasons.take(1).toSet(),
    types = types.take(1).toSet(),
    ageRatings = ageRatings.take(1).toSet(),
    genres = genres - excludedGenres,
    userMarks = userMarks - excludedUserMarks,
)

// FilterCatalog
@Serializable
data class FilterCatalog(
    val genres: List<FilterOption> = emptyList(),
    val types: List<FilterOption> = emptyList(),
    val studios: List<FilterOption> = emptyList(),
    val creators: List<FilterOption> = emptyList(),
) {
    companion object {
        val Empty = FilterCatalog()
    }
}

@Serializable
data class FilterOption(
    val title: String,
    val value: String,
)

// FilterOptions
val statusFilterOptions = listOf(
    FilterOption("Released", "released"),
    FilterOption("Ongoing", "ongoing"),
    FilterOption("Announcements", "announcement"),
)

val seasonFilterOptions = listOf(
    FilterOption("Winter", "winter"),
    FilterOption("Spring", "spring"),
    FilterOption("Summer", "summer"),
    FilterOption("Fall", "fall"),
)

val translateFilterOptions = listOf(
    FilterOption("Full dubbing", "dubbing"),
    FilterOption("Multi voice", "multivoice"),
    FilterOption("Two voice", "duet"),
    FilterOption("Single voice", "onevoice"),
    FilterOption("Subtitles", "subtitles"),
)

val ageRatingFilterOptions = listOf(
    FilterOption("G", "1"),
    FilterOption("PG", "2"),
    FilterOption("PG-13", "3"),
    FilterOption("R-17+", "4"),
    FilterOption("R+", "5"),
)

const val FAVORITES_FILTER_ID = 4

val userMarkFilterOptions = listOf(
    FilterOption("Watching", "0"),
    FilterOption("Planned", "1"),
    FilterOption("Watched", "2"),
    FilterOption("Dropped", "3"),
    FilterOption("Postponed", "5"),
    FilterOption("Favorites", FAVORITES_FILTER_ID.toString()),
)

// LegacyFilterDefaults
enum class AnimeStatusFilter(
    val title: String,
    val apiValue: String?,
) {
    All("All", null),
}

enum class AnimeGenreFilter(
    val title: String,
    val apiValue: String?,
) {
    All("All genres", null),
}

// Empty clears the catalog. Padding alone cannot satisfy its minimum length.
fun isValidCatalogQuery(query: String): Boolean = query.isEmpty() || query.trim().length >= 2

fun String.offlineFilterIdentity(): String = trim().substringBefore('?').substringBefore('#')
    .trimEnd('/').substringAfterLast('/').trim().lowercase(Locale.ROOT)
private fun String.offlineLabel() = offlineFilterIdentity().replace('ё', 'е').replace(Regex("[\\s_-]+"), " ").trim()
fun String.offlineStatusKey(): String? = when (offlineLabel()) {
    "released", "completed", "complete", "finished", "finished airing", "вышел", "вышло", "завершен", "завершено", "вийшов", "вийшло", "завершений" -> "released"
    "ongoing", "онгоинг", "онґоїнґ", "онгоїнг" -> "ongoing"
    "announcement", "announcements", "announced", "анонс", "анонсы", "анонси", "анонсирован", "анонсовано", "не вышел", "не вышло", "не вийшов", "не вийшло" -> "announcement"
    else -> null
}
fun String.offlineTypeKey(): String? = when (offlineLabel()) {
    "tv", "tv series", "television", "series", "тв", "тв сериал", "сериал", "телесериал", "тв серіал", "серіал", "телесеріал" -> "tv"
    "movie", "film", "фильм", "фільм", "полнометражный фильм", "повнометражний фільм" -> "movie"
    "ova" -> "ova"
    "ona" -> "ona"
    "special", "specials", "tv special", "спешл", "спэшл", "тв спешл", "спецвыпуск", "спецвипуск" -> "special"
    "music", "music video", "музыкальный клип", "музичний кліп" -> "music"
    else -> null
}
fun String.offlineAgeRatingKey(): String? = when (offlineFilterIdentity().replace(Regex("\\s+"), "")) {
    "1", "g" -> "1"
    "2", "pg" -> "2"
    "3", "pg-13" -> "3"
    "4", "r-17+" -> "4"
    "5", "r+" -> "5"
    else -> null
}
