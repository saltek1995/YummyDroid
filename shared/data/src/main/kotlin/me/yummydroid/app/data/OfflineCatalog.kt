package me.yummydroid.app.data

import java.io.File
import java.net.URI
import java.util.Locale
import kotlinx.serialization.Serializable

// Only committed recordings enter the index. A short video can be smaller than a transfer buffer.
const val MIN_COMPLETED_VIDEO_BYTES = 1L

fun isCompletedVideoSize(bytes: Long): Boolean = bytes >= MIN_COMPLETED_VIDEO_BYTES

private val offlineVideoExtensions = setOf("mp4", "m4s", "mkv", "webm", "ts")

fun File.isCompletedVideoFile(bytes: Long): Boolean =
    isCompletedVideoSize(bytes) && extension.lowercase() in offlineVideoExtensions

fun String.toOfflineLocalFile(): File? {
    return runCatching {
        URI(this)
            .takeIf { it.scheme.equals("file", ignoreCase = true) }
            ?.let(::File)
    }.getOrNull()
}

fun OfflineVideoFile.canExportOfflineVideo(): Boolean =
    playbackUrl.toOfflineLocalFile()?.isCompletedVideoFile(bytes) == true

@Serializable
data class OfflineAnimeEntry(
    val anime: Anime,
    val details: AnimeDetails,
    val videos: List<VideoVariant>,
    val updatedAtMs: Long,
) {
    val savedTitle by lazy { OfflineTitle(anime, videos) }
    val downloadedVariants get() = savedTitle.downloadedVariants
    val downloadedVideos get() = savedTitle.downloadedVideos
    val totalBytes get() = savedTitle.totalBytes
}

fun OfflineAnimeEntry.withoutAccountPersonalization(): OfflineAnimeEntry = copy(
    anime = anime.copy(userRating = null), details = details.copy(userRating = null),
    videos = videos.map { if (it.subscribed) it.copy(subscribed = false) else it },
)

// Only fields with reliable saved metadata participate in offline filtering.
data class OfflineFilterPolicy(val effectiveFilters: BrowseFilters, val unsupportedFields: Set<OfflineFilterField>)

fun BrowseFilters.offlineFilterPolicy(entries: List<OfflineAnimeEntry> = emptyList()): OfflineFilterPolicy {
    val unsupported = unsupportedOfflineFields(entries)
    val noSort = OfflineFilterField.Sort in unsupported
    val noGenres = OfflineFilterField.Genres in unsupported
    return OfflineFilterPolicy(copy(
        sort = if (noSort) AnimeSort.Rating else sort,
        sortForward = if (noSort) null else sortForward,
        statuses = if (OfflineFilterField.Statuses in unsupported) emptySet() else statuses,
        types = if (OfflineFilterField.Types in unsupported) emptySet() else types,
        genres = if (noGenres) emptySet() else genres,
        excludedGenres = if (noGenres) emptySet() else excludedGenres,
        ageRatings = if (OfflineFilterField.AgeRatings in unsupported) emptySet() else ageRatings,
        seasons = emptySet(), translates = emptySet(), userMarks = emptySet(), excludedUserMarks = emptySet(),
    ), unsupported)
}

private fun BrowseFilters.unsupportedOfflineFields(entries: List<OfflineAnimeEntry>): Set<OfflineFilterField> =
    buildSet {
        fun checkMetadata(
            field: OfflineFilterField,
            selected: Set<String>,
            key: (String) -> String?,
            value: (OfflineAnimeEntry) -> String,
        ) {
            if (selected.isEmpty()) return
            if (selected.any { key(it) == null } || entries.any { key(value(it)) == null }) add(field)
        }

        checkMetadata(OfflineFilterField.Statuses, statuses, String::offlineStatusKey) {
            it.details.status.ifBlank { it.anime.status }
        }
        checkMetadata(OfflineFilterField.Types, types, String::offlineTypeKey) {
            it.details.type.ifBlank { it.anime.type }
        }
        if (missingGenreTags(entries)) add(OfflineFilterField.Genres)
        checkMetadata(OfflineFilterField.AgeRatings, ageRatings, String::offlineAgeRatingKey) { it.details.minAge }
        if (seasons.isNotEmpty()) add(OfflineFilterField.Seasons)
        if (translates.isNotEmpty()) add(OfflineFilterField.Translations)
        if (dependsOnUserMarks) add(OfflineFilterField.UserMarks)
        if (sort == AnimeSort.Top || sort == AnimeSort.Random) add(OfflineFilterField.Sort)
    }

private fun BrowseFilters.missingGenreTags(entries: List<OfflineAnimeEntry>): Boolean =
    (genres.isNotEmpty() || excludedGenres.isNotEmpty()) && entries.any {
        it.details.genreTags.none { tag -> tag.value.isNotBlank() } && (it.details.genres.isNotEmpty() || it.anime.genres.isNotEmpty())
    }

fun List<OfflineAnimeEntry>.toOfflineFilterCatalog(): FilterCatalog = FilterCatalog(
    genres = flatMap { it.details.genreTags }.toDistinctFilterOptions(),
    types = mapNotNull { entry ->
        val title = entry.details.type.ifBlank { entry.anime.type }.trim()
        title.offlineTypeKey()?.let { FilterOption(title, it) }
    }.toDistinctFilterOptions(),
    studios = flatMap { entry -> entry.details.studios }.toDistinctFilterOptions(),
    creators = flatMap { entry -> entry.details.creators }.toDistinctFilterOptions(),
)

private fun List<FilterOption>.toDistinctFilterOptions(): List<FilterOption> {
    return asSequence()
        .filter { option -> option.title.isNotBlank() && option.value.isNotBlank() }
        .distinctBy(FilterOption::value)
        .toList()
        .sortedByFilterTitle(Locale.getDefault())
}

/** Page only the viewer's saved titles. An explicit empty scope must stay empty. */
fun List<OfflineAnimeEntry>.offlineCatalogPage(
    page: CatalogPageRequest,
    fallback: Boolean,
): RepositoryContent<List<Anime>> {
    val entries = page.includedIds?.let { ids -> filter { it.anime.id in ids } } ?: this
    val policy = page.filters.offlineFilterPolicy(entries)
    val all = entries.matchingOfflineAnime(page.query.orEmpty(), policy.effectiveFilters)
    val rows = all.drop(page.offset).take(page.limit)
    val next = (page.offset.toLong() + rows.size).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
    return RepositoryContent(rows, fallback, AnimePageCursor(next, next < all.size), policy.unsupportedFields)
}

fun List<OfflineAnimeEntry>.filteredOfflineAnime(query: String = "", filters: BrowseFilters): List<Anime> =
    matchingOfflineAnime(query, filters.offlineFilterPolicy(this).effectiveFilters)

private fun List<OfflineAnimeEntry>.matchingOfflineAnime(query: String, effective: BrowseFilters): List<Anime> {
    val normalizedQuery = query.normalizedOfflineSearch()
    val candidates = asSequence().map(::OfflineAnimeFilterCandidate).filter { it.matches(normalizedQuery, effective) }
    val comparator: Comparator<OfflineAnimeFilterCandidate> = when (effective.sort) {
        AnimeSort.Title -> compareBy { it.anime.title.lowercase(Locale.ROOT) }
        AnimeSort.Views -> compareBy { it.anime.views }
        AnimeSort.Year -> compareBy { it.year ?: Int.MIN_VALUE }
        AnimeSort.RatingCounters -> compareBy { it.details.ratingDetails.counters }
        AnimeSort.Id -> compareBy { it.anime.id }
        AnimeSort.Rating, AnimeSort.Top, AnimeSort.Random -> compareBy { it.rating ?: Double.NEGATIVE_INFINITY }
    }
    val directed = if (effective.effectiveSortForward) comparator else comparator.reversed()
    // Only the summary leaves the catalog. There is no need to copy every saved episode.
    return candidates.sortedWith(directed.thenByDescending { it.anime.id })
        .map { it.anime.copy(userRating = null) }
        .toList()
}

private data class OfflineAnimeFilterCandidate(val entry: OfflineAnimeEntry) {
    val anime get() = entry.anime
    val details get() = entry.details
    val year get() = details.year ?: anime.year
    val rating get() = details.rating ?: anime.rating
    private val episodeCount get() = details.episodeCount.takeIf { it > 0 } ?: anime.episodeCount.takeIf { it > 0 }

    fun matches(query: String, filters: BrowseFilters): Boolean {
        return matchesQuery(query) && matchesRanges(filters) && matchesCategories(filters) && matchesPeopleAndGenres(filters)
    }

    private fun matchesQuery(query: String): Boolean {
        if (query.isBlank()) return true
        val haystack = listOf(anime.title, anime.description, details.title, details.description,
            details.otherTitles.joinToString(" "), details.genreTags.joinToString(" ") { it.title }, details.genres.joinToString(" "))
            .joinToString(" ").normalizedOfflineSearch()
        return haystack.contains(query)
    }

    private fun matchesRanges(filters: BrowseFilters): Boolean =
        year.matchesOfflineRange(filters.fromYear, filters.toYear) &&
            rating.matchesOfflineRange(filters.minRating, filters.maxRating) &&
            episodeCount.matchesOfflineRange(filters.episodeFrom, filters.episodeTo)

    private fun matchesCategories(filters: BrowseFilters): Boolean =
        details.status.ifBlank { anime.status }.offlineStatusKey().matchesOfflineSelection(filters.statuses) { it.offlineStatusKey() } &&
            details.type.ifBlank { anime.type }.offlineTypeKey().matchesOfflineSelection(filters.types) { it.offlineTypeKey() } &&
            details.minAge.offlineAgeRatingKey().matchesOfflineSelection(filters.ageRatings) { it.offlineAgeRatingKey() }

    private fun matchesPeopleAndGenres(filters: BrowseFilters): Boolean {
        val genres = details.genreTags.map { it.value }.offlineIdentities()
        val selectedGenres = filters.genres.offlineIdentities()
        return (filters.genres.isEmpty() || selectedGenres.isNotEmpty() && genres.containsAll(selectedGenres)) &&
            genres.intersect(filters.excludedGenres.offlineIdentities()).isEmpty() &&
            details.studios.map { it.value }.offlineIdentities().matchesOfflineSelection(filters.studios) &&
            details.creators.map { it.value }.offlineIdentities().matchesOfflineSelection(filters.creators)
    }
}

private inline fun <T> String?.matchesOfflineSelection(selected: Set<T>, key: (T) -> String?): Boolean =
    selected.isEmpty() || selected.any { key(it) == this }

private fun <T : Comparable<T>> T?.matchesOfflineRange(minimum: T?, maximum: T?): Boolean =
    (minimum == null || this != null && this >= minimum) && (maximum == null || this != null && this <= maximum)

private fun Iterable<String>.offlineIdentities() =
    map { it.offlineFilterIdentity() }.filterTo(mutableSetOf()) { it.isNotBlank() }

private fun Set<String>.matchesOfflineSelection(selected: Set<String>) =
    selected.isEmpty() || intersect(selected.offlineIdentities()).isNotEmpty()

private val offlineSearchSeparators = Regex("[^\\p{L}\\p{N}]+")

private fun String.normalizedOfflineSearch() =
    lowercase(Locale.ROOT).replace('ё', 'е').replace(offlineSearchSeparators, " ").trim()
