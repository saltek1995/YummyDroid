package me.yummydroid.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import coil.compose.AsyncImage
import coil.imageLoader
import coil.request.CachePolicy
import coil.request.ImageRequest
import coil.size.Precision
import coil.size.Scale
import kotlin.math.abs
import kotlin.math.sqrt
import kotlinx.coroutines.CoroutineScope
import me.saket.telephoto.zoomable.rememberZoomableState
import me.saket.telephoto.zoomable.zoomable
import me.yummydroid.app.InputAction

// ScreenshotViewerDialog
@Composable
internal fun ScreenshotViewerDialog(
    screenshots: List<String>,
    initialIndex: Int,
    onDismiss: () -> Unit,
    onRegisterInputActionHandler: (((InputAction) -> Boolean)?) -> Unit,
) {
    if (screenshots.isEmpty()) return
    val pagerState = rememberPagerState(
        initialPage = initialIndex.coerceIn(0, screenshots.lastIndex),
        pageCount = { screenshots.size },
    )
    val scope = rememberCoroutineScope()
    val uiControls = LocalAppNavigationController.current
    val controlOwner = remember { Any() }
    var isClosing by remember { mutableStateOf(false) }

    fun performCommand(command: ScreenshotViewerCommand): Boolean {
        return when (command) {
            ScreenshotViewerCommand.Close -> {
                if (!isClosing) {
                    isClosing = true
                    uiControls.cancel(controlOwner, UiControlOperation.PageTransitionLatest)
                    onDismiss()
                }
                true
            }
            ScreenshotViewerCommand.Previous,
            ScreenshotViewerCommand.Next -> {
                moveScreenshotPage(
                    command = command,
                    pagerState = pagerState,
                    lastPage = screenshots.lastIndex,
                    scope = scope,
                    uiControls = uiControls,
                    controlOwner = controlOwner,
                )
                true
            }
            ScreenshotViewerCommand.Ignore -> false
        }
    }

    val inputActionHandler by rememberUpdatedState { action: InputAction ->
        performCommand(action.toScreenshotViewerCommand())
    }

    DisposableEffect(onRegisterInputActionHandler) {
        onRegisterInputActionHandler { action -> inputActionHandler(action) }
        onDispose { onRegisterInputActionHandler(null) }
    }
    DisposableEffect(uiControls, controlOwner) {
        onDispose {
            uiControls.cancel(controlOwner, UiControlOperation.PageTransitionLatest)
        }
    }

    ScreenshotViewerSurface(
        screenshots = screenshots,
        pagerState = pagerState,
        onCommand = ::performCommand,
    )
}

@Composable
private fun ScreenshotViewerSurface(
    screenshots: List<String>,
    pagerState: PagerState,
    onCommand: (ScreenshotViewerCommand) -> Boolean,
) {
    val currentOnCommand by rememberUpdatedState(onCommand)
    var verticalDrag by remember { mutableFloatStateOf(0f) }
    Dialog(
        onDismissRequest = { currentOnCommand(ScreenshotViewerCommand.Close) },
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false,
        ),
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .yummyAppearMotion(scaleFrom = 1f)
                .background(Color.Black)
                .navigationBarsPadding()
                .pointerInput(Unit) {
                    detectVerticalDragGestures(
                        onDragEnd = {
                            if (shouldDismissScreenshotViewer(verticalDrag)) {
                                currentOnCommand(ScreenshotViewerCommand.Close)
                            }
                            verticalDrag = 0f
                        },
                        onDragCancel = { verticalDrag = 0f },
                    ) { _, dragAmount ->
                        verticalDrag += dragAmount
                    }
                }
                .dialogNavigation { currentOnCommand(ScreenshotViewerCommand.Close) }
                .navigationFocusBoundary()
                .navigationFocusTarget()
                .navigationEntryFocus(preferred = true)
                .focusable()
                .navigationKeyPolicy { event ->
                    event.type == KeyEventType.KeyDown &&
                        currentOnCommand(event.key.toScreenshotViewerCommand())
                },
        ) {
            ScreenshotPager(screenshots, pagerState)
            DialogActionIconButton(
                icon = Icons.Default.Close,
                label = uiText(UiStringKey.Close),
                modifier = Modifier.align(Alignment.TopStart).statusBarsPadding().avoidCornerCutout(atStart = true).padding(12.dp),
                onClick = { currentOnCommand(ScreenshotViewerCommand.Close) },
            )
            ScreenshotPageIndicator(
                currentPage = pagerState.currentPage,
                pageCount = screenshots.size,
            )
        }
    }
}

private fun moveScreenshotPage(
    command: ScreenshotViewerCommand,
    pagerState: PagerState,
    lastPage: Int,
    scope: CoroutineScope,
    uiControls: AppNavigationController,
    controlOwner: Any,
) {
    val target = screenshotViewerTargetPage(command, pagerState.currentPage, lastPage) ?: return
    uiControls.launch(scope, controlOwner, UiControlOperation.PageTransitionLatest) {
        pagerState.animateScrollToPage(target)
    }
}

@Composable
private fun ScreenshotPager(
    screenshots: List<String>,
    pagerState: PagerState,
) {
    val context = LocalContext.current
    val window = LocalWindowInfo.current.containerSize
    val screenEdge = maxOf(window.width, window.height)
    val cacheBytes = remember(context) { context.imageLoader.memoryCache?.maxSize ?: 0 }
    val networkPolicy = LocalImageNetworkPolicy.current
    HorizontalPager(
        state = pagerState,
        modifier = Modifier.fillMaxSize(),
    ) { index ->
        val zoomableState = rememberZoomableState()
        val url = screenshots[index]
        var retry by remember(url) { mutableIntStateOf(0) }
        var loading by remember(url, retry) { mutableStateOf(true) }
        var failed by remember(url, retry) { mutableStateOf(false) }
        val edge = viewerDecodeEdge(screenEdge, cacheBytes, index == pagerState.currentPage)
        val request = remember(context, url, networkPolicy, retry, edge) {
            viewerImageRequest(context, url, edge, networkPolicy, retry)
        }
        Box(Modifier.fillMaxSize()) {
            AsyncImage(
                model = request,
                contentDescription = uiText(me.yummydroid.app.R.string.ui_screenshot_position, index + 1, screenshots.size),
                contentScale = ContentScale.Fit,
                onLoading = { loading = it.painter == null; failed = false },
                onSuccess = { loading = false; failed = false },
                onError = { loading = false; failed = true },
                modifier = Modifier.fillMaxSize().zoomable(zoomableState),
            )
            if (loading) LoadingPane(Modifier.fillMaxSize())
            if (failed) ErrorPane(
                message = uiText(me.yummydroid.app.R.string.ui_image_load_failed),
                onRetry = { retry++ },
                modifier = Modifier.fillMaxSize(),
            )
        }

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
    edge: Int,
    networkPolicy: CachePolicy,
    retry: Int,
): ImageRequest = ImageRequest.Builder(context)
    .data(url)
    .networkCachePolicy(networkPolicy)
    .size(edge, edge)
    .scale(Scale.FIT)
    .precision(Precision.INEXACT)
    .memoryCacheKey("viewer:$url")
    .placeholderMemoryCacheKey("viewer:$url")
    .setParameter("yummy.screenshot.retry", retry, memoryCacheKey = null)
    .build()

@Composable
private fun BoxScope.ScreenshotPageIndicator(
    currentPage: Int,
    pageCount: Int,
) {
    Row(
        modifier = Modifier
            .align(Alignment.TopEnd)
            .statusBarsPadding()
            .avoidCornerCutout(atStart = false)
            .padding(12.dp)
            .background(
                ShelfPanelColor.copy(alpha = 0.76f),
                RoundedCornerShape(50),
            )
            .padding(horizontal = 10.dp, vertical = 5.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = "${currentPage + 1} / $pageCount",
            style = MaterialTheme.typography.labelMedium,
            color = Color.White,
        )
    }
}

// ScreenshotViewerPolicy
internal enum class ScreenshotViewerCommand {
    Close,
    Previous,
    Next,
    Ignore,
}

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

internal fun Key.toScreenshotViewerCommand(): ScreenshotViewerCommand {
    return when (this) {
        Key.DirectionLeft -> ScreenshotViewerCommand.Previous
        Key.DirectionRight -> ScreenshotViewerCommand.Next
        Key.DirectionUp,
        Key.DirectionDown,
        Key.Escape,
        Key.NavigateOut -> ScreenshotViewerCommand.Close
        else -> ScreenshotViewerCommand.Ignore
    }
}

internal fun screenshotViewerTargetPage(
    command: ScreenshotViewerCommand,
    currentPage: Int,
    lastPage: Int,
): Int? {
    return when (command) {
        ScreenshotViewerCommand.Previous -> (currentPage - 1).takeIf { currentPage > 0 }
        ScreenshotViewerCommand.Next -> (currentPage + 1).takeIf { currentPage < lastPage }
        ScreenshotViewerCommand.Close,
        ScreenshotViewerCommand.Ignore -> null
    }
}

internal fun shouldDismissScreenshotViewer(verticalDrag: Float): Boolean {
    return abs(verticalDrag) > SCREENSHOT_DISMISS_DRAG_THRESHOLD
}

private const val SCREENSHOT_DISMISS_DRAG_THRESHOLD = 120f
