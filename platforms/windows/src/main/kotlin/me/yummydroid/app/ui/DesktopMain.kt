package me.yummydroid.app.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.window.WindowDraggableArea
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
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
import java.awt.RenderingHints
import java.awt.dnd.DragSource
import java.awt.event.HierarchyEvent
import java.awt.event.HierarchyListener
import java.awt.event.MouseEvent
import java.awt.image.BufferedImage
import java.util.prefs.Preferences
import javax.imageio.ImageIO
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

internal class DesktopFrame(
    val fullscreen: (Boolean) -> Unit = {},
    val minimize: () -> Unit = {},
    val maximize: () -> Unit = {},
    val maximized: Boolean = false,
    val close: () -> Unit = {},
    val dragArea: @Composable (Modifier) -> Unit = { Spacer(it) },
    val screenHeightPx: () -> Int? = { null },
    val fitVideo: (Double) -> Unit = {},
    val titleDrag: Modifier = Modifier,
)

// The native AWT window needs its own icons at small and large sizes for fractional DPI.
internal fun desktopWindowIcons(): List<Image> {
    val source = checkNotNull(DesktopFrame::class.java.getResourceAsStream("/app_logo_foreground.png")).use {
        ImageIO.read(it)
    }
    return listOf(16, 20, 24, 28, 32, 36, 40, 48, 56, 64, 72, 80, 96, 128, 256).map { side ->
        val bitmap = BufferedImage(side, side, BufferedImage.TYPE_INT_ARGB)
        val graphics = bitmap.createGraphics()
        try {
            graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC)
            graphics.drawImage(source, 0, 0, side, side, null)
        } finally { graphics.dispose() }
        bitmap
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
internal fun Modifier.windowCaptionInput(snap: DesktopWindowSnap?, toggle: (() -> Unit)? = null) = pointerInput(snap) {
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
    var restoreFullscreen by remember { mutableStateOf<(() -> Unit)?>(null) }
    fun capturePlacement() {
        if (restoreFullscreen == null) placement.current = placement.current.updated(windowState)
    }
    val settings = remember { Preferences.userRoot().node("me/yummydroid/app/appearance") }
    val scope = rememberCoroutineScope()
    val preferences = remember { DesktopPreferences(settings) }
    val state = remember {
        val player = desktopPlatform.createPlayer { preferences.player }
        val downloads = DesktopDownloads(scope, cooldowns = preferences.downloadCooldowns)
        DesktopState(scope, DesktopCatalog(), DesktopShelf(), player, downloads, preferences)
    }
    val close: () -> Unit = {
        capturePlacement()
        scope.launch {
            placement.save()
            state.socialDrafts.flushAndAwait()
            exitApplication()
        }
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

    Window(
        title = "YummyDroid",
        state = windowState,
        onCloseRequest = close,
        decoration = WindowDecoration.Undecorated(if (restoreFullscreen == null) 6.dp else 0.dp),
        resizable = true,
    ) {
        LaunchedEffect(window) {
            // Native moves, resizes and placement changes can arrive as separate
            // events. Wait for the final bounds before persisting a drag or Snap.
            snapshotFlow { if (restoreFullscreen == null) placement.current.updated(windowState) else null }.collectLatest { current ->
                if (current == null) return@collectLatest
                delay(250)
                if (window.isShowing && !window.isMinimized && window.placement == windowState.placement) {
                    capturePlacement()
                    placement.save()
                }
            }
        }
        var snap by remember(window) { mutableStateOf<DesktopWindowSnap?>(null) }
        DisposableEffect(window) {
            window.background = java.awt.Color.BLACK
            window.contentPane.background = java.awt.Color.BLACK
            window.iconImages = desktopWindowIcons()
            // Compose can measure content before AWT has created the native peer.
            fun attach() {
                if (!window.isDisplayable || snap != null) return
                window.minimumSize = minimumWindowSize(Dimension(initial.width, initial.height))
                snap = desktopPlatform.enableWindowSnap(window)
            }
            val listener = HierarchyListener { event ->
                if (event.changeFlags and HierarchyEvent.DISPLAYABILITY_CHANGED.toLong() != 0L) {
                    if (window.isDisplayable) attach() else {
                        snap?.close()
                        snap = null
                    }
                }
            }
            window.addHierarchyListener(listener)
            attach()
            onDispose {
                window.removeHierarchyListener(listener)
                snap?.close()
            }
        }
        val toggle = {
            capturePlacement()
            windowState.placement = if (windowState.placement == WindowPlacement.Maximized)
                WindowPlacement.Floating else WindowPlacement.Maximized
        }
        val frame = DesktopFrame(
            fullscreen = { enable ->
                if (enable && restoreFullscreen == null) {
                    capturePlacement()
                    restoreFullscreen = snap?.enterFullscreen() ?: run {
                        val previous = windowState.placement
                        windowState.placement = WindowPlacement.Fullscreen
                        val restore: () -> Unit = {
                            window.placement = WindowPlacement.Floating
                            windowState.placement = previous
                        }
                        restore
                    }
                } else if (!enable) {
                    restoreFullscreen?.invoke()
                    restoreFullscreen = null
                }
            },
            fitVideo = { ratio ->
                if (restoreFullscreen == null && windowState.placement == WindowPlacement.Floating &&
                    !windowState.isMinimized) snap?.fitVideo(ratio)
            },
            minimize = {
                capturePlacement()
                windowState.isMinimized = true
            },
            maximize = toggle,
            maximized = windowState.placement == WindowPlacement.Maximized,
            close = close,
            screenHeightPx = {
                window.graphicsConfiguration.device.displayMode.run { minOf(width, height).takeIf { it > 0 } }
            },
            titleDrag = Modifier.windowCaptionInput(snap),
            dragArea = { modifier ->
                val area = modifier.windowCaptionInput(snap, toggle)
                if (snap != null) Spacer(area) else WindowDraggableArea(area) { }
            },
        )
        val density = LocalDensity.current
        val scale = state.preferences.current.interfaceScale.multiplier
        CompositionLocalProvider(LocalDensity provides Density(density.density * scale, density.fontScale)) {
            DesktopContent(state, frame)
        }
    }
}
