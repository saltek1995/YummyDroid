package me.yummydroid.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.outlined.StarOutline
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.ceil
import me.yummydroid.app.data.Anime
import me.yummydroid.app.data.PlaybackProgress
import me.yummydroid.app.data.PosterCardSize
import me.yummydroid.app.data.VideoSubscription
import me.yummydroid.app.formatRating
import me.yummydroid.app.ui.components.animatedFocusBorder

internal const val AnimeCardPosterAspectRatio = 2f / 3f
internal const val AnimeCardExpandedTitleLines = 8
internal val AnimeCardBadgeHeight = 26.dp

internal val LocalPosterCardSize = compositionLocalOf { PosterCardSize.Standard }
internal val LocalAnimeCardRatings = compositionLocalOf<Map<Long, Int?>> { emptyMap() }

internal fun VideoSubscription.profileAnimeCardData(fallbackTitle: String): Anime = Anime(
    id = animeId,
    title = title.ifBlank { fallbackTitle },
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

internal fun animeCardUserRating(anime: Anime, ratings: Map<Long, Int?>): Int? =
    animeCardUserRating(anime.id, anime.userRating, ratings)

internal fun animeCardUserRating(animeId: Long, payloadRating: Int?, ratings: Map<Long, Int?>): Int? =
    if (ratings.containsKey(animeId)) ratings[animeId] else payloadRating

internal fun ratingAccessibilityDescription(ratingText: String?, userRating: Int?): String =
    listOfNotNull(
        ratingText?.let { "Общая оценка: $it" },
        userRating?.let { "Ваша оценка: $it" } ?: "Вы ещё не оценили",
    ).joinToString(". ")

internal val LocalHistoryProgress = compositionLocalOf<Map<Long, PlaybackProgress>> { emptyMap() }

internal fun String.isReleasedStatus(): Boolean = when (trim().lowercase()) {
    "вышел", "вийшов", "released", "finished airing", "completed" -> true
    else -> false
}

@Composable
private fun compactCardMeta(anime: Anime, meta: String?): String {
    if (meta != null) return meta
    val type = when (anime.type.trim().lowercase()) {
        "полнометражный фильм", "повнометражний фільм", "feature film", "full-length film" -> cardFilmLabel()
        else -> anime.type
    }
    return remember(anime.year, type, anime.status) {
        animeCardMetaText(anime.year, type, anime.status)
    }
}

internal fun animeCardMetaText(year: Int?, type: String, status: String): String = buildString {
    if (year != null && year > 0) append(year)
    if (type.isNotBlank()) {
        if (isNotEmpty()) append(" • ")
        append(type)
    }
    // A standalone status is useful when the server omits the year and type.
    if (status.isNotBlank() && (isEmpty() || !status.isReleasedStatus())) {
        if (isNotEmpty()) append(" • ")
        append(status)
    }
}

internal val CatalogGridGap = 12.dp
internal val BrowseGridVerticalGap = 16.dp

internal fun browseGridItemHeight(
    maxWidth: Dp,
    columns: Int,
    horizontalPadding: Dp,
    gap: Dp = CatalogGridGap,
): Dp {
    if (columns <= 0 || maxWidth <= 0.dp) return 0.dp
    val horizontalGaps = gap * (columns - 1).coerceAtLeast(0).toFloat()
    val itemWidth = ((maxWidth - horizontalPadding * 2f - horizontalGaps) / columns.toFloat())
        .coerceAtLeast(0.dp)
    return itemWidth / AnimeCardPosterAspectRatio
}

internal data class AdaptiveGrid(val padding: Dp, val columns: Int, val itemHeight: Dp)

// The same window can contain several grids with different tab strips, search
// rows and wrapped labels. Use one reference height for the short-window rule.
// The actual bars still determine each grid's scroll and focus insets.
internal val primaryBarHeight = shelfInsets(topTabs = true, showSections = true, hasQuery = false).calculateTopPadding()

@Composable
internal fun adaptiveGrid(width: Dp): AdaptiveGrid {
    val windowHeight = currentWindowSizeDp().height
    val height = if (windowHeight > 0.dp) windowHeight - primaryBarHeight else Dp.Infinity
    return calculateAdaptiveGrid(width, LocalPosterCardSize.current, LocalDensity.current.fontScale, height)
}

@Composable
internal fun AdaptiveGrid.posterWidthPx(): Int =
    gridPosterWidthPx(with(LocalDensity.current) { itemHeight.toPx() })

internal fun shelfHorizontalPadding(width: Dp): Dp =
    if (width < 340.dp) 12.dp else 16.dp

internal fun calculateAdaptiveGrid(
    width: Dp, size: PosterCardSize, font: Float, height: Dp = Dp.Infinity,
    padding: Dp = shelfHorizontalPadding(width),
): AdaptiveGrid {
    val available = (width - padding * 2f).coerceAtLeast(0.dp)
    val scale = font.coerceIn(1f, 1.65f)
    val gap = CatalogGridGap
    val slot = available + gap
    fun capacity(poster: Dp) = (slot / (poster * scale + gap)).toInt()

    if (available <= gap * 2) return AdaptiveGrid(padding, 1, available / AnimeCardPosterAspectRatio)

    // Round one reference grid, then move by at least one whole column in
    // either direction. Three independent divisions can round to the same grid.
    val reference = minOf(capacity(136.dp), maxOf(8, capacity(168.dp)))
    // Prefer a complete first row, including its captions, in a shallow viewport.
    // Leave room for two further size steps without shrinking the smallest covers indefinitely.
    val fittingWidth = maxOf(136.dp * scale, (height - gap * 2) * AnimeCardPosterAspectRatio)
    val minimumLarge = ceil(slot / (fittingWidth + gap)).toInt().coerceIn(1, maxOf(1, capacity(88.dp) - 2))
    val standard = maxOf(reference, minimumLarge + 1)
    val step = ((standard + 2) / 4).coerceAtLeast(1)
    val columns = when (size) {
        PosterCardSize.Compact -> standard + step
        PosterCardSize.Standard -> standard
        PosterCardSize.Large -> maxOf(minimumLarge, standard - step)
    }
    return AdaptiveGrid(padding, columns, browseGridItemHeight(width, columns, padding, gap))
}

@Composable
internal fun Modifier.catalogCardFrame(focused: Boolean): Modifier {
    val shape = RoundedCornerShape(14.dp)
    // Clip the composed poster and scrim once. Clipping each draw separately
    // lets the bright poster bleed through the antialiased edge of the scrim.
    return fillMaxWidth()
        .then(if (focused) Modifier.animatedFocusBorder(true, 14.dp) else Modifier)
        .aspectRatio(AnimeCardPosterAspectRatio)
        .graphicsLayer(shape = shape, clip = true, compositingStrategy = CompositingStrategy.Offscreen)
        .background(MaterialTheme.colorScheme.surface)
}

@Composable
internal fun AdaptiveAnimeCard(
    anime: Anime, meta: String?, extra: (@Composable () -> Unit)?, focused: Boolean, expanded: Boolean,
    modifier: Modifier = Modifier,
    posterWidthPx: Int? = null,
    preparing: Boolean = false,
) {
    // Keep a single focus and click target while the TV grid finishes mounting.
    val frame = modifier.catalogCardFrame(focused)
    Box(if (preparing) frame.semantics { contentDescription = anime.title } else frame) {
        if (preparing) return@Box
        val history = LocalHistoryProgress.current[anime.id]
        val rating = animeCardUserRating(anime, LocalAnimeCardRatings.current)
        CatalogPoster(anime.id, anime.posterUrl, posterWidthPx)
        Column(Modifier.fillMaxSize()) {
            Row(
                Modifier.fillMaxWidth().padding(start = 8.dp, top = 8.dp, end = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalAlignment = Alignment.Top,
            ) {
                val badge = Modifier.background(Color(0xDA111217), RoundedCornerShape(8.dp))
                Column(
                    Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    CardStatistics(anime, rating)
                    extra?.invoke()
                }
                AnimeMarkIcons(anime.id, badge, vertical = true, overPoster = true)
            }
            if (history != null) {
                HistoryCardCaption(anime.title, history, expanded,
                    modifier = Modifier.fillMaxWidth().weight(1f))
            } else CatalogPosterCaption(
                anime.title, compactCardMeta(anime, meta), expanded, Modifier.fillMaxWidth().weight(1f),
            )
        }
        if (history != null) {
            HistoryCardProgress(history, modifier = Modifier.align(Alignment.BottomCenter))
        }
    }
}

@Composable
internal fun CatalogPosterCaption(
    title: String, metadata: String, expanded: Boolean, modifier: Modifier, prefix: String? = null,
) {
    if (!expanded) {
        // Only the focused poster needs a constraint-dependent line count. In the
        // grid, measure metadata first and let Text ellipsize in the remaining space.
        Box(modifier, contentAlignment = Alignment.BottomCenter) {
            PosterCaptionText(title, metadata, prefix, titleLines = 2, metaLines = 1)
        }
        return
    }
    BoxWithConstraints(modifier, contentAlignment = Alignment.BottomCenter) {
        val density = LocalDensity.current
        val compact = LocalPosterCardSize.current == PosterCardSize.Compact
        val titleLine = with(density) { if (compact) 17.sp.toDp() else 19.sp.toDp() }
        val metaLine = with(density) { 17.sp.toDp() }
        val available = (maxHeight - 28.dp).coerceAtLeast(0.dp)
        val metaLines = if (available >= titleLine * 3f + metaLine * 3f) 3 else 1
        val titleLines = ((available - metaLine * metaLines.toFloat()) / titleLine)
            .toInt().coerceIn(1, AnimeCardExpandedTitleLines)
        PosterCaptionText(title, metadata, prefix, titleLines, metaLines)
    }
}

@Composable
private fun PosterCaptionText(title: String, metadata: String, prefix: String?, titleLines: Int, metaLines: Int) {
    val compact = LocalPosterCardSize.current == PosterCardSize.Compact
    val side = if (compact) 7.dp else 9.dp
    val fade = remember {
        Brush.verticalGradient(0f to Color.Transparent, 0.22f to Color(0xBA090A0F), 1f to Color(0xF7090A0E))
    }
    Column(
        Modifier.fillMaxWidth().background(fade)
            .padding(start = side, end = side, bottom = side, top = 18.dp),
        verticalArrangement = Arrangement.Bottom,
    ) {
        Text(title, Modifier.weight(1f, fill = false), color = Color.White, fontWeight = FontWeight.Bold,
            fontSize = if (compact) 13.sp else 15.sp, lineHeight = if (compact) 17.sp else 19.sp,
            maxLines = titleLines, overflow = TextOverflow.Ellipsis)
        PosterMetadata(metadata, prefix, metaLines, Color(0xFFE0E1E5))
    }
}

@Composable
internal fun PosterMetadata(metadata: String, prefix: String?, maxLines: Int, tint: Color) {
    // One text layout keeps the count first and the author on the same baseline.
    // Always reserve the line while sparse recommendations receive their metadata.
    val line = when {
        prefix == null -> metadata
        metadata.isBlank() -> prefix
        else -> "$prefix • $metadata"
    }
    Text(line, color = tint, fontSize = 12.sp, lineHeight = 17.sp, maxLines = maxLines, overflow = TextOverflow.Ellipsis)
}

internal fun cardProgressFraction(positionMs: Long, durationMs: Long): Float? =
    if (durationMs <= 0L) null else (positionMs.toFloat() / durationMs).coerceIn(0f, 1f)

@Composable
private fun CardStatistics(anime: Anime, rating: Int?) {
    val score = remember(anime.rating) { anime.rating?.let(::formatRating) }
    val hasViews = anime.views > 0
    if (score == null && rating == null && !hasViews) return
    val label = remember(score, rating) { ratingAccessibilityDescription(score, rating) }
    // Keep each number with its icon when the marks leave room for only one statistic per line.
    FlowRow(
        Modifier.background(Color(0xDA111217), RoundedCornerShape(8.dp))
            .semantics { contentDescription = label }
            .padding(horizontal = 5.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(5.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        if (score != null || rating != null) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                Icon(if (rating != null) Icons.Default.Star else Icons.Outlined.StarOutline,
                    null, Modifier.size(14.dp), Color(0xFFFFC465))
                Text(score ?: rating.toString(), color = Color.White, maxLines = 1,
                    fontSize = 12.sp, lineHeight = 15.sp, fontWeight = FontWeight.Bold)
            }
        }
        if (hasViews) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                Icon(Icons.Default.Visibility, cardViewsLabel(), Modifier.size(14.dp), Color.White)
                Text(localizedViews(anime.views), color = Color.White, fontSize = 11.sp,
                    lineHeight = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}
