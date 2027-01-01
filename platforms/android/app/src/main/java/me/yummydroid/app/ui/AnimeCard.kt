package me.yummydroid.app.ui

import android.content.Context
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
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import coil.imageLoader
import coil.memory.MemoryCache
import coil.request.CachePolicy
import coil.request.ErrorResult
import coil.request.ImageRequest
import coil.size.Precision
import coil.size.Scale
import me.yummydroid.app.IMAGE_RETRY_ENABLED_PARAMETER

@Composable
internal fun imageNetworkPolicy(): CachePolicy =
    if (LocalImageNetworkAllowed.current) CachePolicy.ENABLED else CachePolicy.DISABLED

@Composable
internal fun PosterImage(
    url: String,
    contentDescription: String?,
    modifier: Modifier = Modifier,
    posterWidthPx: Int? = null,
    cornerRadius: Dp = 0.dp,
    fallbackId: Long? = null,
    artwork: ArtworkFrame? = null,
) {
    if (artwork != null) {
        ScreenshotImage(url, contentDescription, modifier, artwork)
        return
    }
    val context = LocalContext.current
    val networkPolicy = imageNetworkPolicy()
    val imageModifier = if (cornerRadius > 0.dp) {
        modifier.clip(RoundedCornerShape(cornerRadius))
    } else {
        modifier
    }
    val source = rememberScreenshotSource(url)
    val imageUrl = source?.url ?: url
    val model = remember(context, imageUrl, posterWidthPx, networkPolicy) {
        posterImageRequest(context, imageUrl, posterWidthPx, networkPolicy)
    }

    if (fallbackId != null) {
        var unavailable by remember(model) { mutableStateOf(false) }
        if (unavailable) {
            PosterLandscape(fallbackId, imageModifier)
            return
        }
        AsyncImage(
            model = model, contentDescription = contentDescription, contentScale = ContentScale.Crop,
            modifier = imageModifier, onError = { unavailable = true },
        )
        return
    }
    AsyncImage(
        model = model,
        contentDescription = contentDescription,
        contentScale = ContentScale.Crop,
        onError = { source?.tryFallback() },
        modifier = imageModifier,
    )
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
    val networkPolicy = imageNetworkPolicy()
    val active = enabled && LocalUiControlEffectsEnabled.current && LocalShelfPrefetchEnabled.current
    val currentItems by rememberUpdatedState(items)
    val currentPosterUrl by rememberUpdatedState(posterUrl)
    val currentOnNeedMoreItems by rememberUpdatedState(onNeedMoreItems)
    LaunchedEffect(gridState, columnsCount, posterWidthPx, active, leadingItemCount, networkPolicy) {
        if (!active) return@LaunchedEffect
        val worker = PosterPrefetchWorker(context, posterWidthPx, networkPolicy)
        val prefetch = PosterPrefetchWindow(columnsCount, leadingItemCount)
        fun currentRange() = prefetch.range(gridState.layoutInfo, currentItems.size)
        snapshotFlow { currentRange() to currentItems }.collect { (range, visibleItems) ->
            if (!range.isEmpty() && range.last >= visibleItems.size) currentOnNeedMoreItems()
            worker.prefetch(range, ::currentRange) { index ->
                currentItems.getOrNull(index)?.let { currentPosterUrl(it) }
            }
        }
    }
}

// A scroll does not restart an overlapping HTTP request. Recheck the window and
// the corresponding item before each request so obsolete work is skipped.
private class PosterPrefetchWorker(
    private val context: Context,
    private val widthPx: Int,
    private val networkPolicy: CachePolicy,
) {
    private val loader = context.imageLoader
    private val limit = posterPrefetchLimit(widthPx, loader.memoryCache?.maxSize ?: 0)
    private val failedUrls = mutableSetOf<String>()

    suspend fun prefetch(range: IntRange, currentRange: () -> IntRange, posterAt: (Int) -> String?) {
        for (index in range) {
            if (index - range.first >= limit || index !in currentRange()) break
            val url = posterAt(index)?.takeIf(String::isNotBlank) ?: continue
            if (url in failedUrls) continue
            if (!loader.prefetchPoster(context, url, widthPx, networkPolicy)) failedUrls += url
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
