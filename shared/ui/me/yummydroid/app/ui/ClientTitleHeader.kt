package me.yummydroid.app.ui

import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import me.yummydroid.app.R
import me.yummydroid.app.data.AnimeDetails
import me.yummydroid.app.data.RatingDetails
import me.yummydroid.app.formatRating
import me.yummydroid.app.ui.components.dpadClickable
import me.yummydroid.app.ui.theme.YummyRadii

/** Insets for a heading whose first line shares the window caption. */
internal data class ClientTitleCaption(val top: Dp, val end: Dp, val rowHeight: Dp)

@Composable
internal fun ClientTitleHeader(
    details: AnimeDetails,
    online: Boolean,
    geometry: DetailsHeroLayoutGeometry,
    filters: DetailsHeroFilters?,
    episodeSummary: String,
    episodeAvailabilitySummary: String?,
    rating: @Composable () -> Unit,
    posterModifier: (playbackBeside: Boolean) -> Modifier,
    posterViewer: @Composable (url: String, dismiss: () -> Unit) -> Unit,
    actions: @Composable (fullWidth: Boolean) -> Unit,
    modifier: Modifier = Modifier,
    apiEpisodeCount: Int = details.episodeCount,
    downloadedSummary: String? = null,
    interactive: Boolean = true,
    caption: ClientTitleCaption? = null,
    headingModifier: (expanded: Boolean) -> Modifier = { Modifier },
    onCollapse: () -> Unit = {},
    readingModifier: Modifier = Modifier,
    externalRating: @Composable (ExternalRatingDisplay) -> Unit = { ExternalRatingText(it) },
    whileStarted: suspend (suspend () -> Unit) -> Unit = { it() },
) {
    val expansion = rememberSaveable(details.id, details.title, details.otherTitles) { mutableStateOf(false) }
    val expanded by expansion
    var posterOpen by remember(details.id, details.posterUrl, interactive) { mutableStateOf(false) }
    val separateCounts = geometry.separateViewCounts(details)
    val toggle: @Composable (Boolean) -> Modifier = { hasAlternate ->
        headingModifier(expanded).titleToggle(expansion, caption, hasAlternate, onCollapse)
    }
    Column(modifier) {
        if (caption != null) {
            FlowingTitleHeading(
                details, geometry, caption, expanded, toggle,
                modifier = Modifier.fillMaxWidth().then(if (expanded) readingModifier else Modifier),
            )
        }
        DetailsHeroFrame(
            details = details,
            apiEpisodeCount = apiEpisodeCount,
            geometry = geometry,
            filters = filters,
            titlesExpanded = caption == null && expanded,
            titleModifier = if (caption == null) toggle else null,
            ratings = {
                TitleRatings(details, separateCounts, rating, externalRating)
                DetailsHeroProgressSummary(episodeSummary, downloadedSummary, episodeAvailabilitySummary)
                ReleaseCountdown(details, online, interactive, whileStarted)
            },
            poster = { playbackBeside ->
                DetailsPoster(details.posterUrl, details.title, posterModifier(playbackBeside)) { posterOpen = true }
            },
            actions = actions,
            overview = { facts, targets ->
                TitleOverview(
                    facts = facts,
                    filters = targets,
                    mobile = geometry.mobilePortrait,
                    showAudience = separateCounts,
                    heading = uiText(R.string.title_overview),
                    expandLabel = uiText(R.string.mobile_synopsis_expand),
                    collapseLabel = uiText(R.string.mobile_synopsis_collapse),
                    genreLabel = uiText(R.string.title_genres),
                    readingModifier = readingModifier,
                )
            },
        )
    }
    if (posterOpen && interactive) posterViewer(details.posterUrl) { posterOpen = false }
}

@Composable
private fun TitleRatings(
    details: AnimeDetails,
    separateCounts: Boolean,
    rating: @Composable () -> Unit,
    externalRating: @Composable (ExternalRatingDisplay) -> Unit,
) {
    rating()
    if (!separateCounts) DetailsViewCounts(details)
    val external = remember(details.ratingDetails) { detailsHeroExternalRatingDisplays(details.ratingDetails) }
    for (entry in external) externalRating(entry)
}

@Composable
private fun Modifier.titleToggle(
    expansion: MutableState<Boolean>,
    caption: ClientTitleCaption?,
    hasAlternate: Boolean,
    onCollapse: () -> Unit,
): Modifier {
    var expanded by expansion
    val label = uiText(when {
        expanded -> R.string.mobile_titles_collapse
        hasAlternate -> R.string.mobile_titles_expand
        else -> R.string.mobile_title_expand
    })
    return semantics(mergeDescendants = caption != null) {
            heading()
            role = Role.Button
            contentDescription = label
        }
        .dpadClickable(YummyRadii.smallShape) {
            expanded = !expanded
            if (!expanded) onCollapse()
        }
}

internal enum class RatingProvider(val title: String, val size: Dp) {
    WorldArt("World Art", 26.dp),
    Kinopoisk("Kinopoisk", 18.dp),
    Shikimori("Shikimori", 18.dp),
    MyAnimeList("MyAnimeList", 33.dp),
    Anilibria("Anilibria", 20.dp),
}

internal data class ExternalRatingDisplay(val provider: RatingProvider, val value: String) {
    val title get() = provider.title
}

internal fun detailsHeroExternalRatingDisplays(ratingDetails: RatingDetails): List<ExternalRatingDisplay> = buildList {
    fun addRating(provider: RatingProvider, value: Double?) {
        if (value != null) add(ExternalRatingDisplay(provider, formatRating(value)))
    }
    addRating(RatingProvider.WorldArt, ratingDetails.worldArt)
    addRating(RatingProvider.Kinopoisk, ratingDetails.kinopoisk)
    addRating(RatingProvider.Shikimori, ratingDetails.shikimori)
    addRating(RatingProvider.MyAnimeList, ratingDetails.myAnimeList)
    addRating(RatingProvider.Anilibria, ratingDetails.aniDub)
}

internal fun RatingDetails.hasExternalRatings(): Boolean = detailsHeroExternalRatingDisplays(this).isNotEmpty()

@Composable
private fun ExternalRatingText(entry: ExternalRatingDisplay) {
    val name = if (entry.provider == RatingProvider.Kinopoisk) "Кинопоиск" else entry.title
    Text(
        name + " " + entry.value,
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        fontWeight = FontWeight.Black,
    )
}

@Composable
internal fun detailsFactLabel(field: DetailsFactLabel): String = uiText(when (field) {
    DetailsFactLabel.Studios -> R.string.title_studios
    DetailsFactLabel.Directors -> R.string.title_directors
    DetailsFactLabel.Year -> R.string.ui_year_92264e
    DetailsFactLabel.Studio -> R.string.ui_studio
    DetailsFactLabel.Director -> R.string.ui_director
    DetailsFactLabel.Type -> R.string.ui_type
    DetailsFactLabel.AgeRating -> R.string.ui_age_rating
    DetailsFactLabel.Status -> R.string.ui_status
    DetailsFactLabel.Duration -> R.string.ui_duration
})

@Composable
internal fun detailsHourDuration(seconds: Int, total: Boolean): String = uiText(
    if (total) R.string.ux_total_duration else R.string.ux_hours_minutes,
    seconds / 3600, seconds / 60 % 60,
)
