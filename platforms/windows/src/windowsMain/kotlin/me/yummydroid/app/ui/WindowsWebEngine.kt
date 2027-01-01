package me.yummydroid.app.ui

import com.sun.jna.Callback
import com.sun.jna.Library
import com.sun.jna.Native
import com.sun.jna.Pointer
import com.sun.jna.WString
import java.io.File
import java.lang.ref.Reference
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit
import me.yummydroid.app.PlaybackFailure
import me.yummydroid.app.PlaybackFailureKind
import me.yummydroid.app.data.PlaybackProvider
import me.yummydroid.app.data.PlaybackUrlPolicy
import me.yummydroid.app.data.PreferredQuality
import me.yummydroid.app.data.VideoVariant
import me.yummydroid.app.player.PlayerSelection
import me.yummydroid.app.player.VideoEngine
import me.yummydroid.app.player.VideoInput
import me.yummydroid.app.player.VideoPhase
import me.yummydroid.app.player.YummyFrameProtocol
import me.yummydroid.app.player.YummyFrameSession
import me.yummydroid.app.player.yummyVoiceSwitch

/** One browser per attempt. Native callbacks never wait for the UI or ydClose. */
internal class WindowsWebEngine(
    input: VideoInput,
    provider: PlaybackProvider,
    quality: PreferredQuality,
    siteBase: String,
    screenHeightPx: Int?,
    playWhenReady: Boolean = true,
    durationSeconds: Int? = null,
    loadApi: () -> WindowsWebApi = { windowsWebApi },
) : VideoEngine, DesktopVideoGeometry, DesktopPlaybackFailure {
    override val failure: PlaybackFailure get() = session.failure
    override val videoAspect = kotlinx.coroutines.CompletableDeferred<Double>()

    init {
        require(provider == PlaybackProvider.Yummy)
    }

    private val api by lazy(loadApi)
    private val session = YummyFrameSession(
        input.startMs, durationSeconds, playWhenReady, quality, input.speed, siteBase,
        screenHeightPx = { screenHeightPx },
        nowMs = { System.nanoTime() / 1_000_000L },
        send = ::send,
        onAdChanged = ::onAdChanged,
        applyVolume = { send("window.sendToPlayer && sendToPlayer({type:'yd-volume',percent:$it})") },
    )
    override val state = session.state
    val frameMetadata = session.frameMetadata
    private val worker = ScheduledThreadPoolExecutor(1) { task ->
        Thread(task, "YummyDroid-WebView2").apply { isDaemon = true }
    }.apply { setExecuteExistingDelayedTasksAfterShutdownPolicy(false) }
    @Volatile private var closed = false
    private var frameUrl = input.location
    @Volatile private var selectableFrame: String? = null
    @Volatile private var audioQueued = false
    private var parent: Pointer? = null
    private var handle: Pointer? = null
    private var listener: WindowsWebApi.Listener? = null
    private var timeout: ScheduledFuture<*>? = null
    private var generation = 0L

    @Synchronized
    private fun submit(action: () -> Unit) {
        if (closed) return
        worker.execute {
            if (!closed && state.value.phase != VideoPhase.Failed) {
                runCatching(action).onFailure { fail() }
                selectableFrame = frameUrl.takeIf { session.canSelectAudio }
            }
        }
    }

    fun attach(hwnd: Pointer, width: Int, height: Int) = submit {
        if (parent != hwnd) {
            release()
            val url = requireNotNull(desktopWebUri(frameUrl)).toASCIIString()
            val html = YummyFrameProtocol.frameHtml(session.frameUrl(url))
            val currentGeneration = generation
            val callback = WindowsWebApi.Listener { value ->
                val message = value.toString()
                if (message.length <= 64 * 1024) submit {
                    if (generation == currentGeneration) receive(message)
                }
            }
            val directory = File(desktopPlatform.shelfDirectory.parentFile, "WebView2/Player")
            listener = callback
            parent = hwnd
            handle = checkNotNull(api.ydCreateWithFilter(
                hwnd, WString(directory.absolutePath),
                WString("${session.siteOrigin}/__yummydroid_frame.html"),
                WString(html), WString(yummyBridge(session.siteOrigin, state.value.volume)), 0, null, callback, playbackRequestFilter,
            ))
            waitForMedia()
        }
        handle?.let { api.ydBounds(it, 0, 0, width.coerceAtLeast(0), height.coerceAtLeast(0)) }
    }

    fun detach() = submit { release() }

    private fun waitForMedia(timeoutMs: Long = 45_000L) {
        timeout?.cancel(false)
        timeout = worker.schedule({
            if (!closed && !session.ready) fail(PlaybackFailureKind.BufferingTimeout)
        }, timeoutMs, TimeUnit.MILLISECONDS)
    }

    private fun onAdChanged(active: Boolean) {
        handle?.let { api.ydAd(it, if (active) 1 else 0) }
        if (active) waitForMedia(YummyFrameSession.AD_TIMEOUT_MS) else waitForMedia()
    }

    override fun play() = submit { session.requestPlayback(true) }
    override fun pause() = submit { session.requestPlayback(false) }
    override fun seekTo(positionMs: Long) = submit { session.seekTo(positionMs) }
    override fun setSpeed(speed: Float) = submit { session.setSpeed(speed) }
    override fun setVolume(percent: Int) = submit { session.setVolume(percent) }

    fun selectQuality(quality: PreferredQuality): Boolean {
        if (closed || state.value.phase == VideoPhase.Failed || state.value.phase == VideoPhase.Ended) return false
        submit { session.selectQuality(quality) }
        return true
    }

    @Synchronized
    fun selectVoice(current: VideoVariant, change: PlayerSelection): Boolean {
        if (closed || audioQueued) return false
        val studio = yummyVoiceSwitch(current, selectableFrame ?: return false, change) ?: return false
        // Reserve the slot before dispatch. Only the worker touches the frame session.
        audioQueued = true
        submit {
            selectableFrame = null
            if (session.selectAudio(studio)) frameUrl = change.video.url
            else fail(PlaybackFailureKind.SourceUnavailable)
            audioQueued = false
        }
        return true
    }

    private fun send(script: String) {
        handle?.let { api.ydEval(it, WString(script)) }
    }

    private fun receive(message: String) {
        if (message.startsWith("yd-video-size:")) {
            val dimensions = message.removePrefix("yd-video-size:")
            val width = dimensions.substringBefore(':').toIntOrNull() ?: return
            val height = dimensions.substringAfter(':', "").toIntOrNull() ?: return
            if (width in 1..16384 && height in 1..16384) {
                session.observeVideoHeight(height)
                videoAspect.complete(width.toDouble() / height)
            }
            return
        }
        session.receive(message)
        if (state.value.phase == VideoPhase.Failed) release()
        else if (session.ready) {
            timeout?.cancel(false)
            timeout = null
        }
    }

    private fun fail(kind: PlaybackFailureKind = PlaybackFailureKind.PlayerError) {
        session.fail(kind)
        release()
    }

    private fun release() {
        timeout?.cancel(false)
        timeout = null
        generation++
        val old = handle
        parent = null
        handle = null
        session.detachFrame()
        if (old != null) api.ydClose(old)
        Reference.reachabilityFence(listener)
        listener = null
    }

    @Synchronized
    override fun close() {
        if (closed) return
        closed = true
        worker.execute { release() }
        worker.shutdown()
    }
}

// Keep a strong reference for JNA. This runs on the browser thread for every frame resource.
private val playbackRequestFilter = WindowsWebApi.RequestFilter { url ->
    if (PlaybackUrlPolicy.isAdvertising(url.toString())) 1 else 0
}

// The WebView host only accepts messages from the wrapper document. Forward the
// intrinsic dimensions of its direct video frame without exposing the host to frames.
private fun yummyBridge(siteOrigin: String, volume: Int) = """
    if (window === window.top) {
        window.YummyEvents = window.chrome.webview;
        window.addEventListener('message', event => {
            if (event.data?.type !== 'yd-video-size') return;
            const frame = document.querySelector('iframe');
            if (!frame || event.source !== frame.contentWindow || event.origin !== new URL(frame.src).origin) return;
            const {width, height} = event.data;
            if (Number.isInteger(width) && Number.isInteger(height))
                window.YummyEvents.postMessage('yd-video-size:' + width + ':' + height);
        });
    } else if (window.parent === window.top && location.origin === 'https://yummyplayer.me') {
        let level = $volume / 100;
        const applyVolume = video => {
            if (video instanceof HTMLVideoElement && video.volume !== level) video.volume = level;
        };
        window.addEventListener('message', event => {
            if (event.source !== window.parent || event.origin !== '$siteOrigin' || event.data?.type !== 'yd-volume') return;
            const percent = event.data.percent;
            if (!Number.isInteger(percent) || percent < 0 || percent > 100) return;
            level = percent / 100;
            document.querySelectorAll('video').forEach(applyVolume);
        });
        document.addEventListener('loadedmetadata', event => applyVolume(event.target), true);
        document.addEventListener('playing', event => applyVolume(event.target), true);
        let reportedWidth = 0, reportedHeight = 0;
        const reportSize = event => {
            const v = event.target;
            if (!(v instanceof HTMLVideoElement) || v.readyState < v.HAVE_CURRENT_DATA) return;
            const width = v.videoWidth, height = v.videoHeight;
            if (!width || !height) return;
            // A rendition can change in place without replacing the element or firing "playing".
            if (event.type === 'timeupdate' && reportedWidth === width && reportedHeight === height) return;
            // The page can preload another, hidden rendition while the visible one keeps playing.
            if (!v.isConnected || v.hidden || !v.clientWidth || !v.clientHeight) return;
            if (v.checkVisibility && !v.checkVisibility({checkOpacity:true, checkVisibilityCSS:true})) return;
            reportedWidth = width;
            reportedHeight = height;
            window.parent.postMessage({type:'yd-video-size', width, height}, '$siteOrigin');
        };
        for (const type of ['loadeddata','playing','resize','seeked','timeupdate'])
            document.addEventListener(type, reportSize, true);
    }
""".trimIndent()

internal val windowsWebApi by lazy {
    val dll = System.getProperty("yummydroid.webview.path")?.let(::File)
        ?: System.getProperty("jpackage.app-path")?.let { File(File(it).parentFile, "app/YummyWebView.dll") }
    require(dll != null && dll.isAbsolute && dll.isFile)
    Native.load(dll.absolutePath, WindowsWebApi::class.java, mapOf(Library.OPTION_OPEN_FLAGS to 0x1100))
}

internal interface WindowsWebApi : Library {
    fun interface Listener : Callback { fun invoke(message: WString) }
    fun interface RequestFilter : Callback { fun invoke(url: WString): Int }
    fun ydCreateWithFilter(
        parent: Pointer?, directory: WString, url: WString, html: WString, script: WString,
        frameMessages: Int, userAgent: WString?, listener: Listener, filter: RequestFilter?,
    ): Pointer?
    fun ydBounds(handle: Pointer, x: Int, y: Int, width: Int, height: Int)
    fun ydEval(handle: Pointer, script: WString)
    fun ydRespond(handle: Pointer, id: Long, status: Int, reason: WString, headers: WString, body: ByteArray?, size: Int)
    fun ydAd(handle: Pointer, active: Int)
    fun ydClose(handle: Pointer)
}
