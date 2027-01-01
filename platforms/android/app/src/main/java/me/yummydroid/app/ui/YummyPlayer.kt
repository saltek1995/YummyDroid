package me.yummydroid.app.ui

import android.annotation.SuppressLint
import android.graphics.Color
import android.os.Looper
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.annotation.OptIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.SimpleBasePlayer
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.PlayerView
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import me.yummydroid.app.PlaybackFailureKind
import me.yummydroid.app.data.DEFAULT_SITE_BASE_URL
import me.yummydroid.app.data.PlayerWebPolicy
import me.yummydroid.app.data.PreferredQuality
import me.yummydroid.app.data.VideoVariant
import me.yummydroid.app.player.VideoPhase
import me.yummydroid.app.player.YummyFrameProtocol
import me.yummydroid.app.player.YummyFrameSession
import me.yummydroid.app.playbackScreenHeightPx
import okhttp3.HttpUrl

/** The site player owns decoding and track selection. Media3 owns the application controls. */
@OptIn(UnstableApi::class)
internal class YummyPlayer(
    private var url: String,
    videoId: Long,
    startMs: Long,
    durationSeconds: Int?,
    play: Boolean,
    quality: PreferredQuality,
    speed: Float,
    siteBaseUrl: String = DEFAULT_SITE_BASE_URL,
    private val resourceResponse: (String) -> WebResourceResponse? = PlayerWebPolicy::blockedResponse,
) : SimpleBasePlayer(Looper.getMainLooper()) {
    constructor(binding: NativeVideoPlayerRuntimeBinding) : this(
        binding.stream.url, binding.currentVideo.id, binding.startPositionMs,
        binding.currentVideo.durationSeconds, binding.shouldPlayOnLoad(),
        binding.playbackPreferredQuality, binding.settings.playerSpeed.value,
        binding.stream.headers["Referer"] ?: DEFAULT_SITE_BASE_URL,
    )

    private var item = MediaItem.Builder().setMediaId("video:$videoId").build()
    private var frame: WebView? = null
    val videoView: View? get() = frame
    private val session = YummyFrameSession(
        startMs, durationSeconds, play, quality, speed, siteBaseUrl,
        screenHeightPx = { frame?.let { playbackScreenHeightPx(it.context) } },
        nowMs = SystemClock::elapsedRealtime,
        send = { frame?.evaluateJavascript(it, null) },
        onAdChanged = ::setAdVisibility,
    )
    private var metadata by mutableStateOf(session.frameMetadata.value)
    val audioLabel get() = metadata.audioLabel
    val currentHeight get() = metadata.currentHeight
    val preferredQuality get() = metadata.preferredQuality
    private var released = false
    private var error: PlaybackException? = null
    private var pitch = 1f

    fun waitingForAd(nowMs: Long) = session.waitingForAd(nowMs)
    fun controllerVideo(video: VideoVariant) = metadata.controllerVideo(video)

    override fun getState(): State {
        val snapshot = session.state.value
        val state = when (snapshot.phase) {
            VideoPhase.Failed -> STATE_IDLE
            VideoPhase.Ended -> STATE_ENDED
            VideoPhase.Opening, VideoPhase.Buffering -> STATE_BUFFERING
            VideoPhase.Playing, VideoPhase.Paused, VideoPhase.Suppressed -> STATE_READY
        }
        return State.Builder()
            .setAvailableCommands(COMMANDS)
            .setPlaylist(listOf(MediaItemData.Builder(item.mediaId)
                .setMediaItem(item)
                .setIsSeekable(true)
                .setDurationUs(if (snapshot.durationMs > 0) snapshot.durationMs * 1000 else C.TIME_UNSET)
                .build()))
            .setPlaybackState(state)
            .setPlayWhenReady(session.playWhenReady, PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)
            .setIsLoading(state == STATE_BUFFERING)
            .setPlaybackParameters(PlaybackParameters(snapshot.speed, pitch))
            .setContentPositionMs { session.state.value.positionMs }
            .setContentBufferedPositionMs { session.bufferedPositionMs.coerceAtLeast(session.state.value.positionMs) }
            .setTotalBufferedDurationMs { (session.bufferedPositionMs - session.state.value.positionMs).coerceAtLeast(0) }
            .setPlayerError(error)
            .build()
    }

    override fun handleSetPlayWhenReady(playWhenReady: Boolean): ListenableFuture<*> {
        session.requestPlayback(playWhenReady)
        return Futures.immediateVoidFuture()
    }

    override fun handleSeek(mediaItemIndex: Int, positionMs: Long, seekCommand: Int): ListenableFuture<*> {
        session.seekTo(positionMs)
        return Futures.immediateVoidFuture()
    }

    override fun handleSetPlaybackParameters(playbackParameters: PlaybackParameters): ListenableFuture<*> {
        pitch = playbackParameters.pitch
        session.setSpeed(playbackParameters.speed)
        return Futures.immediateVoidFuture()
    }

    val hasEnded get() = playbackState == STATE_ENDED

    val canSelectAudio get() = !released && error == null && frame != null && session.canSelectAudio

    fun selectAudio(video: VideoVariant, studio: String) {
        if (!session.selectAudio(studio)) return fail()
        url = video.url
        item = MediaItem.Builder().setMediaId("video:${video.id}").build()
        invalidateState()
    }

    fun selectQuality(quality: PreferredQuality) {
        session.selectQuality(quality)
        metadata = session.frameMetadata.value
    }

    @Composable
    fun selection(binding: NativeVideoPlayerRuntimeBinding, texts: PlayerControlTexts): NativePlayerSelectionSnapshot {
        val qualities = metadata.qualities
        val options = remember(qualities) {
            if (qualities.isEmpty()) emptyList() else listOf(
                QualityOption(null, -1, "Auto", 0, 0, "auto", preferredQuality = PreferredQuality.Auto),
            ) + qualities.sourceQualityOptions()
        }
        val voices = remember(binding.groups, binding.selectedVideo, texts) {
            playerVoiceSelectionOptions(binding.groups, binding.selectedVideo, texts)
        }
        val key = metadata.preferredQuality.height?.let { "height:$it" } ?: "auto"
        return NativePlayerSelectionSnapshot(
            tracks = Tracks.EMPTY, playbackSourceOptions = binding.sourceOptions,
            subtitleOptions = emptyList(), subtitlesLoading = false, voiceOptions = voices,
            qualityOptions = options, selectedQualityKey = key, selectedSubtitleKey = SUBTITLE_OFF_KEY,
            streamSelectedQualityKey = key, onTracksChanged = {}, onSelectedQualityKeyChanged = {},
            onSelectedSubtitleKeyChanged = {}, onControllerSelectedSubtitleKeyChanged = {},
        )
    }

    fun attach(view: PlayerView) {
        if (released || error != null) return
        val host = view.overlayFrameLayout ?: return fail()
        val web = frame ?: openFrame(view) ?: return
        if (web.parent !== host) {
            (web.parent as? ViewGroup)?.removeView(web)
            host.addView(web, 0, ViewGroup.LayoutParams(-1, -1))
        }
    }

    private fun openFrame(view: PlayerView): WebView? {
        try {
            if (WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)) {
                val web = WebView(view.context)
                frame = web
                web.configurePlayer()
                WebViewCompat.addWebMessageListener(web, "YummyEvents", setOf(session.siteOrigin)) {
                        source, message, _, mainFrame, _ ->
                    if (mainFrame && source === web && frame === web) message.data?.let(::receive)
                }
                web.loadDataWithBaseURL(session.siteBaseUrl, YummyFrameProtocol.frameHtml(frameUrl()), "text/html", "UTF-8", null)
                return web
            }
        } catch (_: RuntimeException) {
            frame?.let { destroyFrame(it, rendererGone = false) }
        }
        view.post { fail() }
        return null
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun WebView.configurePlayer() {
        setBackgroundColor(Color.BLACK)
        isFocusable = false
        isFocusableInTouchMode = false
        settings.javaScriptEnabled = true
        settings.domStorageEnabled = true
        PlayerWebPolicy.configure(this)
        settings.mediaPlaybackRequiresUserGesture = false
        webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) =
                PlayerWebPolicy.blockNavigation(request) || request.url.scheme != "https" ||
                    request.url.host != "yummyplayer.me" || request.url.port !in listOf(-1, 443)

            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest) =
                resourceResponse(request.url.toString())

            override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail?): Boolean {
                if (frame === view) {
                    destroyFrame(view, rendererGone = true)
                    fail()
                }
                return true
            }
        }
    }

    private fun setAdVisibility(inAd: Boolean) {
        frame?.let { view ->
            view.alpha = if (inAd) 0f else 1f
            if (WebViewFeature.isFeatureSupported(WebViewFeature.MUTE_AUDIO)) {
                WebViewCompat.setAudioMuted(view, inAd)
            }
        }
    }

    private fun fail() {
        if (released || error != null) return
        session.fail()
        val code = if (session.failure.kind == PlaybackFailureKind.SourceUnavailable) {
            PlaybackException.ERROR_CODE_IO_UNSPECIFIED
        } else PlaybackException.ERROR_CODE_UNSPECIFIED
        error = PlaybackException("YummyPlayer", null, code)
        invalidateState()
    }

    internal fun receive(message: String) {
        if (released || error != null) return
        session.receive(message)
        if (session.state.value.phase == VideoPhase.Failed) return fail()
        metadata = session.frameMetadata.value
        invalidateState()
    }

    private fun destroyFrame(view: WebView, rendererGone: Boolean) {
        frame = null
        (view.parent as? ViewGroup)?.removeView(view)
        if (!rendererGone) view.stopLoading()
        view.destroy()
    }

    override fun handleRelease(): ListenableFuture<*> {
        released = true
        frame?.let { destroyFrame(it, rendererGone = false) }
        return Futures.immediateVoidFuture()
    }

    internal fun frameUrl(): HttpUrl = session.frameUrl(url)

    companion object {
        private val COMMANDS = Player.Commands.Builder().addAll(
            COMMAND_RELEASE, COMMAND_PLAY_PAUSE, COMMAND_GET_CURRENT_MEDIA_ITEM, COMMAND_GET_TIMELINE,
            COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM, COMMAND_SEEK_TO_DEFAULT_POSITION,
            COMMAND_SEEK_BACK, COMMAND_SEEK_FORWARD, COMMAND_SET_SPEED_AND_PITCH,
        ).build()
    }
}
