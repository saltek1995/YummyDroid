package me.yummydroid.app.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.window.WindowDraggableArea
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.awt.ComposeWindow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerButton
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.isPrimaryPressed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.*
import java.awt.Dimension
import java.awt.Image
import java.awt.dnd.DragSource
import java.awt.event.HierarchyEvent
import java.awt.event.HierarchyListener
import java.awt.event.MouseEvent
import java.util.prefs.Preferences
import javax.imageio.ImageIO
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.plus

internal class DesktopFrame(
    val fullscreen: (Boolean) -> Unit = {},
    val minimize: () -> Unit = {},
    val maximize: () -> Unit = {},
    val maximized: Boolean = false,
    val close: () -> Unit = {},
    private val snap: DesktopWindowSnap? = null,
    private val fallbackDragArea: @Composable (Modifier) -> Unit = { Spacer(it) },
    val screenHeightPx: () -> Int? = { null },
    val fitVideo: (Double) -> Unit = {},
) {
    val titleDrag = Modifier.windowCaptionInput(snap)

    @Composable
    fun dragArea(modifier: Modifier, draggable: Boolean = true, onDoubleClick: () -> Unit = maximize) {
        val area = modifier.windowCaptionInput(if (draggable) snap else null, onDoubleClick)
        if (draggable && snap == null) fallbackDragArea(area) else Spacer(area)
    }
}

// The native AWT window needs its own icons at small and large sizes for fractional DPI.
internal fun desktopWindowIcons(): List<Image> {
    return listOf(16, 20, 24, 28, 32, 36, 40, 48, 56, 64, 72, 80, 96, 128, 256).map { side ->
        checkNotNull(DesktopFrame::class.java.getResourceAsStream("/window-icons/$side.png")).use { ImageIO.read(it) }
    }
}

// AWT returns the usable work area in logical units, already adjusted for display scaling.
internal fun initialWindowSize(workArea: Dimension): Dimension = Dimension(
    (workArea.width - 48).coerceIn(minOf(840, workArea.width), 1280),
    (workArea.height - 48).coerceIn(minOf(480, workArea.height), 800),
)

internal fun minimumWindowSize(size: Dimension) = Dimension(minOf(size.width, 360), minOf(size.height, 260))

// Let AWT count clicks using the user's own double-click settings. Complete a
// double-click on release, so a drag on the second press cannot also toggle.
@OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
internal fun Modifier.windowCaptionInput(snap: DesktopWindowSnap?, toggle: (() -> Unit)? = null) = pointerInput(snap, toggle) {
    val threshold = DragSource.getDragThreshold() * density
    awaitPointerEventScope {
        var start: Offset? = null
        var doubleClick = false
        while (true) {
            // The heading handles clicks. Claim only a real drag, before clickable or the scroll view.
            val event = awaitPointerEvent(PointerEventPass.Initial)
            val change = event.changes.first()
            when (event.type) {
                PointerEventType.Press -> {
                    start = change.position.takeIf { event.button == PointerButton.Primary && !change.isConsumed }
                    doubleClick = (event.nativeEvent as? MouseEvent)?.clickCount == 2
                }
                PointerEventType.Move -> {
                    val origin = start ?: continue
                    if ((change.position - origin).getDistance() < threshold) continue
                    start = null
                    if (snap != null && event.buttons.isPrimaryPressed && !change.isConsumed) {
                        change.consume()
                        snap.beginDrag()
                    }
                }
                PointerEventType.Release -> {
                    val click = start != null && doubleClick && event.button == PointerButton.Primary && !change.isConsumed
                    start = null
                    if (click) toggle?.invoke()
                }
            }
        }
    }
}

fun main() {
    desktopPlatform.initializeProcess()
    application { DesktopApplication() }
}

@OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
@Composable
private fun ApplicationScope.DesktopApplication() {
    val placement = remember { DesktopWindowPlacementStore(desktopPlatform.shelfDirectory) }
    val initial = placement.initial
    val windowState = rememberWindowState(
        placement = if (initial.maximized) WindowPlacement.Maximized else WindowPlacement.Floating,
        position = WindowPosition(initial.x.dp, initial.y.dp),
        width = initial.width.dp, height = initial.height.dp,
    )
    val controller = remember(placement, windowState) { DesktopWindowController(placement, windowState) }
    val settings = remember { Preferences.userRoot().node("me/yummydroid/app/appearance") }
    val scope = rememberCoroutineScope()
    val downloadJob = remember(scope) { Job(scope.coroutineContext.job) }
    val preferences = remember { DesktopPreferences(settings) }
    val state = remember {
        val player = desktopPlatform.createPlayer { preferences.player }
        val downloads = DesktopDownloads(scope + downloadJob, cooldowns = preferences.downloadCooldowns)
        DesktopState(scope, DesktopCatalog(), DesktopShelf(), player, downloads, preferences)
    }
    var closing by remember { mutableStateOf(false) }
    val close = remember(scope, state) {
        scope.desktopExit(downloadJob, persist = {
            controller.capturePlacement()
            closing = true
            placement.save()
            state.socialDrafts.flushAndAwait()
        }, exit = ::exitApplication)
    }
    val current = preferences.current
    LaunchedEffect(state, current.downloadParallelism, current.downloadSpeedLimitMegabytesPerSecond) {
        state.downloads.updateLimits(current)
    }
    val foreground = remember { kotlinx.coroutines.flow.MutableStateFlow(!windowState.isMinimized) }
    LaunchedEffect(windowState.isMinimized) { foreground.value = !windowState.isMinimized }
    LaunchedEffect(state) {
        state.start()
        state.observeConnectivity(foreground)
    }
    LaunchedEffect(state) { state.updates.checkOnStartup(current.autoCheckUpdates) }

    if (closing) return
    Window(
        title = "YummyDroid",
        state = windowState,
        onCloseRequest = close,
        decoration = WindowDecoration.Undecorated(if (controller.fullscreen) 0.dp else 6.dp),
        resizable = true,
    ) {
        DesktopWindowFrame(state, controller, close)
    }
}

internal fun CoroutineScope.desktopExit(
    downloads: Job,
    persist: suspend () -> Unit,
    exit: () -> Unit,
): () -> Unit {
    val shutdown = launch(start = CoroutineStart.LAZY) {
        downloads.cancel()
        persist()
        // Cancel transfers immediately. Accepted tickets and cancellations can still be queued
        // behind a slow disk write, so closing the process on a deadline would lose them.
        downloads.join()
        exit()
    }
    return { shutdown.start() }
}

internal class DesktopWindowController(
    val placement: DesktopWindowPlacementStore,
    val windowState: WindowState,
) {
    private var restoreFullscreen by mutableStateOf<(() -> Unit)?>(null)
    val fullscreen get() = restoreFullscreen != null
    var pendingFullscreen by mutableStateOf(false)
        private set

    fun capturePlacement() {
        if (!fullscreen) placement.current = placement.current.updated(windowState)
    }

    suspend fun observePlacement(window: ComposeWindow) {
        // Native moves, resizes and placement changes can arrive as separate
        // events. Wait for the final bounds before persisting a drag or Snap.
        snapshotFlow { if (fullscreen) null else placement.current.updated(windowState) }.collectLatest { current ->
            if (current == null) return@collectLatest
            delay(250)
            if (window.isShowing && !window.isMinimized && window.placement == windowState.placement) {
                capturePlacement()
                placement.save()
            }
        }
    }

    fun toggleMaximized() {
        capturePlacement()
        windowState.placement = if (windowState.placement == WindowPlacement.Maximized)
            WindowPlacement.Floating else WindowPlacement.Maximized
    }

    fun minimize() {
        capturePlacement()
        windowState.isMinimized = true
    }

    fun fitVideo(ratio: Double, snap: DesktopWindowSnap?) {
        if (!fullscreen && windowState.placement == WindowPlacement.Floating && !windowState.isMinimized) {
            snap?.fitVideo(ratio)
        }
    }

    fun setFullscreen(enable: Boolean, displayable: Boolean, enter: () -> (() -> Unit)) {
        pendingFullscreen = enable && !displayable
        if (enable && !pendingFullscreen && !fullscreen) {
            capturePlacement()
            restoreFullscreen = enter()
        } else if (!enable) {
            restoreFullscreen?.invoke()
            restoreFullscreen = null
        }
    }
}

private fun DesktopWindowController.setFullscreen(enable: Boolean, window: ComposeWindow, snap: DesktopWindowSnap?) {
    // Keep the same borderless peer. Exclusive full screen can pin the HWND above other applications.
    setFullscreen(enable, window.isDisplayable) { snap?.enterFullscreen() ?: window.expandToMonitor() }
}

@Composable
private fun rememberWindowSnap(window: ComposeWindow, controller: DesktopWindowController): State<DesktopWindowSnap?> {
    val snap = remember(window) { mutableStateOf<DesktopWindowSnap?>(null) }
    DisposableEffect(window) {
        window.background = java.awt.Color.BLACK
        window.contentPane.background = java.awt.Color.BLACK
        window.iconImages = desktopWindowIcons()
        // Compose can measure content before AWT has created the native peer.
        fun attach() {
            if (!window.isDisplayable || snap.value != null) return
            val initial = controller.placement.initial
            window.minimumSize = minimumWindowSize(Dimension(initial.width, initial.height))
            snap.value = desktopPlatform.enableWindowSnap(window)
            if (controller.pendingFullscreen) controller.setFullscreen(true, window, snap.value)
        }
        val listener = HierarchyListener { event ->
            if (event.changeFlags and HierarchyEvent.DISPLAYABILITY_CHANGED.toLong() != 0L) {
                if (window.isDisplayable) attach() else {
                    snap.value?.close()
                    snap.value = null
                }
            }
        }
        window.addHierarchyListener(listener)
        attach()
        onDispose {
            window.removeHierarchyListener(listener)
            snap.value?.close()
        }
    }
    return snap
}

@OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
@Composable
private fun FrameWindowScope.DesktopWindowFrame(state: DesktopState, controller: DesktopWindowController, close: () -> Unit) {
    val windowState = controller.windowState
    LaunchedEffect(window) { controller.observePlacement(window) }
    val snap by rememberWindowSnap(window, controller)
    val frame = DesktopFrame(
        fullscreen = { controller.setFullscreen(it, window, snap) },
        fitVideo = { controller.fitVideo(it, snap) },
        minimize = controller::minimize,
        maximize = controller::toggleMaximized,
        maximized = windowState.placement == WindowPlacement.Maximized,
        close = close,
        screenHeightPx = {
            window.graphicsConfiguration.device.displayMode.run { minOf(width, height).takeIf { it > 0 } }
        },
        snap = snap,
        fallbackDragArea = { WindowDraggableArea(it) { } },
    )
    val density = LocalDensity.current
    val scale = state.preferences.current.interfaceScale.multiplier
    CompositionLocalProvider(LocalDensity provides Density(density.density * scale, density.fontScale)) {
        DesktopContent(state, frame)
    }
}
