package me.yummydroid.app.ui

import com.sun.jna.Pointer
import java.io.File
import java.io.IOException
import java.lang.ref.Reference
import java.util.IdentityHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import me.yummydroid.app.PlaybackFailure
import me.yummydroid.app.PlaybackFailureKind
import me.yummydroid.app.playbackSourceFailure
import me.yummydroid.app.data.PlaybackProvider
import me.yummydroid.app.data.looksLikeAdaptiveStreamUrl
import me.yummydroid.app.data.yummyDashAudioRole
import me.yummydroid.app.data.PlaybackRuntimeSession
import me.yummydroid.app.data.PlaybackRuntimeState
import me.yummydroid.app.data.ResolvedSubtitleTrack
import me.yummydroid.app.player.PLAYBACK_SEEK_BUFFER_GRACE_MS
import me.yummydroid.app.player.PlaybackSample
import me.yummydroid.app.player.PlaybackWait
import me.yummydroid.app.player.PlaybackWatchdog
import me.yummydroid.app.player.resolvedPlaybackDurationMs
import me.yummydroid.app.player.VideoEngine
import me.yummydroid.app.player.VideoInput
import me.yummydroid.app.player.VideoPhase
import me.yummydroid.app.player.VideoSnapshot
import me.yummydroid.app.player.VideoTrack

/** LibVLC calls, including blocking stop/release, run serially off the Compose and decoder threads. */
internal class WindowsVlcEngine(
    private val input: VideoInput,
    private val nowMs: () -> Long = { System.nanoTime() / 1_000_000L },
    private val mediaClient: okhttp3.OkHttpClient = desktopDownloadClient,
    loadApi: () -> WindowsVlcApi = { windowsVlcApi },
) : VideoEngine, DesktopVideoGeometry, DesktopPlaybackFailure {
    internal val frames = WindowsVlcFrames()
    override val videoAspect = frames.videoAspect
    private val snapshots = MutableStateFlow(
        VideoSnapshot(positionMs = input.startMs.coerceAtLeast(0), speed = input.speed.validSpeed()),
    )
    override val state = snapshots.asStateFlow()
    @Volatile override var failure = PlaybackFailure(PlaybackFailureKind.PlayerError)
        private set
    val failureKind get() = failure.kind
    private val api by lazy(loadApi)
    private val worker = Executors.newSingleThreadScheduledExecutor { task ->
        Thread(task, "YummyDroid-LibVLC").apply { isDaemon = true }
    }
    private var instance: Pointer? = null
    private var player: Pointer? = null
    @Volatile private var session: PlaybackRuntimeSession? = null

    private var source: WindowsVlcDataSource? = null
    private var playWhenReady = false
    private var watchdog = PlaybackWatchdog()
    private var suppressedUntilMs: Long? = null
    private val networkInput = desktopWebUri(input.location) != null
    private var seeking = false
    private var eventManager: Pointer? = null
    private val attached = mutableListOf<Int>()
    private var observedOutput = frames.output
    private var sourceHeight: Int? = null
    private val pictureProgress = VlcPictureProgress()
    private var resynchronized = false
    private var pendingSubtitle: Int? = null
    private var pendingDelayUs: Long? = null
    private val subtitleFiles = mutableListOf<File>()
    private val subtitleIds = IdentityHashMap<ByteArray, Int>()
    private val attachmentLock = Mutex()
    private var attachment: Attachment? = null
    private var pauseRequested = false
    private var polling = false
    @Volatile private var closed = false
    private val cachePercent = AtomicInteger(NO_CACHE_EVENT)
    @Volatile private var encounteredError = false

    // In v3 an input error can be immediately followed by input death, overwriting get_state with Ended.
    private val events = WindowsVlcApi.Event { event, _ ->
        when (event.getInt(0)) {
            PLAYER_ERROR -> encounteredError = true
            PLAYER_BUFFERING -> {
                // libvlc_event_t.u on x64 reports cache fill, not a position on the media timeline.
                val fill = event.getFloat(16)
                cachePercent.set(if (fill >= 0f && fill < 100f) fill.toInt() else NO_CACHE_EVENT)
            }
        }
    }

    @Synchronized
    private fun submit(command: () -> Unit) {
        if (closed) return
        if (!polling) {
            worker.scheduleWithFixedDelay({ guarded { poll() } }, 200, 200, TimeUnit.MILLISECONDS)
            polling = true
        }
        worker.execute { guarded(command) }
    }

    private fun guarded(command: () -> Unit) {
        if (closed || snapshots.value.phase == VideoPhase.Failed) return
        runCatching(command).onFailure {
            if (!frames.failed && networkInput) {
                // A failed open can return synchronously or surface as a later native error.
                failure = it.playbackSourceFailure() ?: source?.failure ?: failure
            }
            failPlayback()
        }
    }

    private fun failPlayback() {
        snapshots.value = snapshots.value.copy(phase = VideoPhase.Failed, bufferingPercent = null)
        runCatching { updateSession() }
        runCatching { session?.playbackError("LIBVLC_PLAYBACK_ERROR") }
        release()
    }

    override fun play() = submit {
        pauseRequested = false
        if (!playWhenReady || snapshots.value.phase == VideoPhase.Ended) watchdog = PlaybackWatchdog()
        playWhenReady = true
        if (snapshots.value.phase == VideoPhase.Ended) {
            release()
            suppressedUntilMs = null
            snapshots.value = VideoSnapshot(speed = snapshots.value.speed, volume = snapshots.value.volume)
        }
        val handle = player?.also { updateSession() } ?: open()
        if (!closed) check(api.libvlc_media_player_play(handle) == 0)
    }

    override fun pause() = submit {
        playWhenReady = false
        val handle = player
        if (handle == null) {
            // Start the input in VLC's paused state. No preview playback or mixer mute.
            val paused = open()
            if (!closed) check(api.libvlc_media_player_play(paused) == 0)
        } else {
            pauseRequested = true
            pauseIfReady(handle)
            updateSession()
        }
    }

    // LibVLC 3 stops the input if asked to pause before it becomes pausable.
    private fun pauseIfReady(handle: Pointer) {
        if (pauseRequested && api.libvlc_media_player_can_pause(handle) != 0) {
            api.libvlc_media_player_set_pause(handle, 1)
            pauseRequested = false
        }
    }

    override fun seekTo(positionMs: Long) = submit {
        val current = snapshots.value
        val target = positionMs.coerceIn(0, current.durationMs.takeIf { it > 0 } ?: Long.MAX_VALUE)
        if (current.phase == VideoPhase.Ended) {
            if (current.durationMs > 0 && target == current.durationMs) return@submit
            // The input is dead. Keep the chosen start time for open() without starting playback.
            release()
            playWhenReady = false
            suppressedUntilMs = null
            snapshots.value = VideoSnapshot(
                phase = VideoPhase.Paused,
                positionMs = target,
                durationMs = current.durationMs,
                seekable = current.seekable,
                speed = current.speed,
                volume = current.volume,
            )
            return@submit
        }
        // The jump in media time must not be mistaken for advancing audio.
        pictureProgress.reset()
        session?.seek(target)
        seeking = true
        suppressedUntilMs = nowMs() + PLAYBACK_SEEK_BUFFER_GRACE_MS
        cachePercent.set(NO_CACHE_EVENT)
        source?.segments?.seek()
        player?.let { api.libvlc_media_player_set_time(it, target) }
        snapshots.value = snapshots.value.copy(positionMs = target, bufferingPercent = null, receivedThroughMs = null)
        updateSession()
    }

    override fun setVolume(percent: Int) = submit {
        val volume = percent.coerceIn(0, 100)
        player?.let { api.libvlc_audio_set_volume(it, volume) }
        snapshots.value = snapshots.value.copy(volume = volume)
    }

    override fun setSpeed(speed: Float) = submit {
        val rate = speed.validSpeed()
        if (player?.let { api.libvlc_media_player_set_rate(it, rate) } != -1) {
            snapshots.value = snapshots.value.copy(speed = rate)
            updateSession()
        }
    }

    fun setSubtitle(id: Int) = submit {
        pendingSubtitle = id
        if (attachment == null) player?.let { selectSubtitle(it, snapshots.value.subtitleTracks) }
    }

    private fun selectSubtitle(handle: Pointer, tracks: List<VideoTrack>) {
        val id = pendingSubtitle ?: return
        if (tracks.isNotEmpty() && (id == -1 || tracks.any { it.id == id })) {
            runCatching { api.libvlc_video_set_spu(handle, id) }
            pendingSubtitle = null
        }
    }

    fun setSubtitleDelay(delayMs: Int) = submit {
        pendingDelayUs = delayMs * 1_000L
        player?.let(::applySubtitleDelay)
    }

    private fun applySubtitleDelay(handle: Pointer) {
        val delay = pendingDelayUs ?: return
        if (runCatching { api.libvlc_video_set_spu_delay(handle, delay) }.getOrNull() == 0) pendingDelayUs = null
    }

    private class Attachment(
        val bytes: ByteArray,
        val knownId: Int?,
        val existingIds: Set<Int>,
        val result: CompletableDeferred<Int>,
        val started: Long = System.nanoTime(),
    )

    suspend fun attachSubtitle(bytes: ByteArray, extension: String): Int {
        val suffix = extension.lowercase()
        if (bytes.isEmpty() || suffix !in setOf("srt", "vtt", "ass", "ssa")) throw IOException("Unsupported subtitle")
        // After add_slave, VLC selects asynchronously even if the caller changes its mind.
        // Wait for that selection before attributing the next new SPU to another file.
        attachmentLock.lock()
        val result = CompletableDeferred<Int>()
        result.invokeOnCompletion { attachmentLock.unlock() }
        synchronized(this) {
            if (closed) {
                result.completeExceptionally(IOException("Player closed"))
            } else worker.execute {
                // Bypass guarded(): a bad optional subtitle must never release the player.
                runCatching { startAttachment(bytes, suffix, result) }
                    .onFailure { result.completeExceptionally(IOException("Cannot attach subtitle", it)) }
            }
        }
        return result.await()
    }

    internal suspend fun awaitSubtitleReady(): Boolean {
        // The metadata can be visible before open() has started the provider session or VLC can select a track.
        val ready = state.first { it.phase != VideoPhase.Opening && it.phase != VideoPhase.Buffering }
        return ready.phase == VideoPhase.Playing || ready.phase == VideoPhase.Paused
    }

    internal suspend fun loadSubtitle(track: ResolvedSubtitleTrack): SubtitleDocument {
        check(awaitSubtitleReady())
        val lease = session
        check(input.sessionDescriptor == null || lease != null)
        return track.loadDocument(mediaClient, lease)
    }

    private fun startAttachment(bytes: ByteArray, suffix: String, result: CompletableDeferred<Int>) {
        val handle = checkNotNull(player)
        check(!closed && snapshots.value.phase != VideoPhase.Ended)
        val knownId = subtitleIds[bytes]
        val existing = mutableSetOf<Int>()
        if (knownId == null) {
            subtitleTracks(handle).mapTo(existing) { it.id }
            existing.add(api.libvlc_video_get_spu(handle))
            val file = File.createTempFile("yummydroid-", ".$suffix")
            subtitleFiles.add(file)
            file.writeBytes(bytes)
            val uri = file.toPath().toUri().toASCIIString()
            check(api.libvlc_media_player_add_slave(handle, 0, uri, 1) == 0)
        } else {
            check(api.libvlc_video_set_spu(handle, knownId) == 0)
        }
        pendingSubtitle = null
        attachment = Attachment(bytes, knownId, existing, result)
    }

    private fun checkAttachment(snapshot: VideoSnapshot) {
        val request = attachment ?: return
        val id = snapshot.subtitleId
        val matchesRequest = request.knownId == null || request.knownId == id
        if (id >= 0 && id !in request.existingIds && matchesRequest) {
            attachment = null
            subtitleIds[request.bytes] = id
            request.result.complete(id)
        } else if (snapshot.phase == VideoPhase.Ended || System.nanoTime() - request.started >= TimeUnit.SECONDS.toNanos(5)) {
            failAttachment()
        }
    }

    private fun failAttachment() {
        val request = attachment ?: return
        attachment = null
        request.result.completeExceptionally(IOException("Subtitle was not selected"))
    }

    private fun open(): Pointer {
        val arguments = vlcArguments()
        val vlc = checkNotNull(api.libvlc_new(arguments.size, arguments))
        instance = vlc
        if (input.location.isVlcUri()) require(networkInput || input.location.startsWith("file:", true))
        if (networkInput) openNetworkSource()
        val handle = createPlayer(vlc, source?.location ?: input.location)
        api.libvlc_video_set_callbacks(handle, frames.lock, null, frames.display, null)
        api.libvlc_video_set_format_callbacks(handle, frames.format, frames.cleanup)
        val manager = api.libvlc_media_player_event_manager(handle)
        eventManager = manager
        for (type in listOf(PLAYER_ERROR, PLAYER_BUFFERING)) {
            check(api.libvlc_event_attach(manager, type, events, null) == 0)
            attached.add(type)
        }
        api.libvlc_media_player_set_rate(handle, snapshots.value.speed)
        api.libvlc_audio_set_volume(handle, snapshots.value.volume)
        return handle
    }

    private fun vlcArguments(): Array<String> = buildList {
        add("--quiet")
        add("--no-video-title-show")
        add("--no-osd")
        // VLC may discard the entire first batch before the memory output sees a frame,
        // especially when starting partway through a GOP with an audio clock.
        add("--no-drop-late-frames")
        // DirectSound adjusts the individual audio buffer. Prevent fallback to MMDevice,
        // which writes the persistent Windows audio session shared by other player instances.
        add("--aout=directsound,none")
        add("--no-volume-save")
        add("--sub-text-scale=${input.subtitleAppearance.normalized().sizePercent}")
        // A master with separate audio must stay intact. Start at the requested representation.
        input.targetHeight?.takeIf { it > 0 }?.let {
            add("--adaptive-logic=highest")
            add("--adaptive-maxheight=$it")
        }
    }.toTypedArray()

    private fun openNetworkSource() {
        input.sessionDescriptor?.let { descriptor ->
            session = descriptor.open(mediaClient)
            updateSession()
        }
        // LibVLC 3 only accepts User-Agent and Referer as native media options.
        val customHeaders = input.headers.keys.any { !it.equals("User-Agent", true) && !it.equals("Referer", true) }
        val filterAudio = input.provider.yummyDashAudioRole(input.providerAudioId) != null
        val segmented = input.location.looksLikeAdaptiveStreamUrl(input.mimeType)
        if (session != null || input.provider == PlaybackProvider.Cvh || customHeaders || filterAudio || segmented) {
            source = WindowsVlcDataSource(input, session, mediaClient)
        }
    }

    private fun createPlayer(vlc: Pointer, location: String): Pointer {
        val media = checkNotNull(
            if (location.isVlcUri()) api.libvlc_media_new_location(vlc, location)
            else api.libvlc_media_new_path(vlc, location),
        )
        return try {
            val position = snapshots.value.positionMs
            if (!playWhenReady) api.libvlc_media_add_option(media, ":start-paused")
            if (position > 0) api.libvlc_media_add_option(media, ":start-time=${position / 1000.0}")
            if (networkInput && source == null) addNativeHeaders(media)
            checkNotNull(api.libvlc_media_player_new_from_media(media)).also { player = it }
        } finally {
            api.libvlc_media_release(media)
        }
    }

    private fun addNativeHeaders(media: Pointer) {
        for ((key, value) in input.headers) {
            if (value.any { it == '\r' || it == '\n' || it == '\u0000' }) continue
            when (key.lowercase()) {
                "user-agent" -> api.libvlc_media_add_option(media, ":http-user-agent=$value")
                "referer" -> api.libvlc_media_add_option(media, ":http-referrer=$value")
            }
        }
    }

    private data class VlcSample(
        val phase: VideoPhase,
        val positionMs: Long,
        val fill: Int?,
        val awaitingPicture: Boolean,
    ) {
        val waiting = awaitingPicture || phase == VideoPhase.Opening || phase == VideoPhase.Buffering
    }

    private fun poll() {
        val handle = player ?: return
        val previous = snapshots.value
        if (previous.phase == VideoPhase.Ended) return
        val now = nowMs()
        val sample = readPlayback(handle, previous, now)
        handlePause(handle, previous, sample.phase)
        val tracks = runCatching { subtitleTracks(handle) }.getOrDefault(previous.subtitleTracks)
        applySubtitleDelay(handle)
        publishSnapshot(handle, previous, sample, tracks)
        if (playbackStalled(sample.waiting, now)) {
            failure = source?.failure?.takeUnless { it.isTransientSourceFailure }
                ?: PlaybackFailure(PlaybackFailureKind.BufferingTimeout, playWhenReady = playWhenReady)
            return failPlayback()
        }
        checkAttachment(snapshots.value)
        if (attachment == null) selectSubtitle(handle, tracks)
        if (!sample.waiting) seeking = false
        updateSession()
        if (sample.phase == VideoPhase.Ended) session?.ended()
    }

    private fun readPlayback(handle: Pointer, previous: VideoSnapshot, now: Long): VlcSample {
        val nativeState = api.libvlc_media_player_get_state(handle)
        val fill = cachePercent.get().takeUnless { it == NO_CACHE_EVENT }
        val time = api.libvlc_media_player_get_time(handle)
        observeOutput(handle, frames.output)
        // A final 100% event can be missing. Retire the partial fill once playback actually advances.
        val advancing = observedOutput.displayed && time > previous.positionMs
        val phase = playbackPhase(nativeState, fill != null && !advancing)
        checkPlayback(nativeState, phase)
        val awaitingPicture = waitingForFrame(handle, nativeState, phase, time, previous.positionMs, now)
        // VLC can display the first picture before it reports the HLS start time.
        // Explicit seeks (including a rewind to zero) already published their target.
        val position = time.takeIf { it > 0L } ?: previous.positionMs
        return VlcSample(phase, position, fill, awaitingPicture)
    }

    private fun observeOutput(handle: Pointer, output: WindowsVlcFrames.Output) {
        if (output !== observedOutput) {
            pictureProgress.outputChanged(output.pictureId != observedOutput.pictureId)
            observedOutput = output
            sourceHeight = null
        }
        // The size query can lag the first picture. Cache only a valid result for this output.
        if (output.displayed && sourceHeight == null) sourceHeight = mediaHeight(handle)
    }

    // The RV32 output can have extra lines for the decoder.
    private fun mediaHeight(handle: Pointer): Int? {
        val height = IntArray(1)
        if (api.libvlc_video_get_size(handle, 0, IntArray(1), height) != 0) return null
        return height[0].takeIf { it > 0 }
    }

    private fun waitingForFrame(
        handle: Pointer, nativeState: Int, phase: VideoPhase, time: Long, previousMs: Long, now: Long,
    ): Boolean {
        val advancing = time > previousMs
        if (nativeState != STATE_PLAYING || !playWhenReady || now < (suppressedUntilMs ?: Long.MIN_VALUE)) {
            pictureProgress.reset()
            return phase == VideoPhase.Playing && !observedOutput.displayed
        }
        if (phase == VideoPhase.Buffering && !advancing) {
            pictureProgress.buffering(now)
            return false
        }
        val count = frames.presentedFrames
        val stalled = pictureProgress.observe(observedOutput.displayed, count, time, advancing, now)
        if (stalled && advancing && !resynchronized) resynchronize(handle, time, count)
        return pictureProgress.waiting
    }

    private fun resynchronize(handle: Pointer, time: Long, count: Long) {
        if (api.libvlc_media_player_is_seekable(handle) == 0) return
        // The decoder may already have delivered a new picture while we sampled the player.
        if (frames.output !== observedOutput || frames.presentedFrames != count) return
        resynchronized = true
        api.libvlc_media_player_set_time(handle, time)
    }

    private fun playbackPhase(nativeState: Int, buffering: Boolean): VideoPhase =
        when (nativeState) {
            0, 1 -> VideoPhase.Opening
            2 -> VideoPhase.Buffering
            STATE_PLAYING -> if (buffering) VideoPhase.Buffering else VideoPhase.Playing
            4 -> VideoPhase.Paused
            6 -> VideoPhase.Ended
            else -> VideoPhase.Failed
        }

    private fun checkPlayback(nativeState: Int, phase: VideoPhase) {
        // A broken frame callback can itself trigger a LibVLC error. Refreshing the URL cannot fix it.
        check(!frames.failed)
        val endedWithoutVideo = phase == VideoPhase.Ended && !frames.output.hasPicture
        if (encounteredError || nativeState == STATE_ERROR || endedWithoutVideo) {
            // LibVLC's generic input error also covers decoder failures. Only the transport
            // can positively identify a failed request that merits refreshing the URL.
            error("LibVLC media input failed")
        }
        check(phase != VideoPhase.Failed)
    }

    private fun handlePause(handle: Pointer, previous: VideoSnapshot, phase: VideoPhase) {
        if (phase == VideoPhase.Playing || phase == VideoPhase.Buffering) pauseIfReady(handle)
        // At time zero VLC can pause before presenting the first picture. Request exactly
        // one frame while paused, without starting the clock or changing the audio session.
        val enteredPause = phase == VideoPhase.Paused && previous.phase != VideoPhase.Paused
        if (!enteredPause || playWhenReady) return
        if (previous.positionMs == 0L && !frames.output.hasPicture) api.libvlc_media_player_next_frame(handle)
    }

    private fun publishSnapshot(
        handle: Pointer,
        previous: VideoSnapshot,
        sample: VlcSample,
        tracks: List<VideoTrack>,
    ) {
        val (phase, position, fill, awaitingPicture) = sample
        if (!sample.waiting && fill != null) cachePercent.compareAndSet(fill, NO_CACHE_EVENT)
        val length = api.libvlc_media_player_get_length(handle)
        val volume = api.libvlc_audio_get_volume(handle)
        snapshots.value = previous.copy(
            phase = if (awaitingPicture) VideoPhase.Opening else phase,
            bufferingPercent = fill.takeIf { sample.waiting },
            positionMs = position,
            receivedThroughMs = source?.segments?.throughMs(position),
            durationMs = length.takeIf { it > 0 } ?: previous.durationMs,
            volume = if (volume >= 0) volume.coerceAtMost(100) else previous.volume,
            seekable = phase == VideoPhase.Ended && previous.seekable || api.libvlc_media_player_is_seekable(handle) != 0,
            subtitleTracks = tracks,
            subtitleId = runCatching { api.libvlc_video_get_spu(handle) }.getOrDefault(-1),
            receivedBytes = source?.receivedBytes ?: 0L,
            videoHeight = sourceHeight,
            videoQualities = source?.segments?.videoQualities.orEmpty(),
        )
    }

    private fun playbackStalled(waiting: Boolean, now: Long): Boolean {
        val snapshot = snapshots.value
        return watchdog.observe(
            nowMs = now,
            wait = when {
                !waiting -> null
                frames.output.hasPicture -> PlaybackWait.Rebuffer
                else -> PlaybackWait.Startup
            },
            preset = input.bufferPreset,
            enabled = playWhenReady && !closed,
            suppressedUntilMs = suppressedUntilMs,
            sample = PlaybackSample(
                positionMs = snapshot.positionMs,
                bufferedPositionMs = snapshot.bufferedPositionMs ?: 0L,
                durationMs = resolvedPlaybackDurationMs(snapshot.durationMs, 0L, input.durationSeconds),
                receivedBytes = snapshot.receivedBytes,
                bufferingPercent = snapshot.bufferingPercent ?: 0,
                isLoading = source?.loading ?: networkInput,
            ),
        ) != null
    }

    private fun updateSession() {
        val runtime = session ?: return
        val state = snapshots.value
        runtime.update(PlaybackRuntimeState(
            positionMs = state.positionMs,
            durationMs = state.durationMs,
            speed = state.speed,
            playWhenReady = playWhenReady && state.phase != VideoPhase.Ended && state.phase != VideoPhase.Failed,
            isPlaying = playWhenReady && state.phase == VideoPhase.Playing,
            isBuffering = state.phase == VideoPhase.Buffering,
            isSeeking = seeking,
            providerResolution = input.targetHeight?.toString(),
            qualityHeight = input.targetHeight,
            providerAudioId = input.providerAudioId,
            manifestUrl = input.location,
            subtitleLanguage = state.subtitleTracks.firstOrNull { it.id == state.subtitleId }?.label,
            completedMediaBytes = source?.completedMediaBytes ?: 0L,
            renderedFirstFrame = frames.output.hasPicture,
        ))
    }

    private fun subtitleTracks(handle: Pointer): List<VideoTrack> {
        val head = api.libvlc_video_get_spu_description(handle) ?: return emptyList()
        return try {
            buildList {
                // libvlc_track_description_t on x64 contains an int, padding and two pointers.
                var node: Pointer? = head
                while (node != null) {
                    val id = node.getInt(0)
                    if (id >= 0) {
                        val label = node.getPointer(8)?.getString(0, "UTF-8").orEmpty()
                        add(VideoTrack(id, label.ifBlank { id.toString() }))
                    }
                    node = node.getPointer(16)
                }
            }
        } finally {
            api.libvlc_track_description_list_release(head)
        }
    }

    @Synchronized
    override fun close() {
        if (closed) return
        closed = true
        worker.execute { release() }
        worker.shutdown()
    }

    private fun release() {
        failAttachment()
        if (snapshots.value.phase != VideoPhase.Failed && snapshots.value.phase != VideoPhase.Ended) {
            runCatching { updateSession() }
        }
        // Interrupt pending requests before LibVLC waits for its input thread to stop.
        runCatching { source?.close() }
        source = null
        runCatching { session?.close() }
        session = null
        seeking = false
        eventManager?.let { manager ->
            for (type in attached) runCatching { api.libvlc_event_detach(manager, type, events, null) }
        }
        attached.clear()
        eventManager = null
        player?.let {
            runCatching { api.libvlc_media_player_stop(it) }
            runCatching { api.libvlc_media_player_release(it) }
        }
        player = null
        pauseRequested = false
        subtitleIds.clear()
        for (file in subtitleFiles) runCatching { if (!file.delete()) file.deleteOnExit() }
        subtitleFiles.clear()
        instance?.let { runCatching { api.libvlc_release(it) } }
        instance = null
        frames.close()
        observedOutput = frames.output
        sourceHeight = null
        Reference.reachabilityFence(events)
        cachePercent.set(NO_CACHE_EVENT)
        encounteredError = false
        pictureProgress.reset()
        resynchronized = false
    }

    private companion object {
        const val STATE_PLAYING = 3
        const val NO_CACHE_EVENT = -1
        const val PLAYER_BUFFERING = 0x103
        const val PLAYER_ERROR = 0x10A
        const val STATE_ERROR = 7
    }
}

private fun Float.validSpeed() = takeIf { it.isFinite() && it > 0f } ?: 1f
private fun String.isVlcUri() = startsWith("file:", ignoreCase = true) || contains("://")
