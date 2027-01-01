package me.yummydroid.app.ui

import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import coil.compose.AsyncImage
import coil.imageLoader
import coil.request.CachePolicy
import coil.request.ImageRequest
import coil.size.Precision
import coil.size.Scale
import coil.size.Size
import kotlin.math.sqrt
import me.saket.telephoto.zoomable.rememberZoomableState
import me.saket.telephoto.zoomable.zoomable
import me.yummydroid.app.InputAction

@Composable
internal fun ArtworkWindow(onDismiss: () -> Unit, content: @Composable () -> Unit) = MediaAppearanceTheme {
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
        content = content,
    )
}

@Composable
internal fun ScreenshotViewerDialog(
    screenshots: List<String>,
    initialIndex: Int,
    onDismiss: () -> Unit,
    onRegisterInputActionHandler: (((InputAction) -> Boolean)?) -> Unit,
    description: String? = null,
) {
    ArtworkViewer(
        urls = screenshots,
        initialIndex = initialIndex,
        onDismiss = onDismiss,
        description = description,
        registerInput = { command ->
            val dispatch by rememberUpdatedState(command)
            DisposableEffect(onRegisterInputActionHandler) {
                onRegisterInputActionHandler { action -> dispatch(action.toScreenshotViewerCommand()) }
                onDispose { onRegisterInputActionHandler(null) }
            }
        },
    )
}

@Composable
internal fun ScreenshotImage(url: String, label: String?, modifier: Modifier, artwork: ArtworkFrame) {
    val context = LocalContext.current
    val networkPolicy = imageNetworkPolicy()
    val source = rememberScreenshotSource(url, artwork.attempt)
    val imageUrl = source?.url ?: url
    val inline = artwork.page == ArtworkPage.Illustration
    val request = if (inline) {
        remember(context, imageUrl, networkPolicy) {
            posterImageRequest(context, imageUrl, null, networkPolicy).newBuilder().scale(Scale.FIT).build()
        }
    } else {
        val window = LocalWindowInfo.current.containerSize
        val cacheBytes = remember(context) { context.imageLoader.memoryCache?.maxSize ?: 0 }
        val edge = viewerDecodeEdge(maxOf(window.width, window.height), cacheBytes, artwork.page == ArtworkPage.Current)
        remember(context, imageUrl, networkPolicy, artwork.attempt, edge) {
            viewerImageRequest(context, imageUrl, Size(edge, edge), networkPolicy, artwork.attempt)
        }
    }
    var load by remember(request) { mutableStateOf(ArtworkLoad.Loading) }
    artwork.Content(load, modifier) { bounds ->
        AsyncImage(
            model = request,
            contentDescription = label,
            contentScale = ContentScale.Fit,
            onLoading = { load = if (inline || it.painter == null) ArtworkLoad.Loading else ArtworkLoad.Ready },
            onSuccess = { load = ArtworkLoad.Ready },
            onError = { load = if (source?.tryFallback() == true) ArtworkLoad.Loading else ArtworkLoad.Failed },
            modifier = if (inline) bounds else bounds.zoomable(rememberZoomableState()),
        )
    }
}

// Leave space for a second page during swipes. Only the current picture gets
// extra detail for zoom. FIT bounds both axes even for very wide screenshots.
internal fun viewerDecodeEdge(screenEdge: Int, cacheBytes: Int, current: Boolean): Int {
    val maxEdge = sqrt(cacheBytes.coerceAtLeast(0) / 8.0).toInt().coerceIn(1280, 3840)
    val viewport = screenEdge.takeIf { it > 0 }?.coerceAtMost(maxEdge) ?: 1280
    return if (current) (viewport + viewport / 2).coerceAtMost(maxEdge) else viewport
}

internal fun viewerImageRequest(
    context: android.content.Context,
    url: String,
    size: Size,
    networkPolicy: CachePolicy,
    retry: Int,
): ImageRequest = ImageRequest.Builder(context)
    .data(url)
    .networkCachePolicy(networkPolicy)
    .size(size)
    .scale(Scale.FIT)
    .precision(Precision.INEXACT)
    .memoryCacheKey("viewer:$url")
    .placeholderMemoryCacheKey("viewer:$url")
    .setParameter("yummy.screenshot.retry", retry, memoryCacheKey = null)
    .build()

internal fun InputAction.toScreenshotViewerCommand(): ScreenshotViewerCommand {
    return when (this) {
        InputAction.Back,
        InputAction.Up,
        InputAction.Down -> ScreenshotViewerCommand.Close
        InputAction.Left -> ScreenshotViewerCommand.Previous
        InputAction.Right -> ScreenshotViewerCommand.Next
        InputAction.Confirm,
        InputAction.Play,
        InputAction.Pause,
        InputAction.PlayPause,
        InputAction.PreviousEpisode,
        InputAction.NextEpisode -> ScreenshotViewerCommand.Ignore
    }
}
