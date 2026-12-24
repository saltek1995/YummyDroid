package me.yummydroid.app.ui

import me.yummydroid.app.R
import me.yummydroid.app.formatPlaybackTime
import me.yummydroid.app.data.PlaybackProgress

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.draw.clip
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.outlined.StarOutline
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material3.Icon
import me.yummydroid.app.formatRating
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import me.yummydroid.app.data.Anime
import me.yummydroid.app.data.PosterCardSize
import me.yummydroid.app.ui.components.animatedFocusBorder

internal val LocalHistoryProgress = androidx.compose.runtime.compositionLocalOf<Map<Long, PlaybackProgress>> { emptyMap() }

@Composable
private fun compactCardMeta(anime: Anime, meta: String): String {
    if (meta != anime.meta) return meta
    val type = when (anime.type.trim().lowercase()) {
        "полнометражный фильм", "повнометражний фільм", "feature film", "full-length film" -> uiText(R.string.ux_film)
        else -> anime.type
    }
    val status = anime.status.takeUnless { it.trim().lowercase() in setOf("вышел", "вийшов", "released", "finished airing", "completed") }
    return listOfNotNull(anime.year?.takeIf { it > 0 }?.toString(), type, status)
        .filter { it.isNotBlank() }.joinToString(" • ").ifBlank { meta }
}

internal data class AdaptiveGrid(val padding: Dp, val columns: Int, val itemHeight: Dp, val horizontal: Boolean = false) {
    val horizontalHeight: Dp? get() = itemHeight.takeIf { horizontal }
}

@Composable
internal fun adaptiveGrid(width: Dp, height: Dp, size: PosterCardSize): AdaptiveGrid {
    return calculateAdaptiveGrid(width, size, LocalDensity.current.fontScale, height)
}

internal fun shelfHorizontalPadding(width: Dp): Dp =
    maxOf(if (width < 340.dp) 12.dp else 16.dp, (width - 1440.dp) / 2f)

internal fun calculateAdaptiveGrid(width: Dp, size: PosterCardSize, font: Float, height: Dp = Dp.Infinity): AdaptiveGrid {
    val padding = shelfHorizontalPadding(width)
    val available = (width - padding * 2f).coerceAtLeast(0.dp)
    val minWidth = when (size) {
        PosterCardSize.Compact -> 112.dp
        PosterCardSize.Standard -> 136.dp
        PosterCardSize.Large -> 194.dp
    } * font.coerceIn(1f, 1.65f)
    val gap = CatalogGridGap
    // Keep titles beside their posters in shallow windows, including the first row below Continue.
    if (width > height && height < 380.dp && width >= 456.dp) {
        val rowHeight = maxOf(96.dp, 86.dp * font.coerceAtLeast(1f))
        val rowWidth = rowHeight * AnimeCardPosterAspectRatio + minWidth + 34.dp
        val across = ((available + gap) / (rowWidth + gap)).toInt().coerceIn(1, 5)
        return AdaptiveGrid(padding, across, rowHeight, horizontal = true)
    }
    val columns = ((available + gap) / (minWidth + gap)).toInt().coerceIn(1, 8)
    return AdaptiveGrid(padding, columns, browseGridItemHeight(width, columns, padding, gap))
}

@Composable
internal fun AdaptiveAnimeCard(
    anime: Anime, meta: String, extra: (@Composable () -> Unit)?, focused: Boolean, expanded: Boolean,
    horizontalHeight: Dp? = null,
    posterWidthPx: Int? = null,
) {
    val history = LocalHistoryProgress.current[anime.id]
    val subtitle = if (history != null) uiText(R.string.ux_history_position, history.episode, formatPlaybackTime(history.positionMs))
        else compactCardMeta(anime, meta)
    val shape = RoundedCornerShape(14.dp)
    val colors = MaterialTheme.colorScheme
    val base = Modifier.fillMaxWidth().animatedFocusBorder(focused, 14.dp).background(colors.surface, shape)
    val rating = animeCardUserRating(anime, LocalAnimeCardRatings.current)
    val cell = if (horizontalHeight != null) base.height(horizontalHeight) else base.aspectRatio(AnimeCardPosterAspectRatio)
    Box(cell.clip(shape)) {
        if (horizontalHeight != null) {
            Row(Modifier.fillMaxSize(), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.fillMaxHeight().aspectRatio(AnimeCardPosterAspectRatio, matchHeightConstraintsFirst = true)) {
                    PosterImage(anime.posterUrl, null, Modifier.fillMaxSize(), posterWidthPx)
                    if (extra != null) Box(Modifier.align(Alignment.BottomCenter).padding(bottom = 5.dp)) { extra() }
                }
                Column(
                    Modifier.weight(1f).padding(horizontal = 10.dp, vertical = 4.dp),
                    verticalArrangement = Arrangement.spacedBy(3.dp),
                ) {
                    Text(anime.title, color = colors.onSurface, fontWeight = FontWeight.Bold,
                        fontSize = 15.sp, lineHeight = 19.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Text(subtitle, color = colors.onSurfaceVariant, fontSize = 12.sp, lineHeight = 17.sp,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                    CardStatistics(anime, rating)
                }
                AnimeMarkIcons(anime.id, Modifier.padding(end = 8.dp), vertical = true)
            }
        } else {
            PosterImage(anime.posterUrl, null, Modifier.fillMaxSize(), posterWidthPx)
            Column(Modifier.fillMaxSize()) {
                Row(
                    Modifier.fillMaxWidth().padding(start = 8.dp, top = 8.dp, end = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalAlignment = Alignment.Top,
                ) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        CardStatistics(anime, rating)
                        extra?.invoke()
                    }
                    AnimeMarkIcons(
                        anime.id,
                        Modifier.background(Color(0xDA111217), RoundedCornerShape(8.dp)),
                        vertical = true,
                    )
                }
                BoxWithConstraints(Modifier.fillMaxWidth().weight(1f)) {
                    val density = LocalDensity.current
                    val titleLine = with(density) { 19.sp.toDp() }
                    val metaLine = with(density) { 17.sp.toDp() }
                    val available = (maxHeight - 28.dp).coerceAtLeast(0.dp)
                    val metaLines = if (expanded && available >= titleLine * 3f + metaLine * 3f) 3 else 1
                    val titleLines = ((available - metaLine * metaLines.toFloat()) / titleLine)
                        .toInt().coerceIn(1, if (expanded) AnimeCardExpandedTitleLines else 2)
                    Column(
                        Modifier.align(Alignment.BottomCenter).fillMaxWidth()
                            .background(Brush.verticalGradient(
                                0f to Color.Transparent, 0.22f to Color(0xBA090A0F), 1f to Color(0xF7090A0E),
                            ))
                            .padding(start = 9.dp, end = 9.dp, bottom = 9.dp, top = 18.dp),
                        verticalArrangement = Arrangement.Bottom,
                    ) {
                        Text(anime.title, color = Color.White, fontWeight = FontWeight.Bold,
                            fontSize = 15.sp, lineHeight = 19.sp, maxLines = titleLines, overflow = TextOverflow.Ellipsis)
                        Text(subtitle, color = Color(0xFFE0E1E5), fontSize = 12.sp, lineHeight = 17.sp,
                            maxLines = metaLines, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
        if (history != null && history.durationMs > 0) {
            val fraction = (history.positionMs.toFloat() / history.durationMs).coerceIn(0f, 1f)
            val label = uiText(R.string.ux_history_progress, (100 * fraction).toInt())
            Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(3.dp)
                .semantics { contentDescription = label }.background(Color.White.copy(alpha = 0.3f))) {
                Box(Modifier.fillMaxWidth(fraction).fillMaxHeight().background(colors.primary))
            }
        }
    }
}

@Composable
private fun CardStatistics(anime: Anime, rating: Int?) {
    val score = anime.rating?.let(::formatRating)
    if (score == null && rating == null && anime.views <= 0) return
    // Keep each number with its icon when the marks leave room for only one statistic per line.
    FlowRow(
        Modifier.background(Color(0xDA111217), RoundedCornerShape(8.dp))
            .semantics { contentDescription = ratingAccessibilityDescription(score, rating) }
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
        if (anime.views > 0) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                Icon(Icons.Default.Visibility, null, Modifier.size(14.dp), Color.White)
                Text(localizedViews(anime.views), color = Color.White, fontSize = 11.sp,
                    lineHeight = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}
