package me.yummydroid.app.ui

import java.text.Collator
import java.util.Locale
import me.yummydroid.app.CatalogNotice
import me.yummydroid.app.R
import me.yummydroid.app.data.AnimeSort
import me.yummydroid.app.data.BrowseFilters
import me.yummydroid.app.data.FilterCatalog
import me.yummydroid.app.data.FilterOption
import me.yummydroid.app.data.ageRatingFilterOptions
import me.yummydroid.app.data.catalogSortOptions
import me.yummydroid.app.data.normalizedForCatalog
import me.yummydroid.app.data.withCatalogSort
import me.yummydroid.app.data.seasonFilterOptions
import me.yummydroid.app.data.statusFilterOptions
import me.yummydroid.app.data.translateFilterOptions
import me.yummydroid.app.data.userMarkFilterOptions
import me.yummydroid.app.preservesHistoryOrder

internal fun CatalogNotice.messageResource() = when (this) {
    CatalogNotice.SavedTitles -> R.string.ui_offline_only_downloaded_anime_are_shown
    CatalogNotice.UnsupportedFilters -> R.string.ui_offline_filters_unavailable
}

internal fun List<FilterOption>.sortedByTitle(
    locale: Locale = Locale.getDefault(),
): List<FilterOption> {
    val collator = Collator.getInstance(locale).apply { strength = Collator.PRIMARY }
    return sortedWith { first, second ->
        val titleComparison = collator.compare(first.title, second.title)
        if (titleComparison != 0) titleComparison else first.value.compareTo(second.value)
    }
}

internal fun Set<String>.toggleSingle(value: String): Set<String> =
    if (value in this) emptySet() else setOf(value)

internal fun BrowseFilters.toggleIncludedGenre(value: String): BrowseFilters = copy(
    genres = genres.toggle(value), excludedGenres = excludedGenres - value,
)

internal fun BrowseFilters.toggleExcludedGenre(value: String): BrowseFilters = copy(
    excludedGenres = excludedGenres.toggle(value), genres = genres - value,
)

internal fun Number?.filterText(): String = when (this) {
    null -> ""
    is Double -> if (this % 1.0 == 0.0) toInt().toString() else toString()
    else -> toString()
}

internal fun integerInput(value: String): String = value.filter(Char::isDigit).take(5)

internal fun decimalInput(value: String): String {
    val builder = StringBuilder()
    var dotSeen = false
    value.replace(',', '.').forEach { char ->
        when {
            char.isDigit() -> builder.append(char)
            char == '.' && !dotSeen -> {
                builder.append(char)
                dotSeen = true
            }
        }
    }
    return builder.toString().take(4)
}

private val yearBounds = 1900..2100
private val episodeBounds = 0..10000
private val ratingBounds = 0..10

private fun String.filterNumber(bounds: IntRange, decimal: Boolean): Double? {
    if (any { !it.isDigit() && !(decimal && it in ".,") }) return null
    val number = if (decimal) replace(',', '.').toDoubleOrNull() else toIntOrNull()?.toDouble()
    return number?.takeIf { it >= bounds.first && it <= bounds.last }
}

internal fun String.yearFilterValue(): Int? = filterNumber(yearBounds, decimal = false)?.toInt()
internal fun String.episodeFilterValue(): Int? = filterNumber(episodeBounds, decimal = false)?.toInt()
internal fun String.ratingFilterValue(): Double? = filterNumber(ratingBounds, decimal = true)

internal fun BrowseFilters.normalizedForFiltersDialog(
    isAuthorized: Boolean = false,
    forcedOfflineMode: Boolean = false,
    isHistory: Boolean = false,
): BrowseFilters {
    val normalized = normalizedForCatalog().let { filters ->
        if (isHistory && unfinishedOnly) filters.copy(unfinishedOnly = true) else filters
    }
    val authorizedFilters = if (isAuthorized) {
        normalized
    } else {
        normalized.copy(userMarks = emptySet(), excludedUserMarks = emptySet())
    }
    return if (forcedOfflineMode) {
        authorizedFilters.copy(
            offlineOnly = true,
            userMarks = emptySet(),
            excludedUserMarks = emptySet(),
        )
    } else {
        authorizedFilters
    }
}

internal fun mergedFilterOptions(
    catalogOptions: List<FilterOption>,
    selectedValues: Set<String>,
    selectedTitles: Map<String, String>,
): List<FilterOption> {
    val selectedOptions = selectedValues.map { value ->
        FilterOption(title = selectedTitles[value] ?: value, value = value)
    }
    return (catalogOptions + selectedOptions)
        .filter { it.title.isNotBlank() && it.value.isNotBlank() }
        .distinctBy { it.value }
}

private data class NamedFilterSelection(
    val values: Set<String>,
    val titles: Map<String, String>,
)

internal fun BrowseFilters.toggleStudioFilter(value: String, title: String?): BrowseFilters {
    val selection = toggleNamedFilter(studios, studioTitles, value, title)
    return copy(studios = selection.values, studioTitles = selection.titles)
}

internal fun BrowseFilters.toggleCreatorFilter(value: String, title: String?): BrowseFilters {
    val selection = toggleNamedFilter(creators, creatorTitles, value, title)
    return copy(creators = selection.values, creatorTitles = selection.titles)
}

private fun toggleNamedFilter(
    values: Set<String>,
    titles: Map<String, String>,
    value: String,
    title: String?,
): NamedFilterSelection {
    return if (value in values) {
        NamedFilterSelection(values - value, titles - value)
    } else {
        val resolvedTitle = title?.takeIf(String::isNotBlank) ?: value
        NamedFilterSelection(values + value, titles + (value to resolvedTitle))
    }
}

internal fun BrowseFilters.advancedFilterCount(isAuthorized: Boolean): Int {
    val commonCount = excludedGenres.size +
        seasons.size +
        types.size +
        studios.size +
        creators.size +
        translates.size +
        ageRatings.size +
        listOfNotNull(fromYear, toYear, minRating, maxRating, episodeFrom, episodeTo).size
    val markCount = if (isAuthorized) userMarks.size + excludedUserMarks.size else 0
    return commonCount + markCount + if (offlineOnly) 1 else 0
}

internal fun Set<String>.toggle(value: String): Set<String> =
    if (value in this) this - value else this + value

// Keep applied selections removable during a failed request and available to undo until Apply.
internal fun FilterCatalog.withSelections(
    filters: BrowseFilters,
    genreTags: List<FilterOption> = emptyList(),
): FilterCatalog = copy(
    genres = mergedFilterOptions(genres, filters.genres + filters.excludedGenres, genreTags.associate { it.value to it.title }),
    types = mergedFilterOptions(types, filters.types, emptyMap()),
    studios = mergedFilterOptions(studios, filters.studios, filters.studioTitles),
    creators = mergedFilterOptions(creators, filters.creators, filters.creatorTitles),
)

internal fun AnimeSort.catalogSortLabel() = when (this) {
    AnimeSort.Rating -> R.string.ui_rating_5709e2
    AnimeSort.RatingCounters -> R.string.ui_sort_votes
    AnimeSort.Views -> R.string.ui_sort_views
    AnimeSort.Year -> R.string.ui_year
    AnimeSort.Top -> R.string.ui_sort_top
    AnimeSort.Title -> R.string.ui_sort_a_z
    AnimeSort.Id -> R.string.ui_sort_new
    AnimeSort.Random -> R.string.ui_sort_random
}

internal fun FilterOption.catalogOptionLabel(group: String) = when (group) {
    "status" -> when (value) {
        "released" -> R.string.ui_released
        "ongoing" -> R.string.ui_ongoing
        "announcement", "announce" -> R.string.ui_announcements
        else -> null
    }
    "seasons" -> when (value) {
        "winter" -> R.string.ui_winter
        "spring" -> R.string.ui_spring
        "summer" -> R.string.ui_summer
        "fall" -> R.string.ui_fall
        else -> null
    }
    "translates" -> when (value) {
        "dubbing" -> R.string.ui_full_dubbing
        "multivoice" -> R.string.ui_multi_voice
        "duet" -> R.string.ui_two_voice
        "onevoice" -> R.string.ui_single_voice
        "subtitles" -> R.string.ui_subtitles
        else -> null
    }
    "user_marks", "excluded_user_marks" -> when (value) {
        "0" -> R.string.ui_watching
        "1" -> R.string.ui_planned
        "2" -> R.string.ui_watched
        "3" -> R.string.ui_dropped
        "4" -> R.string.ui_favorites
        "5" -> R.string.ui_postponed
        else -> null
    }
    else -> null
}

internal sealed interface CatalogFilterSection {
    val id: String
    val advanced get() = id != "sort" && id != "status" && id != "genres"
    val title get() = when (id) {
        "sort" -> R.string.ui_sorting
        "status" -> R.string.ui_status
        "genres" -> R.string.ui_genres
        "excluded_genres" -> R.string.ui_exclude_genres
        "types" -> R.string.ui_type
        "studios" -> R.string.ui_studio
        "creators" -> R.string.ui_director
        "years" -> R.string.ui_year
        "seasons" -> R.string.ui_season
        "translates" -> R.string.ui_voice
        "age" -> R.string.ui_age
        "rating_range" -> R.string.ui_rating_5709e2
        "episodes" -> R.string.ui_episodes
        "user_marks" -> R.string.ui_marks
        "excluded_user_marks" -> R.string.ui_exclude_marks
        else -> error("Unknown filter group $id")
    }
}

// A range owns its text, including incomplete years and trailing decimal separators.
internal data class CatalogFilterRange(
    override val id: String,
    val bounds: IntRange,
    val from: String,
    val to: String,
    val decimal: Boolean = false,
) : CatalogFilterSection {
    constructor(id: String, bounds: IntRange, from: Number?, to: Number?, decimal: Boolean = false) :
        this(id, bounds, from.filterText(), to.filterText(), decimal)

    val start = from.filterNumber(bounds, decimal)
    val end = to.filterNumber(bounds, decimal)
    val reversed = start != null && end != null && start > end
    val valid = (from.isEmpty() || start != null) && (to.isEmpty() || end != null) && !reversed
}

internal data class CatalogFilterRanges(
    val years: CatalogFilterRange,
    val ratings: CatalogFilterRange,
    val episodes: CatalogFilterRange,
) {
    constructor(filters: BrowseFilters) : this(
        CatalogFilterRange("years", yearBounds, filters.fromYear, filters.toYear),
        CatalogFilterRange("rating_range", ratingBounds, filters.minRating, filters.maxRating, decimal = true),
        CatalogFilterRange("episodes", episodeBounds, filters.episodeFrom, filters.episodeTo),
    )

    val valid get() = years.valid && ratings.valid && episodes.valid

    fun update(range: CatalogFilterRange) = when (range.id) {
        years.id -> copy(years = range)
        ratings.id -> copy(ratings = range)
        episodes.id -> copy(episodes = range)
        else -> error("Unknown range ${range.id}")
    }

    fun applyTo(filters: BrowseFilters) = filters.copy(
        fromYear = years.start?.toInt(), toYear = years.end?.toInt(),
        minRating = ratings.start, maxRating = ratings.end,
        episodeFrom = episodes.start?.toInt(), episodeTo = episodes.end?.toInt(),
    )
}

internal class CatalogFilterGroup(
    override val id: String,
    val options: List<FilterOption>,
    val selected: Set<String>,
    val remote: Boolean = false,
    val active: Boolean = selected.isNotEmpty(),
    val toggle: (FilterOption) -> BrowseFilters,
) : CatalogFilterSection {
    val searchable get() = remote && id != "types"
    val summary get() = selectedOptionSummary(options, selected)
}

internal fun selectedOptionSummary(options: List<FilterOption>, selected: Set<String>): String {
    val names = options.filter { it.value in selected }.map { it.title }
    val preview = names.take(2).joinToString(", ")
    return if (names.size > 2) "$preview +${names.size - 2}" else preview
}

internal inline fun catalogSortChoices(
    history: Boolean,
    historyTitle: String,
    title: (AnimeSort) -> String,
): List<FilterOption> = buildList {
    if (history) add(FilterOption(historyTitle, "history"))
    catalogSortOptions.forEach { add(FilterOption(title(it), it.apiValue)) }
}

internal fun BrowseFilters.catalogFilterSections(
    catalog: FilterCatalog,
    history: Boolean,
    sortChoices: List<FilterOption>,
    ranges: CatalogFilterRanges = CatalogFilterRanges(this),
    isAuthorized: Boolean = false,
): List<CatalogFilterSection> = buildList {
    val chronological = history && preservesHistoryOrder
    add(CatalogFilterGroup(
        "sort", sortChoices, setOf(if (chronological) "history" else sort.apiValue),
        active = if (history) !chronological else sort != AnimeSort.Top,
    ) { option ->
        val byDate = option.value == "history"
        val choice = if (byDate) AnimeSort.Top else catalogSortOptions.first { it.apiValue == option.value }
        withCatalogSort(choice).copy(sortExplicitlySelected = history && !byDate)
    })
    add(CatalogFilterGroup("status", statusFilterOptions, statuses) { copy(statuses = statuses.toggleSingle(it.value)) })
    add(CatalogFilterGroup("genres", catalog.genres, genres, remote = true) { toggleIncludedGenre(it.value) })
    add(CatalogFilterGroup("excluded_genres", catalog.genres, excludedGenres, remote = true) { toggleExcludedGenre(it.value) })
    add(CatalogFilterGroup("types", catalog.types, types, remote = true) { copy(types = types.toggleSingle(it.value)) })
    add(CatalogFilterGroup("studios", catalog.studios, studios, remote = true) { toggleStudioFilter(it.value, it.title) })
    add(CatalogFilterGroup("creators", catalog.creators, creators, remote = true) { toggleCreatorFilter(it.value, it.title) })
    add(ranges.years)
    add(CatalogFilterGroup("seasons", seasonFilterOptions, seasons) { copy(seasons = seasons.toggleSingle(it.value)) })
    add(CatalogFilterGroup("translates", translateFilterOptions, translates) { copy(translates = translates.toggle(it.value)) })
    add(CatalogFilterGroup("age", ageRatingFilterOptions, ageRatings) { copy(ageRatings = ageRatings.toggleSingle(it.value)) })
    add(ranges.ratings)
    add(ranges.episodes)
    if (isAuthorized) {
        add(CatalogFilterGroup("user_marks", userMarkFilterOptions, userMarks) { copy(userMarks = userMarks.toggle(it.value)) })
        add(CatalogFilterGroup("excluded_user_marks", userMarkFilterOptions, excludedUserMarks) {
            copy(excludedUserMarks = excludedUserMarks.toggle(it.value))
        })
    }
}
