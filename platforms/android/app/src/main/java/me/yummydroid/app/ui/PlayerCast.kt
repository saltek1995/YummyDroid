package me.yummydroid.app.ui

import me.yummydroid.app.data.DEFAULT_SEEK_SECONDS
import android.app.UiModeManager
import android.content.Context
import android.content.res.Configuration
import android.database.Cursor
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.OpenableColumns
import android.view.View
import android.widget.Toast
import androidx.annotation.OptIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.media3.cast.CastPlayer
import androidx.media3.cast.DefaultMediaItemConverter
import androidx.media3.cast.MediaItemConverter
import androidx.media3.cast.MediaRouteButtonFactory
import androidx.media3.cast.RemoteCastPlayer
import androidx.media3.common.DeviceInfo
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.PlayerTransferState
import androidx.media3.common.util.UnstableApi
import androidx.mediarouter.app.MediaRouteButton
import com.google.android.gms.cast.Cast
import com.google.android.gms.cast.CastStatusCodes
import com.google.android.gms.cast.MediaInfo
import com.google.android.gms.cast.MediaQueueItem
import com.google.android.gms.cast.framework.CastContext
import com.google.android.gms.cast.framework.CastSession
import com.google.android.gms.cast.framework.SessionManager
import com.google.android.gms.cast.framework.SessionManagerListener
import com.google.android.gms.common.ConnectionResult
import com.google.android.gms.common.GoogleApiAvailability
import fi.iki.elonen.NanoHTTPD
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.io.InputStream
import java.net.Inet4Address
import java.net.NetworkInterface
import java.nio.ByteBuffer
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import me.yummydroid.app.AppLog
import me.yummydroid.app.R
import me.yummydroid.app.YummyCastPlaybackPayload
import me.yummydroid.app.withYummyCastPayload

internal fun isCastSenderSupported(uiModeType: Int, playServicesStatus: Int): Boolean {
    return uiModeType != Configuration.UI_MODE_TYPE_TELEVISION &&
        uiModeType != Configuration.UI_MODE_TYPE_WATCH &&
        uiModeType != Configuration.UI_MODE_TYPE_CAR &&
        playServicesStatus == ConnectionResult.SUCCESS
}

@OptIn(UnstableApi::class)
internal class PlayerCastSession private constructor(
    private val localPlayer: Player,
    private val castPlayer: CastPlayer?,
    private val mediaItemConverter: LocalCastMediaItemConverter?,
    private val connectionObserver: CastConnectionObserver?,
    private val playbackReturn: CastPlaybackReturnCoordinator,
) {
    val playbackPlayer: Player = castPlayer ?: localPlayer
    val available: Boolean = castPlayer != null
    private val remotePlayback = mutableStateOf(playbackPlayer.isRemotePlayback())
    val isRemotePlayback: State<Boolean> = remotePlayback
    val connectionPending: State<Boolean> = connectionObserver?.connectionPending ?: mutableStateOf(false)
    private val mainHandler = Handler(Looper.getMainLooper())
    private var controller: PlayerCastController? = null
    private var controllerBinding: PlayerCastControllerBinding? = null
    private var episodeIndex: CastEpisodeIndex? = null
    private var localPlaybackRestoredHandler: ((Long) -> Unit)? = null

    fun forCurrentReceiver(action: () -> Unit): (() -> Unit)? =
        connectionObserver?.forCurrentReceiver(action)

    fun episodeIndexFor(binding: PlayerControllerBinding): CastEpisodeIndex =
        episodeIndex?.takeIf { it.matches(binding) } ?: CastEpisodeIndex(binding).also { episodeIndex = it }

    private val playerListener = object : Player.Listener {
        override fun onDeviceInfoChanged(deviceInfo: androidx.media3.common.DeviceInfo) {
            val isRemote = deviceInfo.playbackType == DeviceInfo.PLAYBACK_TYPE_REMOTE
            if (!isRemote) mainHandler.post(::restoreLocalPlaybackAfterCast)
            updateRemotePlayback(
                isRemote &&
                    (connectionObserver?.isConnected() ?: true),
            )
        }
    }

    fun startObserving() {
        // The previous composition must release its namespace before this player registers.
        connectionObserver?.start()
        playbackPlayer.addListener(playerListener)
        connectionObserver?.setEpisodeCommandHandler { command ->
            controllerBinding?.let { binding -> dispatchCastEpisodeCommand(command, binding) }
        }
        connectionObserver?.setSelectionCommandHandler { command ->
            controllerBinding?.let { binding -> dispatchCastSelectionCommand(command, binding) }
        }
        connectionObserver?.setReceiverStoppingHandler {
            captureRemotePlaybackReturn()
            connectionObserver.endCurrentSession(stopReceiverApplication = false)
        }
        connectionObserver?.setConnectionStateHandler { connected ->
            if (!connected) captureRemotePlaybackReturn()
            mainHandler.post {
                updateRemotePlayback(
                    resolveRemotePlaybackAfterConnectionChange(
                        currentRemotePlayback = remotePlayback.value,
                        playerIsRemotePlayback = playbackPlayer.isRemotePlayback(),
                        connected = connected,
                    ),
                )
            }
        }
    }

    fun bind(button: MediaRouteButton, binding: PlayerCastControllerBinding?) {
        controllerBinding = binding
        if (binding != null) controller?.updateBinding(binding)
        connectionObserver?.updateSelectionState(binding?.selectionState)
        button.visibility = if (available) View.VISIBLE else View.GONE
        if (!available) return
        if (button.getTag(R.id.yummy_cast_route_initialized) != true) {
            button.contentDescription = button.context.getString(R.string.player_cast)
            button.setBackgroundResource(R.drawable.player_center_control_background)
            MediaRouteButtonFactory.setUpMediaRouteButton(button.context, button)
            button.setTag(R.id.yummy_cast_route_initialized, true)
        }
        (button as? YummyCastRouteButton)?.onConnectedClick = {
            if (!remotePlayback.value || binding == null) {
                false
            } else {
                controller?.dismiss()
                controller = PlayerCastController(
                    context = button.context,
                    player = playbackPlayer,
                    deviceName = connectionObserver?.currentDeviceName().orEmpty(),
                    binding = binding,
                    onStopCasting = ::stopCasting,
                    onDismissed = { dismissed -> if (controller === dismissed) controller = null },
                ).also(PlayerCastController::show)
                true
            }
        }
    }

    fun stopCasting() {
        connectionObserver?.endCurrentSession(stopReceiverApplication = true)
    }

    fun updatePayload(payload: YummyCastPlaybackPayload) {
        mediaItemConverter?.updatePayload(payload)
    }

    fun setLocalPlaybackRestoredHandler(handler: (Long) -> Unit) {
        localPlaybackRestoredHandler = handler
    }

    fun release() {
        // A pending local-network permission result must not act on a released receiver.
        remotePlayback.value = false
        controllerBinding = null
        episodeIndex = null
        localPlaybackRestoredHandler = null
        mainHandler.removeCallbacksAndMessages(null)
        controller?.dismiss()
        controller = null
        connectionObserver?.setConnectionStateHandler(null)
        connectionObserver?.release()
        if (mediaItemConverter != null) LocalCastMediaServer.endSession()
        playbackPlayer.removeListener(playerListener)
        releasePlayerSession(localPlayer, playbackPlayer)
    }

    private fun captureRemotePlaybackReturn() {
        if (!playbackPlayer.isRemotePlayback()) return
        playbackReturn.capture(
            positionMs = playbackPlayer.currentPosition,
            playWhenReady = playbackPlayer.playWhenReady,
        )
    }

    private fun restoreLocalPlaybackAfterCast() {
        val state = playbackReturn.consume() ?: return
        if (localPlayer.currentMediaItem == null) return
        val restoredAtMs = SystemClock.elapsedRealtime()
        localPlaybackRestoredHandler?.invoke(restoredAtMs)
        localPlayer.seekTo(state.positionMs)
        if (localPlayer.playbackState == Player.STATE_IDLE) localPlayer.prepare()
        localPlayer.playWhenReady = state.playWhenReady
        AppLog.d(
            CAST_LOG_TAG,
            "Restored local playback after Cast: position=${state.positionMs}, play=${state.playWhenReady}",
        )
    }

    private fun updateRemotePlayback(remote: Boolean) {
        remotePlayback.value = remote
        if (!remote) {
            controller?.dismiss()
            controller = null
        }
    }

    companion object {
        fun localOnly(player: Player) = PlayerCastSession(
            localPlayer = player,
            castPlayer = null,
            mediaItemConverter = null,
            connectionObserver = null,
            playbackReturn = CastPlaybackReturnCoordinator(),
        )

        fun create(
            context: Context,
            localPlayer: Player,
            payload: YummyCastPlaybackPayload,
            beforeLocalTransfer: (Player) -> Unit = {},
        ): PlayerCastSession {
            val appContext = context.applicationContext
            if (!appContext.supportsCastSender()) {
                return localOnly(localPlayer)
            }
            return try {
                val mediaItemConverter = LocalCastMediaItemConverter(
                    context = appContext,
                    payload = payload,
                )
                val remotePlayer = RemoteCastPlayer.Builder(appContext)
                    .setMediaItemConverter(mediaItemConverter)
                    .build()
                val playbackReturn = CastPlaybackReturnCoordinator()
                val castPlayer = CastPlayer.Builder(appContext)
                    .setLocalPlayer(localPlayer)
                    .setRemotePlayer(remotePlayer)
                    .setTransferCallback { sourcePlayer, targetPlayer ->
                        if (sourcePlayer.isRemotePlayback() && !targetPlayer.isRemotePlayback()) {
                            beforeLocalTransfer(sourcePlayer)
                        }
                        transferCastPlaybackState(sourcePlayer, targetPlayer, playbackReturn)
                    }
                    .build()
                PlayerCastSession(
                    localPlayer = localPlayer,
                    castPlayer = castPlayer,
                    mediaItemConverter = mediaItemConverter,
                    connectionObserver = CastConnectionObserver.create(appContext),
                    playbackReturn = playbackReturn,
                )
            } catch (error: RuntimeException) {
                AppLog.w(CAST_LOG_TAG, "Cast sender initialization failed", error)
                localOnly(localPlayer)
            }
        }
    }
}

internal fun releasePlayerSession(localPlayer: Player, playbackPlayer: Player) {
    localPlayer.pause()
    // CastPlayer owns its local player too. Releasing it separately would touch a dead playback thread.
    playbackPlayer.release()
}

internal fun resolveRemotePlaybackAfterConnectionChange(
    currentRemotePlayback: Boolean,
    playerIsRemotePlayback: Boolean,
    connected: Boolean,
): Boolean {
    if (!connected && playerIsRemotePlayback) return currentRemotePlayback
    return connected && playerIsRemotePlayback
}

internal data class CastPlaybackReturnState(
    val positionMs: Long,
    val playWhenReady: Boolean,
)

internal class CastPlaybackReturnCoordinator {
    private var pending: CastPlaybackReturnState? = null

    fun capture(positionMs: Long, playWhenReady: Boolean) {
        pending = CastPlaybackReturnState(
            positionMs = positionMs.coerceAtLeast(0L),
            playWhenReady = playWhenReady,
        )
    }

    fun consume(): CastPlaybackReturnState? {
        val state = pending
        pending = null
        return state
    }
}

@OptIn(UnstableApi::class)
internal fun transferCastPlaybackState(
    sourcePlayer: Player,
    targetPlayer: Player,
    playbackReturn: CastPlaybackReturnCoordinator,
) {
    if (targetPlayer.isRemotePlayback() && sourcePlayer.currentMediaItem?.requiresLocalPlayback() == true) return
    AppLog.d(
        CAST_LOG_TAG,
        "Transferring playback ${sourcePlayer.deviceInfo.playbackType} -> " +
            targetPlayer.deviceInfo.playbackType,
    )
    if (sourcePlayer.isRemotePlayback() && !targetPlayer.isRemotePlayback()) {
        playbackReturn.capture(
            positionMs = sourcePlayer.currentPosition,
            playWhenReady = sourcePlayer.playWhenReady,
        )
    }
    PlayerTransferState.fromPlayer(sourcePlayer).setToPlayer(targetPlayer)
}

private const val CAST_LOG_TAG = "YummyDroidCast"
private const val CAST_CONTROL_NAMESPACE = "urn:x-cast:me.yummydroid.control"
private const val CAST_EPISODE_COMMAND_TYPE = "episode-navigation"
private const val CAST_SELECTION_COMMAND_TYPE = "playback-selection"
private const val CAST_SELECTION_STATE_TYPE = "selection-state"
private const val CAST_SELECTION_STATE_REQUEST_TYPE = "selection-state-request"
private const val CAST_RECEIVER_STOPPING_TYPE = "receiver-stopping"
private val CastControlJson = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
}

@Serializable
internal data class CastControlMessage(
    val type: String = "",
    val direction: String = "",
    val selectionType: String = "",
    val key: String = "",
)

@Serializable
internal data class CastSelectionOption(
    val key: String,
    val label: String,
)

@Serializable
internal data class CastSelectionGroup(
    val title: String,
    val options: List<CastSelectionOption>,
    val selectedKey: String? = null,
    val controlText: String? = null,
)

@Serializable
internal data class CastSelectionState(
    val type: String = CAST_SELECTION_STATE_TYPE,
    val voice: CastSelectionGroup,
    val source: CastSelectionGroup,
    val quality: CastSelectionGroup,
    val speed: CastSelectionGroup = CastSelectionGroup("", emptyList()),
    val skipOpeningsAndEndings: Boolean = true,
    val autoplayNextEpisode: Boolean = true,
    val hasPreviousEpisode: Boolean = false,
    val hasNextEpisode: Boolean = false,
    val seekSeconds: Int = DEFAULT_SEEK_SECONDS,
    val episodes: CastSelectionGroup? = null,
    val subtitle: String = "",
)

internal fun encodeCastSelectionState(state: CastSelectionState): String {
    val message = CastControlJson.encodeToString(CastSelectionState.serializer(), state)
    // Keep the remaining controls available if an exceptional catalog exceeds Cast's message limit.
    return if (state.episodes != null && message.toByteArray().size > 60 * 1024) {
        CastControlJson.encodeToString(CastSelectionState.serializer(), state.copy(episodes = null))
    } else message
}

internal enum class CastEpisodeCommand {
    Previous,
    Next,
}

internal enum class CastSelectionType {
    Episode,
    Voice,
    Source,
    Quality,
    Speed,
}

internal data class CastSelectionCommand(
    val type: CastSelectionType,
    val key: String,
)

private fun parseCastControlMessage(message: String): CastControlMessage? {
    return runCatching {
        CastControlJson.decodeFromString<CastControlMessage>(message)
    }.getOrNull()
}

internal fun parseCastEpisodeCommand(message: String): CastEpisodeCommand? =
    parseCastControlMessage(message)?.episodeCommand()

private fun CastControlMessage.episodeCommand(): CastEpisodeCommand? {
    if (type != CAST_EPISODE_COMMAND_TYPE) return null
    return when (direction) {
        "previous" -> CastEpisodeCommand.Previous
        "next" -> CastEpisodeCommand.Next
        else -> null
    }
}

internal fun parseCastSelectionCommand(message: String): CastSelectionCommand? =
    parseCastControlMessage(message)?.selectionCommand()

private fun CastControlMessage.selectionCommand(): CastSelectionCommand? {
    if (type != CAST_SELECTION_COMMAND_TYPE || key.isBlank()) return null
    val selection = when (selectionType) {
        "episode" -> CastSelectionType.Episode
        "voice" -> CastSelectionType.Voice
        "source" -> CastSelectionType.Source
        "quality" -> CastSelectionType.Quality
        "speed" -> CastSelectionType.Speed
        else -> return null
    }
    return CastSelectionCommand(selection, key)
}

internal fun dispatchCastEpisodeCommand(
    command: CastEpisodeCommand,
    binding: PlayerCastControllerBinding,
): Boolean {
    return when (command) {
        CastEpisodeCommand.Previous -> binding.hasPrevious.also { available ->
            if (available) binding.onPrevious()
        }
        CastEpisodeCommand.Next -> binding.hasNext.also { available ->
            if (available) binding.onNext()
        }
    }
}

internal fun CastSelectionState.group(type: CastSelectionType): CastSelectionGroup = when (type) {
    CastSelectionType.Episode -> episodes ?: CastSelectionGroup("", emptyList())
    CastSelectionType.Voice -> voice
    CastSelectionType.Source -> source
    CastSelectionType.Quality -> quality
    CastSelectionType.Speed -> speed
}

internal fun dispatchCastSelectionCommand(
    command: CastSelectionCommand,
    binding: PlayerCastControllerBinding,
): Boolean {
    val group = binding.selectionState.group(command.type)
    if (group.options.none { option -> option.key == command.key }) return false
    if (group.selectedKey == command.key) return true
    when (command.type) {
        CastSelectionType.Episode -> binding.onSelectEpisode(command.key)
        CastSelectionType.Voice -> binding.onSelectVoice(command.key)
        CastSelectionType.Source -> binding.onSelectSource(command.key)
        CastSelectionType.Quality -> binding.onSelectQuality(command.key)
        CastSelectionType.Speed -> binding.onSelectSpeed(command.key)
    }
    return true
}

private class CastConnectionObserver private constructor(
    private val context: Context,
    private val sessionManager: SessionManager,
) : SessionManagerListener<CastSession> {
    val connectionPending = mutableStateOf(false)
    private var episodeCommandHandler: ((CastEpisodeCommand) -> Unit)? = null
    private var selectionCommandHandler: ((CastSelectionCommand) -> Unit)? = null
    private var receiverStoppingHandler: (() -> Unit)? = null
    private var connectionStateHandler: ((Boolean) -> Unit)? = null
    private var connected = sessionManager.currentCastSession?.isConnected == true
    private var latestSelectionState: CastSelectionState? = null
    private var latestSelectionStateMessage: String? = null
    private val commands = Handler(Looper.getMainLooper())
    private var channel: ControlChannel? = null

    // A resumed receiver can reuse the same CastSession. Scope pending actions to one
    // registration, while resolving the current player binding when each action runs.
    private inner class ControlChannel(val session: CastSession) {
        val callback = Cast.MessageReceivedCallback { _, namespace, message ->
            if (namespace != CAST_CONTROL_NAMESPACE || channel !== this) return@MessageReceivedCallback
            val payload = parseCastControlMessage(message) ?: return@MessageReceivedCallback
            if (payload.type == CAST_SELECTION_STATE_REQUEST_TYPE) {
                sendSelectionState(session)
            } else {
                commands.post {
                    if (channel === this && connected) dispatch(payload)
                }
            }
        }
    }

    private fun dispatch(payload: CastControlMessage) {
        when (payload.type) {
            CAST_EPISODE_COMMAND_TYPE -> payload.episodeCommand()?.let { episodeCommandHandler?.invoke(it) }
            CAST_SELECTION_COMMAND_TYPE -> payload.selectionCommand()?.let { selectionCommandHandler?.invoke(it) }
            CAST_RECEIVER_STOPPING_TYPE -> receiverStoppingHandler?.invoke()
        }
    }

    private var observing = false

    fun start() {
        if (observing) return
        try {
            sessionManager.addSessionManagerListener(this, CastSession::class.java)
            observing = true
            val session = sessionManager.currentCastSession
            connected = session?.isConnected == true
            session?.let(::registerMessageCallback)
        } catch (error: RuntimeException) {
            AppLog.w(CAST_LOG_TAG, "Cast observer registration failed", error)
        }
    }

    fun release() {
        if (observing) {
            observing = false
            detachChannel()
            try {
                sessionManager.removeSessionManagerListener(this, CastSession::class.java)
            } catch (error: RuntimeException) {
                AppLog.w(CAST_LOG_TAG, "Cast observer removal failed", error)
            }
        }
        episodeCommandHandler = null
        selectionCommandHandler = null
        receiverStoppingHandler = null
        connectionStateHandler = null
        latestSelectionState = null
        latestSelectionStateMessage = null
    }

    fun setEpisodeCommandHandler(handler: (CastEpisodeCommand) -> Unit) {
        episodeCommandHandler = handler
    }

    fun setSelectionCommandHandler(handler: (CastSelectionCommand) -> Unit) {
        selectionCommandHandler = handler
    }

    fun setReceiverStoppingHandler(handler: () -> Unit) {
        receiverStoppingHandler = handler
    }

    fun setConnectionStateHandler(handler: ((Boolean) -> Unit)?) {
        connectionStateHandler = handler
        handler?.invoke(connected)
    }

    fun isConnected(): Boolean = connected

    fun forCurrentReceiver(action: () -> Unit): (() -> Unit)? {
        val registration = channel?.takeIf { connected } ?: return null
        return { if (connected && channel === registration) action() }
    }

    fun updateSelectionState(state: CastSelectionState?) {
        if (state == latestSelectionState) return
        latestSelectionState = state
        latestSelectionStateMessage = null
        sendSelectionState()
    }

    fun currentDeviceName(): String? {
        return sessionManager.currentCastSession?.castDevice?.friendlyName
    }

    fun endCurrentSession(stopReceiverApplication: Boolean) {
        sessionManager.endCurrentSession(stopReceiverApplication)
    }

    override fun onSessionStarting(session: CastSession) {
        if (!observing) return
        detachChannel()
        connectionPending.value = true
        updateConnected(false)
        AppLog.d(CAST_LOG_TAG, "Cast session starting")
    }

    override fun onSessionStarted(session: CastSession, sessionId: String) {
        connectedTo(session)
        AppLog.d(CAST_LOG_TAG, "Cast session started")
    }

    override fun onSessionStartFailed(session: CastSession, error: Int) {
        if (!disconnect(session)) return
        LocalCastMediaServer.endSession()
        reportFailure("start", error)
    }

    override fun onSessionResuming(session: CastSession, sessionId: String) {
        if (observing) connectionPending.value = true
    }

    override fun onSessionResumed(session: CastSession, wasSuspended: Boolean) = connectedTo(session)

    private fun connectedTo(session: CastSession) {
        if (!observing) return
        connectionPending.value = false
        updateConnected(true)
        registerMessageCallback(session)
        sendSelectionState(session)
    }

    override fun onSessionResumeFailed(session: CastSession, error: Int) {
        if (!disconnect(session)) return
        LocalCastMediaServer.endSession()
        reportFailure("resume", error)
    }

    override fun onSessionEnding(session: CastSession) {
        disconnect(session)
    }

    override fun onSessionEnded(session: CastSession, error: Int) {
        if (disconnect(session)) LocalCastMediaServer.endSession()
    }

    override fun onSessionSuspended(session: CastSession, reason: Int) {
        disconnect(session)
    }

    private fun disconnect(session: CastSession): Boolean {
        if (!observing || channel?.let { it.session !== session } == true) return false
        connectionPending.value = false
        detachChannel()
        updateConnected(false)
        return true
    }

    private fun updateConnected(value: Boolean) {
        if (connected == value) return
        connected = value
        connectionStateHandler?.invoke(value)
    }

    private fun registerMessageCallback(session: CastSession) {
        detachChannel()
        val registration = ControlChannel(session)
        channel = registration
        try {
            session.setMessageReceivedCallbacks(CAST_CONTROL_NAMESPACE, registration.callback)
        } catch (error: IOException) {
            AppLog.w(CAST_LOG_TAG, "Cast control channel registration failed", error)
        } catch (error: RuntimeException) {
            AppLog.w(CAST_LOG_TAG, "Cast control channel registration failed", error)
        }
    }

    private fun detachChannel() {
        val previous = channel ?: return
        channel = null
        commands.removeCallbacksAndMessages(null)
        try {
            previous.session.removeMessageReceivedCallbacks(CAST_CONTROL_NAMESPACE)
        } catch (error: IOException) {
            AppLog.w(CAST_LOG_TAG, "Cast control channel removal failed", error)
        } catch (error: RuntimeException) {
            AppLog.w(CAST_LOG_TAG, "Cast control channel removal failed", error)
        }
    }

    private fun sendSelectionState(session: CastSession? = sessionManager.currentCastSession) {
        if (session == null || !session.isConnected) return
        val state = latestSelectionState ?: return
        val message = latestSelectionStateMessage ?: encodeCastSelectionState(state).also {
            latestSelectionStateMessage = it
        }
        try {
            session.sendMessage(CAST_CONTROL_NAMESPACE, message)
        } catch (error: RuntimeException) {
            AppLog.w(CAST_LOG_TAG, "Cast selection state delivery failed", error)
        }
    }

    private fun reportFailure(operation: String, error: Int) {
        AppLog.w(
            CAST_LOG_TAG,
            "Cast session $operation failed: $error (${CastStatusCodes.getStatusCodeString(error)})",
        )
        Toast.makeText(context, R.string.player_cast_connection_failed, Toast.LENGTH_LONG).show()
    }

    companion object {
        fun create(context: Context): CastConnectionObserver? {
            return try {
                val manager = CastContext.getSharedInstance(context).sessionManager
                CastConnectionObserver(context.applicationContext, manager)
            } catch (error: RuntimeException) {
                AppLog.w(CAST_LOG_TAG, "Cast session observer initialization failed", error)
                null
            }
        }
    }
}

@Composable
internal fun rememberPlayerCastSession(
    context: Context,
    localPlayer: Player,
    payload: YummyCastPlaybackPayload,
    onLocalPlaybackRestored: (Long) -> Unit,
    beforeLocalTransfer: (Player) -> Unit = {},
): PlayerCastSession {
    val session = remember(context.applicationContext, localPlayer) {
        PlayerCastSession.create(context, localPlayer, payload, beforeLocalTransfer)
    }
    SideEffect {
        session.updatePayload(payload)
        session.setLocalPlaybackRestoredHandler(onLocalPlaybackRestored)
    }
    return session
}

private fun Context.supportsCastSender(): Boolean {
    val uiModeType = (getSystemService(Context.UI_MODE_SERVICE) as UiModeManager).currentModeType
    val playServicesStatus = GoogleApiAvailability.getInstance().isGooglePlayServicesAvailable(this)
    return isCastSenderSupported(uiModeType, playServicesStatus)
}

private fun Player.isRemotePlayback(): Boolean {
    return deviceInfo.playbackType == DeviceInfo.PLAYBACK_TYPE_REMOTE
}

@OptIn(UnstableApi::class)
internal class LocalCastMediaItemConverter(
    private val context: Context,
    payload: YummyCastPlaybackPayload,
    private val localHost: () -> String? = { context.localCastHostAddress() },
) : MediaItemConverter {
    private val delegate = DefaultMediaItemConverter()
    private val originalItems = android.util.LruCache<String, MediaItem>(16)
    @Volatile
    private var payload = payload

    fun updatePayload(payload: YummyCastPlaybackPayload) {
        this.payload = payload
    }

    override fun toMediaQueueItem(mediaItem: MediaItem): MediaQueueItem {
        require(!mediaItem.requiresLocalPlayback()) { "Media requires local playback" }
        val uri = mediaItem.localConfiguration?.uri
        if (uri == null || !uri.isLocalMediaUri()) {
            uri?.toString()?.let { playbackUrl -> originalItems.put(playbackUrl, mediaItem) }
            return delegate.toMediaQueueItem(mediaItem).withYummyCastPayload(payload)
        }
        val mimeType = mediaItem.localConfiguration?.mimeType
        val host = localHost()
            ?: throw IllegalStateException("No local network address available for Chromecast")
        val resource = LocalCastMediaServer.publish(context, host, uri, mimeType)
        // CAF and older receivers may use contentId instead of contentUrl.
        val castItem = mediaItem.buildUpon()
            .setMediaId(resource.url)
            .setUri(resource.url)
            .setMimeType(resource.mimeType)
            .build()
        originalItems.put(resource.url, mediaItem)
        return delegate.toMediaQueueItem(castItem).withYummyCastPayload(payload)
    }

    override fun toMediaItem(mediaQueueItem: MediaQueueItem): MediaItem {
        val converted = delegate.toMediaItem(mediaQueueItem)
        val castUrl = converted.localConfiguration?.uri?.toString()
        val original = castUrl?.let(originalItems::get) ?: return converted
        return original.buildUpon().setMediaMetadata(converted.mediaMetadata).build()
    }
}

private fun MediaQueueItem.withYummyCastPayload(payload: YummyCastPlaybackPayload): MediaQueueItem {
    val sourceMedia = media ?: return this
    val customData = sourceMedia.customData
        ?.withYummyCastPayload(payload)
        ?: org.json.JSONObject().withYummyCastPayload(payload)
    val enrichedMedia = MediaInfo.Builder(sourceMedia.contentId)
        .apply {
            sourceMedia.contentType?.let(::setContentType)
            sourceMedia.contentUrl?.let(::setContentUrl)
            sourceMedia.metadata?.let(::setMetadata)
            sourceMedia.mediaTracks?.let(::setMediaTracks)
            sourceMedia.textTrackStyle?.let(::setTextTrackStyle)
            sourceMedia.hlsSegmentFormat?.let(::setHlsSegmentFormat)
            sourceMedia.hlsVideoSegmentFormat?.let(::setHlsVideoSegmentFormat)
            if (sourceMedia.streamDuration >= 0L) setStreamDuration(sourceMedia.streamDuration)
            if (sourceMedia.streamType != MediaInfo.STREAM_TYPE_INVALID) {
                setStreamType(sourceMedia.streamType)
            }
            setCustomData(customData)
        }
        .build()
    return MediaQueueItem.Builder(enrichedMedia)
        .setAutoplay(autoplay)
        .setStartTime(startTime)
        .setPlaybackDuration(playbackDuration)
        .setPreloadTime(preloadTime)
        .apply {
            activeTrackIds?.let(::setActiveTrackIds)
            this@withYummyCastPayload.customData?.let(::setCustomData)
            if (itemId != MediaQueueItem.INVALID_ITEM_ID) setItemId(itemId)
        }
        .build()
}

private fun Uri.isLocalMediaUri(): Boolean {
    return scheme.equals("file", ignoreCase = true) || scheme.equals("content", ignoreCase = true)
}

internal data class LocalCastByteRange(
    val start: Long,
    val endInclusive: Long,
) {
    val length: Long = endInclusive - start + 1L
}

internal fun parseLocalCastByteRange(header: String, contentLength: Long): LocalCastByteRange? {
    if (contentLength <= 0L || !header.startsWith("bytes=", ignoreCase = true)) return null
    val value = header.substringAfter('=').trim()
    if (',' in value) return null
    val separator = value.indexOf('-')
    if (separator < 0) return null
    val startText = value.substring(0, separator).trim()
    val endText = value.substring(separator + 1).trim()
    if (startText.isBlank()) return localCastSuffixRange(endText, contentLength)
    val start = startText.toLongOrNull()?.takeIf { it in 0 until contentLength } ?: return null
    val end = if (endText.isEmpty()) contentLength - 1L else {
        endText.toLongOrNull()?.coerceAtMost(contentLength - 1L) ?: return null
    }
    if (end < start) return null
    return LocalCastByteRange(start, end)
}

private fun localCastSuffixRange(endText: String, contentLength: Long): LocalCastByteRange? {
    val suffixLength = endText.toLongOrNull()?.takeIf { it > 0L } ?: return null
    val start = (contentLength - suffixLength).coerceAtLeast(0L)
    return LocalCastByteRange(start, contentLength - 1L)
}

internal data class LocalCastResource(val url: String, val mimeType: String)

internal class LocalCastMediaServer private constructor() : NanoHTTPD(0) {
    private val sources = ConcurrentHashMap<String, LocalCastMediaSource>()
    private val pathsByUri = mutableMapOf<Uri, String>()

    private fun register(context: Context, host: String, uri: Uri, requestedMimeType: String?): LocalCastResource {
        val path = pathsByUri.getOrPut(uri) { "/media/" + UUID.randomUUID().toString().replace("-", "") }
        val source = sources[path] ?: LocalCastMediaSource.create(context, uri, requestedMimeType)
        if (!isAlive) start(SOCKET_READ_TIMEOUT, true)
        sources[path] = source
        return LocalCastResource("http://$host:$listeningPort$path", source.mimeType)
    }

    override fun serve(session: IHTTPSession): Response {
        val response = mediaResponse(session)
        response.addHeader("Access-Control-Allow-Origin", "*")
        response.addHeader("Access-Control-Expose-Headers", "Accept-Ranges, Content-Length, Content-Range, Content-Type")
        response.addHeader("Accept-Ranges", "bytes")
        AppLog.d(CAST_LOG_TAG, "Local Cast ${session.method} ${response.status.requestStatus} ${response.mimeType}")
        return response
    }

    private fun mediaResponse(session: IHTTPSession): Response {
        val source = sources[session.uri]
            ?: return newFixedLengthResponse(Response.Status.NOT_FOUND, MIME_PLAINTEXT, "")
        if (session.method == Method.OPTIONS) {
            return newFixedLengthResponse(Response.Status.NO_CONTENT, MIME_PLAINTEXT, "").apply {
                addHeader("Access-Control-Allow-Methods", "GET, HEAD, OPTIONS")
                addHeader("Access-Control-Allow-Headers", "Range, Content-Type, If-Range, Accept")
                addHeader("Access-Control-Allow-Private-Network", "true")
                addHeader("Access-Control-Max-Age", "600")
            }
        }
        if (session.method != Method.GET && session.method != Method.HEAD) {
            return newFixedLengthResponse(Response.Status.METHOD_NOT_ALLOWED, MIME_PLAINTEXT, "")
        }
        return serveMedia(source, session)
    }

    private fun serveMedia(source: LocalCastMediaSource, session: IHTTPSession): Response {
        val rangeHeader = session.headers["range"]
        val range = if (rangeHeader == null) {
            LocalCastByteRange(0L, source.length - 1L)
        } else {
            parseLocalCastByteRange(rangeHeader, source.length) ?: return rangeNotSatisfiable(source.length)
        }
        return try {
            val status = if (rangeHeader == null) Response.Status.OK else Response.Status.PARTIAL_CONTENT
            val body = if (session.method == Method.HEAD) byteArrayOf().inputStream() else source.open(range.start)
            newFixedLengthResponse(status, source.mimeType, body, range.length).apply {
                if (rangeHeader != null) {
                    addHeader("Content-Range", "bytes ${range.start}-${range.endInclusive}/${source.length}")
                }
            }
        } catch (_: SecurityException) {
            // Access to a document can expire between range requests.
            newFixedLengthResponse(Response.Status.FORBIDDEN, MIME_PLAINTEXT, "")
        } catch (error: IOException) {
            AppLog.w("YummyDroidCast", "Local Cast media read failed", error)
            newFixedLengthResponse(Response.Status.INTERNAL_ERROR, MIME_PLAINTEXT, "")
        }
    }

    private fun rangeNotSatisfiable(contentLength: Long): Response {
        return newFixedLengthResponse(Response.Status.RANGE_NOT_SATISFIABLE, MIME_PLAINTEXT, "").apply {
            addHeader("Content-Range", "bytes */$contentLength")
        }
    }

    companion object {
        private var instance: LocalCastMediaServer? = null

        @Synchronized
        fun publish(context: Context, host: String, uri: Uri, mimeType: String?): LocalCastResource {
            val server = instance ?: LocalCastMediaServer().also { instance = it }
            return server.register(context.applicationContext, host, uri, mimeType)
        }

        @Synchronized
        fun endSession() {
            val server = instance ?: return
            instance = null
            server.sources.clear()
            // NanoHTTPD.stop joins its listener thread. A new session gets a separate server.
            kotlin.concurrent.thread(name = "cast-media-stop", isDaemon = true) { server.stop() }
        }
    }
}

internal class LocalCastMediaSource private constructor(
    val length: Long,
    val mimeType: String,
    private val openAt: (Long) -> InputStream,
) {
    fun open(position: Long): InputStream = openAt(position)

    companion object {
        fun create(context: Context, uri: Uri, requestedMimeType: String?): LocalCastMediaSource {
            return if (uri.scheme.equals("file", ignoreCase = true)) {
                fromFile(uri, requestedMimeType)
            } else {
                fromContentUri(context, uri, requestedMimeType)
            }
        }

        private fun fromFile(uri: Uri, requestedMimeType: String?): LocalCastMediaSource {
            val file = uri.path?.let(::File)?.takeIf(File::isFile)
                ?: throw IllegalArgumentException("Local Cast file is unavailable")
            val length = file.length().takeIf { it > 0L }
                ?: throw IllegalArgumentException("Local Cast file is empty")
            return LocalCastMediaSource(length, resolvedMimeType(uri, requestedMimeType)) { position ->
                FileInputStream(file).also { input ->
                    try {
                        input.channel.position(position)
                    } catch (failure: Exception) {
                        input.close()
                        throw failure
                    }
                }
            }
        }

        private fun fromContentUri(
            context: Context,
            uri: Uri,
            requestedMimeType: String?,
        ): LocalCastMediaSource {
            val resolver = context.contentResolver
            val length = resolver.queryContentLength(uri).takeIf { it > 0L }
                ?: resolver.openAssetFileDescriptor(uri, "r")?.use { descriptor ->
                    descriptor.length.takeIf { it > 0L }
                }
                ?: throw IllegalArgumentException("Local Cast content length is unavailable")
            val mimeType = requestedMimeType?.takeIf { it.isNotBlank() && it != "application/octet-stream" }
                ?: resolver.getType(uri)
            return LocalCastMediaSource(length, resolvedMimeType(uri, mimeType)) { position ->
                val descriptor = resolver.openAssetFileDescriptor(uri, "r")
                    ?: throw IOException("Local Cast content is unavailable")
                try {
                    // The auto-closing stream owns the descriptor once creation succeeds.
                    descriptor.createInputStream().also { it.skipFully(position) }
                } catch (failure: Exception) {
                    descriptor.close()
                    throw failure
                }
            }
        }
    }
}

private fun android.content.ContentResolver.queryContentLength(uri: Uri): Long {
    var cursor: Cursor? = null
    return try {
        cursor = query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)
        if (cursor?.moveToFirst() == true) cursor.getLong(0) else -1L
    } catch (_: RuntimeException) {
        -1L
    } finally {
        cursor?.close()
    }
}

private fun InputStream.skipFully(byteCount: Long) {
    var remaining = byteCount
    while (remaining > 0L) {
        val skipped = skip(remaining)
        if (skipped > 0L) {
            remaining -= skipped
        } else if (read() >= 0) {
            remaining--
        } else {
            throw IOException("Unexpected end of local Cast media")
        }
    }
}

private fun resolvedMimeType(uri: Uri, requestedMimeType: String?): String {
    val name = uri.lastPathSegment.orEmpty()
    return when (name.substringAfterLast('.', "").lowercase()) {
        "ts", "m2ts" -> "video/mp2t"
        "mp4", "m4v", "m4s" -> "video/mp4"
        "webm" -> "video/webm"
        else -> requestedMimeType?.substringBefore(';')?.trim()
            ?.takeIf { it.startsWith("video/", ignoreCase = true) }
            ?: NanoHTTPD.getMimeTypeForFile(name).takeIf { it.startsWith("video/") }
            ?: "video/mp4"
    }
}

internal data class CastLanAddress(val address: Inet4Address, val prefixLength: Int, val active: Boolean)

internal fun selectCastLanAddress(addresses: List<CastLanAddress>, receiver: Inet4Address?): String? {
    val remote = receiver?.let { ByteBuffer.wrap(it.address).int }
    return addresses.filterNot { it.address.isLoopbackAddress || it.address.isAnyLocalAddress }
        .maxWithOrNull(compareBy<CastLanAddress> { candidate ->
            val prefix = candidate.prefixLength
            val local = ByteBuffer.wrap(candidate.address.address).int
            if (remote != null && prefix in 1..32 &&
                Integer.numberOfLeadingZeros(local xor remote) >= prefix) prefix else 0
        }.thenBy { it.active }.thenBy { it.address.isSiteLocalAddress })
        ?.address?.hostAddress
}

@Suppress("DEPRECATION")
internal fun ConnectivityManager.localCastHostAddress(receiver: Inet4Address?): String? {
    val active = activeNetwork
    // The default route can be a VPN or cellular even when Cast discovery succeeded over Wi-Fi.
    val lan = allNetworks.flatMap { network ->
        val caps = getNetworkCapabilities(network) ?: return@flatMap emptyList()
        if (caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) ||
            !(caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
                caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET))) return@flatMap emptyList()
        getLinkProperties(network)?.linkAddresses.orEmpty().mapNotNull { link ->
            (link.address as? Inet4Address)?.let { CastLanAddress(it, link.prefixLength, network == active) }
        }
    }
    return selectCastLanAddress(lan, receiver)
}

private fun Context.localCastHostAddress(): String? {
    val receiver = CastContext.getSharedInstance(this).sessionManager.currentCastSession?.castDevice?.inetAddress as? Inet4Address
    getSystemService(ConnectivityManager::class.java)?.localCastHostAddress(receiver)?.let { return it }
    // Tethering interfaces may not appear in ConnectivityManager.
    val fallback = NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
        .filter { it.isUp && !it.isLoopback && !it.isPointToPoint }
        .flatMap { it.interfaceAddresses }
        .mapNotNull { link ->
            (link.address as? Inet4Address)?.takeIf { it.isSiteLocalAddress }
                ?.let { CastLanAddress(it, link.networkPrefixLength.toInt(), false) }
        }
    return selectCastLanAddress(fallback, receiver)
}
