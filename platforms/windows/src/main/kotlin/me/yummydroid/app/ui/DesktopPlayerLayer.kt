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
    create: (VideoInput) -> VideoEngine = ::WindowsVlcEngine,
    surface: @Composable (VideoEngine, Modifier) -> Unit = { engine, modifier -> WindowsVlcSurface(engine, modifier) },
    qualityPreferences: PlaybackQualityPreferences = remember(session) { PlaybackQualityPreferences() },
) = key(session) {
    var initialSizeHandled by remember { mutableStateOf(false) }
    var fullscreen by remember { mutableStateOf(session.options.fullscreen) }
    val currentFrame by rememberUpdatedState(frame)
    DisposableEffect(session) { onDispose { currentFrame.fullscreen(false) } }
    LaunchedEffect(fullscreen) { currentFrame.fullscreen(fullscreen) }
    val settings = session.options.client
    val selections = preferences.playbackSelections
    var current by remember { mutableStateOf(session.initial) }
    var position by remember { mutableLongStateOf(session.resume(current)) }
    var playWhenReady by remember { mutableStateOf(true) }
    var quality by remember {
        mutableStateOf(session.initialQuality ?: qualityPreferences.forAnime(current.animeId, settings.defaultQuality))
    }
    var revision by remember { mutableIntStateOf(0) }
    val recovery = remember { PlaybackRecovery(System::currentTimeMillis) }
    val viewer = context.profileId
    val offlineOnly by rememberUpdatedState(session.access(context).offlineOnly)
    val offlineLabel = uiText(R.string.ui_episode_unavailable_offline)
    val errorLabel = uiText(R.string.ui_could_not_select_video_source)
    val timeoutLabel = uiText(R.string.ui_some_sources_did_not_respond)
    val playerError = uiText(R.string.ui_playback_player_error)
    val bufferingTimeout = uiText(R.string.ui_playback_buffer_not_filling)
    val sourceResolver = remember(session, viewer) {
        PlaybackSourceResolver { video, preference, waitForRuntimeSubtitles ->
            val height = currentFrame.screenHeightPx()
            withContext(Dispatchers.IO) {
                session.resolve?.invoke(video, preference) ?: resolveDesktopMedia(
                    video, preference, desktopDownloadClient, embedded = true, screenHeightPx = height,
                    waitForRuntimeSubtitles = waitForRuntimeSubtitles,
                )
            }
        }
    }
    val sources = remember(viewer, selections) {
        PlaybackSourceCoordinator(
            resolveLocalStream = { video ->
                val path = withContext(Dispatchers.IO) { checkNotNull(session.localPath(video)) }
                ResolvedVideoStream(path, null, emptyMap())
            },
            resolveBestPlayback = sourceResolver::resolveBestPlayback,
            couldNotSelectSourceMessage = { errorLabel },
            readPlaybackSelection = { selections.read(viewer, it) },
            savePlaybackSelection = { selections.save(viewer, it) },
        ).also { it.bindRecovery(recovery) }
    }
    var controls by remember { mutableStateOf<PlayerRemote?>(null) }
    var controlsInput by remember { mutableStateOf<VideoInput?>(null) }
    var pending by remember { mutableStateOf<PlayerEpisodeResumeChoice?>(null) }
    var restorePlaying by remember { mutableStateOf(false) }
    var retainGeneration by remember { mutableIntStateOf(0) }
    fun switch(change: PlayerSelection) {
        if (!session.finished.isActive) return
        controls?.saveBeforeExit()
        recovery.resetAttempts()
        sources.resetRuntime(change.rememberPlaybackChange(qualityPreferences, sources::rememberManualSource))
        position = change.positionMs
        playWhenReady = change.playWhenReady
        quality = change.quality
        current = change.video
        revision++
    }
    fun select(request: PlayerSelection) {
        if (!session.finished.isActive) return
        val (change, offer) = current.planPlaybackChange(
            request, session.videos, pending != null, currentFrame.screenHeightPx(), readHistory,
        ) ?: return
        if (offer == null) {
            switch(change)
        } else {
            restorePlaying = change.previousPlayWhenReady
            controls?.setPlaying(false)
            pending = offer
        }
    }
    fun cancelChoice() {
        pending = null
        controls?.setPlaying(restorePlaying)
    }
    fun back() {
        if (pending != null) return cancelChoice()
        if (fullscreen) fullscreen = false else {
            controls?.saveBeforeExit()
            session.finished.complete(null)
        }
    }
    Box(Modifier.fillMaxSize().secondaryClickBack(::back)) {
        val video = current
        val attempt = revision
        val preference = quality
        var resolving by remember(attempt) { mutableStateOf(true) }
        var retry by remember(attempt) { mutableStateOf<RecoveryStep.Retry?>(null) }
        val screenHeight = remember(attempt) { frame.screenHeightPx() }
        var metadata by remember(attempt) { mutableStateOf(YummyFrameMetadata()) }
        var browserProvider by remember(attempt) { mutableStateOf<PlaybackProvider?>(null) }
        var input by remember(attempt) { mutableStateOf<VideoInput?>(null) }
        var captions by remember(attempt) { mutableStateOf(emptyList<ResolvedSubtitleTrack>()) }
        var networkQualities by remember(viewer) { mutableStateOf<PlaybackSourceQualities?>(null) }
        val qualities = networkQualities?.forVideo(video).orEmpty()
        var mirrors by remember(attempt) { mutableStateOf<PlaybackMirrors?>(null) }
        var error by remember(attempt) { mutableStateOf<String?>(null) }
        fun active() = attempt == revision && session.finished.isActive
        fun load(media: ResolvedVideoStream) {
            input = VideoInput(
                media.url, media.headers, startMs = position, speed = preferences.current.playerSpeed.value, subtitles = captions,
                subtitleAppearance = settings.subtitleAppearance,
                targetHeight = media.selectedVideoHeight ?: preference.playbackTargetHeight(screenHeight),
                sessionDescriptor = media.sessionDescriptor, providerAudioId = media.providerAudioId,
                mimeType = media.mimeType, cvhRequestRecovery = media.cvhRequestRecovery,
                bufferPreset = settings.playerBufferPreset, durationSeconds = current.durationSeconds,
            )
            resolving = false
        }
        fun recover(step: RecoveryStep) {
            if (!active()) return
            input = null
            resolving = false
            if (pending != null) return
            when (step) {
                is RecoveryStep.Stop -> error = step.message ?: if (offlineOnly) offlineLabel else playerError
                is RecoveryStep.Retry -> {
                    resolving = true
                    retry = step
                }
            }
        }
        val retryStep = retry
        LaunchedEffect(session, viewer, attempt, offlineOnly, retryStep) {
            // A connection change cancels pending requests, never the active video input.
            if (!resolving || input != null) return@LaunchedEffect
            if (retryStep != null) {
                if (offlineOnly) recover(RecoveryStep.Stop(offlineLabel))
                else if (recovery.awaitRetry(video, retryStep, ::active) && pending == null) revision++
                else if (active()) resolving = false
                return@LaunchedEffect
            }
            val requested = if (offlineOnly) session.localVariant(video, preference, screenHeight) else video
            error = when {
                requested == null -> offlineLabel
                offlineOnly -> null
                else -> recovery.cooldownMessage(video)
            }
            if (requested == null || error != null) {
                resolving = false
                return@LaunchedEffect
            }
            try {
                val pool = sources.candidates(requested, session.videos, emptySet())
                val resolved = sources.resolve(
                    requested, sources.sessionCandidates(requested, pool, locked = attempt != 0),
                    preference, fastStart = true, screenHeightPx = screenHeight,
                )
                val media = resolved.stream
                currentCoroutineContext().ensureActive()
                if (!active() || offlineOnly && !resolved.video.isOfflineAvailable) return@LaunchedEffect
                current = resolved.video
                fun applyMetadata(stream: ResolvedVideoStream) {
                    captions = stream.subtitles.filter { desktopWebUri(it.uri) != null }
                        .map { it.withSubtitleRequestHeaders(stream.url, stream.headers) }
                    if (!resolved.video.isOfflineAvailable) {
                        networkQualities = PlaybackSourceQualities(resolved.video, stream.availableQualities)
                    }
                }
                applyMetadata(media)
                browserProvider = media.provider.takeIf { media.isYummyFrame }
                mirrors = PlaybackMirrors(media)
                load(media)
                if (offlineOnly || resolved.video.isOfflineAvailable) return@LaunchedEffect
                val playing = input
                val enriched = try {
                    sourceResolver.resolvePlaybackMetadata(resolved, pool, preference)
                } catch (failure: Exception) {
                    currentCoroutineContext().ensureActive()
                    if (failure is CancellationException && failure !is TimeoutCancellationException) throw failure
                    // The initial stream remains playable when optional metadata is unavailable.
                    return@LaunchedEffect
                }
                if (!offlineOnly && active() && current == resolved.video && input === playing && enriched !== resolved) {
                    applyMetadata(enriched.stream)
                }
            } catch (failure: Exception) {
                currentCoroutineContext().ensureActive()
                if (failure is CancellationException && failure !is TimeoutCancellationException) throw failure
                if (active()) recover(recovery.afterResolutionFailure(
                    requested, failure, offlineOnly, { errorLabel }, { timeoutLabel },
                ))
            }
        }
        val previous = key(retainGeneration) { rememberReadyPlayback(video, position, preference, input) }
        val target = playbackTarget(video, position, preference, input, previous)
        val boundInput = input
        val adjacent = remember(video, offlineOnly, preference, screenHeight) {
            session.adjacent(video, offlineOnly, preference, screenHeight)
        }
        val next = adjacent.second
        val countdown = rememberEpisodeAdvance(
            identity = attempt,
            settings = { settings },
            available = { pending == null && active() && next != null },
            onAdvance = { if (next != null) select(video.playerSelection(next, 0, preference, true)) },
        )
        val subtitles = rememberDesktopSubtitleTools(
            video, session.title, settings, controls.takeIf { controlsInput === input }, input, offlineOnly, captions,
        )
        ClientVideoPlayer(
            item = PlayerItem(
                session.title, video, session.videos, target.stream, resolving, preference, qualities, settings.seekSeconds,
                resumeMs = position, retained = target.retained,
                error = error,
                offlineOnly = offlineOnly,
                adjacent = adjacent,
                playWhenReady = playWhenReady,
                autoSkip = settings.skipOpeningsAndEndings,
                skipSegments = metadata.controllerVideo(video).skipSegments,
                skipCountdownSeconds = settings.skipCountdownSeconds,
                showSkipTimelineMarkers = settings.showSkipTimelineMarkers,
            ),
            events = PlayerEvents(
                fullscreen = fullscreen, subtitles = subtitles.takeIf { browserProvider == null },
                transparentSurface = browserProvider != null,
                host = { engine, content ->
                    if (!initialSizeHandled && !target.retained && engine is DesktopVideoGeometry) {
                        LaunchedEffect(engine) {
                            val aspect = engine.videoAspect.await()
                            if (active()) {
                                initialSizeHandled = true
                                if (!fullscreen) currentFrame.fitVideo(aspect)
                            }
                        }
                    }
                    if (engine is WindowsWebEngine) {
                        LaunchedEffect(engine) {
                            engine.frameMetadata.collect {
                                if (active() && boundInput != null && boundInput === input) {
                                    networkQualities = PlaybackSourceQualities(video, it.qualities)
                                    metadata = it
                                }
                            }
                        }
                        WindowsWebSurface(engine, fullscreen) { Box(Modifier.fillMaxSize().secondaryClickBack(::back)) { content() } }
                    } else content()
                },
                bindControls = {
                    controls = it
                    controlsInput = if (it == null) null else boundInput
                },
                windowDragArea = if (fullscreen) null else frame.dragArea,
                windowDragInput = frame.titleDrag,
                hiddenCursor = desktopHiddenCursor,
                windowActions = if (fullscreen) null else ({
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        DesktopWindowActions(frame, Modifier.width(ToolbarTarget)) { fullscreen = true }
                    }
                }),
                back = ::back, retry = { if (active()) select(video.playerSelection(video, position, preference, playWhenReady)) },
                select = { change -> if (active()) select(change) },
                seek = { if (active() && input == null && resolving) position = it },
                intent = { if (active() && input == null && resolving) playWhenReady = it },
                progress = { time, duration ->
                    if (active() && boundInput != null && boundInput === input) {
                        session.record(video, time, duration)
                        recovery.observeProgress(video, time)
                    }
                },
                started = { if (active() && boundInput != null && boundInput === input) sources.confirm(current, video) },
                failed = { time ->
                    if (active() && boundInput != null && boundInput === input && pending == null) {
                        position = time.takeIf { it >= 0L } ?: boundInput.startMs
                        playWhenReady = controls?.intentPlaying ?: playWhenReady
                        val failure = (controls?.engine as? DesktopPlaybackFailure)?.failure
                            ?: PlaybackFailure(PlaybackFailureKind.PlayerError)
                        val mirror = if (offlineOnly) null else mirrors?.next(boundInput.location, failure)
                        if (mirror != null) {
                            load(mirror)
                        } else {
                            retainGeneration++
                            val reason = failure.userMessage({ playerError }, { bufferingTimeout })
                            recover(recovery.afterFailure(video, failure.copy(message = reason), offlineOnly))
                        }
                    }
                },
                episodeAdvance = countdown,
                ended = {
                    if (active() && boundInput != null && boundInput === input) {
                        if (!video.hasFollowingEpisodeIn(session.videos)) session.finished.complete(video.id)
                        else countdown.start()
                    }
                },
                speed = preferences::changePlayerSpeed, fullScreen = { fullscreen = !fullscreen },
                openBrowser = { target ->
                    if (!offlineOnly) runCatching { Desktop.getDesktop().browse(java.net.URI(target.url)) }
                },
            ),
            create = { request ->
                browserProvider?.let { WindowsWebEngine(request, it, preference, DEFAULT_SITE_BASE_URL, screenHeight, playWhenReady, video.durationSeconds) }
                    ?: create(request)
            },
            surface = { engine, modifier -> if (engine !is WindowsWebEngine) surface(engine, modifier) },
        )
        pending?.let { offer ->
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
}
