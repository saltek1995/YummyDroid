package me.yummydroid.app.ui

import me.yummydroid.app.data.BrowseFilters
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.FormatListBulleted
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.outlined.StarOutline
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import me.yummydroid.app.data.AnimeDetails
import me.yummydroid.app.data.FilterOption
import me.yummydroid.app.data.offlineStatusKey
import me.yummydroid.app.formatDuration
import me.yummydroid.app.formatRating
import me.yummydroid.app.ui.components.dpadClickable
import me.yummydroid.app.ui.theme.YummyRadii
import me.yummydroid.app.ui.theme.YummySpacing

// DetailsHeroFacts
internal enum class DetailsFactLabel { Year, Studio, Studios, Director, Directors, Type, AgeRating, Status, Duration }

internal fun titleCatalogFilters(
    focusModifier: ((Int) -> Modifier)? = null,
    open: (BrowseFilters) -> Unit,
) = DetailsHeroFilters(
    focusModifier = focusModifier,
    onYear = { open(BrowseFilters(fromYear = it, toYear = it)) },
    onGenre = { open(BrowseFilters(genres = setOf(it.value))) },
    onStudio = { open(BrowseFilters(studios = setOf(it.value), studioTitles = mapOf(it.value to it.title))) },
    onCreator = { open(BrowseFilters(creators = setOf(it.value), creatorTitles = mapOf(it.value to it.title))) },
)

internal data class DetailsHeroFilters(
    val focusModifier: ((Int) -> Modifier)?,
    val onYear: (Int) -> Unit,
    val onGenre: (FilterOption) -> Unit,
    val onStudio: (FilterOption) -> Unit,
    val onCreator: (FilterOption) -> Unit,
)

internal data class DetailsHeroFact(
    val label: DetailsFactLabel,
    val value: String,
)

internal data class DetailsHeroFactContent(
    val details: AnimeDetails,
    val year: Int?,
    val genres: List<FilterOption>,
    val focus: DetailsFactFocus,
    val facts: List<DetailsHeroFact>,
    val extendedFacts: List<DetailsHeroFact>,
)

internal data class DetailsHeroFactLimits(
    val genres: Int,
    val linkedOptions: Int,
    val plainFacts: Int,
)

internal fun detailsHeroFactLimits(compact: Boolean): DetailsHeroFactLimits =
    if (compact) {
        DetailsHeroFactLimits(genres = 4, linkedOptions = 3, plainFacts = 5)
    } else {
        DetailsHeroFactLimits(genres = 8, linkedOptions = 6, plainFacts = 8)
    }

@Composable
internal fun HeroMetadata(
    content: DetailsHeroFactContent,
    filters: DetailsHeroFilters?,
    groupDuration: Boolean = false,
) {
    if (content.year == null && content.facts.isEmpty()) return
    val colors = MaterialTheme.colorScheme
    val style = MaterialTheme.typography.bodyMedium
    content.year?.let { year ->
        val label = detailsFactLabel(DetailsFactLabel.Year)
        Text(
            year.toString(), color = colors.primary, fontWeight = FontWeight.Bold, style = style,
            modifier = (filters?.focusModifier?.invoke(DetailsHeroFocusIndex.FactYear) ?: Modifier)
                .semantics { contentDescription = "$label $year" }
                .then(if (filters != null) Modifier.dpadClickable(YummyRadii.actionShape) { filters.onYear(year) } else Modifier)
                .padding(vertical = 5.dp),
        )
    }
    val facts = content.facts
    // Keep the last fact beside the clock when the entire metadata line can't fit.
    if (groupDuration && facts.size >= 2 && facts.last().label == DetailsFactLabel.Duration) {
        facts.dropLast(2).forEach { HeroMetadataItem(it) }
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(YummySpacing.sm),
            verticalArrangement = Arrangement.spacedBy(YummySpacing.xs),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            facts.takeLast(2).forEach { HeroMetadataItem(it) }
        }
    } else {
        facts.forEach { HeroMetadataItem(it) }
    }
}

@Composable
private fun HeroMetadataItem(fact: DetailsHeroFact) {
    val label = detailsFactLabel(fact.label)
    val color = MaterialTheme.colorScheme.onSurfaceVariant
    Row(
        Modifier.semantics(mergeDescendants = true) { contentDescription = "$label ${fact.value}" },
        horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically,
    ) {
        if (fact.label == DetailsFactLabel.Duration) {
            Icon(Icons.Default.Schedule, null, Modifier.size(16.dp), color)
        }
        Text(fact.value, color = color, style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
internal fun HeroGenres(
    content: DetailsHeroFactContent,
    filters: DetailsHeroFilters?,
    compact: Boolean,
    genreLabel: String,
    collapseLabel: String,
) {
    val genres = content.genres
    val limit = detailsHeroFactLimits(compact).genres
    var expanded by rememberSaveable(content.details.id) { mutableStateOf(false) }
    val colors = MaterialTheme.colorScheme
    val links = filters?.takeIf { content.details.genreTags.isNotEmpty() }
    val visible = if (expanded) genres else genres.take(limit)
    visible.forEachIndexed { index, genre ->
        val shape = YummyRadii.actionShape
        Text(
            genre.title, color = colors.onSurface, style = MaterialTheme.typography.labelLarge,
            modifier = (links?.focusModifier?.invoke(content.focus.genre(index)) ?: Modifier)
                .background(colors.surface, shape)
                .then(if (links != null) Modifier.dpadClickable(shape) { links.onGenre(genre) } else Modifier)
                .padding(horizontal = 9.dp, vertical = 6.dp),
        )
    }
    if (genres.size > limit) {
        MoreFacts(
            genreLabel, collapseLabel, genres.size - limit, expanded,
            filters?.focusModifier?.invoke(DetailsHeroFocusIndex.GenresToggle) ?: Modifier,
        ) { expanded = !expanded }
    }
}

@Composable
internal fun HeroCredits(
    content: DetailsHeroFactContent,
    filters: DetailsHeroFilters?,
    collapseLabel: String,
) {
    AdaptiveCredits(
        content.details.id, detailsFactLabel(if (content.details.studios.size > 1) DetailsFactLabel.Studios else DetailsFactLabel.Studio),
        content.details.studios, filters?.focusModifier,
        content.focus::studio, filters?.onStudio, DetailsHeroFocusIndex.StudiosToggle, collapseLabel,
    )
    AdaptiveCredits(
        content.details.id, detailsFactLabel(if (content.details.creators.size > 1) DetailsFactLabel.Directors else DetailsFactLabel.Director),
        content.details.creators, filters?.focusModifier,
        content.focus::creator, filters?.onCreator, DetailsHeroFocusIndex.CreatorsToggle, collapseLabel,
    )
}

@Composable
private fun AdaptiveCredits(
    id: Long,
    label: String,
    options: List<FilterOption>,
    focusModifier: ((Int) -> Modifier)?,
    focusIndex: (Int) -> Int,
    onSelected: ((FilterOption) -> Unit)?,
    toggleIndex: Int,
    collapseLabel: String,
) {
    if (options.isEmpty()) return
    var expanded by rememberSaveable(id) { mutableStateOf(false) }
    val visible = if (expanded || options.size <= 2) options else options.take(1)
    val grouped = visible.size > 1
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(if (grouped) 6.dp else 0.dp),
        itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
        visible.forEachIndexed { index, option ->
            val shape = YummyRadii.smallShape
            Text(
                option.title, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary,
                fontWeight = FontWeight.SemiBold,
                modifier = (focusModifier?.invoke(focusIndex(index)) ?: Modifier)
                    .then(if (grouped) Modifier.background(MaterialTheme.colorScheme.surface, shape) else Modifier)
                    .then(if (onSelected != null) Modifier.dpadClickable(shape) { onSelected(option) } else Modifier)
                    .padding(horizontal = if (grouped || focusModifier == null) 8.dp else 0.dp, vertical = 6.dp),
            )
        }
        if (options.size > 2) {
            MoreFacts(label, collapseLabel, options.size - 1, expanded, focusModifier?.invoke(toggleIndex) ?: Modifier) {
                expanded = !expanded
            }
        }
    }
}

@Composable
private fun MoreFacts(
    label: String,
    collapseLabel: String,
    hidden: Int,
    expanded: Boolean,
    modifier: Modifier,
    onClick: () -> Unit,
) {
    val color = MaterialTheme.colorScheme.primary
    val shape = YummyRadii.actionShape
    val count = "+$hidden"
    Row(
        modifier.background(color.copy(alpha = 0.1f), shape)
            .semantics {
                role = Role.Button
                contentDescription = if (expanded) "$collapseLabel · $label" else "$label $count"
            }
            .dpadClickable(shape, onClick)
            .padding(horizontal = 10.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (expanded) Icon(Icons.Default.ExpandLess, null, Modifier.size(20.dp), color)
        else Text(count, style = MaterialTheme.typography.labelLarge, color = color)
    }
}

@Composable
internal fun AnimeDetails.heroFactContent(apiEpisodeCount: Int, compact: Boolean): DetailsHeroFactContent {
    val limits = detailsHeroFactLimits(compact)
    val (short, extended) = heroFacts(apiEpisodeCount).partition { it.value.length <= 30 && '\n' !in it.value }
    return DetailsHeroFactContent(
        details = this,
        year = year?.takeIf { it > 0 },
        genres = remember(genreTags, genres) { genreTags.ifEmpty { genres.map { FilterOption(it, "") } } },
        focus = remember(genreTags.size, genres.size, studios.size, creators.size) { DetailsFactFocus(this) },
        facts = short.take(limits.plainFacts),
        extendedFacts = extended,
    )
}

internal fun titleStatusLabel(status: String): Int? =
    FilterOption(status, status.offlineStatusKey() ?: status.trim().lowercase()).catalogOptionLabel("status")

@Composable
private fun AnimeDetails.heroFacts(apiEpisodeCount: Int): List<DetailsHeroFact> {
    val duration = when {
        durationSeconds >= 3600 -> detailsHourDuration(durationSeconds, apiEpisodeCount > 1)
        else -> formatDuration(durationSeconds)
    }
    return buildList {
        add(DetailsHeroFact(DetailsFactLabel.Type, type))
        add(DetailsHeroFact(DetailsFactLabel.AgeRating, minAge))
        if (episodeCount <= 0 || episodeAired < episodeCount || !status.isReleasedStatus()) {
            val label = remember(status) { titleStatusLabel(status) }
            add(DetailsHeroFact(DetailsFactLabel.Status, label?.let { uiText(it) } ?: status))
        }
        // The progress summary already includes the episode count on both platforms.
        if (durationSeconds > 0 && duration != null) add(DetailsHeroFact(DetailsFactLabel.Duration, duration))
    }.filter { it.value.isPresentFactValue() }
}

// DetailsHeroProgressSummary
@Composable
internal fun DetailsHeroProgressSummary(
    episodeSummary: String,
    downloadedSummary: String?,
    episodeAvailabilitySummary: String? = null,
) {
    if (episodeAvailabilitySummary == null && episodeSummary.isBlank() && downloadedSummary == null) return
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(YummySpacing.md),
        verticalArrangement = Arrangement.spacedBy(YummySpacing.xs),
        itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        if (episodeSummary.isNotBlank()) {
            Text(
                text = episodeSummary,
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        episodeAvailabilitySummary?.let { summary ->
            Text(
                text = summary,
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        downloadedSummary?.let { summary ->
            Text(
                text = summary,
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
// DetailsHeroRatingBadge
@Composable
internal fun DetailsRatingBadge(
    rating: Double,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    userRating: Int? = null,
) {
    val shape = YummyRadii.actionShape
    val ratingColor = ratingColorForSiteScale(rating, isLightAppearance())
    val ratingText = remember(rating) { formatRating(rating) }
    val textStyle = MaterialTheme.typography.titleLarge.withoutFontPadding()
    val description = ratingAccessibilityDescription(ratingText, userRating)
    Surface(
        modifier = modifier
            .semantics { contentDescription = description }
            .then(if (enabled) Modifier.dpadClickable(shape, onClick) else Modifier),
        shape = shape,
        color = Color.Transparent,
        contentColor = ratingColor,
    ) {
        Row(
            modifier = Modifier.heightIn(min = 26.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            Icon(
                if (userRating != null) Icons.Default.Star else Icons.Outlined.StarOutline,
                contentDescription = null,
                modifier = Modifier.size(25.dp),
                tint = ratingColor,
            )
            Text(
                text = ratingText,
                style = textStyle,
                fontWeight = FontWeight.Bold,
            )
        }
    }
}
internal fun ratingColorForSiteScale(rating: Double, light: Boolean = false): Color {
    val color = when {
        rating < 5.0 -> Color(0xFFFF6666)
        rating < 7.0 -> Color(0xFFF2B800)
        else -> Color(0xFF3CCE7B)
    }
    return if (light) Color.Black.copy(alpha = 0.56f).compositeOver(color) else color
}

@Composable
internal fun DetailsViewCounts(details: AnimeDetails, compact: Boolean = false) {
    if (details.views > 0L) HeroMetricItem(
        icon = Icons.Default.Visibility,
        text = localizedViews(details.views),
        compact = compact,
    )
    details.listsCount.takeIf { it > 0L }?.let { count ->
        HeroMetricItem(
            icon = Icons.AutoMirrored.Filled.FormatListBulleted,
            text = localizedViews(count),
            compact = compact,
        )
    }
}

@Composable
private fun HeroMetricItem(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    text: String,
    compact: Boolean,
) {
    val textStyle = with(MaterialTheme.typography) {
        if (compact) labelMedium else labelLarge
    }.withoutFontPadding()
    Row(
        modifier = Modifier.heightIn(min = if (compact) 20.dp else 26.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(if (compact) 16.dp else 19.dp),
        )
        Text(
            text = text,
            style = textStyle,
            autoSize = CompactLabelSize(10.sp, textStyle.fontSize),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
