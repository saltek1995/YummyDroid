package me.yummydroid.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import me.yummydroid.app.data.RelatedAnime
import me.yummydroid.app.formatRating
import me.yummydroid.app.ui.components.dpadClickable
import me.yummydroid.app.ui.theme.YummyColors
import me.yummydroid.app.ui.theme.YummyRadii
import me.yummydroid.app.ui.theme.YummySpacing
import me.yummydroid.app.ui.theme.YummySurfaceRole
import me.yummydroid.app.ui.theme.offlineTextColor
import me.yummydroid.app.ui.theme.yummySurfaceBorder
import me.yummydroid.app.ui.theme.yummySurfaceColor
import me.yummydroid.app.ui.theme.yummySurfaceContentColor

@Composable
internal fun DetailsScreenshotThumbnail(
    screenshot: String,
    description: String,
    onClick: () -> Unit,
    input: ScreenshotInput,
    width: Dp,
    thumbnailWidthPx: Int? = null,
) {
    val shape = RoundedCornerShape(8.dp)
    Box(
        modifier = Modifier.width(width).aspectRatio(16f / 9f)
            .then(input.focus)
            .clip(shape)
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .then(input.edge)
            .dpadClickable(shape, onClick)
            .then(input.navigation),
    ) {
        PosterImage(screenshot, description, Modifier.fillMaxSize(), posterWidthPx = thumbnailWidthPx)
    }
}

@Composable
internal fun RelatedAnimeOrderList(
    relatedAnime: List<RelatedAnime>,
    compact: Boolean,
    onOpenAnime: (Long, Any?) -> Unit,
    focusBlockKey: Any? = null,
    itemModifier: (Int, Any?) -> Modifier = { _, _ -> Modifier },
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        color = yummySurfaceColor(YummySurfaceRole.Panel),
        contentColor = yummySurfaceContentColor(YummySurfaceRole.Panel),
        border = yummySurfaceBorder(YummySurfaceRole.Panel),
        shape = YummyRadii.smallShape,
    ) {
        Column(
            modifier = Modifier.padding(horizontal = YummySpacing.lg, vertical = YummySpacing.md),
            verticalArrangement = Arrangement.spacedBy(YummySpacing.sm),
        ) {
            relatedAnime.forEachIndexed { index, related ->
                val itemFocusKey = detailsRelatedAnimeFocusKey(focusBlockKey, related.id)
                RelatedAnimeOrderRow(
                    index = index + 1,
                    relatedAnime = related,
                    isCompact = compact,
                    onClick = { onOpenAnime(related.id, itemFocusKey) },
                    modifier = itemModifier(index, itemFocusKey),
                )
            }
        }
    }
}

@Composable
private fun RelatedAnimeOrderRow(
    index: Int,
    relatedAnime: RelatedAnime,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    isCompact: Boolean,
) {
    val titleColor = if (relatedAnime.isCurrent) {
        offlineTextColor()
    } else {
        MaterialTheme.colorScheme.primary
    }
    val meta = remember(relatedAnime.type, relatedAnime.relation, relatedAnime.year) {
        listOfNotNull(
            relatedAnime.type.takeIf { it.isNotBlank() },
            relatedAnime.relation.takeIf { it.isNotBlank() },
            relatedAnime.year?.toString(),
        ).joinToString(", ")
    }
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .dpadClickable(YummyRadii.actionShape, onClick),
        color = Color.Transparent,
        contentColor = MaterialTheme.colorScheme.onSurface,
        shape = YummyRadii.actionShape,
    ) {
        RelatedAnimeOrderRowContent(
            index = index,
            relatedAnime = relatedAnime,
            titleColor = titleColor,
            meta = meta,
            compact = isCompact,
        )
    }
}

@Composable
private fun RelatedAnimeOrderRowContent(
    index: Int,
    relatedAnime: RelatedAnime,
    titleColor: Color,
    meta: String,
    compact: Boolean,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = if (compact) 58.dp else 48.dp)
            .padding(horizontal = YummySpacing.sm, vertical = YummySpacing.xs),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(YummySpacing.xs),
    ) {
        Text(
            text = "$index.",
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.widthIn(min = 18.dp),
        )
        if (compact) {
            RelatedAnimeCompactText(relatedAnime.title, meta, titleColor, Modifier.weight(1f))
        } else {
            RelatedAnimeWideText(
                title = relatedAnime.title,
                meta = meta,
                titleColor = titleColor,
                modifier = Modifier.weight(1.3f),
                metaModifier = Modifier.weight(1f),
            )
        }
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(YummySpacing.xs),
        ) {
            RelatedAnimeRating(relatedAnime.rating)
            AnimeMarkIcons(relatedAnime.id)
        }
    }
}

@Composable
private fun RelatedAnimeCompactText(
    title: String,
    meta: String,
    titleColor: Color,
    modifier: Modifier,
) {
    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(YummySpacing.xs),
    ) {
        RelatedAnimeTitle(title, titleColor, Modifier)
        if (meta.isNotBlank()) {
            RelatedAnimeMeta(meta, Modifier)
        }
    }
}

@Composable
private fun RelatedAnimeWideText(
    title: String,
    meta: String,
    titleColor: Color,
    modifier: Modifier,
    metaModifier: Modifier,
) {
    RelatedAnimeTitle(title, titleColor, modifier)
    if (meta.isNotBlank()) RelatedAnimeMeta(meta, metaModifier)
}

@Composable
private fun RelatedAnimeTitle(title: String, color: Color, modifier: Modifier) {
    Text(
        text = title,
        style = MaterialTheme.typography.bodyLarge,
        color = color,
        modifier = modifier,
    )
}

@Composable
private fun RelatedAnimeMeta(meta: String, modifier: Modifier) {
    Text(
        text = meta,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = modifier,
    )
}

@Composable
private fun RelatedAnimeRating(rating: Double?) {
    rating?.let {
        Surface(
            modifier = Modifier.size(AnimeCardBadgeHeight),
            color = YummyColors.rating,
            contentColor = Color(0xFF211200),
            shape = YummyRadii.smallShape,
        ) {
            Box(contentAlignment = Alignment.Center) {
                Text(
                    text = remember(it) { formatRating(it) },
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Bold,
                )
            }
        }
    }
}

internal fun detailsRelatedAnimeFocusKey(blockKey: Any?, animeId: Long): Any? {
    return blockKey?.let { "$it:related:$animeId" }
}
