package me.yummydroid.app.ui

import androidx.compose.foundation.layout.*
import androidx.compose.ui.unit.dp
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerIcon
import java.awt.Desktop
import java.awt.GraphicsEnvironment
import java.awt.Point
import java.awt.Toolkit
import java.awt.image.BufferedImage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import me.yummydroid.app.data.*
import me.yummydroid.app.player.*
import me.yummydroid.app.*

internal val desktopHiddenCursor by lazy {
    if (GraphicsEnvironment.isHeadless()) PointerIcon.Default else {
        val image = BufferedImage(16, 16, BufferedImage.TYPE_INT_ARGB)
        PointerIcon(Toolkit.getDefaultToolkit().createCustomCursor(image, Point(), "Hidden player cursor"))
    }
}

/** Published before the terminal snapshot and retained after the native player is released. */
internal interface DesktopPlaybackFailure {
    val failure: PlaybackFailure
}

@Composable
internal fun DesktopPlayerLayer(
    session: DesktopPlaybackSession,
    frame: DesktopFrame,
    readHistory: (Long) -> List<PlaybackProgress>,
    preferences: DesktopPreferences,
    context: ContentContext,
    create: ((VideoInput) -> VideoEngine)? = null,
    surface: @Composable (VideoEngine, Modifier) -> Unit = { engine, modifier -> WindowsVlcSurface(engine, modifier) },
    qualityPreferences: PlaybackQualityPreferences = remember(session) { PlaybackQualityPreferences() },
    waitForRetry: suspend (Long) -> Unit = { kotlinx.coroutines.delay(it) },
) = key(session) {
    val currentFrame = rememberUpdatedState(frame)
    val offlineOnly = rememberUpdatedState(session.access(context).offlineOnly)
    val player = remember { DesktopPlayerState(session, currentFrame, offlineOnly, qualityPreferences) }
    DisposableEffect(session) { onDispose { player.frame.fullscreen(false) } }
    LaunchedEffect(player.fullscreen) { player.frame.fullscreen(player.fullscreen) }

    val messages = PlaybackMessages(
        uiText(R.string.ui_episode_unavailable_offline),
        uiText(R.string.ui_could_not_select_video_source),
        uiText(R.string.ui_some_sources_did_not_respond),
        uiText(R.string.ui_playback_player_error),
        uiText(R.string.ui_playback_buffer_not_filling),
    )
    val viewer = context.profileId
    val sources = rememberDesktopSources(player, viewer, preferences, messages)
    Box(Modifier.fillMaxSize().secondaryClickBack(player::back)) {
        val attempt = remember(player.revision) { DesktopPlaybackAttempt(player, waitForRetry) }
        fun switch(change: PlayerSelection) {
            if (!attempt.active()) return
            if (attempt.changeFrameQuality(change)) {
                qualityPreferences.select(change.video.animeId, change.quality)
            } else {
                val keepFrame = attempt.changeFrameVoice(change, sources)
                player.switch(change, qualityPreferences, sources.coordinator, keepFrame)
            }
        }
        fun select(request: PlayerSelection) = player.select(request, readHistory, ::switch)

        val video = player.current
        val retry = attempt.retry
        LaunchedEffect(session, viewer, attempt.revision, player.offlineOnly, retry) {
            attempt.resolve(video, retry, sources, preferences, messages)
        }
        val binding = DesktopPlayerBinding(attempt, sources, messages, preferences, ::select)
        binding.Content(create, surface)
        player.ResumeChoice(::switch)
    }
}

/** Window, controls and episode choices survive a stream replacement. */
private class DesktopPlayerState(
    val session: DesktopPlaybackSession,
    currentFrame: State<DesktopFrame>,
    offline: State<Boolean>,
    qualityPreferences: PlaybackQualityPreferences,
) {
    val frame by currentFrame
    val offlineOnly by offline
    val settings = session.options.client
    val recovery = PlaybackRecovery(System::currentTimeMillis)
    var initialSizeHandled by mutableStateOf(false)
    var fullscreen by mutableStateOf(session.options.fullscreen)
        private set
    var current by mutableStateOf(session.initial)
    var position by mutableLongStateOf(session.resume(current))
    var playWhenReady by mutableStateOf(true)
    var quality by mutableStateOf(session.initialQuality ?: qualityPreferences.forAnime(current.animeId, settings.defaultQuality))
    var revision by mutableIntStateOf(0)
    var retainGeneration by mutableIntStateOf(0)
    var controls by mutableStateOf<PlayerRemote?>(null)
        private set
    private var controlsInput by mutableStateOf<VideoInput?>(null)
    var pending by mutableStateOf<PlayerEpisodeResumeChoice?>(null)
        private set
    private var restorePlaying by mutableStateOf(false)

    fun bindControls(remote: PlayerRemote?, input: VideoInput?) {
        controls = remote
        controlsInput = if (remote == null) null else input
    }

    fun controlsFor(input: VideoInput?) = controls.takeIf { controlsInput === input }

    fun switch(
        change: PlayerSelection, preferences: PlaybackQualityPreferences,
        sources: PlaybackSourceCoordinator, keepFrame: Boolean,
    ) {
        if (!session.finished.isActive) return
        if (!keepFrame) controls?.saveBeforeExit()
        recovery.resetAttempts()
        change.rememberPlaybackChange(preferences, sources::rememberManualSource)
        position = change.positionMs
        playWhenReady = change.playWhenReady
        quality = change.quality
        current = change.video
        if (!keepFrame) revision++
    }

    fun select(
        request: PlayerSelection,
        readHistory: (Long) -> List<PlaybackProgress>,
        switch: (PlayerSelection) -> Unit,
    ) {
        if (!session.finished.isActive) return
        val (change, offer) = current.planPlaybackChange(
            request, session.videos, pending != null, frame.screenHeightPx(), readHistory,
        ) ?: return
        if (offer == null) {
            switch(change)
        } else {
            restorePlaying = change.previousPlayWhenReady
            controls?.setPlaying(false)
            pending = offer
        }
    }

    private fun cancelChoice() {
        pending = null
        controls?.setPlaying(restorePlaying)
    }

    fun toggleFullscreen() {
        fullscreen = !fullscreen
    }

    fun back() {
        if (pending != null) return cancelChoice()
        if (fullscreen) fullscreen = false else {
            controls?.saveBeforeExit()
            session.finished.complete(null)
        }
    }

    @Composable
    fun ResumeChoice(switch: (PlayerSelection) -> Unit) {
        val offer = pending ?: return
        fun choose(time: Long) {
            if (pending !== offer) return
            pending = null
            switch(offer.confirmEpisode(current, time, restorePlaying))
        }
        PlayerResumeChoiceDialog(
            video = offer.video, positionMs = offer.positionMs,
            onStartOver = { choose(0L) }, onResume = { choose(offer.positionMs) }, onDismiss = ::cancelChoice,
        )
    }
}

private class PlaybackMessages(
    val offline: String,
    val unavailable: String,
    val timeout: String,
    val playerError: String,
    val bufferingTimeout: String,
)

private class DesktopPlaybackSources(
    val resolver: PlaybackSourceResolver,
    val coordinator: PlaybackSourceCoordinator,
    qualities: MutableState<PlaybackSourceQualities?>,
) {
    var networkQualities by qualities
}

@Composable
private fun rememberDesktopSources(
    player: DesktopPlayerState, viewer: Long?, preferences: DesktopPreferences, messages: PlaybackMessages,
): DesktopPlaybackSources {
    val session = player.session
    val selections = preferences.playbackSelections
    val resolver = remember(session, viewer) {
        PlaybackSourceResolver { video, preference, waitForRuntimeSubtitles ->
            val height = player.frame.screenHeightPx()
            withContext(Dispatchers.IO) {
                session.resolve?.invoke(video, preference) ?: resolveDesktopMedia(
                    video, preference, desktopDownloadClient, embedded = true, screenHeightPx = height,
                    waitForRuntimeSubtitles = waitForRuntimeSubtitles,
                )
            }
        }
    }
    val coordinator = remember(viewer, selections) {
        PlaybackSourceCoordinator(
            resolveLocalStream = { video ->
                val path = withContext(Dispatchers.IO) { checkNotNull(session.localPath(video)) }
                ResolvedVideoStream(path, null, emptyMap())
            },
            resolveBestPlayback = resolver::resolveBestPlayback,
            couldNotSelectSourceMessage = { messages.unavailable },
            readPlaybackSelection = { selections.read(viewer, it) },
            savePlaybackSelection = { selections.save(viewer, it) },
        ).also { it.bindRecovery(player.recovery) }
    }
    val qualities = remember(viewer) { mutableStateOf<PlaybackSourceQualities?>(null) }
    return DesktopPlaybackSources(resolver, coordinator, qualities)
}

/** A revision owns one request and its engine. Late work must still match the active revision. */
private class DesktopPlaybackAttempt(
    val player: DesktopPlayerState,
    private val waitForRetry: suspend (Long) -> Unit,
) {
    val revision = player.revision
    val preference get() = player.quality
    val screenHeight = player.frame.screenHeightPx()
    var resolving by mutableStateOf(true)
        private set
    var retry by mutableStateOf<RecoveryStep.Retry?>(null)
        private set
    var metadata by mutableStateOf(YummyFrameMetadata())
    var browserProvider by mutableStateOf<PlaybackProvider?>(null)
        private set
    var resolvedHeight: Int? = null
        private set
    var input by mutableStateOf<VideoInput?>(null)
        private set
    var captions by mutableStateOf(emptyList<ResolvedSubtitleTrack>())
        private set
    var error by mutableStateOf<String?>(null)
        private set

    fun active() = revision == player.revision && player.session.finished.isActive
    fun awaitingInput() = active() && input == null && resolving

    fun changeFrameQuality(change: PlayerSelection): Boolean {
        if (change.kind != PlaybackChangeKind.Quality || change.video != player.current) return false
        val engine = player.controlsFor(input ?: return false)?.engine as? WindowsWebEngine ?: return false
        if (!engine.selectQuality(change.quality)) return false
        player.quality = change.quality
        return true
    }

    fun changeFrameVoice(change: PlayerSelection, sources: DesktopPlaybackSources): Boolean {
        if (change.kind != PlaybackChangeKind.Voice || player.offlineOnly || browserProvider != PlaybackProvider.Yummy) return false
        val engine = player.controlsFor(input ?: return false)?.engine as? WindowsWebEngine ?: return false
        if (!engine.selectVoice(player.current, change)) return false
        // saveBeforeExit permanently stops the active transport's progress monitor.
        player.session.record(player.current, change.positionMs, engine.state.value.durationMs)
        sources.networkQualities = PlaybackSourceQualities(change.video, metadata.qualities)
        return true
    }

    fun recover(step: RecoveryStep, messages: PlaybackMessages) {
        if (!active()) return
        input = null
        resolving = false
        when (step) {
            is RecoveryStep.Stop -> error = step.message ?: if (player.offlineOnly) messages.offline else messages.playerError
            is RecoveryStep.Retry -> {
                resolving = true
                retry = step
            }
        }
    }

    private suspend fun awaitRetry(video: VideoVariant, step: RecoveryStep.Retry, messages: PlaybackMessages) {
        if (player.offlineOnly) return recover(RecoveryStep.Stop(messages.offline), messages)
        if (!player.recovery.awaitRetry(video, step, ::active, waitForRetry)) return
        // Dismissal restores play intent. Choosing another episode invalidates this revision.
        snapshotFlow { player.pending == null }.first { it }
        if (active() && !player.offlineOnly) player.revision++
    }

    private fun requestedVideo(video: VideoVariant, messages: PlaybackMessages): VideoVariant? {
        val requested = if (player.offlineOnly) player.session.localVariant(video, preference, screenHeight) else video
        error = when {
            requested == null -> messages.offline
            player.offlineOnly -> null
            else -> player.recovery.cooldownMessage(video)
        }
        if (error == null) return requested
        resolving = false
        return null
    }

    suspend fun resolve(
        video: VideoVariant, step: RecoveryStep.Retry?, sources: DesktopPlaybackSources,
        preferences: DesktopPreferences, messages: PlaybackMessages,
    ) {
        // A connection change cancels pending requests, never the active video input.
        if (!resolving || input != null) return
        if (step != null) return awaitRetry(video, step, messages)
        val requested = requestedVideo(video, messages) ?: return
        try {
            val resolved = sources.coordinator.resolve(requested, preference, fastStart = true, screenHeightPx = screenHeight)
            currentCoroutineContext().ensureActive()
            playResolved(resolved, sources, preferences)
        } catch (failure: Exception) {
            failure.checkCancellation()
            if (!active()) return
            val recovery = player.recovery.afterResolutionFailure(
                requested, failure, player.offlineOnly, { messages.unavailable }, { messages.timeout },
            )
            recover(recovery, messages)
        }
    }

    private suspend fun playResolved(
        resolved: ResolvedPlayback, sources: DesktopPlaybackSources, preferences: DesktopPreferences,
    ) {
        if (!active() || player.offlineOnly && !resolved.video.isOfflineAvailable) return
        player.current = resolved.video
        applyMetadata(resolved.video, resolved.stream, sources)
        load(resolved.stream, preferences)
        if (!player.offlineOnly && !resolved.video.isOfflineAvailable) enrichMetadata(resolved, sources)
    }

    private fun load(media: ResolvedVideoStream, preferences: DesktopPreferences) {
        val settings = player.settings
        resolvedHeight = media.selectedVideoHeight
        browserProvider = media.provider.takeIf { media.isYummyFrame }
        input = VideoInput(
            media.url, media.headers, startMs = player.position, speed = preferences.current.playerSpeed.value,
            subtitles = captions, subtitleAppearance = settings.subtitleAppearance,
            targetHeight = media.selectedVideoHeight ?: preference.playbackTargetHeight(screenHeight),
            sessionDescriptor = media.sessionDescriptor, providerAudioId = media.providerAudioId,
            mimeType = media.mimeType, provider = media.provider,
            bufferPreset = settings.playerBufferPreset, durationSeconds = player.current.durationSeconds,
        )
        resolving = false
    }

    private fun applyMetadata(video: VideoVariant, stream: ResolvedVideoStream, sources: DesktopPlaybackSources) {
        captions = stream.subtitles.filter { desktopWebUri(it.uri) != null }
            .map { it.withSubtitleRequestHeaders(stream.url, stream.headers) }
        if (!video.isOfflineAvailable) sources.networkQualities = PlaybackSourceQualities(video, stream.availableQualities)
    }

    private suspend fun enrichMetadata(resolved: ResolvedPlayback, sources: DesktopPlaybackSources) {
        val playing = input
        val enriched = try {
            sources.resolver.resolvePlaybackMetadata(
                resolved, resolved.video.playbackMetadataCandidates(player.session.videos), preference,
            )
        } catch (failure: Exception) {
            failure.checkCancellation()
            // The initial stream remains playable when optional metadata is unavailable.
            return
        }
        if (enriched === resolved || player.offlineOnly) return
        if (!active() || player.current != resolved.video || input !== playing) return
        applyMetadata(resolved.video, enriched.stream, sources)
    }

    private suspend fun Exception.checkCancellation() {
        currentCoroutineContext().ensureActive()
        if (this is CancellationException && this !is TimeoutCancellationException) throw this
    }
}

/** Bind callbacks to the displayed episode and input, including while its old frame is retained. */
private class DesktopPlayerBinding(
    private val attempt: DesktopPlaybackAttempt,
    private val sources: DesktopPlaybackSources,
    private val messages: PlaybackMessages,
    private val preferences: DesktopPreferences,
    private val select: (PlayerSelection) -> Unit,
) {
    private val player = attempt.player
    private val session = player.session
    private val video = player.current
    private val settings = player.settings
    private val preference = attempt.preference
    private val boundInput = attempt.input

    private fun ownsInput() = attempt.active() && boundInput != null && boundInput === attempt.input
    private fun bound() = ownsInput() && video == player.current

    @Composable
    fun Content(create: ((VideoInput) -> VideoEngine)?, surface: @Composable (VideoEngine, Modifier) -> Unit) {
        val previous = key(player.retainGeneration) {
            rememberReadyPlayback(video, player.position, preference, boundInput)
        }
        val target = playbackTarget(video, player.position, preference, boundInput, previous)
        val adjacent = remember(video, player.offlineOnly, preference, attempt.screenHeight) {
            session.adjacent(video, player.offlineOnly, preference, attempt.screenHeight)
        }
        val next = adjacent.second
        val countdown = rememberEpisodeAdvance(
            identity = attempt.revision,
            settings = { settings },
            available = { player.pending == null && attempt.active() && next != null },
            onAdvance = { if (next != null) select(video.playerSelection(next, 0, preference, true)) },
        )
        ClientVideoPlayer(
            item = item(target, adjacent),
            events = events(target.retained, countdown),
            create = { request ->
                create?.invoke(request) ?: attempt.browserProvider?.let {
                    WindowsWebEngine(request, it, preference, DEFAULT_SITE_BASE_URL, attempt.screenHeight,
                        player.playWhenReady, video.durationSeconds)
                } ?: WindowsVlcEngine(request)
            },
            surface = { engine, modifier -> if (engine !is WindowsWebEngine) surface(engine, modifier) },
        )
    }

    @Composable
    private fun item(target: PlaybackTarget<VideoInput>, adjacent: Pair<VideoVariant?, VideoVariant?>) = PlayerItem(
        session.title, video, session.videos, target.stream, attempt.resolving, preference,
        sources.networkQualities?.forVideo(video).orEmpty(), settings.seekSeconds,
        resumeMs = player.position, retained = target.retained,
        error = attempt.error,
        offlineOnly = player.offlineOnly,
        adjacent = adjacent,
        resolvedHeight = if (target.retained) null else attempt.metadata.currentHeight.takeIf { it > 0 } ?: attempt.resolvedHeight,
        // The live transport already owns pause and play. Rebinding its initial intent sends a second command.
        playWhenReady = if (boundInput == null) player.playWhenReady else remember(boundInput) { player.playWhenReady },
        autoSkip = settings.skipOpeningsAndEndings,
        skipSegments = attempt.metadata.controllerVideo(video).skipSegments,
        skipCountdownSeconds = settings.skipCountdownSeconds,
        showSkipTimelineMarkers = settings.showSkipTimelineMarkers,
    )

    @Composable
    private fun events(retained: Boolean, countdown: NextEpisodeCountdown): PlayerEvents {
        val subtitleSession = rememberEpisodeSubtitles<SubtitleDocument>(video)
        val subtitlePopup = remember(subtitleSession) { ShelfPopupAnchor() }.takeIf { subtitleSession.open }
        val subtitles = rememberDesktopSubtitleTools(
            video, session.title, settings, player.controlsFor(boundInput), boundInput, player.offlineOnly, attempt.captions,
            subtitleSession, subtitlePopup,
        )
        val frame = player.frame
        val web = attempt.browserProvider != null
        return PlayerEvents(
            fullscreen = player.fullscreen, subtitles = subtitles.takeUnless { web },
            subtitlePopup = subtitlePopup.takeIf { !web && subtitles != null },
            transparentSurface = web,
            host = { engine, content -> Host(engine, retained, content) },
            bindControls = { player.bindControls(it, boundInput) },
            windowDragArea = { frame.dragArea(it, draggable = !player.fullscreen, onDoubleClick = player::toggleFullscreen) },
            windowDragInput = frame.titleDrag,
            hiddenCursor = desktopHiddenCursor,
            windowActions = if (player.fullscreen) null else ({
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    DesktopWindowActions(frame, Modifier.width(ToolbarTarget), player::toggleFullscreen)
                }
            }),
            back = player::back,
            retry = ::retryPlayback,
            select = { if (attempt.active() && video == player.current) select(it) },
            seek = { if (attempt.awaitingInput()) player.position = it },
            intent = { if (attempt.awaitingInput()) player.playWhenReady = it },
            progress = ::progress,
            failed = ::failed,
            episodeAdvance = countdown,
            ended = { ended(countdown) },
            speed = preferences::changePlayerSpeed,
            fullScreen = player::toggleFullscreen,
            openBrowser = { target ->
                if (!player.offlineOnly) runCatching { Desktop.getDesktop().browse(java.net.URI(target.url)) }
            },
        )
    }

    private fun retryPlayback() {
        if (!attempt.active()) return
        select(video.playerSelection(video, player.position, preference, player.playWhenReady))
    }

    @Composable
    private fun Host(engine: VideoEngine?, retained: Boolean, content: @Composable () -> Unit) {
        if (!player.initialSizeHandled && !retained && engine is DesktopVideoGeometry) {
            LaunchedEffect(engine) {
                val aspect = engine.videoAspect.await()
                if (attempt.active()) {
                    player.initialSizeHandled = true
                    if (!player.fullscreen) player.frame.fitVideo(aspect)
                }
            }
        }
        if (engine is WindowsWebEngine) {
            LaunchedEffect(engine, video) {
                engine.frameMetadata.collect {
                    if (bound()) {
                        sources.networkQualities = PlaybackSourceQualities(video, it.qualities)
                        attempt.metadata = it
                    }
                }
            }
            WindowsWebSurface(engine, player.fullscreen) {
                Box(Modifier.fillMaxSize().secondaryClickBack(player::back)) { content() }
            }
        } else content()
    }

    private fun progress(time: Long, duration: Long) {
        if (!bound()) return
        session.record(video, time, duration)
        player.recovery.observeProgress(video, time)
    }

    private fun failed(time: Long) {
        val input = boundInput ?: return
        // The worker can reject a command before Compose has rebound the new voice.
        if (!ownsInput() || player.pending != null) return
        player.position = time.takeIf { it >= 0L } ?: input.startMs
        player.playWhenReady = player.controls?.intentPlaying ?: player.playWhenReady
        val failure = (player.controls?.engine as? DesktopPlaybackFailure)?.failure
            ?: PlaybackFailure(PlaybackFailureKind.PlayerError)
        player.retainGeneration++
        val reason = failure.userMessage({ messages.playerError }, { messages.bufferingTimeout })
        attempt.recover(player.recovery.afterFailure(player.current, failure.copy(message = reason), player.offlineOnly), messages)
    }

    private fun ended(countdown: NextEpisodeCountdown) {
        if (!bound()) return
        if (!video.hasFollowingEpisodeIn(session.videos)) session.finished.complete(video.id)
        else countdown.start()
    }
}
