package me.yummydroid.app.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.runtime.snapshots.SnapshotStateMap
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.zIndex
import me.yummydroid.app.ClientScreenPath
import me.yummydroid.app.ContentContext
import me.yummydroid.app.LocalWatchHistoryMergePrompt
import me.yummydroid.app.data.UserProfile

internal data class ClientScreenLayer<T>(val key: AppScreenKey, val state: T)

internal class ClientLayers<T>(
    val context: ContentContext,
    val keys: List<AppScreenKey>,
    val renderedLayers: List<ClientScreenLayer<T>>,
    val exitingLayers: List<ClientScreenLayer<T>>,
    val finishExit: (AppScreenKey) -> Unit,
) {
    val activeLayerKey = keys.last()
    val retained = keys.toMutableSet().also { ids -> exitingLayers.forEach { ids.add(it.key) } }
}

internal fun <T> retainedExitingLayers(
    previousLayers: List<ClientScreenLayer<T>>,
    exitingLayers: List<ClientScreenLayer<T>>,
    renderedLayerKeys: Set<AppScreenKey>,
): List<ClientScreenLayer<T>> = (exitingLayers + previousLayers)
    // Playback must stop immediately when its screen leaves the stack.
    .filter { it.key != AppScreenKey.Player && it.key !in renderedLayerKeys }
    .distinctBy { it.key }

// This cache contains only snapshots actually seen by Compose. Navigation can
// change more than once between frames, or restart with an existing path. Never
// reconstruct parent order from the last rendered frame or invent missing titles.
private class LayerSnapshots<T> {
    var committed: List<ClientScreenLayer<T>> = emptyList()
    var exiting by mutableStateOf(emptyList<ClientScreenLayer<T>>())
}

@Composable
internal fun <T> rememberClientLayers(
    context: ContentContext,
    path: ClientScreenPath,
    state: T,
    home: () -> T,
): ClientLayers<T> = key(context) {
    val cache = remember { LayerSnapshots<T>() }
    val keys = path.keys
    val current = keys.last()
    val snapshots = (cache.exiting + cache.committed).associateBy { it.key }
    val rendered = keys.mapNotNull { key ->
        when (key) {
            current -> ClientScreenLayer(key, state)
            AppScreenKey.Home -> snapshots[key] ?: ClientScreenLayer(key, home())
            else -> snapshots[key]
        }
    }
    val leaving = retainedExitingLayers(cache.committed, cache.exiting, keys.toSet())
    SideEffect {
        cache.committed = rendered
        cache.exiting = leaving
    }
    // Remove a layer when its own transition completes. A timer can wake up
    // before a slow frame, or leave an invisible hit target after a fast fade.
    ClientLayers(context, keys, rendered, leaving) { finished ->
        cache.exiting = cache.exiting.filterNot { it.key == finished }
    }
}

@Composable
internal fun <T> AppScreenLayers(
    renderedLayers: List<ClientScreenLayer<T>>,
    exitingLayers: List<ClientScreenLayer<T>>,
    content: @Composable (ClientScreenLayer<T>, Boolean, Float, Boolean) -> Unit,
) {
    val opaqueLayers = remember { mutableStateMapOf<Float, Unit>() }
    // One keyed call site preserves each screen's animation and UI state during its exit.
    CompositionLocalProvider(LocalOpaqueLayers provides opaqueLayers) {
        (renderedLayers + exitingLayers).forEachIndexed { index, layer ->
            val visible = index < renderedLayers.size
            key(layer.key) {
                content(layer, visible && index == renderedLayers.lastIndex,
                    index.toFloat() + if (visible) 0f else 1_000f, visible)
            }
        }
    }
}

private val LocalOpaqueLayers = compositionLocalOf<SnapshotStateMap<Float, Unit>?> { null }

@Composable
internal fun AppLayerContainer(
    zIndex: Float,
    visible: Boolean,
    active: Boolean,
    scaleFrom: Float = 0.99f,
    opaque: Boolean = false,
    foreground: Boolean = active,
    onExit: () -> Unit = {},
    content: @Composable () -> Unit,
) {
    val layers = LocalOpaqueLayers.current
    val moving = remember { mutableStateOf(true) }
    // Keep the underlying screens mounted for Back. Only a fully opaque, settled
    // detail screen can cover them. Restore drawing as soon as its exit starts.
    val settled = opaque && visible && !moving.value
    if (settled && layers != null) {
        DisposableEffect(layers, zIndex) {
            layers[zIndex] = Unit
            onDispose { layers.remove(zIndex) }
        }
    }
    Box(
        modifier = Modifier
            .fillMaxSize()
            .zIndex(zIndex)
            .focusProperties { canFocus = active }
            .focusGroup()
            .navigationFocusBoundary(enabled = active)
            .drawWithContent {
                if (layers == null || layers.keys.none { it > zIndex }) drawContent()
            }
            .layerInput(foreground)
            .yummyAppearMotion(visible, scaleFrom, moving, onExit),
    ) {
        CompositionLocalProvider(LocalUiControlEffectsEnabled provides active) {
            content()
        }
    }
}

private fun Modifier.layerInput(foreground: Boolean): Modifier {
    if (foreground) return this
    return clearAndSetSemantics { }.pointerInput(Unit) {
        // Outgoing content can still be above the destination during its fade.
        awaitPointerEventScope {
            while (true) awaitPointerEvent(PointerEventPass.Initial).changes.forEach { it.consume() }
        }
    }
}

internal val LocalUiControlEffectsEnabled = compositionLocalOf { true }

internal const val YUMMY_FADE_IN_MS = 260
internal const val YUMMY_FADE_OUT_MS = 220

@Composable
internal fun Modifier.yummyAppearMotion(
    visible: Boolean = true,
    scaleFrom: Float = 0.99f,
    moving: MutableState<Boolean> = remember { mutableStateOf(true) },
    onExit: () -> Unit = {},
): Modifier {
    val progress = remember { Animatable(0f) }
    val finished by rememberUpdatedState(onExit)
    LaunchedEffect(visible) {
        moving.value = true
        progress.animateTo(
            targetValue = if (visible) 1f else 0f,
            animationSpec = tween(
                durationMillis = if (visible) YUMMY_FADE_IN_MS else YUMMY_FADE_OUT_MS,
                easing = FastOutSlowInEasing,
            ),
        )
        if (visible) moving.value = false else finished()
    }
    if (visible && !moving.value && progress.value >= 0.999f) {
        return this
    }
    return graphicsLayer {
        val value = progress.value
        alpha = value
        val scale = scaleFrom + ((1f - scaleFrom) * value)
        scaleX = scale
        scaleY = scale
    }
}

@Composable
internal fun Modifier.yummyDialogMotion(): Modifier = navigationFocusBoundary().yummyAppearMotion(scaleFrom = 1f)

internal enum class AppModalBackTarget {
    Update,
    LocalHistoryMerge,
    Settings,
    Profile,
    Login,
    Content,
}

internal fun resolveAppModalBackTarget(
    pendingUpdateVisible: Boolean,
    settingsDialogOpen: Boolean,
    profileDialogOpen: Boolean,
    loginDialogOpen: Boolean,
    localHistoryMergePromptVisible: Boolean = false,
    contentDialogOpen: Boolean = false,
): AppModalBackTarget? = when {
    pendingUpdateVisible -> AppModalBackTarget.Update
    localHistoryMergePromptVisible -> AppModalBackTarget.LocalHistoryMerge
    settingsDialogOpen -> AppModalBackTarget.Settings
    profileDialogOpen -> AppModalBackTarget.Profile
    loginDialogOpen -> AppModalBackTarget.Login
    contentDialogOpen -> AppModalBackTarget.Content
    else -> null
}

// Decide input ownership and visible prompts from the same snapshot. In particular,
// an old account's pending history offer must never block the current account.
internal class ClientDialogs(
    val viewer: UserProfile?,
    offer: LocalWatchHistoryMergePrompt?,
    playing: Boolean,
    val settings: Boolean = false,
    profile: Boolean = false,
    login: Boolean = false,
    update: Boolean = false,
    content: Boolean = false,
) {
    val history = offer?.takeIf { !playing && it.profileId == viewer?.id }
    val top = resolveAppModalBackTarget(
        pendingUpdateVisible = update && !playing,
        settingsDialogOpen = settings,
        profileDialogOpen = profile,
        loginDialogOpen = login,
        localHistoryMergePromptVisible = history != null,
        contentDialogOpen = content,
    )

    fun dismiss(
        answerHistory: (LocalWatchHistoryMergePrompt, Boolean) -> Unit,
        close: (AppModalBackTarget) -> Boolean,
    ): Boolean = when (top) {
        null -> false
        AppModalBackTarget.LocalHistoryMerge -> {
            answerHistory(checkNotNull(history), false)
            true
        }
        else -> close(top)
    }
}

// The owner can be popped before its last frame is drawn. Re-resolving a removed
// page against the new stack would turn its outgoing catalog into an empty title.
private class LayerRoute(var committed: ClientRoute)

private val ClientRoute.opaqueLayer: Boolean
    get() = when (this) {
        ClientRoute.Player, is ClientRoute.Title -> true
        is ClientRoute.Page -> entry.primarySection == null
        else -> false
    }

@Composable
private fun <T> ClientLayers<T>.ScreenStack(
    navigation: CatalogNavigation,
    dialogs: ClientDialogs,
    content: @Composable (ClientScreenLayer<T>, ClientRoute, ClientPageState, Boolean, Boolean) -> Unit,
) {
    // Saved state must survive process recreation. Enum identity hashes do not.
    // Connectivity replaces page data, but must not restart the engine or reset a paused episode.
    key(context.profileId, context.sessionRevision) {
        val pages = key(context.offline, context.language.name) {
            rememberClientPageState(retained, navigation.stack)
        }
        // Keep navigation and scroll state mounted. Layer z-indices (including
        // outgoing screens) must stay inside the content area, below Settings.
        val covered = dialogs.settings
        Box(if (covered) Modifier.fillMaxSize().clearAndSetSemantics { }.drawWithContent { }
            else Modifier.fillMaxSize()) {
            AppScreenLayers(renderedLayers, exitingLayers) { layer, active, z, visible ->
                val interactive = active && dialogs.top == null
                val last = remember { LayerRoute(layer.key.contentRoute(navigation, active)) }
                val route = if (visible) layer.key.contentRoute(navigation, active) else last.committed
                SideEffect { last.committed = route }
                AppLayerContainer(
                    z, visible, interactive, foreground = active,
                    onExit = { finishExit(layer.key) },
                    scaleFrom = if (route == ClientRoute.Player) 1f else .99f,
                    opaque = route.opaqueLayer,
                ) {
                    content(layer, route, pages, active, interactive)
                }
            }
        }
    }
}

// System hosts provide the window, native input and access to their data. No
// host chooses the order in which pages, playback and prompts are mounted.
@Composable
internal fun <T> ClientRoot(
    layers: ClientLayers<T>,
    navigation: CatalogNavigation,
    dialogs: ClientDialogs,
    answerHistory: (LocalWatchHistoryMergePrompt, Boolean) -> Unit,
    modifier: Modifier = Modifier,
    interruptStartup: Boolean = false,
    chrome: @Composable (ClientScreenLayer<T>, Boolean, @Composable () -> Unit) -> Unit = { _, _, content -> content() },
    home: @Composable (ClientScreenLayer<T>, Boolean) -> Unit,
    details: @Composable (ClientScreenLayer<T>, Boolean) -> Unit,
    catalog: @Composable (ClientScreenLayer<T>, CatalogEntry, Boolean) -> Unit,
    player: @Composable (ClientScreenLayer<T>, Boolean) -> Unit,
    notice: @Composable BoxScope.() -> Unit = {},
    panels: @Composable () -> Unit,
    playbackPrompts: @Composable () -> Unit = {},
    update: @Composable () -> Unit = {},
    chooseViewer: @Composable (Boolean) -> Unit = {},
    launchFeed: @Composable (Boolean) -> Unit = {},
    linkedContent: @Composable () -> Unit = {},
) {
    val playing = layers.activeLayerKey == AppScreenKey.Player
    // A covered owner can miss a frame. Its pages and draft still belong to the path.
    SideEffect { navigation.owner = layers.activeLayerKey }
    LaunchedEffect(navigation, layers.keys, navigation.visits) { navigation.keepLayers(layers.keys) }
    Box(Modifier.observeNavigationInput().then(modifier).fillMaxSize()) {
        val context = layers.context
        layers.ScreenStack(navigation, dialogs) { layer, route, pages, active, interactive ->
            if (route == ClientRoute.Player) {
                player(layer, interactive)
            } else key(context.offline, context.language.name) {
                chrome(layer, active) {
                    ClientPage(layer.key, route, pages,
                        home = { home(layer, interactive) },
                        details = { details(layer, interactive) },
                        catalog = { catalog(layer, it, interactive) },
                    )
                }
            }
        }
        ClientOverlays(playing, dialogs, answerHistory, notice, panels, playbackPrompts, update)
        val blocked = playing || interruptStartup || dialogs.top != null
        chooseViewer(blocked)
        launchFeed(blocked)
        linkedContent()
    }
}

@Composable
private fun BoxScope.ClientOverlays(
    playing: Boolean, dialogs: ClientDialogs, answerHistory: (LocalWatchHistoryMergePrompt, Boolean) -> Unit,
    notice: @Composable BoxScope.() -> Unit, panels: @Composable () -> Unit,
    playbackPrompts: @Composable () -> Unit, update: @Composable () -> Unit,
) {
    if (!playing) notice()
    if (!playing || dialogs.top != null) panels()
    when (dialogs.top) {
        AppModalBackTarget.LocalHistoryMerge -> GuestHistoryDialog(dialogs.viewer, dialogs.history, answerHistory)
        AppModalBackTarget.Content -> if (!playing) playbackPrompts()
        AppModalBackTarget.Update -> update()
        else -> Unit
    }
}
