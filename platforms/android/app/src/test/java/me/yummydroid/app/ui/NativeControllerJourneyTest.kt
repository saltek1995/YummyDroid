package me.yummydroid.app.ui

import android.app.Application
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.media3.common.C
import androidx.media3.common.DeviceInfo
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.Player
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import me.yummydroid.app.PipPlayerHandle
import me.yummydroid.app.data.AppSettings
import me.yummydroid.app.data.OfflineVideoFile
import me.yummydroid.app.data.PreferredQuality
import me.yummydroid.app.data.ResolvedVideoStream
import me.yummydroid.app.data.SourceQuality
import me.yummydroid.app.data.VideoVariant
import me.yummydroid.app.data.matchingVoiceKey
import me.yummydroid.app.player.PlaybackChangeKind
import me.yummydroid.app.player.PlayerSelection
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
@androidx.annotation.OptIn(UnstableApi::class)
class NativeControllerJourneyTest {
    private val episode = VideoVariant(
        41, 12, "Direct", playerId = 1, dubbing = "Studio", episode = "1",
        url = "https://example.invalid/first.mp4", index = 1, durationSeconds = 100, views = 0,
        sourceQualities = listOf(SourceQuality(1080), SourceQuality(720)),
    )
    private val alternate = episode.copy(id = 42, player = "VK", playerId = 2)
    private val next = episode.copy(id = 43, episode = "2", index = 2, url = "https://example.invalid/next.mp4")
    private val sessions = mutableListOf<PlayerCastSession>()

    @After
    fun releasePlayers() = sessions.forEach { it.release() }

    @Test
    fun periodicProgressUsesThePlayingEpisodesDurationAndPublishesNewTimingWhenAvailable() {
        val saved = mutableListOf<Triple<VideoVariant, Long, Long>>()
        val local = object : ForwardingPlayer(TestTransportPlayer()) {
            var contentDurationMs = C.TIME_UNSET
            override fun getDuration() = C.TIME_UNSET
            override fun getContentDuration() = contentDurationMs
        }
        val current = binding().copy(
            selectedVideo = next.copy(durationSeconds = 456),
            onPlaybackProgress = { video, position, duration -> saved += Triple(video, position, duration) },
        )
        val active = session(current, local = local)
        active.reportProgress()
        active.reportProgress()
        assertEquals(Triple(episode, 35_000L, 100_000L), saved.single())
        local.contentDurationMs = 101_234L
        active.reportProgress()
        assertEquals(Triple(episode, 35_000L, 101_234L), saved.last())
        assertEquals(2, saved.size)
    }

    @Test
    fun openingAnExternalPickerSavesTheNewPlaybackBeforePausingAndReturningResumesOnlyThatPlayer() {
        val original = binding()
        val previous = session(original)
        var active = previous
        val controls = createNativeVideoPlayerControllerBinding(original, previous, latestSession = { active })
        val progress = mutableListOf<Triple<VideoVariant, Long, Long>>()
        val intents = mutableListOf<Boolean>()
        val qualities = mutableListOf<String?>()
        active = session(
            binding(next).copy(
                onPlaybackProgress = { video, position, duration ->
                    assertTrue(active.playbackPlayer.playWhenReady)
                    progress += Triple(video, position, duration)
                },
                onPlayerControlIntentChanged = { video, playing ->
                    assertEquals(next, video)
                    intents += playing
                },
            ),
            onQuality = { qualities += it },
        )
        active.playbackPlayer.seekTo(49_250L)
        controls.onSelectedQualityKeyChange("height:720")
        controls.onExternalOpened()
        assertEquals("height:720", qualities.single())
        assertEquals(Triple(next, 49_250L, 100_000L), progress.single())
        assertFalse(active.playbackPlayer.playWhenReady)
        assertTrue(previous.playbackPlayer.playWhenReady)
        controls.onRequestPlay()
        assertTrue(active.playbackPlayer.playWhenReady)
        controls.onPausePlayback()
        assertFalse(active.playbackPlayer.playWhenReady)
        assertEquals(listOf(false, true, false), intents)
        assertEquals(1, progress.size)
    }

    @Test
    fun seekingDuringReplacementTargetsTheSelectionWhileProgressStillBelongsToTheRetainedFrame() {
        val progress = mutableListOf<Pair<VideoVariant, Long>>()
        val seeks = mutableListOf<Pair<VideoVariant, Long>>()
        val actions = mutableListOf<String>()
        val original = binding().copy(
            onPlaybackProgress = { video, position, _ -> progress += video to position },
            onPlayerControlIntentChanged = { _, _ -> },
        )
        val retained = session(original)
        var current = original
        val controls = createNativeVideoPlayerControllerBinding(original, retained, latestBinding = { current })
        current = original.copy(
            selectedVideo = next, selectionPositionMs = 20_000L, playbackSelectionResolving = true,
            onPlayerControlSeek = { video, position -> seeks += video to position },
            onToggleSubscription = { actions += "subscribe" },
            onEnterPictureInPicture = { actions += "pip" },
            onSettingsChange = { actions += "seek step ${it.seekSeconds}" },
            onBack = { actions += "back" },
        )
        controls.onPlayerControlSeek(30_000L)
        controls.onExternalOpened()
        assertEquals(next to 30_000L, seeks.single())
        assertEquals(episode to 35_000L, progress.single())
        controls.onToggleSubscription()
        controls.onSettingsChange(current.settings.copy(seekSeconds = 15))
        controls.onEnterPictureInPicture()
        controls.onBack()
        assertEquals(listOf("subscribe", "seek step 15", "pip", "back"), actions)
    }

    @Test
    fun castingFromADownloadToAnOnlineQualityKeepsThePausedPositionAndDoesNotChangeSourcePreference() {
        val file = OfflineVideoFile("file:///cache/first.mp4", "video/mp4", 123, "720p")
        val downloaded = episode.copy(localPlaybackUrl = file.playbackUrl, localFiles = listOf(file))
        val changes = mutableListOf<PlayerSelection>()
        val current = binding(downloaded).copy(onCastSelection = { changes += it })
        val active = session(current, remote = true)
        active.playbackPlayer.seekTo(72_400L)
        active.playbackPlayer.pause()
        val controller = createNativeVideoPlayerControllerBinding(current, active)
        assertTrue(controller.isLocalPlayback)
        val menu = controller.toCastControllerBinding(active.context) { error("Unexpected voice picker") }
        menu.onSelectQuality("height:1080")
        assertEquals(
            PlayerSelection(episode, 72_400L, PreferredQuality.P1080, false, PlaybackChangeKind.Quality, false),
            changes.single(),
        )
        assertTrue(active.selectionLoading.value)
        assertFalse(active.playbackPlayer.playWhenReady)
    }

    @Test
    fun changingCastSourcePausesTheReceiverAndFurtherChoicesKeepThePendingPositionAndIntent() {
        val changes = mutableListOf<PlayerSelection>()
        val original = binding()
        val active = session(original, remote = true)
        var current = original.copy(onCastSelection = {
            assertFalse(active.playbackPlayer.playWhenReady)
            assertTrue(active.selectionLoading.value)
            changes += it
        })
        val controller = createNativeVideoPlayerControllerBinding(original, active, latestBinding = { current })
        val menu = controller.toCastControllerBinding(active.context) { error("Unexpected voice picker") }
        menu.onSelectSource("alternate")
        assertEquals(
            PlayerSelection(alternate, 35_000L, PreferredQuality.P720, true, PlaybackChangeKind.Source, true),
            changes.single(),
        )
        current = current.copy(
            selectedVideo = alternate, selectionPositionMs = 52_000L, playWhenReady = true,
            requestedQuality = PreferredQuality.P1080, playbackSelectionResolving = true,
        )
        val updated = createNativeVideoPlayerControllerBinding(current, active)
        updated.toCastControllerBinding(active.context) { error("Unexpected voice picker") }.onSelectSource("direct")
        assertEquals(
            PlayerSelection(episode, 52_000L, PreferredQuality.P1080, true, PlaybackChangeKind.Source, true),
            changes[1],
        )
        assertEquals(2, changes.size)
    }

    @Test
    fun oldCastMenuCannotInterruptAResumeChoiceAnotherEpisodeOrAReconnectedReceiver() {
        val original = binding()
        val receiver = session(original, remote = true)
        var current = original
        var active = receiver
        val controller = createNativeVideoPlayerControllerBinding(
            original, receiver, latestBinding = { current }, latestSession = { active },
        )
        val menu = controller.toCastControllerBinding(active.context) { error("Unexpected voice picker") }
        current = original.copy(episodeResumeChoicePending = true)
        menu.onSelectSource("alternate")
        current = original.copy(selectedVideo = next)
        menu.onSelectQuality("auto")
        current = original
        active = session(original, remote = true)
        menu.onSelectSource("alternate")
        assertTrue(receiver.playbackPlayer.playWhenReady)
        assertTrue(active.playbackPlayer.playWhenReady)
        assertFalse(receiver.selectionLoading.value)
        assertFalse(active.selectionLoading.value)
        val phone = session(original)
        createNativeVideoPlayerControllerBinding(original, phone).selectCastVoice(phone.context, next)
        assertTrue(phone.playbackPlayer.playWhenReady)
        assertFalse(phone.selectionLoading.value)
    }

    private fun binding(video: VideoVariant = episode) = NativeVideoPlayerRuntimeBinding(
        stream = ResolvedVideoStream(video.localPlaybackUrl.ifEmpty { video.url }, "video/mp4", emptyMap()),
        animeTitle = "Series", currentVideo = video, interactive = true, settings = AppSettings(),
        startPositionMs = 0, playbackPreferredQuality = PreferredQuality.P720, playbackMetadataLoading = false,
        playbackSelectionResolving = false, playWhenReady = true,
        groups = listOf(video, alternate, next).groupBy { it.matchingVoiceKey },
        selectedKey = video.matchingVoiceKey, selectedSourceKey = "direct",
        sourceOptions = listOf(SourceOption("direct", "Direct", episode), SourceOption("alternate", "VK", alternate)),
        previousVideo = null, nextVideo = next, allowSubscription = true, subscriptionActive = false,
        onToggleSubscription = {}, onCastSelection = { error("Obsolete Cast command: $it") },
        onPlayVideoAt = { _, _ -> error("Unexpected episode change") },
        onPlaybackFailed = { _, _, failure -> error("Unexpected playback failure: $failure") },
        onPlaybackStarted = {}, onPlaybackEnded = {}, onPlaybackProgress = { _, _, _ -> },
        onPlayerControlIntentChanged = { _, _ -> error("Unexpected manual playback command") },
        canUsePictureInPicture = true, isInPictureInPicture = false, onEnterPictureInPicture = {},
        onSettingsChange = {}, onBack = {}, offlineMode = false, modifier = Modifier,
    )

    private fun session(
        binding: NativeVideoPlayerRuntimeBinding,
        remote: Boolean = false,
        local: Player = TestTransportPlayer(),
        onQuality: (String?) -> Unit = {},
    ): NativeVideoPlayerRuntimeSession {
        val player = if (remote) object : ForwardingPlayer(local) {
            override fun getDeviceInfo() = DeviceInfo.Builder(DeviceInfo.PLAYBACK_TYPE_REMOTE).build()
        } else local
        val cast = PlayerCastSession.localOnly(player)
        sessions += cast
        val actions = NativePlayerPlaybackActions(player, AppNavigationController(), onControlIntent = {
            binding.onPlayerControlIntentChanged(binding.selectedVideo, it)
        })
        val selection = NativePlayerSelectionSnapshot(
            tracks = Tracks.EMPTY, playbackSourceOptions = binding.sourceOptions,
            subtitleOptions = emptyList(), subtitlesLoading = false, voiceOptions = emptyList(),
            qualityOptions = emptyList(), selectedQualityKey = null, selectedSubtitleKey = SUBTITLE_OFF_KEY,
            streamSelectedQualityKey = null, onTracksChanged = {}, onSelectedQualityKeyChanged = onQuality,
            onSelectedSubtitleKeyChanged = {}, onControllerSelectedSubtitleKeyChanged = {},
        )
        return NativeVideoPlayerRuntimeSession(
            reusablePlayer = null, context = RuntimeEnvironment.getApplication(), activity = null, player = player,
            displayModePlayer = null, playbackPlayer = player, castSession = cast, playbackActions = actions,
            playerView = mutableStateOf(null), playerControlTexts = defaultPlayerControlTexts, selection = selection,
            pipPlayerHandle = object : PipPlayerHandle {
                override val isPlaying get() = player.isPlaying
                override fun play() = actions.requestStart()
                override fun pause() = actions.pause()
            },
            currentSettings = mutableStateOf(binding.settings),
            currentProgressCallback = mutableStateOf(binding.onPlaybackProgress),
            currentProgressVideo = mutableStateOf(binding.currentVideo),
            latestQualityOptions = mutableStateOf(selection.qualityOptions),
            latestSelectedQualityKey = mutableStateOf(selection.selectedQualityKey),
            latestPlaybackPreferredQuality = mutableStateOf(binding.playbackPreferredQuality),
            latestStreamSelectedQualityKey = mutableStateOf(selection.streamSelectedQualityKey),
            fallbackSuppressedUntilMs = mutableLongStateOf(0), selectionLoading = mutableStateOf(false),
        )
    }
}
