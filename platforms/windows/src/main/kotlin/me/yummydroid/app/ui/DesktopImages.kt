package me.yummydroid.app.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.delay

private val desktopImages = DesktopImageCache(fetch = ::fetchDesktopImage)

internal fun desktopImageMemoryBytes(): Long = desktopImages.memoryBytes()

internal fun clearDesktopImageMemory() = desktopImages.clear()

// A local source (for example an offline preview) replaces network loading entirely.
internal val LocalDesktopPoster = staticCompositionLocalOf<((String) -> ImageBitmap?)?> { null }

@Composable
internal fun ArtworkWindow(onDismiss: () -> Unit, content: @Composable () -> Unit) {
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false), content = content)
}

@Composable
internal fun DesktopTitleArtwork(
    urls: List<String>,
    initialIndex: Int,
    dismiss: () -> Unit,
    posterTitle: String? = null,
) {
    ArtworkViewer(urls, initialIndex, dismiss, description = posterTitle)
}

@Composable
internal fun PosterImage(
    url: String,
    contentDescription: String?,
    modifier: Modifier = Modifier,
    posterWidthPx: Int? = null,
    cornerRadius: Dp = 0.dp,
    fallbackId: Long? = null,
    artwork: ArtworkFrame? = null,
    cache: DesktopImageCache = desktopImages,
) {
    val shape = if (cornerRadius > 0.dp) modifier.clip(RoundedCornerShape(cornerRadius)) else modifier
    if (posterWidthPx == null && artwork == null && LocalDesktopPoster.current == null) {
        // Row images specify their size in the modifier. Resolve physical pixels before the
        // first cache lookup. Large backdrops and the full-screen viewer keep the original.
        BoxWithConstraints(shape, propagateMinConstraints = true) {
            if (constraints.maxWidth == 0 || constraints.maxHeight == 0) return@BoxWithConstraints
            val widthPx = constraints.maxWidth.takeIf { it <= desktopPosterMaxWidth }
            DesktopPoster(url, contentDescription, Modifier, widthPx, fallbackId, null, cache)
        }
    } else {
        DesktopPoster(url, contentDescription, shape, posterWidthPx, fallbackId, artwork, cache)
    }
}

@Composable
private fun DesktopPoster(
    url: String,
    contentDescription: String?,
    shape: Modifier,
    posterWidthPx: Int?,
    fallbackId: Long?,
    artwork: ArtworkFrame?,
    cache: DesktopImageCache,
) {
    val local = LocalDesktopPoster.current
    val attempt = artwork?.attempt ?: 0
    // A missing result and a pending load are different. Never flash the fallback while decoding a real cover.
    val result = if (local != null) remember(local, url, attempt) { PosterResult(local(url)) }
    else rememberCachedPoster(url, posterWidthPx, attempt, cache)
    val image = result?.image
    when {
        artwork != null -> {
            val load = when {
                image != null -> ArtworkLoad.Ready
                result == null -> ArtworkLoad.Loading
                else -> ArtworkLoad.Failed
            }
            artwork.Content(load, shape) { bounds ->
                if (image != null) Image(image, contentDescription, bounds, contentScale = ContentScale.Fit)
            }
        }
        image != null -> Image(image, contentDescription, shape, contentScale = ContentScale.Crop)
        result != null && fallbackId != null -> PosterLandscape(fallbackId, shape)
        else -> Box(shape)
    }
}

private class PosterResult(val image: ImageBitmap?)

@Composable
private fun rememberCachedPoster(
    url: String, posterWidthPx: Int?, attempt: Int, cache: DesktopImageCache,
): PosterResult? {
    val allowNetwork = LocalImageNetworkAllowed.current
    val source = rememberScreenshotSource(url, attempt)
    val request = desktopImageKey(source?.url ?: url, posterWidthPx)
    // Keep the last decode across size changes only. A recycled cell starts
    // with its own cached image (if any), never the previous title's poster.
    var poster by remember(cache, url, source, attempt, allowNetwork) { mutableStateOf<PosterResult?>(null) }
    val cached = remember(cache, request, source, attempt, allowNetwork) { cache.peek(request)?.let(::PosterResult) }
    if (cached != null) {
        SideEffect { poster = cached }
        return cached
    }
    LaunchedEffect(cache, request, source, attempt, allowNetwork) {
        val bitmap = cache.load(request, allowNetwork)
        if (bitmap != null) poster = PosterResult(bitmap)
        else if (poster?.image == null && source?.tryFallback() != true) poster = PosterResult(null)
    }
    return poster
}

// Reuse the two full-width gradients while scrolling. While the window is
// resizing, draw them directly to avoid allocating a bitmap for every size.
@Composable
internal fun desktopBackdropScrim(viewport: DpSize): (Brush, Brush) -> Modifier {
    var settled by remember { mutableStateOf(viewport) }
    if (settled != viewport) {
        LaunchedEffect(viewport) {
            delay(120)
            settled = viewport
        }
        return { across, down -> Modifier.background(across).background(down) }
    }
    return ::cachedBackdropScrim
}

private fun cachedBackdropScrim(across: Brush, down: Brush): Modifier = Modifier.drawWithCache {
    val w = size.width.toInt()
    val h = size.height.toInt()
    // Limit the ARGB overlay to 4 MiB. The underlying artwork stays independent
    // and may finish loading or change without invalidating the gradient cache.
    if (w <= 0 || h <= 0 || w.toLong() * h > 1_048_576L) {
        onDrawBehind {
            drawRect(across)
            drawRect(down)
        }
    } else {
        val bitmap = ImageBitmap(w, h)
        CanvasDrawScope().draw(this, layoutDirection, Canvas(bitmap), size) {
            drawRect(across)
            drawRect(down)
        }
        onDrawBehind { drawImage(bitmap) }
    }
}
