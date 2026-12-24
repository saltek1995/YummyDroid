package me.yummydroid.app.ui

import android.content.Context
import android.content.res.Configuration
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyGridLayoutInfo
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.pointer.AwaitPointerEventScope
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.pointer.changedToUpIgnoreConsumed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import coil.compose.AsyncImage
import coil.imageLoader
import coil.memory.MemoryCache
import coil.request.CachePolicy
import coil.request.ErrorResult
import coil.request.ImageRequest
import coil.size.Precision
import coil.size.Scale
import kotlin.math.ceil
import me.yummydroid.app.IMAGE_RETRY_ENABLED_PARAMETER
import me.yummydroid.app.data.Anime
import me.yummydroid.app.ui.components.clearFocusAfterTouch

// AnimeCardPresentation
internal const val AnimeCardPosterAspectRatio = 2f / 3f
internal const val AnimeCardExpandedTitleLines = 8
internal val AnimeCardBadgeHeight = 26.dp

internal fun animeCardTouchHoldEnabled(uiMode: Int): Boolean {
    return (uiMode and Configuration.UI_MODE_TYPE_MASK) != Configuration.UI_MODE_TYPE_TELEVISION
}

internal fun animeCardExpanded(dpadFocused: Boolean, touchHeld: Boolean): Boolean {
    return dpadFocused || touchHeld
}

internal fun animeCardMetaText(anime: Anime, overrideText: String?): String {
    return overrideText ?: anime.meta
}

// AnimeCardRuntime
@Composable
internal fun AnimeCard(
    anime: Anime,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    metaText: String? = null,
    horizontalHeight: Dp? = null,
    posterWidthPx: Int? = null,
    topEndContent: (@Composable () -> Unit)? = null,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val presentation = rememberAnimeCardPresentation(anime = anime, metaText = metaText)

    Box(
        modifier = modifier.animeCardInteraction(
            presentation = presentation,
            interactionSource = interactionSource,
            onClick = onClick,
        ),
    ) {
        AdaptiveAnimeCard(anime, presentation.metaText, topEndContent, presentation.dpadFocused,
            presentation.expanded, horizontalHeight, posterWidthPx)
    }
}

private data class AnimeCardPresentation(
    val dpadFocused: Boolean,
    val expanded: Boolean,
    val touchHoldEnabled: Boolean,
    val metaText: String,
    val onFocusChanged: (Boolean) -> Unit,
    val onTouchHeldChange: (Boolean) -> Unit,
)

@Composable
private fun rememberAnimeCardPresentation(
    anime: Anime,
    metaText: String?,
): AnimeCardPresentation {
    var touchHeld by remember { mutableStateOf(false) }
    var localFocused by remember { mutableStateOf(false) }
    val inputModeManager = LocalInputModeManager.current
    val configuration = LocalConfiguration.current
    val touchHoldEnabled = remember(configuration.uiMode) {
        animeCardTouchHoldEnabled(configuration.uiMode)
    }
    val dpadFocused = localFocused && inputModeManager.inputMode != InputMode.Touch
    val expanded = animeCardExpanded(dpadFocused = dpadFocused, touchHeld = touchHeld)
    val resolvedMetaText = remember(metaText, anime.year, anime.type, anime.status) {
        animeCardMetaText(anime, metaText)
    }

    return AnimeCardPresentation(
        dpadFocused = dpadFocused,
        expanded = expanded,
        touchHoldEnabled = touchHoldEnabled,
        metaText = resolvedMetaText,
        onFocusChanged = { localFocused = it },
        onTouchHeldChange = { touchHeld = it },
    )
}

private fun Modifier.animeCardInteraction(
    presentation: AnimeCardPresentation,
    interactionSource: MutableInteractionSource,
    onClick: () -> Unit,
): Modifier = this
    .navigationFocusTarget()
    .then(if (presentation.expanded) Modifier.zIndex(8f) else Modifier)
    .fillMaxWidth()
    .onFocusChanged { state ->
        presentation.onFocusChanged(state.isFocused || state.hasFocus)
    }
    .animeCardTouchHold(
        enabled = presentation.touchHoldEnabled,
        onTouchHeldChange = presentation.onTouchHeldChange,
    )
    .clickable(
        interactionSource = interactionSource,
        indication = null,
        onClick = onClick,
    )

// AnimeCardTouchInput
internal fun Modifier.animeCardTouchHold(
    enabled: Boolean,
    onTouchHeldChange: (Boolean) -> Unit,
): Modifier {
    if (!enabled) return this
    return pointerInput(Unit) {
        try {
            awaitEachGesture {
                val down = awaitPointerEvent(PointerEventPass.Initial)
                    .changes
                    .firstOrNull { it.pressed }
                    ?: return@awaitEachGesture
                onTouchHeldChange(true)
                awaitAnimeCardTouchEnd(down.id)
                onTouchHeldChange(false)
            }
        } finally {
            onTouchHeldChange(false)
        }
    }.clearFocusAfterTouch(navigable = false)
}

private suspend fun AwaitPointerEventScope.awaitAnimeCardTouchEnd(initialPointerId: PointerId) {
    var pointerId = initialPointerId
    while (true) {
        val changes = awaitPointerEvent(PointerEventPass.Initial).changes
        val tracked = changes.firstOrNull { it.id == pointerId }
        if (tracked?.changedToUpIgnoreConsumed() == true || tracked?.pressed == false) return
        if (tracked == null) {
            pointerId = changes.firstOrNull { it.pressed }?.id ?: return
        }
    }
}

internal fun ratingAccessibilityDescription(ratingText: String?, userRating: Int?): String =
    listOfNotNull(
        ratingText?.let { "Общая оценка: $it" },
        userRating?.let { "Ваша оценка: $it" } ?: "Вы ещё не оценили",
    ).joinToString(". ")

// PosterImage
internal val LocalImageNetworkPolicy = androidx.compose.runtime.compositionLocalOf { CachePolicy.ENABLED }

@Composable
internal fun PosterImage(
    url: String,
    contentDescription: String?,
    modifier: Modifier = Modifier,
    posterWidthPx: Int? = null,
    cornerRadius: Dp = 0.dp,
) {
    val context = LocalContext.current
    val networkPolicy = LocalImageNetworkPolicy.current
    val imageModifier = if (cornerRadius > 0.dp) {
        modifier.clip(RoundedCornerShape(cornerRadius))
    } else {
        modifier
    }
    val model = remember(context, url, posterWidthPx, networkPolicy) {
        posterImageRequest(context, url, posterWidthPx, networkPolicy)
    }

    AsyncImage(
        model = model,
        contentDescription = contentDescription,
        contentScale = ContentScale.Crop,
        modifier = imageModifier,
    )
}

// The grid and its prefetcher share a decoded size. Small layout rounding differences
// should not create multiple cache entries for adjacent columns.
internal fun gridPosterWidthPx(itemHeightPx: Float): Int {
    val width = itemHeightPx * AnimeCardPosterAspectRatio
    return (ceil(width / 64f).toInt() * 64).coerceIn(64, 1152)
}

// Approximate a 2:3 ARGB poster. Do not warm a whole second screen of large
// covers when that would evict the rows that are already visible.
internal fun posterPrefetchLimit(widthPx: Int, cacheBytes: Int): Int {
    val bytesPerPoster = widthPx * (widthPx * 3 / 2) * 4
    return (cacheBytes / 2 / bytesPerPoster).coerceAtLeast(1)
}

private fun posterMemoryKey(url: String, widthPx: Int) = "poster-card-${widthPx}:$url"

internal fun posterImageRequest(context: Context, url: String, posterWidthPx: Int?, networkPolicy: CachePolicy): ImageRequest =
    ImageRequest.Builder(context)
        .data(url)
        .networkCachePolicy(networkPolicy)
        .scale(Scale.FILL)
        .apply {
            if (posterWidthPx != null) {
                size(posterWidthPx, posterWidthPx * 3 / 2)
                precision(Precision.INEXACT)
                memoryCacheKey(posterMemoryKey(url, posterWidthPx))
                allowHardware(true)
            }
            // Other images use AsyncImage's measured bounds instead of full-size originals.
        }
        .crossfade(false)
        .build()

@Composable
internal fun <T> BrowsePosterPrefetch(
    gridState: LazyGridState,
    items: List<T>,
    posterUrl: (T) -> String,
    columnsCount: Int,
    posterWidthPx: Int,
    enabled: Boolean,
    leadingItemCount: Int = 0,
    onNeedMoreItems: () -> Unit = {},
) {
    val context = LocalContext.current
    val networkPolicy = LocalImageNetworkPolicy.current
    val active = enabled && LocalUiControlEffectsEnabled.current
    val currentItems by rememberUpdatedState(items)
    val currentPosterUrl by rememberUpdatedState(posterUrl)
    val currentOnNeedMoreItems by rememberUpdatedState(onNeedMoreItems)
    LaunchedEffect(gridState, columnsCount, posterWidthPx, active, leadingItemCount, networkPolicy) {
        if (!active) return@LaunchedEffect
        val loader = context.imageLoader
        val limit = posterPrefetchLimit(posterWidthPx, loader.memoryCache?.maxSize ?: 0)
        val failedUrls = mutableSetOf<String>()
        val prefetch = PosterPrefetchWindow(columnsCount, leadingItemCount)
        fun currentRange() = prefetch.range(gridState.layoutInfo, currentItems.size)
        snapshotFlow { currentRange() to currentItems }.collect { (range, visibleItems) ->
            if (!range.isEmpty() && range.last >= visibleItems.size) currentOnNeedMoreItems()
            // One worker warms the same decoded cache as visible cards. A scroll does not
            // restart an overlapping HTTP request; obsolete queued work is skipped instead.
            for (index in range) {
                if (index - range.first >= limit || index !in currentRange()) break
                val item = currentItems.getOrNull(index) ?: continue
                val url = currentPosterUrl(item).takeIf(String::isNotBlank) ?: continue
                if (url in failedUrls) continue
                if (!loader.prefetchPoster(context, url, posterWidthPx, networkPolicy)) failedUrls += url
            }
        }
    }
}

private class PosterPrefetchWindow(private val columnsCount: Int, private val leadingItemCount: Int) {
    private var cachedLayoutInfo: LazyGridLayoutInfo? = null
    private var cachedPosterCount = -1
    private var cachedRange = IntRange.EMPTY

    fun range(info: LazyGridLayoutInfo, posterCount: Int): IntRange {
        if (info === cachedLayoutInfo && posterCount == cachedPosterCount) return cachedRange
        var lastVisibleIndex = -1
        var rowHeightPx = 0
        val posterIndices = 0 until posterCount
        for (item in info.visibleItemsInfo) {
            if (item.index - leadingItemCount in posterIndices) {
                lastVisibleIndex = item.index - leadingItemCount
                rowHeightPx = maxOf(rowHeightPx, item.size.height)
            }
        }
        cachedRange = browsePosterPrefetchRange(
            lastVisibleIndex = lastVisibleIndex,
            columnsCount = columnsCount,
            viewportHeightPx = info.viewportSize.height,
            rowHeightPx = rowHeightPx + info.mainAxisItemSpacing,
        )
        cachedLayoutInfo = info
        cachedPosterCount = posterCount
        return cachedRange
    }
}

private suspend fun coil.ImageLoader.prefetchPoster(context: Context, url: String, widthPx: Int, networkPolicy: CachePolicy): Boolean {
    if (memoryCache?.get(MemoryCache.Key(posterMemoryKey(url, widthPx))) != null) return true
    val request = posterImageRequest(context, url, widthPx, networkPolicy).newBuilder()
        .setParameter(IMAGE_RETRY_ENABLED_PARAMETER, false, memoryCacheKey = null)
        .build()
    return execute(request) !is ErrorResult
}

internal fun browsePosterPrefetchRange(
    lastVisibleIndex: Int,
    columnsCount: Int,
    viewportHeightPx: Int,
    rowHeightPx: Int,
): IntRange {
    if (lastVisibleIndex < 0 || columnsCount <= 0 || viewportHeightPx <= 0 || rowHeightPx <= 0) return IntRange.EMPTY
    val pageRows = (viewportHeightPx + rowHeightPx - 1) / rowHeightPx
    val first = lastVisibleIndex + 1
    return first until first + pageRows * columnsCount
}
