package me.yummydroid.app.ui

import android.media.AudioFocusRequest
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.compose.runtime.*
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.core.view.descendants
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.math.abs
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.job
import me.yummydroid.app.*
import me.yummydroid.app.R
import me.yummydroid.app.data.AppSettings
import me.yummydroid.app.data.HistoryAnimeCacheStorage
import me.yummydroid.app.data.PlaybackProgressStorage
import me.yummydroid.app.data.PreferredQuality
import me.yummydroid.app.data.SiteHistoryMode
import me.yummydroid.app.data.UserProfile
import me.yummydroid.app.data.VideoVariant
import me.yummydroid.app.data.YummyAnimeRepository
import me.yummydroid.app.data.matchingVoiceTitle
import me.yummydroid.app.data.selectedOfflinePlayback
import me.yummydroid.app.ui.theme.YummyDroidTheme
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Drive the shared voice picker through the Android action and session coordinators into Media3. */
@RunWith(AndroidJUnit4::class)
@androidx.annotation.OptIn(UnstableApi::class)
class VoiceSelectionJourneyTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val fixtures by lazy {
        File(instrumentation.targetContext.cacheDir, "voice-" + java.util.UUID.randomUUID()).apply { check(mkdir()) }
    }
    private val scope = MainScope()
    private val sent = CopyOnWriteArrayList<Pair<Long, Long>>()
    private val isolatedPrefs = mutableSetOf<String>()
    private val historyContext = object : android.content.ContextWrapper(instrumentation.targetContext) {
        override fun getApplicationContext() = this
        override fun getSharedPreferences(name: String, mode: Int): android.content.SharedPreferences {
            val file = fixtures.name + "-" + name
            isolatedPrefs += file
            return super.getSharedPreferences(file, mode)
        }
    }
    private val state = MutableStateFlow(YummyDroidUiState())
    private val current = { state.value }
    private val update: ((YummyDroidUiState) -> YummyDroidUiState) -> Unit = { state.update(it) }
    private val route get() = state.value.route as AppRoute.Player
    private val probe = PlaybackToneProbe()
    private val decorate = probe::decorate
    private var mounted by mutableStateOf(true)
    private var pending: CompletableDeferred<Unit>? = null
    private lateinit var first: VideoVariant
    private lateinit var second: VideoVariant
    private lateinit var voice: String
    private lateinit var more: String
    private lateinit var playPause: String

    @Test
    fun switchingVoicesKeepsPlayingOrWaitsForExplicitResumeWhenPaused() {
        openPlayer()
        pick(second, retained = first, playing = true)
        resolve(second, playing = true)
        awaitTone(880)

        toggle()
        awaitReady(second, playing = false)
        val pausedAt = compose.runOnIdle { checkNotNull(player()).currentPosition }
        pick(first, retained = second, playing = false)
        resolve(first, playing = false)
        compose.runOnIdle { assertNear(pausedAt, checkNotNull(player()).currentPosition) }
        toggle()
        awaitReady(first, playing = true)
        awaitTone(440)
    }

    @Test
    fun signedInViewerSendsTheDecodedFrameForEachSelectedVoice() {
        openPlayer(viewer = UserProfile(42, "Test", ""))
        toggle()
        awaitReady(first, playing = false)
        val position = compose.runOnIdle { checkNotNull(player()).currentPosition }
        compose.waitUntil(5_000) { sent.any { it.first == first.id } }
        assertNear(position, sent.last().second)
        pick(second, retained = first, playing = false)
        resolve(second, playing = false)
        toggle()
        awaitReady(second, playing = true)
        compose.waitUntil(5_000) { compose.runOnUiThread { checkNotNull(player()).currentPosition > position + 1_000L } }
        // The API truncates to seconds. The player keeps advancing during queueing and HTTP dispatch.
        val before = compose.runOnIdle { checkNotNull(player()).currentPosition / 1_000L * 1_000L }
        compose.mainClock.advanceTimeBy(15_100L)
        compose.waitUntil(5_000) { sent.any { (id, time) -> id == second.id && time >= before } }
        val after = compose.runOnIdle { checkNotNull(player()).currentPosition }
        assertEquals(second.id, sent.last().first)
        assertTrue(sent.last().second in before..after)
    }

    @Test
    fun audioOutputChangeRechecksFormatAndKeepsTheSelectedVoice() {
        openPlayer(PreferredQuality.P1080)
        pick(second, retained = first, playing = true)
        resolve(second, playing = true)
        awaitTone(880)

        probe.requestFormatChange()
        compose.waitUntil("Media3 did not recheck AAC support after the output changed", 5_000) { probe.formatRechecked }
        awaitTone(880)
        awaitReady(second, playing = true)
        compose.runOnIdle {
            assertEquals(second.id, route.video.id)
            assertEquals(PreferredQuality.P1080, route.preferredQuality)
        }
    }

    @Test
    fun switchingBetweenMuxedMp4AndSeparateHlsAudioChangesTheOutputSignal() =
        switchToExternalAudio(PreferredQuality.Auto)

    @Test
    fun unavailablePreferredHeightKeepsExternalHlsAudioDuringVideoTrackSelection() =
        switchToExternalAudio(PreferredQuality.P1080)

    private fun switchToExternalAudio(preference: PreferredQuality) {
        openPlayer(preference)
        val url = nativeHlsFixture(fixtures, externalAudio = true)
        val separate = second.copy(
            id = 3L, url = url, dubbing = "External dub", localPlaybackUrl = url,
            localMimeType = "application/x-mpegURL",
        )
        compose.runOnIdle { state.update { it.copy(videos = LoadState.Ready(listOf(first, separate))) } }
        pick(separate, retained = first, playing = true)
        resolve(separate, playing = true)
        compose.waitUntil(10_000) {
            compose.runOnUiThread {
                val height = checkNotNull(player()).videoSize.height
                if (preference == PreferredQuality.Auto) height > 0 else height == 720
            }
        }
        compose.runOnIdle { assertEquals(preference, route.preferredQuality) }
        awaitTone(660)
        pick(first, retained = separate, playing = true)
        resolve(first, playing = true)
        awaitTone(440)
    }

    @Test
    fun aPauseDuringVoiceResolutionAppliesToTheNewVoice() {
        openPlayer()
        pick(second, retained = first, playing = true)
        toggle()
        compose.runOnIdle { assertFalse(route.playWhenReady) }
        resolve(second, playing = false)
        toggle()
        awaitReady(second, playing = true)
        awaitTone(880)
    }

    @Test
    @androidx.test.filters.SdkSuppress(minSdkVersion = Build.VERSION_CODES.O)
    fun focusReturningWhileSwitchingDoesNotStartTheOldVoice() {
        openPlayer()
        val audio = checkNotNull(instrumentation.targetContext.getSystemService(AudioManager::class.java))
        val interruption = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
            .setOnAudioFocusChangeListener { }
            .build()
        try {
            assertEquals(AudioManager.AUDIOFOCUS_REQUEST_GRANTED, audio.requestAudioFocus(interruption))
            compose.waitUntil(5_000) {
                compose.runOnUiThread {
                    player()?.playbackSuppressionReason == Player.PLAYBACK_SUPPRESSION_REASON_TRANSIENT_AUDIO_FOCUS_LOSS
                }
            }
            pick(second, retained = first, playing = true)
        } finally {
            audio.abandonAudioFocusRequest(interruption)
        }
        compose.runOnIdle { assertFalse(checkNotNull(player()).playWhenReady) }
        resolve(second, playing = true)
        awaitTone(880)
    }

    @Test
    fun reselectingOriginalVoiceCancelsPendingSwitchAndRestoresAudio() {
        openPlayer()
        val superseded = pick(second, retained = first, playing = true)
        val position = route.startPositionMs
        pick(first, retained = first, playing = true)
        assertTrue("Previous resolution was still running", superseded.isCancelled)
        assertEquals(position, route.startPositionMs)
        resolve(first, playing = true)
        awaitTone(440)
    }

    private fun openPlayer(preference: PreferredQuality = PreferredQuality.Auto, viewer: UserProfile? = null) {
        first = video(1L, "First dub", "av-180s.mp4", 180)
        second = video(2L, "Second dub", "stereo-60s.mp4", 60)
        state.value = YummyDroidUiState(
            settings = AppSettings(autoplayNextEpisode = false, skipOpeningsAndEndings = false, defaultQuality = preference),
            videos = LoadState.Ready(listOf(first, second)),
            auth = AuthUiState(viewer),
            historyMode = if (viewer == null) SiteHistoryMode.Disabled else SiteHistoryMode.Synchronize,
        )
        val session = PlaybackSessionCoordinator(
            scope, PlaybackSourceCoordinator(
                resolveLocalStream = { video ->
                    // Owning this gate in the resolver's job makes supersession observable.
                    val gate = CompletableDeferred<Unit>(currentCoroutineContext().job)
                    pending = gate
                    gate.await()
                    checkNotNull(video.selectedOfflinePlayback()).stream
                },
                resolveBestPlayback = { _, _, _, _ -> error("Expected a local recording") },
                couldNotSelectSourceMessage = { "No recording" },
            ),
            current, update, { _, _, _ -> error("Unexpected metadata request") },
            { "https://fixture.invalid" }, { "Offline" }, { "Timeout" }, { throw it },
        )
        val runtime = runtime(session)
        val actions = PlayerScreenActions(
            onSelectGroup = { group -> state.update { it.copy(selectedVideoGroup = group) } },
            onSelection = runtime::selectPlayerVideo,
            onChooseResumePosition = runtime::choosePlayerResumePosition,
            onToggleVideoSubscription = {}, onRetry = runtime::retryVideo,
            onPlaybackFailed = { _, position, failure -> error("Playback failed at $position ms ($failure)") },
            onPlaybackStarted = runtime::confirmPlaybackSource, onPlaybackEnded = runtime::handlePlaybackEnded,
            onPlaybackProgress = if (viewer != null) runtime::savePlaybackProgress
                else { video, position, _ -> session.observePlaybackProgress(video, position) },
            onPlaybackCheckpoint = session::savePlaybackCheckpoint,
            onPlaybackSeek = runtime::updatePendingRecoveryPosition,
            onPlaybackIntentChanged = runtime::updatePendingRecoveryIntent,
            onPlayerControlIntentChanged = runtime::updatePendingPlaybackIntent,
            onPlayerControlSeek = runtime::updatePendingPlaybackPosition,
            onEnterPictureInPicture = {}, onSettingsChange = {}, onBack = {}, onRegisterModalInputActionHandler = {},
        )
        compose.runOnUiThread { runtime.playVideo(first, "Local episode", startPositionMs = 20_000L) }
        compose.setContent {
            CompositionLocalProvider(
                LocalAppNavigationController provides remember { AppNavigationController() },
                LocalPlayerCastEnabled provides false,
                LocalAudioOutputDecorator provides decorate,
            ) {
                YummyDroidTheme {
                    voice = uiText(R.string.player_voice)
                    more = uiText(R.string.player_more)
                    playPause = uiText(R.string.player_play_pause)
                    if (mounted) PlayerScreen(state.collectAsState().value.screen(), actions)
                }
            }
        }
        resolve(first, playing = true)
        awaitTone(440)
    }

    @After
    fun closePlayer() {
        try {
            compose.runOnIdle { mounted = false }
            compose.waitForIdle()
        } finally {
            scope.cancel()
            isolatedPrefs.forEach { instrumentation.targetContext.deleteSharedPreferences(it) }
            fixtures.deleteRecursively()
        }
    }

    private fun video(id: Long, dub: String, asset: String, seconds: Int): VideoVariant {
        val file = File(fixtures, asset)
        instrumentation.context.assets.open("media/realtime-buffer/$asset").use { input ->
            file.outputStream().use(input::copyTo)
        }
        val url = Uri.fromFile(file).toString()
        return VideoVariant(
            id = id, animeId = 1L, player = "Local", dubbing = dub, episode = "1", index = 1,
            url = url, durationSeconds = seconds, views = 0L, localPlaybackUrl = url, localMimeType = "video/mp4",
        )
    }

    private fun showControls() {
        if (compose.onAllNodesWithContentDescription(playPause).fetchSemanticsNodes().isEmpty()) {
            compose.onRoot().performTouchInput { click() }
            compose.waitUntil(5_000) { compose.onAllNodesWithContentDescription(playPause).fetchSemanticsNodes().isNotEmpty() }
        }
    }

    private fun toggle() {
        showControls()
        compose.onNodeWithContentDescription(playPause).assertIsEnabled().performClick()
    }

    private fun pick(target: VideoVariant, retained: VideoVariant, playing: Boolean): CompletableDeferred<Unit> {
        showControls()
        val tool = compose.onNodeWithContentDescription(voice)
        if (compose.onAllNodesWithContentDescription(voice).fetchSemanticsNodes().isEmpty()) {
            compose.onNodeWithContentDescription(more).performClick()
            tool.assert(hasAnyAncestor(isPopup())).performScrollTo()
        }
        tool.assertIsDisplayed().assertIsEnabled().performClick()
        compose.runOnIdle { pending = null }
        compose.onNode(hasText(target.matchingVoiceTitle) and hasAnyAncestor(isPopup())).performClick()
        compose.onNode(playerMenuPopup).assertDoesNotExist()
        compose.waitUntil("Voice resolver did not start", 5_000) { compose.runOnUiThread { pending != null } }
        return compose.runOnIdle {
            assertEquals(LoadState.Loading, state.value.playerStream)
            assertEquals(target.id, route.video.id)
            assertEquals(playing, route.playWhenReady)
            val previous = checkNotNull(player())
            assertEquals("video:${retained.id}", previous.currentMediaItem?.mediaId)
            assertFalse(previous.playWhenReady)
            assertNear(previous.currentPosition, route.startPositionMs)
            checkNotNull(pending)
        }
    }

    private fun resolve(target: VideoVariant, playing: Boolean) {
        val position = compose.runOnIdle {
            val start = route.startPositionMs
            check(checkNotNull(pending).complete(Unit))
            start
        }
        awaitReady(target, playing)
        compose.runOnIdle {
            assertEquals(target.groupKey, state.value.selectedVideoGroup)
            assertNear(position, checkNotNull(player()).currentPosition)
        }
    }

    private fun player() = (compose.activity.window.decorView as ViewGroup)
        .descendants.filterIsInstance<YummyPlayerView>().firstOrNull()?.player

    private fun awaitReady(target: VideoVariant, playing: Boolean) {
        compose.waitUntil("Voice ${target.dubbing} did not become ready, playing=$playing", 20_000) {
            compose.runOnUiThread {
                val active = player()
                state.value.playerStream is LoadState.Ready && active?.currentMediaItem?.mediaId == "video:${target.id}" &&
                    active.playbackState == Player.STATE_READY && active.playWhenReady == playing && active.isPlaying == playing
            }
        }
    }

    private fun awaitTone(hz: Int) {
        probe.reset()
        compose.waitUntil("Missing ${hz}Hz output from the selected voice", 5_000) { probe.heard(hz) }
    }

    private fun assertNear(expected: Long, actual: Long) {
        assertTrue("Expected a position near $expected ms, got $actual ms", abs(actual - expected) <= 1_000L)
    }

    private fun YummyDroidUiState.screen(): PlayerScreenState {
        val player = route as AppRoute.Player
        return PlayerScreenState(
            animeTitle = player.animeTitle, video = player.video, interactive = true, settings = settings,
            startPositionMs = player.startPositionMs, preferredQuality = player.preferredQuality,
            allVideos = videos.readyListOrEmpty(), selectedGroup = selectedVideoGroup, streamState = playerStream,
            playbackMetadataLoading = playbackMetadataLoading, resumeChoicePositionMs = player.resumeChoicePositionMs,
            playWhenReady = player.playWhenReady, isInPictureInPicture = false, forcedOfflineMode = offlineTitleMode,
            allowSubscriptions = false, canUsePictureInPicture = false, episodeResumeChoice = player.episodeResumeChoice,
        )
    }

    private fun runtime(session: PlaybackSessionCoordinator): PlaybackActionRuntime {
        val context = instrumentation.targetContext
        val repository = YummyAnimeRepository(
            api = profileNavigationApi { error("Unexpected API call") }, context = context, isNetworkAvailable = { false },
        )
        val progress = PlaybackProgressStorage(historyContext)
        val storage = HistoryAnimeCacheStorage(historyContext)
        val viewer = state.value.auth.profile?.id
        if (viewer != null) {
            progress.switchProfile(viewer)
            check(progress.setHistoryMode(progress.viewer, state.value.historyMode))
        }
        val account = profileNavigationApi { request ->
            check(request.method == "PUT" && viewer != null)
            val buffer = okio.Buffer()
            checkNotNull(request.body).writeTo(buffer)
            val seconds = org.json.JSONObject(buffer.readUtf8()).getLong("time")
            sent += request.url.pathSegments.last().toLong() to seconds * 1_000L
            "true"
        }
        val delivery = ClientProgressDelivery()
        val cache = ProfilePlaybackHistoryCache()
        val operations = LatestStateOperationCoordinator()
        val retry: CaptchaRetry = { _, _ -> false }
        val history = createWatchHistoryCoordinator(progress, storage, repository, delivery)
        val browse = BrowseContentCoordinator(
            scope, current, update, { error("Unexpected catalog lookup") }, { emptyList() }, { emptyList() },
            history, operations, retry, { "Offline" }, { 0L },
        )
        val marks = AnimeMarkCoordinator(scope, current, update, repository.titleMarkActions, { null }, retry, {}, {}, {})
        return PlaybackActionRuntime(
            scope, repository, session, marks,
            PlaybackHistoryStateRuntime(
                scope, state, progress, history, delivery, operations, cache,
                { owner, sample ->
                    check(owner == viewer)
                    account.saveWatchProgress(sample, "fixture")
                },
                retry, { it == viewer },
            ),
            progress, storage, delivery, cache, browse, current, update,
            updateCachedPlaybackProgress = { _, _ -> }, clearCachedPlaybackProgress = {},
            isActiveProfile = { false }, requestCaptchaRetry = retry, playbackFailureReason = { it.toString() },
            openAnime = { _, _ -> error("Unexpected navigation") }, showNotice = { error(it) },
        )
    }
}
