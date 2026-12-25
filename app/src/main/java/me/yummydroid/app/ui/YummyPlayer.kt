package me.yummydroid.app.ui

import android.annotation.SuppressLint
import android.graphics.Color
import android.os.Looper
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceRequest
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
import me.yummydroid.app.data.DEFAULT_SITE_BASE_URL
import me.yummydroid.app.data.KNOWN_YUMMY_SITE_DOMAINS
import me.yummydroid.app.data.PlayerWebPolicy
import me.yummydroid.app.data.PreferredQuality
import me.yummydroid.app.data.SourceQuality
import me.yummydroid.app.data.VideoSkipKind
import me.yummydroid.app.data.VideoSkipSegment
import me.yummydroid.app.data.VideoVariant
import me.yummydroid.app.data.normalizedSkipSegments
import me.yummydroid.app.data.urlOrigin
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.json.JSONArray
import org.json.JSONObject

/** The site player owns decoding and track selection. Media3 owns the application controls. */
@OptIn(UnstableApi::class)
internal class YummyPlayer(
    private val url: String,
    videoId: Long,
    startMs: Long,
    durationSeconds: Int?,
    play: Boolean,
    quality: PreferredQuality,
    speed: Float,
    private val siteBaseUrl: String = DEFAULT_SITE_BASE_URL,
) : SimpleBasePlayer(Looper.getMainLooper()) {
    constructor(binding: NativeVideoPlayerRuntimeBinding) : this(
        binding.stream.url, binding.currentVideo.id, binding.startPositionMs,
        binding.currentVideo.durationSeconds, binding.playWhenReady,
        binding.playbackPreferredQuality, binding.settings.playerSpeed.value,
        binding.stream.headers["Referer"]?.takeIf { it in KNOWN_YUMMY_SITE_DOMAINS } ?: DEFAULT_SITE_BASE_URL,
    )

    private val siteOrigin = requireNotNull(siteBaseUrl.urlOrigin())
    private val item = MediaItem.Builder().setMediaId("video:$videoId").build()
    private var frame: WebView? = null
    val videoView: View? get() = frame
    var audioLabel: String? = null
        private set
    var currentHeight: Int = 0
        private set
    private var released = false
    private var ready = false
    private var adStartedAtMs: Long? = null
    private val inAd get() = adStartedAtMs != null
    // A lost ad-end event must not disable failure recovery indefinitely.
    fun waitingForAd(nowMs: Long): Boolean = adStartedAtMs?.let { nowMs - it < 120_000L } == true
    private var wanted = play
    private var position = startMs.coerceAtLeast(0)
    private var buffered = position
    private var duration = durationSeconds?.takeIf { it > 0 }?.times(1000L) ?: C.TIME_UNSET
    private var state = if (play) STATE_BUFFERING else STATE_READY
    private var error: PlaybackException? = null
    private var parameters = PlaybackParameters(speed)
    private var selected by mutableStateOf(quality)
    private var heights by mutableStateOf(emptyList<Int>())
    private var segments by mutableStateOf(emptyList<VideoSkipSegment>())
    private var seekPendingUntil = 0L

    // The frame knows the timings for this cut. Keep catalogue timings for missing kinds.
    fun controllerVideo(video: VideoVariant): VideoVariant {
        if (segments.isEmpty()) return video
        val fallback = video.skipSegments.filter { entry -> segments.none { it.kind == entry.kind } }
        val timings = if (fallback.isEmpty()) segments else (segments + fallback).normalizedSkipSegments()
        return video.copy(skipSegments = timings)
    }

    private fun JSONArray.skipSegments(): List<VideoSkipSegment> {
        val limit = duration.takeIf { it > 0 } ?: Long.MAX_VALUE
        return buildList {
            for (index in 0 until length()) {
                val range = optJSONObject(index) ?: continue
                val kind = VideoSkipKind.entries.find { it.title == range.optString("kind") } ?: continue
                val start = range.milliseconds("start") ?: continue
                val end = range.milliseconds("end") ?: continue
                add(VideoSkipSegment(kind, start, end.coerceAtMost(limit)))
            }
        }.normalizedSkipSegments()
    }

    override fun getState(): State = State.Builder()
        .setAvailableCommands(COMMANDS)
        .setPlaylist(listOf(MediaItemData.Builder(item.mediaId)
            .setMediaItem(item)
            .setIsSeekable(true)
            .setDurationUs(if (duration == C.TIME_UNSET) C.TIME_UNSET else duration * 1000)
            .build()))
        .setPlaybackState(state)
        .setPlayWhenReady(wanted, PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)
        .setIsLoading(state == STATE_BUFFERING)
        .setPlaybackParameters(parameters)
        .setContentPositionMs { position }
        .setContentBufferedPositionMs { buffered.coerceAtLeast(position) }
        .setTotalBufferedDurationMs { (buffered - position).coerceAtLeast(0) }
        .setPlayerError(error)
        .build()

    override fun handleSetPlayWhenReady(playWhenReady: Boolean): ListenableFuture<*> {
        wanted = playWhenReady
        if (error == null && state != STATE_ENDED) {
            state = if (wanted) STATE_BUFFERING else STATE_READY
        }
        sendIntent()
        return Futures.immediateVoidFuture()
    }

    private fun sendIntent() = send(if (wanted) "playback.play" else "playback.pause")

    override fun handleSeek(mediaItemIndex: Int, positionMs: Long, seekCommand: Int): ListenableFuture<*> {
        position = positionMs.coerceAtLeast(0)
        seekPendingUntil = Long.MAX_VALUE
        if (state == STATE_ENDED) state = if (wanted) STATE_BUFFERING else STATE_READY
        if (ready && !inAd) sendSeek()
        return Futures.immediateVoidFuture()
    }

    private fun sendSeek() {
        seekPendingUntil = SystemClock.elapsedRealtime() + 3000L
        send("playback.seek", "to", position / 1000.0)
    }

    override fun handleSetPlaybackParameters(playbackParameters: PlaybackParameters): ListenableFuture<*> {
        parameters = playbackParameters
        if (ready && !inAd) send("playback.setRate", "rate", parameters.speed)
        return Futures.immediateVoidFuture()
    }

    fun selectQuality(quality: PreferredQuality) {
        selected = quality.takeIf { it.height in heights } ?: PreferredQuality.Auto
        if (!inAd) send("source.setQuality", "height", selected.height ?: "auto")
    }

    private fun send(type: String, key: String? = null, value: Any? = null) {
        val message = JSONObject().put("type", type)
        if (key != null) message.put("data", JSONObject().put(key, value))
        frame?.evaluateJavascript("window.sendToPlayer && sendToPlayer($message)", null)
    }

    @Composable
    fun selection(binding: NativeVideoPlayerRuntimeBinding, texts: PlayerControlTexts): NativePlayerSelectionSnapshot {
        val options = remember(heights) {
            if (heights.isEmpty()) emptyList() else listOf(
                QualityOption(null, -1, "Auto", 0, 0, "auto", preferredQuality = PreferredQuality.Auto),
            ) + heights.map { SourceQuality(height = it) }.sourceQualityOptions()
        }
        val voices = remember(binding.groups, binding.selectedVideo, texts) {
            playerVoiceSelectionOptions(binding.groups, binding.selectedVideo.groupKey, binding.selectedVideo, texts)
        }
        val key = selected.height?.let { "height:$it" } ?: "auto"
        return NativePlayerSelectionSnapshot(
            tracks = Tracks.EMPTY, playbackSourceOptions = binding.sourceOptions,
            subtitleOptions = emptyList(), subtitlesLoading = false, voiceOptions = voices,
            qualityOptions = options, selectedQualityKey = key, selectedSubtitleKey = SUBTITLE_OFF_KEY,
            streamSelectedQualityKey = key, onTracksChanged = {}, onSelectedQualityKeyChanged = {},
            onSelectedSubtitleKeyChanged = {}, onControllerSelectedSubtitleKeyChanged = {},
        )
    }

    @SuppressLint("SetJavaScriptEnabled")
    fun attach(view: PlayerView) {
        if (released || error != null) return
        val host = view.overlayFrameLayout ?: return fail()
        val web = frame ?: try {
            WebView(view.context).apply {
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
                        PlayerWebPolicy.blockedResponse(request.url.toString())

                    override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                        (view.parent as? ViewGroup)?.removeView(view)
                        if (frame === view) {
                            frame = null
                            fail()
                        }
                        return true
                    }
                }
            }.also { webView ->
                frame = webView
                check(WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER))
                WebViewCompat.addWebMessageListener(webView, "YummyEvents", setOf(siteOrigin)) {
                        _, message, _, mainFrame, _ ->
                    if (mainFrame && frame === webView) message.data?.let(::receive)
                }
                webView.loadDataWithBaseURL(siteBaseUrl, frameHtml(), "text/html", "UTF-8", null)
            }
        } catch (_: RuntimeException) {
            view.post { fail() }
            return
        }
        if (web.parent !== host) {
            (web.parent as? ViewGroup)?.removeView(web)
            host.addView(web, 0, ViewGroup.LayoutParams(-1, -1))
        }
    }

    private fun fail() {
        if (released || error != null) return
        state = STATE_IDLE
        error = PlaybackException("YummyPlayer", null, PlaybackException.ERROR_CODE_IO_UNSPECIFIED)
        invalidateState()
    }

    internal fun receive(message: String) {
        if (released || error != null) return
        val event = runCatching { JSONObject(message) }.getOrNull() ?: return
        val type = event.optString("type")
        if (type == "ad") {
            when (event.optString("phase")) {
                "started" -> {
                    if (inAd || state == STATE_ENDED) return
                    adStartedAtMs = SystemClock.elapsedRealtime()
                    ready = false
                    state = if (wanted) STATE_BUFFERING else STATE_READY
                }
                "ended" -> {
                    if (!inAd) return
                    adStartedAtMs = null
                    // The provider resumes automatically, even if the user paused during the break.
                    if (!wanted) sendIntent()
                }
                else -> return
            }
            frame?.let { view ->
                view.alpha = if (inAd) 0f else 1f
                if (WebViewFeature.isFeatureSupported(WebViewFeature.MUTE_AUDIO)) {
                    WebViewCompat.setAudioMuted(view, inAd)
                }
            }
            invalidateState()
            return
        }
        // Never feed ad time, duration, errors, or completion into the episode lifecycle.
        if (inAd) return
        when (type) {
            "error" -> return fail()
            "ended" -> {
                if (!ready) return
                if (duration > 0) position = duration
                state = STATE_ENDED
            }
            "ready" -> sendIntent()
            "state" -> {
                if (state == STATE_ENDED || !event.optBoolean("ready")) return
                audioLabel = event.optString("audio").takeIf { it.isNotBlank() }
                currentHeight = event.optInt("height")
                val qualities = event.optJSONArray("heights")
                if (qualities != null) {
                    heights = List(qualities.length()) { qualities.optInt(it) }
                        .filter { it > 0 && PreferredQuality.fromHeight(it) != null }.distinct().sortedDescending()
                }
                event.milliseconds("duration")?.takeIf { it > 0 }?.let { duration = it }
                event.optJSONArray("segments")?.let { segments = it.skipSegments() }
                if (!ready) {
                    ready = true
                    if (seekPendingUntil != 0L) sendSeek()
                    send("playback.setRate", "rate", parameters.speed)
                    selectQuality(selected)
                    if (!wanted) sendIntent()
                }
                event.milliseconds("time")?.let { time ->
                    // A snapshot requested before a seek can arrive after the local timeline moved.
                    if (SystemClock.elapsedRealtime() >= seekPendingUntil || kotlin.math.abs(time - position) < 2000) {
                        seekPendingUntil = 0L
                        position = time
                    }
                }
                buffered = event.milliseconds("buffered") ?: position
                state = if (wanted && (event.optBoolean("buffering") || event.optBoolean("paused"))) {
                    STATE_BUFFERING
                } else STATE_READY
            }
            else -> return
        }
        invalidateState()
    }

    override fun handleRelease(): ListenableFuture<*> {
        released = true
        frame?.let {
            (it.parent as? ViewGroup)?.removeView(it)
            it.stopLoading()
            it.destroy()
        }
        frame = null
        return Futures.immediateVoidFuture()
    }

    internal fun frameUrl(): HttpUrl {
        val source = url.toHttpUrl()
        return source.newBuilder().query(null).fragment(null).apply {
            for (name in listOf("default_audio", "default_subs", "opening", "openings", "ending", "endings")) {
                source.queryParameter(name)?.let { addQueryParameter(name, it) }
            }
            addQueryParameter("parent_origin", siteOrigin)
            addQueryParameter("chrome", "hidden")
            // chrome only controls the bottom bar. Disable overlays before the first frame.
            addQueryParameter(
                "hide",
                "controlBar,centerPlayButton,loadingOverlay,mobileSeekOverlay,emptyState," +
                    "audioSelector,episodeSelector,autoNextToggle",
            )
            val disabled = "autoNextEpisode,autoSkip,segmentSkip,hotkeys,pip,previewScreen"
            addQueryParameter("disable", if (wanted) disabled else "$disabled,autoplay")
            if (wanted) addQueryParameter("enable", "autoplay")
            addQueryParameter("start_from", (position / 1000.0).toString())
        }.build()
    }

    private fun frameHtml(): String {
        return """
            <!doctype html><meta name="viewport" content="width=device-width,initial-scale=1">
            <style>body{margin:0;background:#000}iframe{position:fixed;inset:0;width:100%;height:100%;border:0;pointer-events:none}</style>
            <iframe allow="autoplay; encrypted-media" tabindex="-1"></iframe>
            <script>
            const player = document.querySelector('iframe'), originUrl = 'https://yummyplayer.me';
            window.sendToPlayer = message => player.contentWindow.postMessage(message, originUrl);
            let generation = 0;
            const snapshot = () => sendToPlayer({type:'state.get', id:String(generation)});
            window.addEventListener('message', event => {
              if (event.source !== player.contentWindow || event.origin !== originUrl || !event.data) return;
              const {type, data} = event.data;
              if (type === 'ready') {
                clearInterval(window.snapshotTimer);
                window.snapshotTimer = setInterval(snapshot, 500);
              }
              if (type === 'ad' && data) {
                generation++;
                YummyEvents.postMessage(JSON.stringify({type, phase:data.phase}));
              } else if (type === 'state' && data && event.data.id === String(generation)) {
                const {ready, paused, buffering, time, duration, buffered, quality} = data;
                YummyEvents.postMessage(JSON.stringify({type, ready, paused, buffering, time, duration,
                  buffered, segments: data.segments, audio: data.audio && data.audio.label, height: quality && quality.height,
                  heights: quality && quality.available}));
              } else if (['ready','error','ended'].includes(type)) {
                YummyEvents.postMessage(JSON.stringify({type}));
              }
            });
            player.src = ${JSONObject.quote(frameUrl().toString())};
            </script>
        """.trimIndent()
    }

    companion object {
        private val COMMANDS = Player.Commands.Builder().addAll(
            COMMAND_RELEASE, COMMAND_PLAY_PAUSE, COMMAND_GET_CURRENT_MEDIA_ITEM, COMMAND_GET_TIMELINE,
            COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM, COMMAND_SEEK_TO_DEFAULT_POSITION,
            COMMAND_SEEK_BACK, COMMAND_SEEK_FORWARD, COMMAND_SET_SPEED_AND_PITCH,
        ).build()

        private fun JSONObject.milliseconds(key: String) =
            optDouble(key).takeIf { it.isFinite() && it >= 0 }?.let { (it * 1000).toLong() }
    }
}
