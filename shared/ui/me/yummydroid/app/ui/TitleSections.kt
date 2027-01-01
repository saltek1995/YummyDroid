package me.yummydroid.app.ui

import me.yummydroid.app.data.SimilarTitlesResult
import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.collapse
import androidx.compose.ui.semantics.expand
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import me.yummydroid.app.R
import me.yummydroid.app.data.Anime
import me.yummydroid.app.data.AnimeDetails
import me.yummydroid.app.data.RelatedAnime
import me.yummydroid.app.ui.components.HorizontalScrollEdgeContentPadding
import me.yummydroid.app.ui.components.HorizontalScrollEdgeFrame
import me.yummydroid.app.ui.components.dpadClickable
import me.yummydroid.app.ui.theme.YummyRadii
import me.yummydroid.app.ui.theme.YummySpacing

internal enum class DetailsFocusBlock(val online: Boolean = false) {
    Screenshots,
    RelatedAnime,
    Recommendations(online = true),
    Comments(online = true),
}

internal val defaultDetailsSectionOrder: List<DetailsFocusBlock> = DetailsFocusBlock.entries
internal const val DetailsScreenshotLimit = 24
internal val TitleScreenshotWidth = 320.dp
internal val SimilarTitleWidth = 172.dp
internal val LocalScreenshotFallbacks = staticCompositionLocalOf<Map<String, String>> { emptyMap() }

// Keep the full-size URL as the gallery identity, even when only the smaller rendition decodes.
internal class ScreenshotSource(original: String, private val alternate: String) {
    var url by mutableStateOf(original)
        private set

    fun tryFallback(): Boolean {
        if (url == alternate) return false
        url = alternate
        return true
    }
}

@Composable
internal fun rememberScreenshotSource(url: String, retry: Int = 0): ScreenshotSource? {
    val alternate = LocalScreenshotFallbacks.current[url] ?: return null
    return remember(url, alternate, retry, LocalImageNetworkAllowed.current) { ScreenshotSource(url, alternate) }
}

@Composable
internal fun detailsSectionTitle(section: DetailsFocusBlock): String = uiText(when (section) {
    DetailsFocusBlock.Screenshots -> R.string.details_section_screenshots
    DetailsFocusBlock.RelatedAnime -> R.string.ui_anime_release_order
    DetailsFocusBlock.Recommendations -> R.string.ui_similar
    DetailsFocusBlock.Comments -> R.string.ui_comments
})

internal data class TitleSectionAvailability(
    val hasScreenshots: Boolean,
    val hasRelated: Boolean,
    val showOnline: Boolean,
    val combinedFailure: Boolean,
) {
    fun visibleIn(order: List<DetailsFocusBlock>): List<DetailsFocusBlock> {
        // When the two online sections share one failed request, keep just the first retry.
        val firstOnline = order.firstOrNull { it.online }
        return order.filter { section ->
            when (section) {
                DetailsFocusBlock.Screenshots -> hasScreenshots
                DetailsFocusBlock.RelatedAnime -> hasRelated
                DetailsFocusBlock.Recommendations, DetailsFocusBlock.Comments ->
                    showOnline && (!combinedFailure || section == firstOnline)
            }
        }
    }
}

internal data class RelatedTitlesFocus(
    val blockKey: Any? = null,
    val header: Modifier = Modifier,
    val item: (Int, Any?) -> Modifier,
)

@Composable
internal fun TitleSections(
    details: AnimeDetails,
    order: List<DetailsFocusBlock>,
    windowWidth: Dp,
    relatedExpanded: Boolean,
    onRelatedExpandedChange: (Boolean) -> Unit,
    onOpenAnime: (Long, Any?) -> Unit,
    screenshots: @Composable (List<String>) -> Unit,
    similar: @Composable () -> Unit,
    comments: @Composable () -> Unit,
    relatedFocus: RelatedTitlesFocus,
    showOnline: Boolean = true,
    combinedFailure: (@Composable () -> Unit)? = null,
) {
    val frames = remember(details.screenshots) { details.screenshots.take(DetailsScreenshotLimit) }
    val availability = TitleSectionAvailability(
        hasScreenshots = frames.isNotEmpty(),
        hasRelated = details.relatedAnime.isNotEmpty(),
        showOnline = showOnline,
        combinedFailure = combinedFailure != null,
    )
    val openRelated: (Long, Any?) -> Unit = { id, focusKey ->
        if (id > 0 && id != details.id) onOpenAnime(id, focusKey)
    }
    for (section in availability.visibleIn(order)) key(section) {
        when (section) {
            DetailsFocusBlock.Screenshots -> CompositionLocalProvider(
                LocalScreenshotFallbacks provides details.screenshotFallbacks,
            ) { screenshots(frames) }
            DetailsFocusBlock.RelatedAnime -> RelatedTitlesSection(
                related = details.relatedAnime,
                expanded = relatedExpanded,
                onToggle = { onRelatedExpandedChange(!relatedExpanded) },
                compact = windowWidth < 680.dp,
                onOpenAnime = openRelated,
                focus = relatedFocus,
            )
            DetailsFocusBlock.Recommendations -> (combinedFailure ?: similar)()
            DetailsFocusBlock.Comments -> (combinedFailure ?: comments)()
        }
    }
}

@Composable
private fun RelatedTitlesSection(
    related: List<RelatedAnime>,
    expanded: Boolean,
    onToggle: () -> Unit,
    compact: Boolean,
    onOpenAnime: (Long, Any?) -> Unit,
    focus: RelatedTitlesFocus,
) {
    Column(
        Modifier.fillMaxWidth().padding(horizontal = YummySpacing.lg, vertical = YummySpacing.xs),
        verticalArrangement = Arrangement.spacedBy(YummySpacing.sm),
    ) {
        Box(
            focus.header.fillMaxWidth().heightIn(min = 48.dp)
                .background(MaterialTheme.colorScheme.surface, YummyRadii.actionShape)
                .semantics {
                    role = Role.Button
                    if (expanded) collapse { onToggle(); true } else expand { onToggle(); true }
                }
                .dpadClickable(YummyRadii.actionShape, onToggle)
                .padding(horizontal = 12.dp, vertical = 6.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                detailsSectionTitle(DetailsFocusBlock.RelatedAnime),
                Modifier.fillMaxWidth().padding(horizontal = 32.dp),
                style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Center,
            )
            Icon(
                if (expanded) Icons.Default.KeyboardArrowUp else Icons.Default.KeyboardArrowDown,
                null, Modifier.align(Alignment.CenterEnd), tint = MaterialTheme.colorScheme.primary,
            )
        }
        if (expanded) RelatedAnimeOrderList(related, compact, onOpenAnime, focus.blockKey, focus.item)
    }
}

internal data class ScreenshotInput(
    val focus: Modifier = Modifier,
    val edge: Modifier = Modifier,
    val navigation: Modifier = Modifier,
)

@Composable
internal fun TitleScreenshotRow(
    frames: List<String>,
    state: LazyListState,
    onOpen: (Int) -> Unit,
    thumbnailWidthPx: Int? = null,
    input: (Int) -> ScreenshotInput = { ScreenshotInput() },
) {
    BoxWithConstraints(Modifier.fillMaxWidth().padding(vertical = YummySpacing.sm)) {
        // Leave a glimpse of the next frame, but keep the current one fully on screen.
        val inset = HorizontalScrollEdgeContentPadding
        val trailing = if (frames.size > 1) YummySpacing.md + YummySpacing.lg else inset
        val width = (maxWidth - inset - trailing).coerceIn(1.dp, TitleScreenshotWidth)
        HorizontalScrollEdgeFrame(state, Modifier.fillMaxWidth()) {
            LazyRow(
                state = state,
                modifier = Modifier.fillMaxWidth(),
                contentPadding = PaddingValues(horizontal = inset),
                horizontalArrangement = Arrangement.spacedBy(YummySpacing.md),
            ) {
                itemsIndexed(frames, key = { index, frame -> "screenshot:$index:$frame" }) { index, frame ->
                    DetailsScreenshotThumbnail(
                        frame, uiText(R.string.ui_screenshot_position, index + 1, frames.size),
                        onClick = { onOpen(index) },
                        input = input(index),
                        width = width,
                        thumbnailWidthPx = thumbnailWidthPx,
                    )
                }
            }
        }
    }
}

@Composable
internal fun SimilarTitlesSection(
    result: SimilarTitlesResult?,
    retry: () -> Unit,
    modifier: Modifier = Modifier,
    retryModifier: Modifier = Modifier,
    content: @Composable (List<Anime>) -> Unit,
) {
    Column(
        modifier.fillMaxWidth().focusGroup().padding(vertical = 10.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(
            detailsSectionTitle(DetailsFocusBlock.Recommendations),
            Modifier.fillMaxWidth().padding(horizontal = 16.dp).semantics { heading() },
            style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center,
        )
        when {
            result == null -> LoadingIndicator()
            result.failed -> {
                Text(uiText(R.string.similar_titles_failed), color = MaterialTheme.colorScheme.onSurfaceVariant)
                DialogActionButton(uiText(R.string.ui_retry), onClick = retry, modifier = retryModifier)
            }
            result.titles.isEmpty() -> Text(
                uiText(R.string.similar_titles_empty), color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            else -> content(result.titles)
        }
    }
}

@Composable
internal fun SimilarTitlesRow(
    titles: List<Anime>,
    state: LazyListState,
    card: @Composable (Int, Anime, Modifier) -> Unit,
) {
    HorizontalScrollEdgeFrame(state, Modifier.fillMaxWidth()) {
        LazyRow(
            state = state,
            modifier = Modifier.fillMaxWidth(),
            contentPadding = PaddingValues(horizontal = HorizontalScrollEdgeContentPadding),
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            itemsIndexed(titles, key = { index, anime -> "similar:$index:${anime.id}" }) { index, anime ->
                card(index, anime, Modifier.width(SimilarTitleWidth))
            }
        }
    }
}
