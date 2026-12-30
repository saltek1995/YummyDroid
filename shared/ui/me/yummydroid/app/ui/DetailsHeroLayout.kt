package me.yummydroid.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpRect
import androidx.compose.ui.unit.constrainHeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import me.yummydroid.app.data.AnimeDetails
import me.yummydroid.app.ui.components.dpadClickable

/** Bounds in the app window, independent of status bar visibility. */
internal data class TopCutout(val left: Dp, val right: Dp, val bottom: Dp)

private val minimumPosterWidth = 104.dp

internal const val DETAILS_HERO_FOCUS_GRAPH_SIZE = 80

internal object DetailsHeroFocusIndex {
    const val PrimaryAction = 0
    const val DownloadAction = 1
    const val ResetAction = 2
    const val RatingBadge = 3
    const val Poster = 4
    const val ShareAction = 5
    const val EpisodesAction = 6
    const val Synopsis = 7
    const val Titles = 8
    const val GenresToggle = 9
    const val SynopsisBody = 10
    const val StudiosToggle = 11
    const val CreatorsToggle = 12
    const val ExtendedFacts = 13
    const val MaterialsAction = 14
    const val SubscriptionsAction = 15
    const val MarkStart = 24
    const val FactGenreStart = 32
    const val FactYear = 40
    const val FactStudioStart = 41
    const val FactCreatorStart = 47
}

internal const val LIGHT_DETAILS_TEXT_SCRIM_ALPHA = 0.90f

internal fun detailsTextScrim(background: Color, light: Boolean): Color =
    background.copy(alpha = if (light) LIGHT_DETAILS_TEXT_SCRIM_ALPHA else 0.8f)

/** Keep the right hand side of a wide backdrop visible, and the text region legible. */
@Composable
internal fun BoxScope.DetailsBackdrop(
    url: String?,
    geometry: DetailsHeroLayoutGeometry,
    scrimModifier: (Brush, Brush) -> Modifier = { across, down -> Modifier.background(across).background(down) },
) {
    if (url.isNullOrBlank()) return
    val bg = MaterialTheme.colorScheme.background
    val light = isLightAppearance()
    // Only the header needs a backdrop. A taller cover should not extend the
    // image and its two scrims behind the full-width synopsis.
    val height = geometry.topPadding + minOf(geometry.posterWidth * 1.5f + 64.dp, 292.dp)
    val scrim = remember(bg, light, scrimModifier) {
        val across = Brush.horizontalGradient(
            0f to bg.copy(alpha = 0.96f), 0.42f to detailsTextScrim(bg, light),
            0.78f to bg.copy(alpha = if (light) 0.83f else 0.32f), 1f to bg.copy(alpha = 0.18f),
        )
        val down = Brush.verticalGradient(
            0f to Color.Transparent, 0.45f to bg.copy(alpha = 0.14f), 1f to bg,
        )
        scrimModifier(across, down)
    }
    Box(Modifier.matchParentSize()) {
        Box(Modifier.fillMaxWidth().height(height)) {
            PosterImage(url, contentDescription = null, modifier = Modifier.matchParentSize())
            Box(Modifier.matchParentSize().then(scrim))
        }
    }
}

// DetailsDescriptionSection
@Composable
internal fun DetailsDescriptionSection(description: String) {
    val normalizedDescription = description.trim()
    if (normalizedDescription.isBlank()) return
    Text(
        text = normalizedDescription,
        style = MaterialTheme.typography.bodyLarge,
        color = MaterialTheme.colorScheme.onSurface,
        modifier = Modifier.fillMaxWidth(),
    )
}

// DetailsFactValue
private val MissingFactValues = setOf(
    "-",
    "\u2014",
    "\u0432\u0402\u201d",
)

internal fun String.isPresentFactValue(): Boolean {
    val normalized = trim()
    return normalized.isNotBlank() &&
        !normalized.equals("unknown", ignoreCase = true) &&
        !normalized.equals("null", ignoreCase = true) &&
        normalized !in MissingFactValues
}

// DetailsPoster
@Composable
internal fun DetailsPoster(
    posterUrl: String,
    title: String,
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
) {
    if (posterUrl.isBlank()) return
    val shape = RoundedCornerShape(12.dp)
    val interactiveModifier = if (onClick != null) {
        Modifier.dpadClickable(shape, onClick)
    } else {
        Modifier
    }
    Box(
        modifier = modifier
            .aspectRatio(2f / 3f)
            .border(1.dp, MaterialTheme.colorScheme.onSurface.copy(alpha = 0.14f), shape)
            .clip(shape)
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .then(interactiveModifier),
    ) {
        PosterImage(
            url = posterUrl,
            contentDescription = title,
            modifier = Modifier.fillMaxSize(),
        )
    }
}

@Composable
internal fun DetailsHeroFrame(
    details: AnimeDetails,
    apiEpisodeCount: Int,
    geometry: DetailsHeroLayoutGeometry,
    filters: DetailsHeroFilters? = null,
    ratings: @Composable () -> Unit,
    poster: @Composable (playbackBeside: Boolean) -> Unit,
    actions: @Composable (fullWidth: Boolean) -> Unit,
    overview: @Composable (DetailsHeroFactContent, DetailsHeroFilters?) -> Unit,
    titlesExpanded: Boolean = false,
    titleModifier: (@Composable (hasAlternate: Boolean) -> Modifier)? = null,
) {
    val facts = details.heroFactContent(apiEpisodeCount, geometry.expanded && geometry.compact)
    val mobile = geometry.mobilePortrait
    val hasCover = details.posterUrl.isNotBlank()
    val scale = LocalDensity.current.fontScale
    // Reserve room before wrapping text. The actual cover is measured last, so
    // resizing it never needs a second pass or a state write from layout.
    val coverLimit = when {
        !hasCover -> 0.dp
        mobile || titlesExpanded -> geometry.posterWidth
        else -> minOf(geometry.posterWidth, 212.dp * scale.coerceIn(1f, 1.35f))
    }
    val gutter = if (hasCover) coverLimit + geometry.gap else 0.dp
    val infoWidth = (geometry.contentWidth - gutter).coerceAtLeast(1.dp)
    val stacked = mobile || infoWidth < 280.dp
    // Expanded names get the whole reading width. The cover and facts
    // stay paired below them instead of leaving a tall empty gutter.
    val fullHeading = mobile && hasCover && titlesExpanded
    val metadataBelow = mobile && !fullHeading && infoWidth < 180.dp * scale
    Column(
        Modifier.fillMaxWidth().padding(
            start = geometry.horizontalPadding + geometry.posterStartInset,
            end = geometry.horizontalPadding + geometry.posterEndInset,
            top = geometry.topPadding, bottom = geometry.verticalPadding,
        ),
        verticalArrangement = Arrangement.spacedBy(if (mobile) 16.dp else 12.dp),
    ) {
        // Keep each interactive subtree in one composition slot on resize, including
        // open menus and the poster viewer. Only their measured positions change.
        Layout(
            modifier = Modifier.fillMaxWidth(),
            content = {
                Box(propagateMinConstraints = true) { if (hasCover) poster(!stacked) }
                // A window can host the same heading between its caption controls.
                Box {
                    if (titleModifier != null) TitleHeading(details, geometry, infoWidth, titlesExpanded, titleModifier)
                }
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(if (mobile) 8.dp else 12.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                    itemVerticalAlignment = Alignment.CenterVertically,
                ) { ratings() }
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(if (mobile) 8.dp else 12.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                    itemVerticalAlignment = Alignment.CenterVertically,
                ) { HeroMetadata(facts, filters, groupDuration = mobile) }
                Box { actions(stacked) }
            },
        ) { items, constraints ->
            val width = constraints.maxWidth
            val reserved = gutter.roundToPx().coerceIn(0, width)
            val column = Constraints.fixedWidth(width - reserved)
            val full = Constraints.fixedWidth(width)
            val maxCoverWidth = coverLimit.roundToPx().coerceAtMost(width)
            val thumbnail = if (stacked) items[0].measure(Constraints.fixedWidth(maxCoverWidth)) else null
            val thumbnailHeight = thumbnail?.height ?: 0
            val heading = items[1].measure(if (fullHeading) full else column)
            // With a large system font a four-line heading can already fill
            // the cover. Give the scores and release counts a full line below it.
            val scoresBelow = metadataBelow && hasCover && infoWidth < 142.dp * scale &&
                heading.height >= thumbnailHeight * 0.7f
            val scores = items[2].measure(if (scoresBelow) full else column)
            val meta = items[3].measure(if (metadataBelow) full else column)
            val controls = items[4].measure(if (stacked) full else column)
            val scoresTop = (if (scoresBelow) maxOf(thumbnailHeight, heading.height) else heading.height) + when {
                titleModifier == null -> 0.dp
                fullHeading -> 12.dp
                mobile -> 6.dp
                else -> 8.dp
            }.roundToPx()
            val coverTop = if (fullHeading) scoresTop else 0
            val coverBottom = coverTop + thumbnailHeight
            val scoresBottom = scoresTop + scores.height
            val metaTop = (if (metadataBelow) maxOf(coverBottom, scoresBottom) else scoresBottom) +
                if (meta.height == 0) 0 else (if (mobile) 4.dp else 8.dp).roundToPx()
            val infoEnd = metaTop + meta.height
            val actionsTop = (if (stacked) maxOf(coverBottom, infoEnd) else infoEnd) +
                (if (mobile) 16.dp else 12.dp).roundToPx()
            val height = actionsTop + controls.height
            // Match the action strip down to the last pixel. For very long titles
            // keep the cover anchored to the heading and let the column continue.
            val cover = thumbnail ?: run {
                val h = minOf(height, maxCoverWidth * 3 / 2)
                items[0].measure(Constraints.fixed((h * 2 + 1) / 3, h))
            }
            val textStart = if (stacked) reserved else 0
            layout(width, constraints.constrainHeight(height)) {
                cover.placeRelative(if (stacked) 0 else width - cover.width, coverTop)
                heading.placeRelative(if (fullHeading) 0 else textStart, 0)
                scores.placeRelative(if (scoresBelow) 0 else textStart, scoresTop)
                meta.placeRelative(if (metadataBelow) 0 else textStart, metaTop)
                controls.placeRelative(0, actionsTop)
            }
        }
        overview(facts, filters)
    }
}

@Composable
private fun alternateNames(details: AnimeDetails) = remember(details.otherTitles, details.title) {
    details.otherTitles.asSequence().map { it.trim() }
        .filter { it.isPresentFactValue() && !it.equals(details.title, ignoreCase = true) }
        .distinct().joinToString("  ·  ")
}

@Composable
private fun TitleHeading(
    details: AnimeDetails,
    geometry: DetailsHeroLayoutGeometry,
    width: Dp,
    expanded: Boolean,
    toggle: @Composable (Boolean) -> Modifier,
) {
    val mobile = geometry.mobilePortrait
    val density = LocalDensity.current
    val alternate = alternateNames(details)
    val typography = MaterialTheme.typography
    val titleStyle = when {
        mobile && width < 220.dp -> typography.titleLarge.copy(fontSize = 20.sp, lineHeight = 24.sp)
        mobile -> typography.headlineSmall.copy(lineHeight = 28.sp)
        geometry.compact -> typography.headlineSmall
        else -> typography.headlineMedium.copy(fontSize = 30.sp, lineHeight = 36.sp)
    }.copy(fontWeight = FontWeight.ExtraBold)
    val subtitleStyle = if (mobile) typography.bodySmall else typography.bodyMedium
    val maxLines = when {
        mobile && density.fontScale >= 1.3f -> 4
        mobile -> 3
        else -> 2
    }
    val measurer = rememberTextMeasurer()
    val expandable = expanded || with(density) {
        val available = Constraints(maxWidth = width.roundToPx())
        measurer.measure(details.title, titleStyle, maxLines = maxLines, constraints = available).didOverflowHeight ||
            (alternate.isNotEmpty() &&
                measurer.measure(alternate, subtitleStyle, maxLines = 1, constraints = available).didOverflowHeight)
    }
    val collapsed = expandable && !expanded
    val modifier = if (expandable) toggle(alternate.isNotEmpty()) else Modifier
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
            Text(
                details.title, modifier = Modifier.weight(1f), style = titleStyle,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = if (collapsed) maxLines else Int.MAX_VALUE, overflow = TextOverflow.Ellipsis,
            )
            if (expandable) {
                Icon(
                    if (collapsed) Icons.Default.ExpandMore else Icons.Default.ExpandLess, null,
                    Modifier.padding(start = 4.dp, top = 2.dp).size(20.dp), tint = MaterialTheme.colorScheme.primary,
                )
            }
        }
        if (!collapsed && alternate.isNotEmpty()) {
            Text(alternate, style = subtitleStyle, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** Only the first line shares space with the caption buttons. Measure the
 * actual line break so the rest uses the same margins as the synopsis. */
@Composable
internal fun FlowingTitleHeading(
    details: AnimeDetails,
    geometry: DetailsHeroLayoutGeometry,
    caption: ClientTitleCaption,
    expanded: Boolean,
    toggle: @Composable (Boolean) -> Modifier,
    modifier: Modifier,
) {
    val alternate = alternateNames(details)
    val width = geometry.contentWidth
    val lineWidth = width - caption.end
    val typography = MaterialTheme.typography
    val style = if (lineWidth < 400.dp) typography.titleLarge.copy(fontSize = 20.sp, lineHeight = 24.sp)
        else typography.headlineSmall.copy(lineHeight = 28.sp)
    val bold = style.copy(fontWeight = FontWeight.ExtraBold)
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    val name = details.title
    fun firstBreak(available: Dp): Int {
        val max = with(density) { available.roundToPx().coerceAtLeast(1) }
        val text = measurer.measure(name, bold, maxLines = 2, constraints = Constraints(maxWidth = max))
        return if (text.lineCount > 1) text.getLineStart(1) else name.length
    }
    val naturalBreak = firstBreak(lineWidth)
    val expandable = alternate.isNotEmpty() || naturalBreak < name.length && measurer.measure(
        name.substring(naturalBreak), bold, maxLines = 1,
        constraints = Constraints(maxWidth = with(density) { width.roundToPx().coerceAtLeast(1) }),
    ).hasVisualOverflow
    // Let the focus highlight extend into the gutter. All text starts on the same baseline grid.
    val inset = if (expandable) minOf(10.dp, geometry.horizontalPadding) else 0.dp
    val split = if (expandable) firstBreak(lineWidth - 24.dp - inset) else naturalBreak
    val first = name.substring(0, split).trimEnd()
    val rest = name.substring(split)
    val target = if (expandable) toggle(alternate.isNotEmpty()) else Modifier
    // Wrapped lines and alternate names extend into the bright side of the backdrop.
    // Fade below the measured heading so the rest of the artwork remains visible.
    val backdrop = if (rest.isNotEmpty() || expanded && alternate.isNotEmpty()) {
        val shade = detailsTextScrim(MaterialTheme.colorScheme.background, isLightAppearance())
        Modifier.drawWithCache {
            val height = size.height + 48.dp.toPx()
            val fade = Brush.verticalGradient(
                listOf(shade, shade.copy(alpha = 0f)), startY = size.height, endY = height,
            )
            onDrawBehind { drawRect(fade, size = size.copy(height = height)) }
        }
    } else Modifier
    Column(
        backdrop.padding(
            start = geometry.horizontalPadding - inset, end = geometry.horizontalPadding,
            top = caption.top, bottom = 8.dp,
        ).then(modifier),
    ) {
        Row(
            Modifier.fillMaxWidth().padding(end = caption.end).then(target)
                .heightIn(min = caption.rowHeight).padding(horizontal = inset),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(first, Modifier.weight(1f), style = bold, color = MaterialTheme.colorScheme.onSurface, maxLines = 1)
            if (expandable) Icon(
                if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore, null,
                Modifier.padding(start = 4.dp).size(20.dp), tint = MaterialTheme.colorScheme.primary,
            )
        }
        if (rest.isNotEmpty()) Text(
            rest, Modifier.fillMaxWidth().padding(start = inset), style = bold, color = MaterialTheme.colorScheme.onSurface,
            maxLines = if (expandable && !expanded) 1 else Int.MAX_VALUE, overflow = TextOverflow.Ellipsis,
        )
        if (expanded && alternate.isNotEmpty()) Text(
            alternate, Modifier.fillMaxWidth().padding(start = inset, top = 4.dp), style = typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

internal data class DetailsHeroLayoutGeometry(
    val expanded: Boolean,
    val mobilePortrait: Boolean,
    val mobileBanner: Boolean,
    val compact: Boolean,
    val horizontalPadding: Dp,
    val verticalPadding: Dp,
    val topPadding: Dp,
    val posterStartInset: Dp,
    val posterEndInset: Dp,
    val gap: Dp,
    val posterWidth: Dp,
    val contentWidth: Dp,
)

internal fun resolveDetailsHeroLayoutGeometry(
    maxWidth: Dp,
    windowHeight: Dp,
    responsiveWidth: Dp = maxWidth,
    responsiveHeight: Dp = windowHeight,
    fontScale: Float = 1f,
    cutout: TopCutout? = null,
    rightCutout: DpRect? = null,
    hasArtwork: Boolean = false,
    television: Boolean = false,
    leftCutout: DpRect? = null,
): DetailsHeroLayoutGeometry {
    val shortLandscape = windowHeight < 400.dp && minOf(maxWidth, responsiveWidth) >= 460.dp
    val expanded = shortLandscape ||
        (minOf(maxWidth, responsiveWidth) >= 600.dp && maxWidth >= 600.dp * fontScale.coerceIn(1f, 1.4f))
    val mobile = !television && !expanded &&
        minOf(maxWidth, responsiveWidth) < 600.dp && responsiveHeight > responsiveWidth
    val banner = mobile && hasArtwork
    val horizontal = if (maxWidth < 340.dp) 12.dp else 16.dp
    val vertical = if (responsiveHeight < 460.dp) 12.dp else 16.dp
    val headerTop = if (banner) {
        minOf(windowHeight * 0.10f, maxWidth * 0.20f, 92.dp).coerceAtLeast(vertical)
    } else vertical
    // A scrolling title can cross a side camera at any height. Inset the entire
    // column, including the text and action strip, on the affected edge only.
    fun DpRect.intersectsSide() = top >= 56.dp && top < windowHeight && bottom > headerTop
    val left = leftCutout?.takeIf { it.intersectsSide() }
        ?.let { (it.right + 4.dp - horizontal).coerceAtLeast(0.dp) } ?: 0.dp
    val right = rightCutout?.takeIf { it.intersectsSide() }
        ?.let { (maxWidth - horizontal - it.left + 4.dp).coerceAtLeast(0.dp) } ?: 0.dp
    val width = (maxWidth - horizontal * 2 - left - right).coerceAtLeast(0.dp)
    val gap = if (expanded) 20.dp else 14.dp
    val cover = if (!mobile && width >= 280.dp + gap + minimumPosterWidth) {
        // At most a third of the content width and about four fifths of
        // the viewport height. Leave room for keyboard-accessible actions.
        minOf(width * 0.31f, windowHeight * 0.53f, 286.dp, width - gap - 280.dp)
    } else {
        minOf(maxWidth * 0.26f, windowHeight * 0.30f, 132.dp).coerceAtLeast(minimumPosterWidth)
    }
    val top = cutout?.takeIf { it.left < maxWidth - horizontal && it.right > horizontal }
        ?.let { maxOf(headerTop, it.bottom + 4.dp) } ?: headerTop
    return DetailsHeroLayoutGeometry(
        expanded = expanded, mobilePortrait = mobile, mobileBanner = banner,
        compact = !expanded || shortLandscape || responsiveHeight < 460.dp,
        horizontalPadding = horizontal, verticalPadding = vertical, topPadding = top,
        posterStartInset = left, posterEndInset = right,
        gap = gap,
        posterWidth = minOf(cover, width * 0.36f), contentWidth = width,
    )
}

internal fun DetailsHeroLayoutGeometry.separateViewCounts(details: AnimeDetails): Boolean =
    mobilePortrait && (details.views > 0L || details.listsCount > 0L)
