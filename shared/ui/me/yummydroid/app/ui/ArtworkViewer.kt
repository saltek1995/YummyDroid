package me.yummydroid.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ChevronLeft
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.dismiss
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlin.math.abs
import kotlinx.coroutines.launch
import me.yummydroid.app.R
import me.yummydroid.app.ui.components.focusRing
import me.yummydroid.app.ui.theme.YummySpacing

// The full-window layer isolates focus and Back even when an article already owns a dialog.
// Only the overlaid controls need safe insets. The image always gets the whole viewport.
@Composable
internal fun ArtworkViewer(
    urls: List<String>,
    initialIndex: Int,
    onDismiss: () -> Unit,
    description: String? = null,
    registerInput: (@Composable ((ScreenshotViewerCommand) -> Boolean) -> Unit)? = null,
) {
    if (urls.isEmpty()) return
    val pager = rememberPagerState(initialPage = initialIndex.coerceIn(urls.indices)) { urls.size }
    val scope = rememberCoroutineScope()
    val mouse = LocalClientInput.current.mouse
    val title = description ?: uiText(R.string.ui_screenshot_position, pager.currentPage + 1, urls.size)
    val dismissViewer by rememberUpdatedState(onDismiss)
    var closing by remember { mutableStateOf(false) }
    fun command(action: ScreenshotViewerCommand): Boolean {
        if (action == ScreenshotViewerCommand.Ignore) return false
        if (closing) return true
        if (action == ScreenshotViewerCommand.Close) {
            closing = true
            dismissViewer()
        } else {
            val page = screenshotViewerTargetPage(action, pager.targetPage, urls.lastIndex)
            if (page != null) scope.launch { pager.animateScrollToPage(page) }
        }
        return true
    }
    registerInput?.invoke(::command)
    val close: () -> Unit = { command(ScreenshotViewerCommand.Close) }
    ArtworkWindow(close) {
        val gestures = if (mouse) {
            Modifier.pointerInput(Unit) { detectTapGestures { close() } }
        } else Modifier.pointerInput(Unit) {
            var drag = 0f
            detectVerticalDragGestures(
                onDragStart = { drag = 0f },
                onDragEnd = { if (shouldDismissScreenshotViewer(drag)) close() },
            ) { _, delta -> drag += delta }
        }
        Box(
            Modifier.fillMaxSize()
                .background(Color.Black)
                .observeNavigationInput()
                .semantics {
                    paneTitle = title
                    dismiss { command(ScreenshotViewerCommand.Close) }
                }
                .dialogNavigation(close)
                .navigationKeyPolicy { event ->
                    event.type == KeyEventType.KeyDown && command(event.key.toScreenshotViewerCommand())
                }
                .navigationFocusBoundary()
                .navigationFocusTarget()
                .navigationEntryFocus(preferred = true)
                .focusable()
                .then(gestures),
        ) {
            HorizontalPager(state = pager, modifier = Modifier.fillMaxSize()) { index ->
                val label = description ?: uiText(R.string.ui_screenshot_position, index + 1, urls.size)
                ArtworkImage(urls[index], label, if (pager.currentPage == index) ArtworkPage.Current else ArtworkPage.Adjacent)
            }
            ArtworkControls(mouse, pager, urls.size, close, ::command)
        }
    }
}

@Composable
private fun ArtworkControls(
    mouse: Boolean,
    pager: PagerState,
    count: Int,
    close: () -> Unit,
    command: (ScreenshotViewerCommand) -> Boolean,
) {
    Box(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).padding(YummySpacing.sm)) {
        if (mouse) {
            ViewerAction(Icons.Default.Close, uiText(R.string.ui_close), Modifier.align(Alignment.TopEnd), close)
            if (pager.currentPage > 0) {
                ViewerAction(Icons.Default.ChevronLeft, uiText(R.string.gallery_previous), Modifier.align(Alignment.CenterStart)) {
                    command(ScreenshotViewerCommand.Previous)
                }
            }
            if (pager.currentPage < count - 1) {
                ViewerAction(Icons.Default.ChevronRight, uiText(R.string.gallery_next), Modifier.align(Alignment.CenterEnd)) {
                    command(ScreenshotViewerCommand.Next)
                }
            }
        }
        if (count > 1) {
            Text(
                uiText(R.string.gallery_position, pager.currentPage + 1, count),
                Modifier.align(Alignment.BottomCenter).background(ViewerScrim, CircleShape)
                    .padding(horizontal = YummySpacing.md, vertical = YummySpacing.xs),
                color = Color.White, style = MaterialTheme.typography.labelMedium,
            )
        }
    }
}

private val ViewerScrim = Color.Black.copy(alpha = 0.62f)

@Composable
private fun ViewerAction(icon: ImageVector, label: String, modifier: Modifier, onClick: () -> Unit) {
    Box(modifier) {
        ActionHint(label) {
            IconButton(onClick = onClick, modifier = Modifier.focusRing(CircleShape, true)) {
                Box(Modifier.size(36.dp).background(ViewerScrim, CircleShape), contentAlignment = Alignment.Center) {
                    Icon(icon, label, Modifier.size(22.dp), tint = Color.White)
                }
            }
        }
    }
}

internal enum class ScreenshotViewerCommand {
    Close,
    Previous,
    Next,
    Ignore,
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
