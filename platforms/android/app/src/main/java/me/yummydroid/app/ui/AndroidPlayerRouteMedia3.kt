package me.yummydroid.app.ui

import android.view.ContextThemeWrapper
import androidx.annotation.OptIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Cast
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.NotificationsActive
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.PlayerView
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.isActive
import me.yummydroid.app.R
import me.yummydroid.app.data.VideoVariant
import me.yummydroid.app.player.*

/** The existing runtime owns the provider lease, Cast and its Player.Listener. This adapter
 * only publishes transport state for the common controls and forwards user commands. */
internal class AndroidMedia3Engine(private val player: Player) : VideoEngine {
    override val state = MutableStateFlow(VideoSnapshot(canSetVolume = false))

    override fun currentPositionMs(): Long = player.currentPosition.coerceAtLeast(0L)

    fun observe(): () -> Unit {
        // Progress needs a clock. Transport commands must see end, pause and seek changes
        // immediately, even when the next key arrives between two clock ticks.
        val listener = object : Player.Listener {
            override fun onEvents(player: Player, events: Player.Events) = refresh()
        }
        player.addListener(listener)
        refresh()
        return { player.removeListener(listener) }
    }

    fun refresh() {
        val phase = when {
            player.playerError != null -> VideoPhase.Failed
            player.playbackState == Player.STATE_ENDED -> VideoPhase.Ended
            player.playbackState == Player.STATE_IDLE -> VideoPhase.Opening
            !player.playWhenReady -> VideoPhase.Paused
            player.playbackSuppressionReason != Player.PLAYBACK_SUPPRESSION_REASON_NONE -> VideoPhase.Suppressed
            player.playbackState == Player.STATE_BUFFERING -> VideoPhase.Buffering
            else -> VideoPhase.Playing
        }
        state.value = VideoSnapshot(
            phase = phase,
            positionMs = currentPositionMs(),
            durationMs = player.duration.coerceAtLeast(0L),
            bufferedPositionMs = if (player.isCommandAvailable(Player.COMMAND_GET_CURRENT_MEDIA_ITEM)) {
                player.bufferedPosition.takeIf { it >= 0L }
            } else null,
            canSetVolume = false,
            speed = player.playbackParameters.speed,
            seekable = player.isCommandAvailable(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM) && player.isCurrentMediaItemSeekable,
        )
    }

    override fun play() {
        if (player.playbackState == Player.STATE_ENDED) player.seekToDefaultPosition()
        if (player.playbackState != Player.STATE_IDLE && !player.playWhenReady) player.play()
    }
    override fun pause() = player.pause()
    override fun seekTo(positionMs: Long) = player.seekTo(positionMs)
    override fun setVolume(percent: Int) = Unit
    override fun setSpeed(speed: Float) {
        if (player.isCommandAvailable(Player.COMMAND_SET_SPEED_AND_PITCH)) player.setPlaybackSpeed(speed)
    }
    override fun close() = Unit
}

@OptIn(UnstableApi::class)
@Composable
internal fun AndroidMedia3Surface(
    engine: AndroidMedia3Engine,
    session: NativeVideoPlayerRuntimeSession,
    controller: PlayerControllerBinding,
    modifier: Modifier,
) {
    DisposableEffect(engine) {
        val detach = engine.observe()
        onDispose { detach() }
    }
    LaunchedEffect(engine) {
        while (isActive) {
            delay(250L)
            engine.refresh()
        }
    }
    val player = selectNativePlayerViewPlayer(
        session.displayModePlayer ?: session.player, session.playbackPlayer, controller.isRemotePlayback,
    )
    LocalPlayerViewContent.current(modifier.nativeVideoPresentation(session)) { view ->
        session.playerView.value = view
        view.useController = false
        view.isFocusable = false
        view.setShowBuffering(PlayerView.SHOW_BUFFERING_NEVER)
        (player as? YummyPlayer)?.attach(view)
        if (view.player !== player) view.player = player
        view.setVideoPreparationMaskVisible(session.displayModePlayer?.preparingDisplay == true)
        view.subtitleView?.applySubtitleAppearance(controller.settings.subtitleAppearance)
        if (view is YummyPlayerView) view.updateScreenAwakePolicy(controller.isRemotePlayback)
    }
}

@OptIn(UnstableApi::class)
@Composable
internal fun androidPlayerActions(
    state: PlayerScreenState,
    subscribed: Boolean,
    subscribe: () -> Unit,
    controller: PlayerControllerBinding?,
): List<PlayerTool> = buildList {
    if (state.allowSubscriptions) {
        add(PlayerTool(uiText(if (subscribed) R.string.ui_subscribed else R.string.player_subscription),
            if (subscribed) Icons.Default.NotificationsActive else Icons.Default.Notifications) { subscribe() })
    }
    if (controller != null && controller.castSession.available) {
        add(castPlayerTool(state, controller))
    }
}

@OptIn(UnstableApi::class)
@Composable
private fun castPlayerTool(state: PlayerScreenState, controller: PlayerControllerBinding): PlayerTool {
    var routeButton by remember { mutableStateOf<YummyCastRouteButton?>(null) }
    val context = LocalContext.current
    var voiceSources by remember(controller.selectedVideo, controller.isRemotePlayback, state.forcedOfflineMode) {
        mutableStateOf<List<VideoVariant>>(emptyList())
    }
    if (voiceSources.isNotEmpty() && state.interactive && !state.isInPictureInPicture) {
        PlaybackSourceChoiceDialog(voiceSources, onDismiss = { voiceSources = emptyList() }) { chosen ->
            voiceSources = emptyList()
            controller.selectCastVoice(context, chosen)
        }
    }
    return PlayerTool(uiText(R.string.player_cast), Icons.Default.Cast, custom = { modifier ->
        AndroidView(
            modifier = modifier.navigationFocusTarget(),
            factory = { context ->
                YummyCastRouteButton(ContextThemeWrapper(context, R.style.ThemeOverlay_YummyDroid_MediaRouteButton))
            },
            onRelease = { button -> if (routeButton === button) routeButton = null },
            update = { button ->
                routeButton = button
                button.servesLocalMedia = controller.isLocalPlayback
                controller.castSession.bind(
                    button,
                    if (controller.isRemotePlayback) controller.toCastControllerBinding(button.context) {
                        voiceSources = it
                    } else null,
                )
            },
        )
    }) { routeButton?.performClick() }
}
