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
import androidx.compose.ui.layout.Measurable
import androidx.compose.ui.layout.MeasurePolicy
import androidx.compose.ui.layout.MeasureResult
import androidx.compose.ui.layout.MeasureScope
import androidx.compose.ui.layout.Placeable
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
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
    val frame = HeroMeasurePolicy(
        geometry, LocalDensity.current.fontScale, details.posterUrl.isNotBlank(), titlesExpanded, titleModifier != null,
    )
    val rowGap = if (mobile) 8.dp else 12.dp
    Column(
        Modifier.fillMaxWidth().padding(
            start = geometry.horizontalPadding + geometry.posterStartInset,
            end = geometry.horizontalPadding + geometry.posterEndInset,
            top = geometry.topPadding, bottom = geometry.verticalPadding,
        ),
        verticalArrangement = Arrangement.spacedBy(frame.sectionGap),
    ) {
        // Keep each interactive subtree in one composition slot on resize, including
        // open menus and the poster viewer. Only their measured positions change.
        Layout(
            modifier = Modifier.fillMaxWidth(),
            content = {
                Box(propagateMinConstraints = true) { if (frame.hasCover) poster(!frame.stacked) }
                // A window can host the same heading between its caption controls.
                Box {
                    if (titleModifier != null) TitleHeading(details, geometry, frame.infoWidth, titlesExpanded, titleModifier)
                }
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(rowGap),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                    itemVerticalAlignment = Alignment.CenterVertically,
                ) { ratings() }
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(rowGap),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                    itemVerticalAlignment = Alignment.CenterVertically,
                ) { HeroMetadata(facts, filters, groupDuration = mobile) }
                Box { actions(frame.stacked) }
            },
            measurePolicy = frame,
        )
        overview(facts, filters)
    }
}

private class HeroMeasurePolicy(
    geometry: DetailsHeroLayoutGeometry,
    scale: Float,
    val hasCover: Boolean,
    titlesExpanded: Boolean,
    hasHeading: Boolean,
) : MeasurePolicy {
    private val mobile = geometry.mobilePortrait
    // Reserve room before wrapping text. The actual cover is measured last, so
    // resizing it never needs a second pass or a state write from layout.
    private val coverLimit = when {
        !hasCover -> 0.dp
        mobile || titlesExpanded -> geometry.posterWidth
        else -> minOf(geometry.posterWidth, 212.dp * scale.coerceIn(1f, 1.35f))
    }
    private val gutter = if (hasCover) coverLimit + geometry.gap else 0.dp
    val infoWidth = (geometry.contentWidth - gutter).coerceAtLeast(1.dp)
    val stacked = mobile || infoWidth < 280.dp
    // Expanded names get the whole reading width. The cover and facts
    // stay paired below them instead of leaving a tall empty gutter.
    private val fullHeading = mobile && hasCover && titlesExpanded
    private val metadataBelow = mobile && !fullHeading && infoWidth < 180.dp * scale
    private val narrowScores = metadataBelow && hasCover && infoWidth < 142.dp * scale
    private val headingGap = when {
        !hasHeading -> 0.dp
        fullHeading -> 12.dp
        mobile -> 6.dp
        else -> 8.dp
    }
    private val metadataGap = if (mobile) 4.dp else 8.dp
    val sectionGap = if (mobile) 16.dp else 12.dp

    override fun MeasureScope.measure(measurables: List<Measurable>, constraints: Constraints): MeasureResult {
        val width = constraints.maxWidth
        val columns = HeroTextColumns(width, gutter.roundToPx().coerceIn(0, width), stacked)
        val maxCoverWidth = coverLimit.roundToPx().coerceAtMost(width)
        val thumbnail = if (stacked) measurables[0].measure(Constraints.fixedWidth(maxCoverWidth)) else null
        val thumbnailHeight = thumbnail?.height ?: 0
        val heading = measurables[1].measure(columns.constraints(fullHeading))
        // With a large system font a four-line heading can already fill
        // the cover. Give the scores and release counts a full line below it.
        val scoresBelow = narrowScores && heading.height >= thumbnailHeight * 0.7f
        val scores = measurables[2].measure(columns.constraints(scoresBelow))
        val meta = measurables[3].measure(columns.constraints(metadataBelow))
        val controls = measurables[4].measure(columns.constraints(stacked))
        val top = rowOffsets(heading, scores, meta, thumbnailHeight, scoresBelow)
        val height = top.actions + controls.height
        // Match the action strip down to the last pixel. For very long titles
        // keep the cover anchored to the heading and let the column continue.
        val cover = thumbnail ?: run {
            val h = minOf(height, maxCoverWidth * 3 / 2)
            measurables[0].measure(Constraints.fixed((h * 2 + 1) / 3, h))
        }
        return layout(width, constraints.constrainHeight(height)) {
            cover.placeRelative(if (stacked) 0 else width - cover.width, top.cover)
            heading.placeRelative(columns.start(fullHeading), 0)
            scores.placeRelative(columns.start(scoresBelow), top.scores)
            meta.placeRelative(columns.start(metadataBelow), top.metadata)
            controls.placeRelative(0, top.actions)
        }
    }

    private fun MeasureScope.rowOffsets(
        heading: Placeable, scores: Placeable, metadata: Placeable, thumbnail: Int, scoresBelow: Boolean,
    ): HeroRowOffsets {
        val headingEnd = if (scoresBelow) maxOf(thumbnail, heading.height) else heading.height
        val scoresTop = headingEnd + headingGap.roundToPx()
        val coverTop = if (fullHeading) scoresTop else 0
        val coverBottom = coverTop + thumbnail
        val scoresBottom = scoresTop + scores.height
        val metaTop = (if (metadataBelow) maxOf(coverBottom, scoresBottom) else scoresBottom) +
            if (metadata.height == 0) 0 else metadataGap.roundToPx()
        val infoEnd = metaTop + metadata.height
        val actionsTop = (if (stacked) maxOf(coverBottom, infoEnd) else infoEnd) + sectionGap.roundToPx()
        return HeroRowOffsets(coverTop, scoresTop, metaTop, actionsTop)
    }
}

private class HeroRowOffsets(val cover: Int, val scores: Int, val metadata: Int, val actions: Int)

private class HeroTextColumns(width: Int, reserved: Int, stacked: Boolean) {
    private val full = Constraints.fixedWidth(width)
    private val column = Constraints.fixedWidth(width - reserved)
    private val textStart = if (stacked) reserved else 0

    fun constraints(span: Boolean) = if (span) full else column
    fun start(span: Boolean) = if (span) 0 else textStart
}

@Composable
private fun alternateNames(details: AnimeDetails) = remember(details.otherTitles, details.title) {
    details.otherTitles.asSequence().map { it.trim() }
        .filter { it.isPresentFactValue() && !it.equals(details.title, ignoreCase = true) }
        .distinct().joinToString("  ·  ")
}

private class HeadingStyle(val title: TextStyle, val subtitle: TextStyle, val maxLines: Int) {
    fun overflows(measurer: TextMeasurer, name: String, alternate: String, width: Int): Boolean {
        val available = Constraints(maxWidth = width)
        return measurer.measure(name, title, maxLines = maxLines, constraints = available).didOverflowHeight ||
            (alternate.isNotEmpty() &&
                measurer.measure(alternate, subtitle, maxLines = 1, constraints = available).didOverflowHeight)
    }
}

@Composable
private fun headingStyle(geometry: DetailsHeroLayoutGeometry, width: Dp): HeadingStyle {
    val mobile = geometry.mobilePortrait
    val density = LocalDensity.current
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
    return HeadingStyle(titleStyle, subtitleStyle, maxLines)
}

@Composable
private fun HeadingToggleIcon(expanded: Boolean, modifier: Modifier) {
    Icon(
        if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore, null,
        modifier.size(20.dp), tint = MaterialTheme.colorScheme.primary,
    )
}

@Composable
private fun TitleHeading(
    details: AnimeDetails,
    geometry: DetailsHeroLayoutGeometry,
    width: Dp,
    expanded: Boolean,
    toggle: @Composable (Boolean) -> Modifier,
) {
    val density = LocalDensity.current
    val alternate = alternateNames(details)
    val style = headingStyle(geometry, width)
    val measurer = rememberTextMeasurer()
    val expandable = expanded || style.overflows(measurer, details.title, alternate, with(density) { width.roundToPx() })
    val collapsed = expandable && !expanded
    val modifier = if (expandable) toggle(alternate.isNotEmpty()) else Modifier
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
            Text(
                details.title, modifier = Modifier.weight(1f), style = style.title,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = if (collapsed) style.maxLines else Int.MAX_VALUE, overflow = TextOverflow.Ellipsis,
            )
            if (expandable) HeadingToggleIcon(expanded, Modifier.padding(start = 4.dp, top = 2.dp))
        }
        if (!collapsed && alternate.isNotEmpty()) {
            Text(alternate, style = style.subtitle, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

private class CaptionedTitle(
    val first: String,
    val rest: String,
    val style: TextStyle,
    val inset: Dp,
    val expandable: Boolean,
)

/** Only the first line shares space with the caption buttons. Measure the
 * actual line break so the rest uses the same margins as the synopsis. */
@Composable
private fun measureCaptionedTitle(
    name: String,
    hasAlternate: Boolean,
    geometry: DetailsHeroLayoutGeometry,
    caption: ClientTitleCaption,
): CaptionedTitle {
    val width = geometry.contentWidth
    val lineWidth = width - caption.end
    val typography = MaterialTheme.typography
    val style = if (lineWidth < 400.dp) typography.titleLarge.copy(fontSize = 20.sp, lineHeight = 24.sp)
        else typography.headlineSmall.copy(lineHeight = 28.sp)
    val bold = style.copy(fontWeight = FontWeight.ExtraBold)
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    fun firstBreak(available: Dp): Int {
        val max = with(density) { available.roundToPx().coerceAtLeast(1) }
        val text = measurer.measure(name, bold, maxLines = 2, constraints = Constraints(maxWidth = max))
        return if (text.lineCount > 1) text.getLineStart(1) else name.length
    }
    val naturalBreak = firstBreak(lineWidth)
    val expandable = hasAlternate || naturalBreak < name.length && measurer.measure(
        name.substring(naturalBreak), bold, maxLines = 1,
        constraints = Constraints(maxWidth = with(density) { width.roundToPx().coerceAtLeast(1) }),
    ).hasVisualOverflow
    // Let the focus highlight extend into the gutter. All text starts on the same baseline grid.
    val inset = if (expandable) minOf(10.dp, geometry.horizontalPadding) else 0.dp
    val split = if (expandable) firstBreak(lineWidth - 24.dp - inset) else naturalBreak
    return CaptionedTitle(name.substring(0, split).trimEnd(), name.substring(split), bold, inset, expandable)
}

@Composable
private fun Modifier.headingBackdrop(wrapped: Boolean, showAlternate: Boolean): Modifier {
    // Wrapped lines and alternate names extend into the bright side of the backdrop.
    // Fade below the measured heading so the rest of the artwork remains visible.
    if (!wrapped && !showAlternate) return this
    val shade = detailsTextScrim(MaterialTheme.colorScheme.background, isLightAppearance())
    return drawWithCache {
        val height = size.height + 48.dp.toPx()
        val fade = Brush.verticalGradient(
            listOf(shade, shade.copy(alpha = 0f)), startY = size.height, endY = height,
        )
        onDrawBehind { drawRect(fade, size = size.copy(height = height)) }
    }
}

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
    val title = measureCaptionedTitle(details.title, alternate.isNotEmpty(), geometry, caption)
    val target = if (title.expandable) toggle(alternate.isNotEmpty()) else Modifier
    val showAlternate = expanded && alternate.isNotEmpty()
    val backdrop = Modifier.headingBackdrop(title.rest.isNotEmpty(), showAlternate)
    val inset = title.inset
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
            Text(title.first, Modifier.weight(1f), style = title.style, color = MaterialTheme.colorScheme.onSurface, maxLines = 1)
            if (title.expandable) HeadingToggleIcon(expanded, Modifier.padding(start = 4.dp))
        }
        if (title.rest.isNotEmpty()) Text(
            title.rest, Modifier.fillMaxWidth().padding(start = inset), style = title.style,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = if (title.expandable && !expanded) 1 else Int.MAX_VALUE, overflow = TextOverflow.Ellipsis,
        )
        if (showAlternate) Text(
            alternate, Modifier.fillMaxWidth().padding(start = inset, top = 4.dp), style = MaterialTheme.typography.bodyMedium,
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

private class HeroViewport(
    val maxWidth: Dp,
    val windowHeight: Dp,
    responsiveWidth: Dp,
    responsiveHeight: Dp,
    fontScale: Float,
    television: Boolean,
) {
    private val available = minOf(maxWidth, responsiveWidth)
    private val shortLandscape = windowHeight < 400.dp && available >= 460.dp
    val expanded = shortLandscape || (available >= 600.dp && maxWidth >= 600.dp * fontScale.coerceIn(1f, 1.4f))
    val mobile = !television && !expanded && available < 600.dp && responsiveHeight > responsiveWidth
    val compact = !expanded || shortLandscape || responsiveHeight < 460.dp
    val gap = if (expanded) 20.dp else 14.dp

    fun posterWidth(width: Dp): Dp {
        val cover = if (!mobile && width >= 280.dp + gap + minimumPosterWidth) {
            // Leave room for keyboard-accessible actions in a short window.
            minOf(width * 0.31f, windowHeight * 0.53f, 286.dp, width - gap - 280.dp)
        } else {
            minOf(maxWidth * 0.26f, windowHeight * 0.30f, 132.dp).coerceAtLeast(minimumPosterWidth)
        }
        return minOf(cover, width * 0.36f)
    }
}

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
    val viewport = HeroViewport(maxWidth, windowHeight, responsiveWidth, responsiveHeight, fontScale, television)
    val banner = viewport.mobile && hasArtwork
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
    val top = cutout?.takeIf { it.left < maxWidth - horizontal && it.right > horizontal }
        ?.let { maxOf(headerTop, it.bottom + 4.dp) } ?: headerTop
    return DetailsHeroLayoutGeometry(
        expanded = viewport.expanded, mobilePortrait = viewport.mobile, mobileBanner = banner,
        compact = viewport.compact,
        horizontalPadding = horizontal, verticalPadding = vertical, topPadding = top,
        posterStartInset = left, posterEndInset = right,
        gap = viewport.gap,
        posterWidth = viewport.posterWidth(width), contentWidth = width,
    )
}

internal fun DetailsHeroLayoutGeometry.separateViewCounts(details: AnimeDetails): Boolean =
    mobilePortrait && (details.views > 0L || details.listsCount > 0L)
