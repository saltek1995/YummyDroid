package me.yummydroid.app.ui

import android.content.Context
import android.os.Bundle
import android.util.AttributeSet
import android.view.ContextThemeWrapper
import android.view.LayoutInflater
import android.view.View
import android.widget.FrameLayout
import androidx.annotation.OptIn
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.movableContentOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.ResolvingDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.audio.AudioOffloadSupport
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.AudioOutputProvider
import androidx.media3.exoplayer.audio.AudioTrackAudioOutputProvider
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import androidx.media3.exoplayer.trackselection.ExoTrackSelection
import androidx.media3.exoplayer.trackselection.MappingTrackSelector.MappedTrackInfo
import androidx.media3.exoplayer.upstream.DefaultBandwidthMeter
import androidx.media3.ui.PlayerView
import me.yummydroid.app.R
import me.yummydroid.app.data.APP_USER_AGENT
import me.yummydroid.app.data.CvhMediaResponseInterceptor
import me.yummydroid.app.data.YummyDashAudioInterceptor
import me.yummydroid.app.data.yummyDashAudioRole
import me.yummydroid.app.data.PlaybackProvider
import me.yummydroid.app.data.PlayerDecoderMode
import me.yummydroid.app.data.PreferredQuality
import me.yummydroid.app.data.selectForPreferredQuality
import me.yummydroid.app.data.ResolvedVideoStream
import me.yummydroid.app.data.SourceQuality
import me.yummydroid.app.data.PlaybackRuntimeSession
import me.yummydroid.app.data.PlaybackRuntimeState
import me.yummydroid.app.data.PlaybackSessionDescriptor
import me.yummydroid.app.player.mergePlaybackRequestHeaders
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient

internal typealias PlayerViewContent = @Composable (Modifier, (PlayerView) -> Unit) -> Unit

internal val LocalPlayerViewContent = staticCompositionLocalOf<PlayerViewContent> {
    error("Player view content is not provided")
}

@Composable
@OptIn(UnstableApi::class)
internal fun rememberPlayerViewContent(): PlayerViewContent {
    val configuration = LocalConfiguration.current
    return remember(configuration.densityDpi, configuration.fontScale) {
        // Loading and ready content share the actual view tree, including its video surface.
        movableContentOf<Modifier, (PlayerView) -> Unit> { modifier, update ->
            AndroidView(
                factory = ::inflateYummyPlayerView,
                modifier = modifier,
                onReset = {},
                onRelease = { view -> view.player = null },
                update = update,
            )
        }
    }
}

// Compose video and controls in one window. A separate hardware video layer can appear
// black on the panel even while Android screenshots and the decoder show valid frames.
@OptIn(UnstableApi::class)
internal fun inflateYummyPlayerView(context: Context): YummyPlayerView {
    val themed = ContextThemeWrapper(context, R.style.Theme_YummyDroid_Player)
    return LayoutInflater.from(themed).inflate(R.layout.yummy_player_view, FrameLayout(themed), false) as YummyPlayerView
}

// VideoPlayerFactory
private const val DEFAULT_INITIAL_VIDEO_BITRATE = 12_000_000L
private const val MAX_INITIAL_VIDEO_BITRATE = 50_000_000L
private const val INITIAL_VIDEO_BITRATE_HEADROOM = 2L

@OptIn(UnstableApi::class)
internal class ReusableVideoPlayer internal constructor(
    val player: ExoPlayer,
    private val httpDataSourceFactory: StreamHttpDataSourceFactory,
    private val mediaSourceFactory: SubtitleMediaSourceFactory,
    val networkProgress: PlaybackNetworkProgress,
    private val bandwidthEstimate: () -> Long = { 0L },
) {
    private var activeStream: ResolvedVideoStream? = null
    private var seeking = false
    private var preparingProvider = false
    private val providerMetrics = ProviderPlaybackMetrics({ httpDataSourceFactory.runtimeSession }, ::updateProviderState)

    init {
        player.addAnalyticsListener(providerMetrics)
        player.addListener(object : Player.Listener {
            override fun onEvents(player: Player, events: Player.Events) {
                if (player.playbackState == Player.STATE_READY || player.playbackState == Player.STATE_ENDED) seeking = false
                updateProviderState()
            }
            override fun onPositionDiscontinuity(oldPosition: Player.PositionInfo, newPosition: Player.PositionInfo, reason: Int) {
                if (reason == Player.DISCONTINUITY_REASON_SEEK && !preparingProvider) {
                    seeking = true
                    httpDataSourceFactory.runtimeSession?.seek(newPosition.positionMs)
                    updateProviderState()
                }
            }
            override fun onPlaybackStateChanged(playbackState: Int) {
                if (playbackState == Player.STATE_ENDED && !preparingProvider) {
                    updateProviderState()
                    httpDataSourceFactory.runtimeSession?.ended()
                }
            }
            override fun onPlayerError(error: PlaybackException) {
                updateProviderState()
                httpDataSourceFactory.runtimeSession?.playbackError(error.errorCodeName)
            }
        })
    }

    fun updateProviderState() {
        if (preparingProvider) return
        val session = httpDataSourceFactory.runtimeSession ?: return
        providerMetrics.selectSession(player.videoDecoderCounters)
        providerMetrics.sampleDecoderCounters(player.videoDecoderCounters)
        // ExoPlayer retains old formats until asynchronous renderer callbacks arrive.
        val videoFormat = player.videoFormat.takeIf { providerMetrics.firstFrame }
        val audioFormat = player.audioFormat.takeIf { providerMetrics.firstFrame }
        val subtitle = player.currentTracks.groups.asSequence().filter { it.type == C.TRACK_TYPE_TEXT }
            .flatMap { group -> (0 until group.length).asSequence().filter(group::isTrackSelected).map(group::getTrackFormat) }
            .firstOrNull().takeIf { providerMetrics.firstFrame }
        session.update(PlaybackRuntimeState(
            positionMs = player.currentPosition.coerceAtLeast(0L),
            playWhenReady = player.hasActivePlaybackIntent(),
            speed = player.playbackParameters.speed,
            providerResolution = videoFormat?.height?.takeIf { it > 0 }?.toString()
                ?: activeStream?.selectedVideoHeight?.toString(),
            providerAudioId = activeStream?.providerAudioId,
            durationMs = player.duration.takeIf { it != C.TIME_UNSET }?.coerceAtLeast(0L) ?: 0L,
            bufferedDurationMs = player.totalBufferedDuration.coerceAtLeast(0L),
            isPlaying = player.isPlaying,
            isBuffering = player.playbackState == Player.STATE_BUFFERING,
            isSeeking = seeking,
            manifestUrl = activeStream?.url,
            audioTrackLabel = audioFormat?.label ?: audioFormat?.language,
            qualityHeight = videoFormat?.height?.takeIf { it > 0 } ?: activeStream?.selectedVideoHeight,
            subtitleLanguage = subtitle?.language ?: subtitle?.label,
            completedMediaBytes = providerMetrics.completedMediaBytes,
            bandwidthEstimate = bandwidthEstimate().takeIf { it > 0 },
            droppedVideoFrames = providerMetrics.droppedFrames,
            videoWidth = videoFormat?.width?.coerceAtLeast(0) ?: 0,
            videoHeight = videoFormat?.height?.coerceAtLeast(0) ?: 0,
            videoBitrate = videoFormat?.bitrate?.takeIf { it > 0 },
            videoFrameRate = videoFormat?.frameRate?.takeIf { it.isFinite() && it > 0 },
            renderedFirstFrame = providerMetrics.firstFrame,
        ))
    }

    val providerStateUpdateIntervalMs: Long
        get() = if (httpDataSourceFactory.runtimeSession != null) 250L else 1_000L

    fun closeProviderSession() {
        updateProviderState()
        httpDataSourceFactory.close()
        providerMetrics.selectSession()
    }

    fun providerSessionDiagnostics(): String? = httpDataSourceFactory.runtimeSession?.diagnostics()

    fun subtitleSession(stream: ResolvedVideoStream): PlaybackRuntimeSession? =
        httpDataSourceFactory.runtimeSession.takeIf { activeStream?.sessionDescriptor === stream.sessionDescriptor }

    fun load(
        targetPlayer: Player,
        stream: ResolvedVideoStream,
        mediaMetadata: MediaMetadata,
        mediaId: String,
        startPositionMs: Long,
        playWhenReady: Boolean,
    ) {
        val remote = targetPlayer.deviceInfo.playbackType == androidx.media3.common.DeviceInfo.PLAYBACK_TYPE_REMOTE
        require(!remote || stream.canPlayOnCast()) { "Media requires local playback" }
        updateProviderState()
        // Diagnostics are attached to the owned ExoPlayer, while the target can be a display/cast wrapper.
        player.recordPlaybackLoad(activeStream, stream)
        val previousStream = activeStream
        activeStream = stream
        val previousSession = try {
            httpDataSourceFactory.update(stream, activateSession = !remote)
        } catch (failure: Exception) {
            activeStream = previousStream
            throw failure
        }
        preparingProvider = true
        try {
            mediaSourceFactory.setLoadErrorHandlingPolicy(PlaybackLoadErrorHandlingPolicy(stream.provider))
            seeking = false
            providerMetrics.selectSession(player.videoDecoderCounters)
            httpDataSourceFactory.runtimeSession?.update(PlaybackRuntimeState(
                positionMs = startPositionMs.coerceAtLeast(0L),
                playWhenReady = playWhenReady,
                speed = targetPlayer.playbackParameters.speed,
                providerResolution = stream.selectedVideoHeight?.toString(),
                providerAudioId = stream.providerAudioId,
                manifestUrl = stream.url,
                qualityHeight = stream.selectedVideoHeight,
                completedMediaBytes = providerMetrics.completedMediaBytes,
                droppedVideoFrames = providerMetrics.droppedFrames,
            ))
            targetPlayer.prepareMediaItemForPlayback(
                providerMetrics.beginMediaItem(stream.toMediaItem(mediaMetadata, mediaId)),
                startPositionMs.coerceAtLeast(0L),
                playWhenReady,
            )
        } finally {
            preparingProvider = false
            previousSession?.close()
        }
        updateProviderState()
    }

    fun prepareLocalProviderSession(sourcePlayer: Player) {
        val stream = activeStream ?: return
        if (stream.sessionDescriptor == null || httpDataSourceFactory.runtimeSession != null) return
        httpDataSourceFactory.update(stream)?.close()
        providerMetrics.selectSession()
        httpDataSourceFactory.runtimeSession?.update(PlaybackRuntimeState(
            positionMs = sourcePlayer.currentPosition.coerceAtLeast(0L),
            playWhenReady = sourcePlayer.playWhenReady,
            speed = sourcePlayer.playbackParameters.speed,
            providerResolution = stream.selectedVideoHeight?.toString(),
            providerAudioId = stream.providerAudioId,
            manifestUrl = stream.url,
            qualityHeight = stream.selectedVideoHeight,
        ))
    }
}

internal fun Player.prepareMediaItemForPlayback(
    mediaItem: MediaItem,
    startPositionMs: Long,
    playWhenReady: Boolean,
) {
    this.playWhenReady = playWhenReady
    setMediaItem(mediaItem, startPositionMs.coerceAtLeast(0L))
    prepare()
}

private data class StreamRequestProperties(
    val userAgent: String,
    val headers: Map<String, String>,
    val session: PlaybackRuntimeSession? = null,
    val client: OkHttpClient,
    val cvhProgressiveUri: String? = null,
    val deferredSubtitles: Map<String, me.yummydroid.app.data.DeferredPlaybackSubtitle> = emptyMap(),
)

@OptIn(UnstableApi::class)
internal class StreamHttpDataSourceFactory(
    private val httpClient: OkHttpClient,
    stream: ResolvedVideoStream,
) : DataSource.Factory {
    @Volatile
    private var requestProperties = stream.requestProperties(httpClient)
    private var descriptor: PlaybackSessionDescriptor? = null
    val runtimeSession: PlaybackRuntimeSession? get() = requestProperties.session

    /** Caller closes the retired lease after replacing/cancelling the old media load. */
    fun update(stream: ResolvedVideoStream, activateSession: Boolean = true): PlaybackRuntimeSession? {
        val nextDescriptor = stream.sessionDescriptor.takeIf { activateSession }
        val previous = requestProperties.session
        val next = if (descriptor === nextDescriptor) previous else nextDescriptor?.open(httpClient)
        descriptor = nextDescriptor
        requestProperties = stream.requestProperties(httpClient, next)
        return previous.takeIf { it !== next }
    }

    fun close() {
        val previous = requestProperties.session
        descriptor = null
        requestProperties = requestProperties.copy(session = null)
        previous?.close()
    }

    override fun createDataSource(): DataSource {
        val properties = requestProperties
        val resolveHeaders = properties.headerResolver()
        val delegate = OkHttpDataSource.Factory(properties.client)
            .setUserAgent(properties.userAgent)
            .createDataSource()
        // HLS can reuse one DataSource. Read the originating lease for EVERY open,
        // never whichever new session happens to be current in this factory.
        val source = properties.cvhProgressiveUri?.let { CvhProgressiveDataSource(delegate, it) } ?: delegate
        val resolved = ResolvingDataSource(source) { dataSpec ->
            dataSpec.withRequestHeaders(resolveHeaders(dataSpec.uri.toString(), dataSpec.httpRequestHeaders))
        }
        return if (properties.deferredSubtitles.isEmpty()) resolved else {
            DeferredSubtitleDataSource(resolved, properties.deferredSubtitles, properties.session)
        }
    }

    internal fun requestHeadersResolver(): (String, Map<String, String>) -> Map<String, String> =
        requestProperties.headerResolver()
}

private fun StreamRequestProperties.headerResolver(): (String, Map<String, String>) -> Map<String, String> = { url, extra ->
    mergePlaybackRequestHeaders(headers, extra, session?.requestHeaders(url))
}

/** Pick the first HLS/DASH representation before Media3 requests any media segments. */
@OptIn(UnstableApi::class)
internal class PlaybackTrackSelector(context: Context) : DefaultTrackSelector(context) {
    override fun selectVideoTrack(
        mappedTrackInfo: MappedTrackInfo,
        rendererFormatSupports: Array<Array<IntArray>>,
        mixedMimeTypeSupports: IntArray,
        params: Parameters,
        selectedAudioLanguage: String?,
    ): android.util.Pair<ExoTrackSelection.Definition, Int>? {
        if (params.maxVideoHeight == Int.MAX_VALUE) {
            return super.selectVideoTrack(mappedTrackInfo, rendererFormatSupports, mixedMimeTypeSupports, params, selectedAudioLanguage)
        }
        val heights = buildSet<Int> {
            for (renderer in 0 until mappedTrackInfo.rendererCount) {
                if (mappedTrackInfo.getRendererType(renderer) != C.TRACK_TYPE_VIDEO) continue
                mappedTrackInfo.collectVideoHeights(renderer, this)
            }
        }
        val target = heights.selectForPreferredQuality(
            PreferredQuality.Auto, height = { it }, screenHeightPx = params.maxVideoHeight,
        )
        // Media3 still owns renderer, codec and audio compatibility. Only constrain this video selection.
        val fixed = params.buildUpon().clearViewportSizeConstraints()
            .setMinVideoSize(0, target ?: 0)
            .setMaxVideoSize(Int.MAX_VALUE, target ?: params.maxVideoHeight)
            .setForceHighestSupportedBitrate(true)
            .build()
        return super.selectVideoTrack(mappedTrackInfo, rendererFormatSupports, mixedMimeTypeSupports, fixed, selectedAudioLanguage)
    }

    private fun MappedTrackInfo.collectVideoHeights(renderer: Int, heights: MutableSet<Int>) {
        val groups = getTrackGroups(renderer)
        for (group in 0 until groups.length) {
            for (track in 0 until groups[group].length) {
                if (getTrackSupport(renderer, group, track) != C.FORMAT_HANDLED) continue
                val format = groups[group].getFormat(track)
                if (format.height > 0 && format.roleFlags and C.ROLE_FLAG_TRICK_PLAY == 0) heights.add(format.height)
            }
        }
    }
}

@OptIn(UnstableApi::class)
internal fun createVideoPlayer(
    context: Context,
    stream: ResolvedVideoStream,
    httpClient: OkHttpClient,
    renderersFactory: DefaultRenderersFactory,
    loadControl: DefaultLoadControl,
): ReusableVideoPlayer {
    val bandwidthMeter = DefaultBandwidthMeter.Builder(context)
        .setInitialBitrateEstimate(initialVideoBitrateEstimate(stream.availableQualities))
        .build()
    val trackSelector = PlaybackTrackSelector(context).apply {
        parameters = buildUponParameters()
            .setAllowInvalidateSelectionsOnRendererCapabilitiesChange(true)
            .setMaxVideoSize(Int.MAX_VALUE, Int.MAX_VALUE)
            .setMaxVideoBitrate(Int.MAX_VALUE)
            .build()
    }
    val httpDataSourceFactory = StreamHttpDataSourceFactory(httpClient, stream)
    val networkProgress = PlaybackNetworkProgress()
    val dataSourceFactory = DefaultDataSource.Factory(context, httpDataSourceFactory)
        .setTransferListener(networkProgress)

    val mediaSourceFactory = SubtitleMediaSourceFactory(dataSourceFactory)
        .setLoadErrorHandlingPolicy(PlaybackLoadErrorHandlingPolicy(stream.provider))
    val player = ExoPlayer.Builder(context, renderersFactory)
        .setMediaSourceFactory(mediaSourceFactory)
        .setBandwidthMeter(bandwidthMeter)
        .setTrackSelector(trackSelector)
        .setLoadControl(loadControl)
        .setWakeMode(C.WAKE_MODE_NETWORK)
        .build()
        .apply {
            setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(C.USAGE_MEDIA)
                    .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
                    .build(),
                true,
            )
            playWhenReady = false
            attachPlaybackLoadDiagnostics(networkProgress)
            if (me.yummydroid.app.BuildConfig.DEBUG) addAnalyticsListener(PlaybackAudioDiagnostics(this))
        }
    return ReusableVideoPlayer(player, httpDataSourceFactory, mediaSourceFactory, networkProgress) { bandwidthMeter.bitrateEstimate }
}

private fun ResolvedVideoStream.requestProperties(
    httpClient: OkHttpClient,
    session: PlaybackRuntimeSession? = null,
): StreamRequestProperties {
    val userAgent = headers.entries
        .firstOrNull { (name, _) -> name.equals("User-Agent", ignoreCase = true) }
        ?.value
        ?.takeIf(String::isNotBlank)
        ?: APP_USER_AGENT
    val requestHeaders = headers.filterKeys { name -> !name.isMedia3ManagedRequestHeader() }
    val cvhHost = if (provider == PlaybackProvider.Cvh) url.toHttpUrlOrNull()?.host else null
    val role = provider.yummyDashAudioRole(providerAudioId)
    return StreamRequestProperties(
        userAgent = userAgent,
        headers = requestHeaders,
        session = session,
        client = when {
            cvhHost != null -> httpClient.newBuilder().addInterceptor(CvhMediaResponseInterceptor(cvhHost)).build()
            role != null -> httpClient.newBuilder().apply {
                interceptors().add(0, YummyDashAudioInterceptor(url, role))
            }.build()
            else -> httpClient
        },
        cvhProgressiveUri = url.takeIf {
            cvhHost != null && mimeType?.substringBefore(';')?.trim().equals("video/mp4", ignoreCase = true)
        },
        deferredSubtitles = subtitles.mapNotNull { track -> track.deferredLoad?.let { track.uri to it } }.toMap(),
    )
}

private fun String.isMedia3ManagedRequestHeader(): Boolean {
    return equals("User-Agent", ignoreCase = true) || equals("Accept-Encoding", ignoreCase = true)
}

internal fun initialVideoBitrateEstimate(qualities: List<SourceQuality>): Long {
    val highestDeclaredBitrate = qualities.maxOfOrNull { it.bitrate.coerceAtLeast(0).toLong() } ?: 0L
    return (highestDeclaredBitrate * INITIAL_VIDEO_BITRATE_HEADROOM)
        .coerceIn(DEFAULT_INITIAL_VIDEO_BITRATE, MAX_INITIAL_VIDEO_BITRATE)
}

// PlaybackRequestHeaders.playback adds these browser defaults even to public direct URLs.
// The receiver issues its own requests. Never send provider headers or session details.
private val castOptionalHeaders = setOf(
    "accept", "accept-encoding", "accept-language", "user-agent", "origin", "referer",
    "sec-fetch-dest", "sec-fetch-mode", "sec-fetch-site",
)

internal fun ResolvedVideoStream.canPlayOnCast(): Boolean {
    if (provider == PlaybackProvider.Yummy || isBrowserFrame) return false
    if (url.startsWith("file:", true) || url.startsWith("content:", true)) return true
    return allowsDirectCastRequest()
}

private fun ResolvedVideoStream.allowsDirectCastRequest(): Boolean {
    // CVH validates the original browser identity and referer on its CDN.
    if (sessionDescriptor != null || provider == PlaybackProvider.Cvh) return false
    val media = url.toHttpUrlOrNull() ?: return false
    if (media.username.isNotEmpty() || media.password.isNotEmpty()) return false
    return headers.all { (name, value) -> value.isBlank() || name.trim().lowercase() in castOptionalHeaders }
}

private const val LOCAL_PLAYBACK_ONLY = "me.yummydroid.app.localPlaybackOnly"

internal fun MediaItem.requiresLocalPlayback(): Boolean =
    requestMetadata.extras?.getBoolean(LOCAL_PLAYBACK_ONLY) == true

internal fun ResolvedVideoStream.toMediaItem(
    mediaMetadata: MediaMetadata = MediaMetadata.EMPTY,
    mediaId: String = "",
): MediaItem {
    val mediaItemBuilder = MediaItem.Builder().setUri(url)
        .setMediaMetadata(mediaMetadata)
    if (!canPlayOnCast()) {
        // Keep only the decision on the item so later Media3 transfers can check it too.
        mediaItemBuilder.setRequestMetadata(
            MediaItem.RequestMetadata.Builder()
                .setExtras(Bundle().apply { putBoolean(LOCAL_PLAYBACK_ONLY, true) })
                .build(),
        )
    }
    if (mediaId.isNotBlank()) mediaItemBuilder.setMediaId(mediaId)
    mimeType?.let { mediaItemBuilder.setMimeType(it) }
    val subtitleConfigurations = subtitles.mapNotNull { it.toMedia3SubtitleConfiguration() }
    if (subtitleConfigurations.isNotEmpty()) {
        mediaItemBuilder.setSubtitleConfigurations(subtitleConfigurations)
    }
    return mediaItemBuilder.build()
}

// YummyPlayerView
@OptIn(UnstableApi::class)
internal class YummyPlayerView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : PlayerView(context, attrs, defStyleAttr) {
    private var localPlayback = true

    fun updateScreenAwakePolicy(isRemotePlayback: Boolean) {
        localPlayback = !isRemotePlayback
        refreshScreenAwake()
    }

    private fun refreshScreenAwake() {
        val active = player
        // Preserve the session through a rebuffer, but release the screen immediately
        // on pause, loss of audio focus, completion or a handoff to a receiver.
        keepScreenOn = localPlayback && active != null &&
            active.playWhenReady && active.playbackSuppressionReason == Player.PLAYBACK_SUPPRESSION_REASON_NONE &&
            (active.playbackState == Player.STATE_READY || active.playbackState == Player.STATE_BUFFERING)
    }

    private val screenAwakeListener = object : Player.Listener {
        override fun onPlaybackStateChanged(playbackState: Int) = refreshScreenAwake()

        override fun onPlaybackSuppressionReasonChanged(playbackSuppressionReason: Int) = refreshScreenAwake()

        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
            refreshScreenAwake()
        }
    }

    override fun setPlayer(player: Player?) {
        if (this.player === player) return
        this.player?.removeListener(screenAwakeListener)
        super.setPlayer(player)
        player?.addListener(screenAwakeListener)
        refreshScreenAwake()
    }
}

internal fun Player.hasActivePlaybackIntent(): Boolean =
    playWhenReady && (playbackState == Player.STATE_READY || playbackState == Player.STATE_BUFFERING)

// YummyRenderersFactory
@OptIn(UnstableApi::class)
internal class YummyRenderersFactory(
    context: Context,
    decoderMode: PlayerDecoderMode = PlayerDecoderMode.Auto,
    private val decorateAudioOutput: (AudioOutputProvider) -> AudioOutputProvider = { it },
) : SubtitleDelayRenderersFactory(context) {
    init {
        setEnableDecoderFallback(true)
        setMediaCodecSelector(decoderMode.mediaCodecSelector())
    }

    override fun buildAudioSink(
        context: Context,
        enableFloatOutput: Boolean,
        enableAudioTrackPlaybackParams: Boolean,
    ): AudioSink {
        val outputProvider = AudioTrackAudioOutputProvider.Builder(context)
            .setAudioOffloadSupportProvider { _, _ -> AudioOffloadSupport.DEFAULT_UNSUPPORTED }
            .build()
        val sink = DefaultAudioSink.Builder(context)
            .setEnableFloatOutput(enableFloatOutput)
            .setEnableAudioOutputPlaybackParameters(enableAudioTrackPlaybackParams)
            .setAudioOutputProvider(decorateAudioOutput(outputProvider))
            .build()
        return if (me.yummydroid.app.BuildConfig.DEBUG) sink.withPlaybackGainDiagnostics() else sink
    }
}

// State belonging to the Media3 view
internal inline fun <reified T> View.tagValue(tagId: Int): T? {
    return getTag(tagId) as? T
}

internal fun View.clearTagValue(tagId: Int) {
    setTag(tagId, null)
}

internal fun View.removeTaggedRunnable(tagId: Int) {
    tagValue<Runnable>(tagId)?.let(::removeCallbacks)
    clearTagValue(tagId)
}
