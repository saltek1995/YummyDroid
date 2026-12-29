package me.yummydroid.app.ui

import me.yummydroid.app.data.AnimeDetails

private const val FixedGenreSlots = DetailsHeroFocusIndex.FactYear - DetailsHeroFocusIndex.FactGenreStart
private const val FixedCreditSlots = DetailsHeroFocusIndex.FactCreatorStart - DetailsHeroFocusIndex.FactStudioStart

/** Reserve overflow even while collapsed so expanding a group keeps the other focus targets stable. */
internal class DetailsFactFocus(details: AnimeDetails) {
    private val genreCount = if (details.genreTags.isEmpty()) details.genres.size else details.genreTags.size
    private val extraStudioStart = DETAILS_HERO_FOCUS_GRAPH_SIZE + (genreCount - FixedGenreSlots).coerceAtLeast(0)
    private val extraCreatorStart = extraStudioStart + (details.studios.size - FixedCreditSlots).coerceAtLeast(0)
    val heroSize = extraCreatorStart + (details.creators.size - FixedCreditSlots).coerceAtLeast(0)

    fun genre(index: Int): Int = if (index < FixedGenreSlots) DetailsHeroFocusIndex.FactGenreStart + index
        else DETAILS_HERO_FOCUS_GRAPH_SIZE + index - FixedGenreSlots

    fun studio(index: Int): Int = if (index < FixedCreditSlots) DetailsHeroFocusIndex.FactStudioStart + index
        else extraStudioStart + index - FixedCreditSlots

    fun creator(index: Int): Int = if (index < FixedCreditSlots) DetailsHeroFocusIndex.FactCreatorStart + index
        else extraCreatorStart + index - FixedCreditSlots
}
