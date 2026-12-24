package me.yummydroid.app.ui

import androidx.compose.runtime.Stable
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.setValue
import me.yummydroid.app.BrowseSection
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.gestures.ScrollableState
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.withFrameNanos
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.modifier.modifierLocalOf
import androidx.compose.ui.modifier.modifierLocalProvider
import androidx.compose.ui.modifier.modifierLocalConsumer
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.input.InputMode
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import me.yummydroid.app.InputAction
import me.yummydroid.app.InputActionEvent

// DpadFocusPolicy
internal fun InputActionEvent.shouldInitializeFocusBeforePlatformDispatch(
    layerHadPointerInput: Boolean,
    touchInputMode: Boolean,
): Boolean {
    if (action !in DpadFocusActions) return false
    return followsPointerInput || layerHadPointerInput || touchInputMode
}

private val DpadFocusActions = setOf(
    InputAction.Up,
    InputAction.Down,
    InputAction.Left,
    InputAction.Right,
    InputAction.Confirm,
)

// FocusRequesterExtensions
internal fun FocusRequester.requestFocusSafely(): Boolean {
    return runCatching { requestFocus() }.getOrDefault(false)
}

// AppNavigationController
internal enum class UiControlOperation(
    internal val channel: Channel,
    internal val mode: Mode,
) {
    NavigationLatest(Channel.Navigation, Mode.Latest),
    RestoreFocus(Channel.Navigation, Mode.Latest),
    NavigationSerial(Channel.Navigation, Mode.Serial),
    PageTransitionLatest(Channel.PageTransition, Mode.Latest),
    ContentScrollLatest(Channel.ContentScroll, Mode.Latest),
    RelocationLatest(Channel.Relocation, Mode.Latest),
    InputModeLatest(Channel.InputMode, Mode.Latest),
    PlaybackLatest(Channel.Playback, Mode.Latest),
    ;

    internal enum class Channel(val interactive: Boolean) {
        Navigation(true),
        PageTransition(true),
        ContentScroll(true),
        Relocation(true),
        InputMode(true),
        Playback(false),
    }
    internal enum class Mode { Latest, Serial }
}

@Stable
internal class AppNavigationController(initialHomeSection: BrowseSection = BrowseSection.Catalog) {
    private val focusWindows = mutableMapOf<Any, MutableSet<NavigationFocusTarget>>()

    fun registerFocusTarget(window: Any, target: NavigationFocusTarget) {
        focusWindows.getOrPut(window) { linkedSetOf() }.add(target)
    }

    fun unregisterFocusTarget(window: Any, target: NavigationFocusTarget) {
        val targets = focusWindows[window] ?: return
        targets.remove(target)
        if (targets.isEmpty()) focusWindows.remove(window)
    }

    fun moveWindowFocus(window: Any, direction: VisualGridDirection): Boolean {
        val targets = focusWindows[window].orEmpty().filter { it.enabled() }
        val bounds = targets.mapIndexedNotNull { index, target -> target.bounds()?.copy(index = index) }
        val sourceIndex = targets.indexOfFirst { it.focused }
        if (sourceIndex < 0) {
            val entry = bounds.filter { it.hasUsableSize() }.minWithOrNull(compareBy<VisualFocusBounds> { it.top }.thenBy { it.left })
            return entry?.let { targets[it.index].requestFocus() } == true
        }
        val source = targets[sourceIndex]
        val targetIndex = visualFocusDirectionalTarget(bounds, sourceIndex, direction)
        val target = targetIndex?.let(targets::get)
        if (scrollBeforeLeavingRegion(source.scrollRegion(), target?.scrollRegion(), direction)) return true
        if (target == null) return true
        // A failed request must not fall through to a different spatial search.
        target.requestFocus()
        return true
    }

    fun scrollFocusedRegion(direction: VisualGridDirection): Boolean {
        val source = focusWindows.values.asSequence().flatten().firstOrNull { it.focused && it.enabled() }
        return scrollBeforeLeavingRegion(source?.scrollRegion(), null, direction)
    }

    fun handleFocusPolicy(enabled: Boolean, event: KeyEvent, policy: (KeyEvent) -> Boolean): Boolean {
        if (!enabled) return event.key.toVisualGridDirectionOrNull() != null
        if (event.type == KeyEventType.KeyDown && event.key.toVisualGridDirectionOrNull() != null) activeLayerHadPointerInput = false
        if (editorOwnsKey(event.key)) return false
        return policy(event)
    }

    fun editorOwnsKey(key: Key): Boolean = focusWindows.values.any { targets -> targets.any { it.ownsEditingKey(key) } }

    fun moveFocusedControl(direction: VisualGridDirection): Boolean {
        val scope = focusWindows.entries.firstOrNull { (_, targets) -> targets.any { it.focused && it.enabled() } }?.key
        return scope?.let { moveWindowFocus(it, direction) } == true
    }

    private data class InputContext(
        val activeLayerKey: AppScreenKey?,
        val homeSection: BrowseSection,
        val topAppModal: AppModalBackTarget?,
    )

    private data class ModalHandler(val registration: Any, val handle: (InputAction) -> Boolean)
    private val modalInputActionHandlers = mutableStateMapOf<Any, ModalHandler>()
    private var dpadFocusRecoveryHandler by mutableStateOf<(() -> Boolean)?>(null)
    private var dpadFocusRecoveryHandlerOwner by mutableStateOf<Any?>(null)
    var playerInputController by mutableStateOf<PlayerInputController?>(null)
        private set

    fun bindPlayerInput(adapter: PlayerInputController): () -> Unit {
        playerInputController = adapter
        return { if (playerInputController === adapter) playerInputController = null }
    }
    val homeBackToTopHandlers = mutableStateMapOf<BrowseSection, HomeBackToTopHandler>()
    var homeBrowseBackState by mutableStateOf(
        HomeBrowseBackState(initialHomeSection, settledAtStateSection = true),
    )
    var activeLayerFocusNonce by mutableLongStateOf(0L)
    var activeLayerHadPointerInput by mutableStateOf(false)
    var focusContextRevision: Long = 0L
        private set
    private var observedInputContext: InputContext? = null
    private val dialogWindows = mutableListOf<Any>()

    fun enterDialog(window: Any) {
        dialogWindows.add(window)
        invalidateFocus()
    }

    fun leaveDialog(window: Any) {
        val active = dialogWindows.lastOrNull() === window
        dialogWindows.remove(window)
        if (active) invalidateFocus()
    }

    fun ownsFocus(window: Any): Boolean = dialogWindows.isEmpty() || dialogWindows.last() === window

    private fun invalidateFocus() {
        focusContextRevision++
        cancel(UiControlOperation.NavigationLatest)
        cancel(UiControlOperation.RelocationLatest)
        cancel(UiControlOperation.ContentScrollLatest)
    }

    @Synchronized
    fun beginDirectionalInput() {
        activeLayerHadPointerInput = false
        focusContextRevision++
        val restore = UiControlOperation.RestoreFocus
        if (runningOperations[restore.channel]?.operation == restore) cancel(restore)
    }

    fun registerModalInputActionHandler(owner: Any, handler: ((InputAction) -> Boolean)?, registration: Any = owner) {
        if (handler != null) {
            modalInputActionHandlers[owner] = ModalHandler(registration, handler)
        } else if (modalInputActionHandlers[owner]?.registration === registration) {
            modalInputActionHandlers.remove(owner)
        }
    }

    fun activeModalInputActionHandler(
        activeLayerKey: AppScreenKey?,
        topAppModal: AppModalBackTarget?,
    ): ((InputAction) -> Boolean)? {
        val owner = when (topAppModal) {
            null -> activeLayerKey
            AppModalBackTarget.Profile -> AppModalInputOwner.ProfileDialog
            AppModalBackTarget.Settings -> AppModalInputOwner.SettingsDialog
            AppModalBackTarget.Login,
            AppModalBackTarget.LocalHistoryMerge,
            AppModalBackTarget.Update -> null
        }
        return owner?.let(modalInputActionHandlers::get)?.handle
    }

    fun registerDpadFocusRecoveryHandler(owner: Any, handler: (() -> Boolean)?) {
        if (handler != null) {
            dpadFocusRecoveryHandlerOwner = owner
            dpadFocusRecoveryHandler = handler
        } else if (dpadFocusRecoveryHandlerOwner == owner) {
            dpadFocusRecoveryHandler = null
            dpadFocusRecoveryHandlerOwner = null
        }
    }

    fun activeDpadFocusRecoveryHandler(activeLayerKey: AppScreenKey?): (() -> Boolean)? {
        return dpadFocusRecoveryHandler.takeIf {
            isAppInputHandlerOwnerActive(dpadFocusRecoveryHandlerOwner, activeLayerKey)
        }
    }

    fun synchronizeInputContext(
        activeLayerKey: AppScreenKey?,
        homeSection: BrowseSection,
        topAppModal: AppModalBackTarget?,
    ): Boolean {
        val next = InputContext(activeLayerKey, homeSection, topAppModal)
        val previous = observedInputContext
        observedInputContext = next
        val layerChanged = previous == null || previous.activeLayerKey != next.activeLayerKey
        if (layerChanged) {
            activateLayer(activeLayerKey, homeSection)
        } else {
            synchronizeSameLayerInputContext(requireNotNull(previous), next)
        }
        return layerChanged
    }

    private fun synchronizeSameLayerInputContext(previous: InputContext, next: InputContext) {
        if (previous.topAppModal != next.topAppModal) {
            focusContextRevision++
            cancelInteractive()
        }
        val homeSectionChanged = next.activeLayerKey == AppScreenKey.Home &&
            previous.homeSection != next.homeSection
        if (homeSectionChanged) invalidateFocus()
        val modalClosed = previous.topAppModal != null && next.topAppModal == null
        if (homeSectionChanged || modalClosed) activeLayerFocusNonce += 1L
    }

    private fun activateLayer(activeLayerKey: AppScreenKey?, homeSection: BrowseSection) {
        focusContextRevision++
        cancelAll()
        modalInputActionHandlers.keys
            .filterIsInstance<AppScreenKey>()
            .filter { owner -> owner != activeLayerKey }
            .toList()
            .forEach(modalInputActionHandlers::remove)
        if (!isAppInputHandlerOwnerActive(dpadFocusRecoveryHandlerOwner, activeLayerKey)) {
            dpadFocusRecoveryHandler = null
            dpadFocusRecoveryHandlerOwner = null
        }
        if (activeLayerKey != AppScreenKey.Player) {
            playerInputController = null
        }
        if (activeLayerKey != AppScreenKey.Home) {
            homeBackToTopHandlers.clear()
            homeBrowseBackState = HomeBrowseBackState(homeSection, settledAtStateSection = true)
        }
        activeLayerHadPointerInput = false
        activeLayerFocusNonce += 1L
    }

    fun launchRootUiTransition(scope: CoroutineScope, block: suspend () -> Unit) {
        launch(scope, this, UiControlOperation.NavigationLatest, block)
    }

    fun cancelRootUiTransition() = cancel(this, UiControlOperation.NavigationLatest)

    fun registerHomeBackToTopHandler(section: BrowseSection, handler: HomeBackToTopHandler?) {
        if (handler != null) {
            homeBackToTopHandlers[section] = handler
        } else {
            homeBackToTopHandlers.remove(section)
        }
    }

    private var inputBinding: AppNavigationBinding? = null

    fun bindInput(binding: AppNavigationBinding) { inputBinding = binding }

    fun handleInput(event: InputActionEvent): Boolean {
        val handled = inputBinding?.handleInput(event) == true
        if (event.action in DpadFocusActions) activeLayerHadPointerInput = false
        return handled
    }

    fun markPointerInputAndClearFocus() {
        recordPointerInput()
        inputBinding?.markPointerInputAndClearFocus()
    }

    fun recordPointerInput() {
        focusContextRevision++
        activeLayerHadPointerInput = true
        cancelInteractive()
    }

    fun openDownloadsSection() { inputBinding?.openDownloadsSection() }

    private data class RunningOperation(val owner: Any, val operation: UiControlOperation, val job: Job)

    private val runningOperations = mutableMapOf<UiControlOperation.Channel, RunningOperation>()
    private val channelLocks = UiControlOperation.Channel.entries.associateWith { Mutex() }

    @Synchronized
    fun isActive(operation: UiControlOperation): Boolean {
        return runningOperations[operation.channel]?.job?.isActive == true
    }

    @Synchronized
    fun launch(
        scope: CoroutineScope,
        owner: Any,
        operation: UiControlOperation,
        block: suspend () -> Unit,
    ): Boolean {
        val running = runningOperations[operation.channel]
        if (
            operation.mode == UiControlOperation.Mode.Serial &&
            running?.job?.isActive == true &&
            running.owner === owner
        ) {
            return false
        }
        running?.job?.cancel()

        lateinit var launched: Job
        launched = scope.launch(start = CoroutineStart.LAZY) {
            channelLocks.getValue(operation.channel).withLock { block() }
        }
        runningOperations[operation.channel] = RunningOperation(owner, operation, launched)
        launched.invokeOnCompletion {
            synchronized(this) {
                if (runningOperations[operation.channel]?.job === launched) {
                    runningOperations.remove(operation.channel)
                }
            }
        }
        launched.start()
        return true
    }

    @Synchronized
    fun cancel(owner: Any, operation: UiControlOperation) {
        val running = runningOperations[operation.channel] ?: return
        if (running.owner !== owner) return
        runningOperations.remove(operation.channel)
        running.job.cancel()
    }

    @Synchronized
    fun cancel(operation: UiControlOperation) {
        runningOperations.remove(operation.channel)?.job?.cancel()
    }

    @Synchronized
    fun cancelAll() {
        val jobs = runningOperations.values.map(RunningOperation::job)
        runningOperations.clear()
        jobs.forEach(Job::cancel)
    }

    @Synchronized
    fun cancelInteractive() {
        val jobs = UiControlOperation.Channel.entries
            .filter(UiControlOperation.Channel::interactive)
            .mapNotNull { channel -> runningOperations.remove(channel)?.job }
        jobs.forEach(Job::cancel)
    }
}

internal val LocalAppNavigationController = staticCompositionLocalOf<AppNavigationController> {
    error("AppNavigationController is not provided")
}

// Opening a modal changes input ownership, not the contents of every card behind it.
internal val LocalUiControlEffectsEnabled = compositionLocalOf { true }

@Composable
internal fun rememberModalInputRegistration(owner: Any): (((InputAction) -> Boolean)?) -> Unit {
    val controller = LocalAppNavigationController.current
    return remember(controller, owner) {
        val registration = Any()
        val update: (((InputAction) -> Boolean)?) -> Unit = { handler ->
            controller.registerModalInputActionHandler(owner, handler, registration)
        }
        update
    }
}

// A target is an adapter to a live Compose node; the application controller owns traversal.
internal class NavigationFocusTarget(
    val enabled: () -> Boolean,
    val bounds: () -> VisualFocusBounds?,
    val requestFocus: () -> Boolean,
    val editingText: () -> Boolean = { false },
    val textInput: Boolean = false,
    val scrollRegion: () -> NavigationScrollRegion? = { null },
) {
    var focused = false

    fun ownsEditingKey(key: Key): Boolean {
        if (!focused || !enabled()) return false
        return (key.isHorizontalNavigationKey() && editingText()) || (key == Key.Spacebar && textInput)
    }
}

private val LocalNavigationFocusScope = modifierLocalOf<Any?> { null }
private val LocalNavigationScrollRegion = modifierLocalOf<NavigationScrollRegion?> { null }

internal class NavigationScrollRegion(
    val canScroll: (VisualGridDirection) -> Boolean,
    val scroll: (VisualGridDirection) -> Unit,
) {
    var parent: NavigationScrollRegion? = null
}

// Drain the innermost scroll area before leaving it; a modal boundary resets the ancestry.
internal fun scrollBeforeLeavingRegion(
    source: NavigationScrollRegion?,
    target: NavigationScrollRegion?,
    direction: VisualGridDirection,
): Boolean {
    if (!direction.isVertical()) return false
    val targetAncestors = generateSequence(target) { it.parent }.toSet()
    val region = generateSequence(source) { it.parent }
        .takeWhile { it !in targetAncestors }
        .firstOrNull { it.canScroll(direction) } ?: return false
    region.scroll(direction)
    return true
}

internal fun Modifier.navigationVerticalScroll(state: ScrollState): Modifier =
    navigationScrollRegion(state).verticalScroll(state)

internal fun Modifier.navigationScrollRegion(state: ScrollableState): Modifier = composed {
    val controller = LocalAppNavigationController.current
    val scope = rememberCoroutineScope()
    val viewportHeight = remember { intArrayOf(0) }
    val region = remember(state, controller, scope) {
        NavigationScrollRegion(
            canScroll = { direction -> if (direction == VisualGridDirection.Up) state.canScrollBackward else state.canScrollForward },
            scroll = { direction ->
                controller.launch(scope, state, UiControlOperation.ContentScrollLatest) {
                    val distance = viewportHeight[0] * 0.6f * if (direction == VisualGridDirection.Up) -1f else 1f
                    state.animateScrollBy(distance, tween(120))
                }
            },
        )
    }
    DisposableEffect(controller, state) {
        onDispose { controller.cancel(state, UiControlOperation.ContentScrollLatest) }
    }
    modifierLocalConsumer { region.parent = LocalNavigationScrollRegion.current }
        .modifierLocalProvider(LocalNavigationScrollRegion) { region }
        .onGloballyPositioned { viewportHeight[0] = it.size.height }
}

internal fun Key.isHorizontalNavigationKey(): Boolean = this == Key.DirectionLeft || this == Key.DirectionRight

internal fun shouldEditTextWithArrows(fieldFocused: Boolean, keyboardVisible: Boolean): Boolean = fieldFocused && keyboardVisible

private class WindowFocusRegistration(
    private val controller: AppNavigationController,
    private val window: android.view.View,
    textInput: Boolean,
    enabled: () -> Boolean,
) {
    val requester = FocusRequester()
    var coordinates: LayoutCoordinates? = null
    var scrollRegion: NavigationScrollRegion? = null
    private var registered = false
    private var scope: Any = window
    val target = NavigationFocusTarget(
        enabled = { enabled() && window.hasWindowFocus() },
        bounds = {
            coordinates?.takeIf { it.isAttached }?.boundsInWindow(clipBounds = false)?.let {
                VisualFocusBounds(0, it.left, it.top, it.right, it.bottom)
            }
        },
        requestFocus = { requester.requestFocusSafely() },
        editingText = { textInput && keyboardVisible() },
        textInput = textInput,
        scrollRegion = { scrollRegion },
    )

    fun register() {
        registered = true
        controller.registerFocusTarget(scope, target)
    }

    fun unregister() {
        registered = false
        controller.unregisterFocusTarget(scope, target)
    }

    fun moveTo(next: Any) {
        if (scope === next) return
        if (registered) controller.unregisterFocusTarget(scope, target)
        scope = next
        if (registered) controller.registerFocusTarget(next, target)
    }

    private fun keyboardVisible(): Boolean =
        androidx.core.view.ViewCompat.getRootWindowInsets(window)
            ?.isVisible(androidx.core.view.WindowInsetsCompat.Type.ime()) == true

    fun handleTextDirection(event: KeyEvent, onHorizontalExit: (() -> Boolean)?): Boolean {
        if (!target.textInput || !target.focused || event.type != KeyEventType.KeyDown) return false
        if (!event.key.isHorizontalNavigationKey() || shouldEditTextWithArrows(target.focused, keyboardVisible())) return false
        if (onHorizontalExit?.invoke() == true) return true
        controller.moveWindowFocus(scope, requireNotNull(event.key.toVisualGridDirectionOrNull()))
        return true
    }
}

internal fun Modifier.navigationFocusTarget(
    enabled: Boolean = true,
    textInput: Boolean = false,
    onHorizontalExit: (() -> Boolean)? = null,
): Modifier = composed {
    val controller = LocalAppNavigationController.current
    val window = LocalView.current
    val active by rememberUpdatedState(enabled && LocalUiControlEffectsEnabled.current)
    val registration = remember(controller, window, textInput) {
        WindowFocusRegistration(controller, window, textInput) { active }
    }
    DisposableEffect(registration) {
        registration.register()
        onDispose { registration.unregister() }
    }
    Modifier
        .modifierLocalConsumer {
            registration.scrollRegion = LocalNavigationScrollRegion.current
            registration.moveTo(LocalNavigationFocusScope.current ?: window)
        }
        .onPreviewKeyEvent { registration.handleTextDirection(it, onHorizontalExit) }
        .focusRequester(registration.requester)
        .onGloballyPositioned { registration.coordinates = it }
        .onFocusChanged { registration.target.focused = it.isFocused }
}

internal fun Modifier.navigationKeyPolicy(
    policy: (KeyEvent) -> Boolean,
): Modifier = composed {
    val controller = LocalAppNavigationController.current
    val enabled = LocalUiControlEffectsEnabled.current
    onPreviewKeyEvent { event -> controller.handleFocusPolicy(enabled, event, policy) }
}

internal fun Modifier.navigationFocusBoundary(enabled: Boolean = true): Modifier = composed {
    val controller = LocalAppNavigationController.current
    val window = LocalView.current
    val scope = remember(window) { Any() }
    val inputMode = LocalInputModeManager.current
    modifierLocalProvider(LocalNavigationFocusScope) { scope }
        .modifierLocalProvider(LocalNavigationScrollRegion) { null }
        .onPreviewKeyEvent { event ->
            if (enabled && event.type == KeyEventType.KeyDown && event.key.toVisualGridDirectionOrNull() != null &&
                controller.ownsFocus(window) && !controller.editorOwnsKey(event.key)
            ) controller.beginDirectionalInput()
            false
        }.onKeyEvent { event ->
            val direction = event.key.toVisualGridDirectionOrNull()
            if (direction == null || event.type != KeyEventType.KeyDown) return@onKeyEvent false
            if (enabled && controller.ownsFocus(window) && !controller.editorOwnsKey(event.key)) {
                inputMode.requestInputMode(InputMode.Keyboard)
                controller.moveWindowFocus(scope, direction)
            }
            true
        }
}

// Selection dialogs declare their entry; retries and cancellation belong to the controller.
internal fun Modifier.navigationEntryFocus(preferred: Boolean, key: Any? = Unit): Modifier = composed {
    val requester = remember { FocusRequester() }
    val inputMode = LocalInputModeManager.current
    UiControlEffect(
        preferred, key, operation = UiControlOperation.RestoreFocus,
        enabled = preferred && inputMode.inputMode != InputMode.Touch,
    ) {
        repeat(8) {
            withFrameNanos { }
            if (inputMode.inputMode == InputMode.Touch || requester.requestFocusSafely()) return@UiControlEffect
        }
    }
    focusRequester(requester)
}

internal fun shouldRunUiControlEffect(
    layerEnabled: Boolean,
    effectEnabled: Boolean,
): Boolean = layerEnabled && effectEnabled

@Composable
internal fun UiControlEffect(
    vararg keys: Any?,
    operation: UiControlOperation = UiControlOperation.NavigationLatest,
    enabled: Boolean = true,
    block: suspend () -> Unit,
) {
    val uiControls = LocalAppNavigationController.current
    val layerEnabled = LocalUiControlEffectsEnabled.current
    val shouldRun = shouldRunUiControlEffect(layerEnabled, enabled)
    val window = LocalView.current
    val scope = rememberCoroutineScope()
    val owner = remember { Any() }
    val currentBlock by rememberUpdatedState(block)

    LaunchedEffect(uiControls, operation, shouldRun, *keys) {
        if (shouldRun && (operation.channel != UiControlOperation.Channel.Navigation || uiControls.ownsFocus(window))) {
            uiControls.launch(scope, owner, operation) { currentBlock() }
        } else {
            uiControls.cancel(owner, operation)
        }
    }
    DisposableEffect(uiControls, owner, operation) {
        onDispose { uiControls.cancel(owner, operation) }
    }
}

// VisualFocusModifiers
internal fun Modifier.visualFocusGridItem(
    state: VisualFocusGridState,
    index: Int,
    horizontal: Boolean = true,
    vertical: Boolean = false,
    leftExit: FocusRequester? = null,
    rightExit: FocusRequester? = null,
    upExit: FocusRequester? = null,
    downExit: FocusRequester? = null,
    blockKey: Any? = null,
    blockEntryIndex: Int = index,
    consumeDisabledAxis: Boolean = false,
    blockedDirections: Set<VisualGridDirection> = emptySet(),
    focusKey: Any? = null,
): Modifier {
    val configuration = VisualFocusItemConfiguration(
        navigation = VisualFocusNavigationPolicy(
            horizontal = horizontal,
            vertical = vertical,
            blockedDirections = blockedDirections.toSet(),
            consumeDisabledAxis = consumeDisabledAxis,
        ),
        leftExit = leftExit,
        rightExit = rightExit,
        upExit = upExit,
        downExit = downExit,
        blockKey = blockKey,
        blockEntryIndex = blockEntryIndex,
        focusKey = focusKey,
    )
    return then(Modifier.visualFocusGridItemModifier(state, index, configuration))
}

internal fun Modifier.visualFocusGridItemIfPresent(
    state: VisualFocusGridState?,
    index: Int,
    blockKey: Any? = null,
    blockEntryIndex: Int = index,
    blockedDirections: Set<VisualGridDirection> = emptySet(),
): Modifier {
    if (state == null) return this
    return visualFocusGridItem(
        state = state,
        index = index,
        horizontal = true,
        vertical = true,
        blockKey = blockKey,
        blockEntryIndex = blockEntryIndex,
        blockedDirections = blockedDirections,
    )
}

private fun Modifier.visualFocusGridItemModifier(
    state: VisualFocusGridState,
    index: Int,
    configuration: VisualFocusItemConfiguration,
): Modifier {
    return composed {
        val requester = state.requester(index) ?: return@composed Modifier
        DisposableEffect(state, index) {
            onDispose { state.clearBounds(index) }
        }
        Modifier
            .focusRequester(requester)
            .onFocusChanged { focusState ->
                state.updateFocusedIndex(
                    index = index,
                    focused = focusState.isFocused || focusState.hasFocus,
                )
            }
            .onGloballyPositioned { coordinates ->
                val rect = coordinates.boundsInWindow(clipBounds = false)
                state.updateBounds(
                    index = index,
                    bounds = configuration.toBounds(index, rect),
                    coordinates = coordinates,
                )
            }
            .navigationKeyPolicy { event ->
                if (event.type != KeyEventType.KeyDown) {
                    return@navigationKeyPolicy false
                }
                handleManagedDpadNavigationKey(
                    key = event.key,
                    ownsDirection = configuration.navigation::owns,
                ) { direction ->
                    if (configuration.navigation.canNavigate(direction)) {
                        state.requestFocusTarget(
                            index = index,
                            direction = direction,
                            exit = configuration.exit(direction),
                        )
                    }
                }
            }
    }
}

internal fun virtualBlockEntryToMaterialize(
    source: VisualFocusBounds?,
    target: VisualFocusBounds?,
    direction: VisualGridDirection,
    materializedEntryIndex: Int?,
    entryHasBounds: Boolean,
): Int? {
    if (!direction.isVertical()) return null
    val targetBlockKey = target?.blockKey ?: return null
    if (source?.blockKey == targetBlockKey) return null
    val entryIndex = materializedEntryIndex ?: return null
    return entryIndex.takeIf { it != target.index && !entryHasBounds }
}

internal fun Modifier.focusEntryGroup(entry: FocusRequester?): Modifier {
    if (entry == null) return focusGroup()
    return focusProperties {
        onEnter = { entry.requestFocusSafely() }
    }.focusGroup()
}

internal data class VisualFocusNavigationPolicy(
    val horizontal: Boolean,
    val vertical: Boolean,
    val blockedDirections: Set<VisualGridDirection> = emptySet(),
    val consumeDisabledAxis: Boolean = false,
) {
    fun canNavigate(direction: VisualGridDirection): Boolean {
        if (direction in blockedDirections) return false
        return when (direction) {
            VisualGridDirection.Left,
            VisualGridDirection.Right -> horizontal
            VisualGridDirection.Up,
            VisualGridDirection.Down -> vertical
        }
    }

    fun owns(direction: VisualGridDirection): Boolean {
        return direction in blockedDirections || canNavigate(direction) || consumeDisabledAxis
    }
}

private data class VisualFocusItemConfiguration(
    val navigation: VisualFocusNavigationPolicy,
    val leftExit: FocusRequester?,
    val rightExit: FocusRequester?,
    val upExit: FocusRequester?,
    val downExit: FocusRequester?,
    val blockKey: Any?,
    val blockEntryIndex: Int,
    val focusKey: Any?,
) {
    fun exit(direction: VisualGridDirection): FocusRequester? {
        return when (direction) {
            VisualGridDirection.Left -> leftExit
            VisualGridDirection.Right -> rightExit
            VisualGridDirection.Up -> upExit
            VisualGridDirection.Down -> downExit
        }
    }

    fun toBounds(index: Int, rect: Rect): VisualFocusBounds {
        return VisualFocusBounds(
            index = index,
            left = rect.left,
            top = rect.top,
            right = rect.right,
            bottom = rect.bottom,
            blockKey = blockKey,
            blockEntryIndex = blockEntryIndex,
            horizontal = navigation.horizontal,
            vertical = navigation.vertical,
            consumeDisabledAxis = navigation.consumeDisabledAxis,
            focusKey = focusKey ?: blockKey?.let {
                VisualFocusRestoreKey(it, blockEntryIndex)
            },
        )
    }
}

private data class VisualFocusRestoreKey(
    val blockKey: Any,
    val blockEntryIndex: Int,
)

// VisualFocusRetentionState
internal class VisualFocusRetentionState(private val size: Int) {
    private val focusedIndexState = mutableIntStateOf(-1)
    private val lastFocusedIndexState = mutableIntStateOf(-1)
    private val lastFocusedKeyState = mutableStateOf<Any?>(null)

    val focusedIndex: Int? get() = focusedIndexState.intValue.takeIf(::contains)
    val lastFocusedIndex: Int? get() = lastFocusedIndexState.intValue.takeIf(::contains)
    val lastFocusedKey: Any? get() = lastFocusedKeyState.value

    fun focus(index: Int, focusKey: Any?) {
        focusedIndexState.intValue = index
        lastFocusedIndexState.intValue = index
        lastFocusedKeyState.value = focusKey
    }

    fun clearFocusedIndex(index: Int) {
        if (focusedIndexState.intValue == index) {
            focusedIndexState.intValue = -1
        }
    }

    fun updateLastFocusedKey(focusKey: Any) {
        lastFocusedKeyState.value = focusKey
    }

    private fun contains(index: Int): Boolean = index in 0 until size
}

// VisualFocusTargetRegistry
internal class VisualFocusTargetRegistry(
    size: Int,
) {
    private val targets = List(size) { VisualFocusTargetSlot() }
    private val blockEntryMaterializers = mutableMapOf<Any, VisualFocusBlockEntryMaterializer>()
    private var nextMaterializerRegistrationId = 0L

    val size: Int get() = targets.size

    fun contains(index: Int): Boolean = index in targets.indices

    fun requester(index: Int): FocusRequester? = targets.getOrNull(index)?.requester

    fun bounds(index: Int): VisualFocusBounds? = targets.getOrNull(index)?.bounds

    fun coordinates(index: Int): LayoutCoordinates? = targets.getOrNull(index)?.coordinates

    fun hasBounds(index: Int): Boolean = bounds(index) != null

    fun updateBounds(
        index: Int,
        bounds: VisualFocusBounds,
        coordinates: LayoutCoordinates,
    ): Any? {
        val target = targets.getOrNull(index) ?: return null
        target.coordinates = coordinates
        if (target.bounds == bounds) return null
        target.bounds = bounds
        return bounds.focusKey
    }

    fun clearBounds(index: Int) {
        targets.getOrNull(index)?.clearLayout()
    }

    fun registerBlockEntryMaterializer(
        blockKey: Any,
        entryIndex: Int,
        materialize: () -> Unit,
    ): Long {
        val registrationId = ++nextMaterializerRegistrationId
        blockEntryMaterializers[blockKey] = VisualFocusBlockEntryMaterializer(
            registrationId = registrationId,
            entryIndex = entryIndex,
            materialize = materialize,
        )
        return registrationId
    }

    fun unregisterBlockEntryMaterializer(blockKey: Any, registrationId: Long): Boolean {
        val registered = blockEntryMaterializers[blockKey]
        if (registered?.registrationId != registrationId) return false
        blockEntryMaterializers.remove(blockKey)
        return true
    }

    fun materializeBlockEntry(blockKey: Any, entryIndex: Int): Boolean {
        val materializer = blockEntryMaterializers[blockKey] ?: return false
        if (materializer.entryIndex != entryIndex) return false
        materializer.materialize()
        return true
    }

    fun focusTarget(
        index: Int,
        direction: VisualGridDirection,
        exit: FocusRequester?,
    ): FocusRequester? {
        val target = focusTargetIndex(index, direction)
        return when {
            target != null -> requester(target)
            exit != null -> exit
            else -> null
        }
    }

    fun requestFocusTarget(
        index: Int,
        direction: VisualGridDirection,
        exit: FocusRequester?,
    ): VisualFocusRequestResult {
        val target = focusTargetIndex(index, direction)
        return when {
            target != null -> requestResolvedTarget(index, target, direction)
            exit != null -> if (exit.requestFocusSafely()) VisualFocusRequestResult.Focused else VisualFocusRequestResult.Failed
            contains(index) -> VisualFocusRequestResult.Consumed
            else -> VisualFocusRequestResult.Failed
        }
    }

    private fun requestResolvedTarget(
        sourceIndex: Int,
        targetIndex: Int,
        direction: VisualGridDirection,
    ): VisualFocusRequestResult {
        val source = bounds(sourceIndex)
        val target = bounds(targetIndex)
        val materializer = target?.blockKey?.let(blockEntryMaterializers::get)
        val materializedEntryIndex = virtualBlockEntryToMaterialize(
            source = source,
            target = target,
            direction = direction,
            materializedEntryIndex = materializer?.entryIndex,
            entryHasBounds = materializer?.let { entry -> hasBounds(entry.entryIndex) } == true,
        )
        if (materializer != null && materializedEntryIndex != null) {
            materializer.materialize()
            return VisualFocusRequestResult.Materializing(materializedEntryIndex)
        }
        return if (requester(targetIndex)?.requestFocusSafely() == true) {
            VisualFocusRequestResult.Focused
        } else {
            VisualFocusRequestResult.Failed
        }
    }

    fun requestFirstAvailableFocus(): Boolean {
        return availableFocusIndexes().any { index ->
            requester(index)?.requestFocusSafely() == true
        }
    }

    fun requestFocusByKey(focusKey: Any?): Boolean? {
        if (focusKey == null) return null
        val target = currentBounds().firstOrNull { bounds -> bounds.focusKey == focusKey }
            ?: return false
        return requestFocusAt(target.index)
    }

    fun requestFocusAt(index: Int): Boolean {
        if (!contains(index) || !hasBounds(index)) return false
        return requester(index)?.requestFocusSafely() == true
    }

    private fun availableFocusIndexes(): List<Int> {
        return currentBounds()
            .sortedWith(compareBy<VisualFocusBounds> { it.top }.thenBy { it.left })
            .map { it.index }
    }

    private fun focusTargetIndex(index: Int, direction: VisualGridDirection): Int? {
        return visualFocusDirectionalTarget(
            bounds = currentBounds(),
            sourceIndex = index,
            direction = direction,
        )
    }

    private fun currentBounds(): Collection<VisualFocusBounds> {
        return targets.mapIndexedNotNull { index, target ->
            val bounds = target.bounds ?: return@mapIndexedNotNull null
            currentBounds(target, bounds)?.copy(index = index)?.takeIf { it.hasUsableSize() }
        }
    }

    private fun currentBounds(target: VisualFocusTargetSlot, bounds: VisualFocusBounds): VisualFocusBounds? {
        val itemCoordinates = target.coordinates?.takeIf { it.isAttached } ?: return null
        return runCatching {
            val rect = itemCoordinates.boundsInWindow(clipBounds = false)
            bounds.copy(
                left = rect.left,
                top = rect.top,
                right = rect.right,
                bottom = rect.bottom,
            )
        }.getOrNull()
    }

}

internal sealed interface VisualFocusRequestResult {
    data object Focused : VisualFocusRequestResult
    data object Consumed : VisualFocusRequestResult
    data object Failed : VisualFocusRequestResult
    data class Materializing(val targetIndex: Int) : VisualFocusRequestResult
}

private data class VisualFocusBlockEntryMaterializer(
    val registrationId: Long,
    val entryIndex: Int,
    val materialize: () -> Unit,
)

private fun VisualGridDirection.isVertical(): Boolean {
    return this == VisualGridDirection.Up || this == VisualGridDirection.Down
}

private class VisualFocusTargetSlot(
    val requester: FocusRequester = FocusRequester(),
    var bounds: VisualFocusBounds? = null,
    var coordinates: LayoutCoordinates? = null,
) {
    fun clearLayout() {
        bounds = null
        coordinates = null
    }
}

// VisualFocusBounds
internal data class VisualFocusBounds(
    val index: Int,
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
    val blockKey: Any? = null,
    val blockEntryIndex: Int = index,
    val horizontal: Boolean = true,
    val vertical: Boolean = true,
    val consumeDisabledAxis: Boolean = false,
    val focusKey: Any? = null,
) {
    val centerX: Float get() = (left + right) / 2f
    val centerY: Float get() = (top + bottom) / 2f
    val width: Float get() = right - left
    val height: Float get() = bottom - top
}

internal fun visualFocusDirectionalTarget(
    bounds: Collection<VisualFocusBounds>,
    sourceIndex: Int,
    direction: VisualGridDirection,
): Int? {
    val usableBounds = bounds.filter { it.hasUsableSize() }
    val source = usableBounds.firstOrNull { it.index == sourceIndex } ?: return null
    val candidates = visualFocusCandidates(
        bounds = usableBounds,
        source = source,
        direction = direction,
    )
    val target = candidates.minWithOrNull(
        visualFocusComparator(
            bounds = usableBounds,
            source = source,
            direction = direction,
        ),
    ) ?: return null
    return usableBounds.entryIndexForTargetBlock(source, target, direction) ?: target.index
}

// VisualFocusGeometry
internal fun VisualFocusBounds.hasUsableSize(): Boolean {
    return left.isFinite() &&
        top.isFinite() &&
        right.isFinite() &&
        bottom.isFinite() &&
        width > 0f &&
        height > 0f
}

internal fun VisualFocusBounds.canNavigate(direction: VisualGridDirection): Boolean {
    return when (direction) {
        VisualGridDirection.Left,
        VisualGridDirection.Right -> horizontal
        VisualGridDirection.Up,
        VisualGridDirection.Down -> vertical
    }
}

private fun VisualFocusBounds.isDirectionallyReachableFrom(
    source: VisualFocusBounds,
    direction: VisualGridDirection,
): Boolean {
    return when (direction) {
        VisualGridDirection.Left -> right <= source.left
        VisualGridDirection.Right -> left >= source.right
        VisualGridDirection.Up -> if (encloses(source)) centerY < source.centerY else top < source.top
        VisualGridDirection.Down -> if (encloses(source)) centerY > source.centerY else bottom > source.bottom
    }
}

private fun VisualFocusBounds.perpendicularOverlapWith(
    source: VisualFocusBounds,
    direction: VisualGridDirection,
): Float {
    return when (direction) {
        VisualGridDirection.Left,
        VisualGridDirection.Right -> overlap(top, bottom, source.top, source.bottom)
        VisualGridDirection.Up,
        VisualGridDirection.Down -> overlap(left, right, source.left, source.right)
    }
}

private fun VisualFocusBounds.majorDistanceFrom(
    source: VisualFocusBounds,
    direction: VisualGridDirection,
): Float {
    return when (direction) {
        VisualGridDirection.Left -> distanceAlongPositiveAxis(-right, -left, -source.left)
        VisualGridDirection.Right -> distanceAlongPositiveAxis(left, right, source.right)
        VisualGridDirection.Up -> distanceAlongPositiveAxis(-bottom, -top, -source.top)
        VisualGridDirection.Down -> distanceAlongPositiveAxis(top, bottom, source.bottom)
    }
}

private fun distanceAlongPositiveAxis(
    nearEdge: Float,
    farEdge: Float,
    sourceEdge: Float,
): Float = if (nearEdge >= sourceEdge) nearEdge - sourceEdge else farEdge - sourceEdge

private fun VisualFocusBounds.perpendicularCenterDistanceFrom(
    source: VisualFocusBounds,
    direction: VisualGridDirection,
): Float {
    return when (direction) {
        VisualGridDirection.Left,
        VisualGridDirection.Right -> abs(centerY - source.centerY)
        VisualGridDirection.Up,
        VisualGridDirection.Down -> abs(centerX - source.centerX)
    }
}

private fun VisualFocusBounds.perpendicularGapFrom(
    source: VisualFocusBounds,
    direction: VisualGridDirection,
): Float {
    return when (direction) {
        VisualGridDirection.Left,
        VisualGridDirection.Right -> gap(top, bottom, source.top, source.bottom)
        VisualGridDirection.Up,
        VisualGridDirection.Down -> gap(left, right, source.left, source.right)
    }
}

internal fun visualFocusCandidates(
    bounds: Collection<VisualFocusBounds>,
    source: VisualFocusBounds,
    direction: VisualGridDirection,
): List<VisualFocusBounds> {
    // A card can contain a separate action in its top corner. Visit that action
    // vertically before leaving the card, even though its rectangle is enclosed.
    if (direction.isVertical()) {
        val nested = bounds.filter { candidate ->
            candidate.index != source.index && source.encloses(candidate) &&
                if (direction == VisualGridDirection.Up) candidate.centerY < source.centerY else candidate.centerY > source.centerY
        }
        if (nested.isNotEmpty()) return nested.nearestVerticalLayer(source, direction)
    }
    val directionalCandidates = bounds
        .asSequence()
        .filter { it.index != source.index }
        .filter { candidate -> candidate.isDirectionallyReachableFrom(source, direction) }
        .toList()
    if (direction.isVertical()) {
        // Padding below a nested button can make the neighbouring card look like the next row.
        val card = bounds.asSequence().filter { it.encloses(source) }.minByOrNull { it.width * it.height }
        val candidates = if (card == null) directionalCandidates else directionalCandidates.filter {
            it.index == card.index || card.encloses(it) || !it.isSameVerticalLayerAs(card)
        }
        return candidates.nearestVerticalLayer(source, direction)
    }
    val overlappingCandidates = directionalCandidates
        .filter { candidate -> candidate.perpendicularOverlapWith(source, direction) > 0f }
    return overlappingCandidates
        .nearestHorizontalLayer(source, direction)
}

private fun VisualFocusBounds.encloses(other: VisualFocusBounds): Boolean =
    left <= other.left && top <= other.top && right >= other.right && bottom >= other.bottom &&
        (width > other.width || height > other.height)

private fun List<VisualFocusBounds>.nearestVerticalLayer(
    source: VisualFocusBounds,
    direction: VisualGridDirection,
): List<VisualFocusBounds> {
    val usesStructuredBlocks = source.blockKey != null || any { candidate -> candidate.blockKey != null }
    val seed = if (usesStructuredBlocks) {
        minWithOrNull(
            compareBy<VisualFocusBounds>(
                { it.majorDistanceFrom(source, direction) + it.perpendicularGapFrom(source, direction) },
                { it.majorDistanceFrom(source, direction) },
                { it.perpendicularCenterDistanceFrom(source, direction) },
                { it.index },
            ),
        )
    } else {
        minWithOrNull(
            compareBy<VisualFocusBounds>(
                { it.majorDistanceFrom(source, direction) },
                { it.perpendicularGapFrom(source, direction) },
                { it.perpendicularCenterDistanceFrom(source, direction) },
                { it.index },
            ),
        )
    }
        ?: return emptyList()
    return filter { candidate -> candidate.isSameVerticalLayerAs(seed) }
}

private fun VisualFocusBounds.isSameVerticalLayerAs(other: VisualFocusBounds): Boolean {
    if (overlap(top, bottom, other.top, other.bottom) > 0f) return true
    val layerTolerance = max(height, other.height) * 0.35f
    return abs(centerY - other.centerY) <= layerTolerance
}

private fun List<VisualFocusBounds>.nearestHorizontalLayer(
    source: VisualFocusBounds,
    direction: VisualGridDirection,
): List<VisualFocusBounds> {
    val seed = minWithOrNull(
        compareBy<VisualFocusBounds>(
            { it.perpendicularGapFrom(source, direction) },
            { it.perpendicularCenterDistanceFrom(source, direction) },
            { it.majorDistanceFrom(source, direction) },
            { it.index },
        ),
    ) ?: return emptyList()
    return filter { candidate -> candidate.isSameHorizontalLayerAs(seed) }
}

private fun VisualFocusBounds.isSameHorizontalLayerAs(other: VisualFocusBounds): Boolean {
    if (overlap(top, bottom, other.top, other.bottom) > 0f) return true
    val layerTolerance = max(height, other.height) * 0.35f
    return abs(centerY - other.centerY) <= layerTolerance
}

internal fun visualFocusComparator(
    bounds: Collection<VisualFocusBounds>,
    source: VisualFocusBounds,
    direction: VisualGridDirection,
): Comparator<VisualFocusBounds> {
    val usesStructuredBlocks = source.blockKey != null || bounds.any { candidate -> candidate.blockKey != null }
    if (
        usesStructuredBlocks &&
        (direction == VisualGridDirection.Up || direction == VisualGridDirection.Down)
    ) {
        return compareBy<VisualFocusBounds>(
            { it.majorDistanceFrom(source, direction) + it.perpendicularGapFrom(source, direction) },
            { it.majorDistanceFrom(source, direction) },
            { candidate ->
                if (candidate.isReciprocalVisualTargetOf(source, bounds, direction)) 0 else 1
            },
            { it.perpendicularCenterDistanceFrom(source, direction) },
            { it.index },
        )
    }
    return compareBy<VisualFocusBounds>(
        { it.majorDistanceFrom(source, direction) },
        { it.perpendicularGapFrom(source, direction) },
        { candidate ->
            if (candidate.isReciprocalVisualTargetOf(source, bounds, direction)) 0 else 1
        },
        { it.perpendicularCenterDistanceFrom(source, direction) },
        { it.index },
    )
}

private fun VisualFocusBounds.isReciprocalVisualTargetOf(
    source: VisualFocusBounds,
    bounds: Collection<VisualFocusBounds>,
    direction: VisualGridDirection,
): Boolean {
    val reverseDirection = direction.opposite()
    val reverseCandidates = visualFocusCandidates(
        bounds = bounds,
        source = this,
        direction = reverseDirection,
    )
    val reverseTarget = reverseCandidates.minWithOrNull(
        compareBy<VisualFocusBounds>(
            { it.majorDistanceFrom(this, reverseDirection) },
            { it.perpendicularGapFrom(this, reverseDirection) },
            { it.perpendicularCenterDistanceFrom(this, reverseDirection) },
            { it.index },
        ),
    )
    return reverseTarget?.index == source.index
}

internal fun Collection<VisualFocusBounds>.entryIndexForTargetBlock(
    source: VisualFocusBounds,
    target: VisualFocusBounds,
    direction: VisualGridDirection,
): Int? {
    if (direction == VisualGridDirection.Left || direction == VisualGridDirection.Right) return null
    val targetBlockKey = target.blockKey ?: return null
    if (source.blockKey == targetBlockKey) return null
    val entryIndex = target.blockEntryIndex
    firstOrNull { candidate ->
        candidate.index == entryIndex && candidate.blockKey == targetBlockKey
    }?.let { return it.index }
    return filter { candidate -> candidate.blockKey == targetBlockKey }
        .minWithOrNull(
            compareBy<VisualFocusBounds>(
                { it.blockEntryIndex },
                { it.top },
                { it.left },
                { it.index },
            ),
        )
        ?.index
}

private fun VisualGridDirection.opposite(): VisualGridDirection = when (this) {
    VisualGridDirection.Left -> VisualGridDirection.Right
    VisualGridDirection.Right -> VisualGridDirection.Left
    VisualGridDirection.Up -> VisualGridDirection.Down
    VisualGridDirection.Down -> VisualGridDirection.Up
}

private fun overlap(
    firstStart: Float,
    firstEnd: Float,
    secondStart: Float,
    secondEnd: Float,
): Float {
    return min(firstEnd, secondEnd) - max(firstStart, secondStart)
}

private fun gap(
    firstStart: Float,
    firstEnd: Float,
    secondStart: Float,
    secondEnd: Float,
): Float {
    return when {
        firstEnd < secondStart -> secondStart - firstEnd
        secondEnd < firstStart -> firstStart - secondEnd
        else -> 0f
    }
}

// VisualFocusGridCoordinator
internal class VisualFocusGridState internal constructor(
    size: Int,
    private val currentFocusContextRevision: () -> Long = { 0L },
    private val onNavigationEdge: (VisualGridDirection) -> Unit = {},
) {
    private val targets = VisualFocusTargetRegistry(size)
    private val retention = VisualFocusRetentionState(size)

    val size: Int get() = targets.size
    val focusedIndex: Int? get() = retention.focusedIndex
    val focusedCoordinates: LayoutCoordinates? get() = focusedIndex?.let(targets::coordinates)
    val lastFocusedIndex: Int? get() = retention.lastFocusedIndex
    val lastFocusedKey: Any? get() = retention.lastFocusedKey

    fun requester(index: Int): FocusRequester? = targets.requester(index)

    fun updateBounds(index: Int, bounds: VisualFocusBounds, coordinates: LayoutCoordinates) {
        val updatedFocusKey = targets.updateBounds(index, bounds, coordinates)
        if (retention.focusedIndex == index && updatedFocusKey != null) {
            retention.updateLastFocusedKey(updatedFocusKey)
        }
    }

    fun clearBounds(index: Int) {
        targets.clearBounds(index)
        retention.clearFocusedIndex(index)
    }

    fun updateFocusedIndex(index: Int, focused: Boolean) {
        if (!targets.contains(index)) return
        if (focused) {
            if (pendingMaterializedFocusIndex != index) pendingMaterializedFocusIndex = null
            retention.focus(index, targets.bounds(index)?.focusKey)
        } else {
            retention.clearFocusedIndex(index)
        }
    }

    fun focusTarget(
        index: Int,
        direction: VisualGridDirection,
        exit: FocusRequester?,
    ): FocusRequester? = targets.focusTarget(index, direction, exit)

    fun requestFocusTarget(
        index: Int,
        direction: VisualGridDirection,
        exit: FocusRequester?,
    ): Boolean {
        return when (val result = targets.requestFocusTarget(index, direction, exit)) {
            VisualFocusRequestResult.Consumed -> {
                pendingMaterializedFocusIndex = null
                onNavigationEdge(direction)
                true
            }
            VisualFocusRequestResult.Focused -> {
                pendingMaterializedFocusIndex = null
                true
            }
            VisualFocusRequestResult.Failed -> {
                pendingMaterializedFocusIndex = null
                false
            }
            is VisualFocusRequestResult.Materializing -> {
                pendingMaterializedFocusIndex = result.targetIndex
                true
            }
        }
    }

    fun registerVirtualBlockEntry(
        blockKey: Any,
        entryIndex: Int,
        materialize: () -> Unit,
    ): Long = targets.registerBlockEntryMaterializer(blockKey, entryIndex, materialize)

    fun unregisterVirtualBlockEntry(blockKey: Any, entryIndex: Int, registrationId: Long) {
        val removed = targets.unregisterBlockEntryMaterializer(blockKey, registrationId)
        if (removed && pendingMaterializedFocusIndex == entryIndex) pendingMaterializedFocusIndex = null
    }

    fun requestVirtualBlockEntry(blockKey: Any, entryIndex: Int): Boolean {
        if (requestFocusAt(entryIndex)) {
            pendingMaterializedFocusIndex = null
            return true
        }
        return if (targets.materializeBlockEntry(blockKey, entryIndex)) {
            pendingMaterializedFocusIndex = entryIndex
            true
        } else {
            pendingMaterializedFocusIndex = null
            false
        }
    }

    fun completePendingMaterializedFocus(): Boolean {
        val index = pendingMaterializedFocusIndex ?: return false
        if (pendingFocusContextRevision != currentFocusContextRevision()) {
            pendingMaterializedFocusIndex = null
            return false
        }
        if (!targets.hasBounds(index)) return false
        if (!targets.requestFocusAt(index)) return false
        pendingMaterializedFocusIndex = null
        return true
    }

    fun requestFirstAvailableFocus(): Boolean = targets.requestFirstAvailableFocus()

    fun requestRetainedOrFirstAvailableFocus(): Boolean {
        if (requestLastFocusedFocus()) return true
        val retainedIndex = focusedIndex?.takeIf(targets::hasBounds)
        if (retainedIndex != null && requestFocusAt(retainedIndex)) return true
        return requestFirstAvailableFocus()
    }

    fun requestLastFocusedFocus(): Boolean {
        requestFocusByKey(lastFocusedKey)?.let { restored ->
            if (restored) return true
        }
        val index = lastFocusedIndex?.takeIf(targets::hasBounds)
            ?: return false
        return requestFocusAt(index)
    }

    fun requestFocusByKey(focusKey: Any?): Boolean? = targets.requestFocusByKey(focusKey)

    fun requestFocusAt(index: Int): Boolean = targets.requestFocusAt(index)

    private var pendingFocusContextRevision = 0L
    private var pendingMaterializedFocusIndex: Int? = null
        set(value) {
            field = value
            if (value != null) pendingFocusContextRevision = currentFocusContextRevision()
        }
}

// VisualFocusGridRemember
@Composable
internal fun rememberVisualFocusGridState(
    size: Int,
    key: Any? = Unit,
): VisualFocusGridState {
    val controller = LocalAppNavigationController.current
    return remember(size, key, controller) {
        VisualFocusGridState(
            size = size.coerceAtLeast(0),
            currentFocusContextRevision = { controller.focusContextRevision },
            onNavigationEdge = { controller.scrollFocusedRegion(it) },
        )
    }
}

// VisualGridDirection
internal enum class VisualGridDirection {
    Left,
    Right,
    Up,
    Down,
}

internal fun InputAction.toVisualGridDirectionOrNull(): VisualGridDirection? = when (this) {
    InputAction.Left -> VisualGridDirection.Left
    InputAction.Right -> VisualGridDirection.Right
    InputAction.Up -> VisualGridDirection.Up
    InputAction.Down -> VisualGridDirection.Down
    else -> null
}

// VisualGridKeyNavigation
internal fun Key.toVisualGridDirectionOrNull(): VisualGridDirection? {
    return when (this) {
        Key.DirectionLeft -> VisualGridDirection.Left
        Key.DirectionRight -> VisualGridDirection.Right
        Key.DirectionUp -> VisualGridDirection.Up
        Key.DirectionDown -> VisualGridDirection.Down
        else -> null
    }
}

internal fun handleVisualGridNavigationKey(
    key: Key,
    itemCount: Int,
    columns: Int,
    sourceIndex: Int,
    moveFocusTo: (Int) -> Unit,
    onEdgeExit: (VisualGridDirection) -> Unit,
): Boolean {
    if (columns <= 0 || itemCount <= 0 || sourceIndex !in 0 until itemCount) return false
    return handleManagedDpadNavigationKey(key) { direction ->
        val target = visualGridMoveTarget(sourceIndex, itemCount, columns, direction)
        if (target != null) {
            moveFocusTo(target)
        } else {
            onEdgeExit(direction)
        }
    }
}

internal fun handleManagedDpadNavigationKey(
    key: Key,
    ownsDirection: (VisualGridDirection) -> Boolean = { true },
    onDirection: (VisualGridDirection) -> Unit,
): Boolean {
    val direction = key.toVisualGridDirectionOrNull() ?: return false
    if (!ownsDirection(direction)) return false
    onDirection(direction)
    return true
}

// VisualGridMovePolicy
internal fun visualGridMoveTarget(
    index: Int,
    total: Int,
    columns: Int,
    direction: VisualGridDirection,
): Int? {
    if (total <= 0 || columns <= 0 || index !in 0 until total) return null
    val column = index % columns
    return when (direction) {
        VisualGridDirection.Left -> (index - 1).takeIf { column > 0 && it >= 0 }
        VisualGridDirection.Right -> (index + 1).takeIf {
            column < columns - 1 && it < total
        }
        VisualGridDirection.Up -> (index - columns).takeIf { it >= 0 }
        VisualGridDirection.Down -> (index + columns).coerceAtMost(total - 1)
            .takeIf { index / columns < (total - 1) / columns }
    }
}

// VisualGridPaging
internal class VisualGridPage(val itemCount: Int, val columns: Int) {
    fun horizontalTarget(
        sourceIndex: Int,
        targetCount: Int,
        direction: VisualGridDirection,
        targetColumns: Int = columns,
    ): Int? {
        if (sourceIndex !in 0 until itemCount || targetCount <= 0 || columns <= 0 || targetColumns <= 0) return null
        val column = sourceIndex % columns
        val targetColumn = when (direction) {
            VisualGridDirection.Left -> if (column == 0) targetColumns - 1 else return null
            VisualGridDirection.Right -> if (column == columns - 1 || sourceIndex == itemCount - 1) 0 else return null
            else -> return null
        }
        return ((sourceIndex / columns) * targetColumns + targetColumn).coerceAtMost(targetCount - 1)
    }
}

internal fun visualGridPageSize(columns: Int, rows: Int): Int {
    val safeColumns = columns.coerceAtLeast(1).toLong()
    val safeRows = rows.coerceAtLeast(1).toLong()
    return (safeColumns * safeRows)
        .coerceAtMost(Int.MAX_VALUE.toLong())
        .toInt()
}

internal fun visualGridPageCount(total: Int, pageSize: Int): Int {
    if (total <= 0) return 1
    val safePageSize = pageSize.coerceAtLeast(1)
    return ((total - 1) / safePageSize + 1).coerceAtLeast(1)
}

internal fun visualGridPageStart(page: Int, pageSize: Int, total: Int): Int {
    if (total <= 0) return 0
    val safePageSize = pageSize.coerceAtLeast(1)
    val lastPage = visualGridPageCount(total, safePageSize) - 1
    return page.coerceIn(0, lastPage) * safePageSize
}

internal fun visualGridActivePageLocalIndex(
    activePage: Boolean,
    localIndex: Int,
    activeTotal: Int,
): Boolean {
    return activePage && localIndex in 0 until activeTotal
}
