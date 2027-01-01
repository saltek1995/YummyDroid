package me.yummydroid.app.ui

import android.view.ContextThemeWrapper
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.media3.common.DeviceInfo
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import me.yummydroid.app.R
import me.yummydroid.app.data.AppSettings
import me.yummydroid.app.data.PlaybackProvider
import me.yummydroid.app.data.PreferredQuality
import me.yummydroid.app.data.ResolvedVideoStream
import me.yummydroid.app.data.VideoVariant
import me.yummydroid.app.data.matchingVoiceKey
import org.junit.Test
import org.robolectric.RuntimeEnvironment

@androidx.annotation.OptIn(UnstableApi::class)
class CastPlaybackTransitionsTest : RobolectricComposeFixture() {
    private val episode = VideoVariant(
        41, 12, "Direct", dubbing = "Studio", episode = "1", url = "https://example.invalid/first.mp4",
        index = 1, durationSeconds = 100, views = 0,
    )
    private val next = episode.copy(id = 42, episode = "2", index = 2, url = "https://example.invalid/second.mp4")
    private val advances = mutableListOf<Pair<Long, Long>>()
    private val ended = mutableListOf<Long>()
    private lateinit var session: NativeVideoPlayerRuntimeSession
    private lateinit var controls: PlayerControllerBinding

    @Test
    fun replacingPlaybackDuringEpisodeChoiceDoesNotStartItBehindThePrompt() {
        val original = runtimeBinding()
        val prompt = original.copy(episodeResumeChoicePending = true)
        val current = mountPlayer(original)
        compose.runOnIdle { current.value = prompt }
        compose.runOnIdle {
            assertFalse(session.playbackPlayer.playWhenReady)
            assertFalse(prompt.shouldPlayOnLoad(replacedIntent = true))
            current.value = prompt.newPlayback(1)
        }
        compose.runOnIdle {
            assertFalse(session.playbackPlayer.playWhenReady)
            current.value = original.newPlayback(1)
        }
        compose.runOnIdle {
            assertTrue(session.playbackPlayer.playWhenReady)
            assertFalse(original.shouldPlayOnLoad(replacedIntent = false))
            assertTrue(advances.isEmpty())
        }
    }

    @Test
    fun onlyAnEligibleForegroundOrPictureInPictureEpisodeCanAdvance() {
        val original = runtimeBinding()
        val current = mountPlayer(original)
        val blocked = listOf(
            original.copy(nextVideo = null),
            original.copy(playbackSelectionResolving = true),
            original.copy(episodeResumeChoicePending = true),
            original.copy(playbackError = "Source change failed"),
            original.copy(interactive = false),
        )
        for ((index, binding) in blocked.withIndex()) {
            compose.runOnIdle { current.value = binding.newPlayback(index + 1) }
            finishEpisode()
            compose.runOnIdle {
                assertEquals(index + 1, ended.size)
                assertTrue(advances.isEmpty())
            }
        }
        compose.runOnIdle { current.value = original.newPlayback(6) }
        finishEpisode(selectionLoading = true)
        compose.runOnIdle {
            assertTrue(advances.isEmpty())
            current.value = original.copy(interactive = false, isInPictureInPicture = true).newPlayback(7)
        }
        finishEpisode()
        compose.runOnIdle { current.value = original.newPlayback(8) }
        finishEpisode()
        compose.runOnIdle {
            assertEquals(List(8) { episode.id }, ended)
            assertEquals(listOf(next.id to 0L, next.id to 0L), advances)
        }
    }

    @Test
    fun failedSwitchInvalidatesTheCountdownAndAClosedReceiverCannotReplaceLocalPlayback() {
        val original = runtimeBinding().copy(settings = AppSettings(nextEpisodeDelaySeconds = 30))
        val current = mountPlayer(original)
        finishEpisode()
        compose.onNodeWithText("Play now").assertIsDisplayed()
        compose.runOnIdle { current.value = original.copy(playbackError = "Switch failed") }
        compose.onNodeWithText("Play now").performClick()
        compose.onNodeWithText("Play now").assertDoesNotExist()
        compose.runOnIdle {
            assertTrue(advances.isEmpty())
            controls.selectCastVoice(session.context, next)
            assertFalse(session.selectionLoading.value)
            assertEquals(listOf(episode.id), ended)
        }
    }

    @Test
    fun connectedRouteOpensTheControllerInsteadOfTheChooserEvenForDownloadedMedia() {
        val context = ContextThemeWrapper(
            RuntimeEnvironment.getApplication(), R.style.Theme_YummyDroid_MediaRouteDialog,
        )
        val button = YummyCastRouteButton(context)
        var opens = 0
        button.onConnectedClick = { opens++; true }
        button.setOnClickListener { error("Opened the chooser for an existing connection") }
        assertTrue(button.performClick())
        button.servesLocalMedia = true
        assertTrue(button.performClick())
        assertEquals(2, opens)
    }

    @Test
    fun receiverSelectionRejectsWebOnlyAndExternalSourcesButAcceptsDownloadedEpisodes() {
        val player = TestTransportPlayer()
        val cast = PlayerCastSession.localOnly(player)
        val selected = mutableListOf<VideoVariant>()
        try {
            val context = RuntimeEnvironment.getApplication()
            val binding = selectionBinding(player, cast, selected)
            binding.selectCastVoice(context, next.copy(player = "Yummy"))
            binding.selectCastVoice(context, next.copy(player = "YouTube"))
            assertTrue(selected.isEmpty())
            val downloaded = next.copy(localPlaybackUrl = "file:///second.mp4")
            binding.selectCastVoice(context, downloaded)
            binding.selectCastVoice(context, next)
            assertEquals(listOf(downloaded, next), selected)
        } finally {
            cast.release()
        }
    }

    @Test
    fun restrictedStreamStaysLocalAndPausedReceiverReturnsItsPositionExactlyOnce() {
        val restricted = ResolvedVideoStream(
            episode.url, "video/mp4", mapOf("Authorization" to "fixture"),
        ).toMediaItem()
        val local = object : ForwardingPlayer(TestTransportPlayer()) {
            override fun getCurrentMediaItem(): MediaItem = restricted
        }
        val receiver = object : ForwardingPlayer(TestTransportPlayer()) {
            override fun getDeviceInfo() = DeviceInfo.Builder(DeviceInfo.PLAYBACK_TYPE_REMOTE).build()
        }
        val returned = CastPlaybackReturnCoordinator()
        try {
            receiver.pause()
            assertTrue(local.playWhenReady)
            transferCastPlaybackState(local, receiver, returned)
            assertFalse(receiver.playWhenReady)
            assertNull(returned.consume())
            receiver.seekTo(18_000L)
            transferCastPlaybackState(receiver, local, returned)
            assertFalse(local.playWhenReady)
            assertEquals(CastPlaybackReturnState(18_000L, false), returned.consume())
            assertNull(returned.consume())
        } finally {
            receiver.release()
            local.release()
        }
    }

    private fun mountPlayer(initial: NativeVideoPlayerRuntimeBinding) = mutableStateOf(initial).also { current ->
        setEnglishContent(LocalPlayerCastEnabled provides false) {
            NativeVideoPlayerRuntime(current.value) { runtime, controller ->
                session = runtime
                controls = controller
            }
        }
    }

    private fun finishEpisode(selectionLoading: Boolean = false) {
        compose.runOnIdle {
            val frame = session.player as YummyPlayer
            assertNull(frame.videoView)
            frame.receive("""{"type":"state","ready":true,"duration":100,"time":99}""")
            session.selectionLoading.value = selectionLoading
            frame.receive("""{"type":"ended"}""")
        }
    }

    private fun NativeVideoPlayerRuntimeBinding.newPlayback(generation: Int) =
        copy(stream = stream.copy(playbackGeneration = generation.toLong()))

    private fun runtimeBinding() = NativeVideoPlayerRuntimeBinding(
        stream = ResolvedVideoStream(
            "https://example.invalid/frame", "text/html", emptyMap(), provider = PlaybackProvider.Yummy,
        ),
        animeTitle = "Series", currentVideo = episode, interactive = true,
        settings = AppSettings(autoplayNextEpisode = true, nextEpisodeDelaySeconds = 0),
        startPositionMs = 0, playbackPreferredQuality = PreferredQuality.Auto, playbackMetadataLoading = false,
        playbackSelectionResolving = false, playWhenReady = true,
        groups = mapOf(episode.matchingVoiceKey to listOf(episode, next)),
        selectedKey = episode.matchingVoiceKey, sourceOptions = emptyList(), selectedSourceKey = null,
        previousVideo = null, nextVideo = next, allowSubscription = false, subscriptionActive = false,
        onToggleSubscription = {}, onCastSelection = { error("Selection from a disconnected receiver") },
        onPlayVideoAt = { video, position -> advances += video.id to position },
        onPlaybackFailed = { _, _, failure -> error("Unexpected playback failure: $failure") },
        onPlaybackStarted = {}, onPlaybackEnded = { ended += it.id }, onPlaybackProgress = { _, _, _ -> },
        canUsePictureInPicture = true, isInPictureInPicture = false, onEnterPictureInPicture = {},
        onSettingsChange = {}, onBack = {}, offlineMode = false, modifier = Modifier,
    )

    private fun selectionBinding(
        player: TestTransportPlayer,
        cast: PlayerCastSession,
        selected: MutableList<VideoVariant>,
    ): PlayerControllerBinding {
        val state = PlayerControllerState(
            player, player, cast, isRemotePlayback = true,
            stream = ResolvedVideoStream(episode.url, "video/mp4", emptyMap()), animeTitle = "Series",
            currentVideo = episode, isLocalPlayback = false,
            groups = mapOf(episode.matchingVoiceKey to listOf(episode, next)),
            voiceOptions = emptyList(), selectedKey = episode.matchingVoiceKey,
            sourceOptions = emptyList(), selectedSourceKey = null, previousVideo = null, nextVideo = next,
            allowSubscription = false, subscriptionActive = false,
            qualityOptions = emptyList(), selectedQualityKey = null,
            subtitleOptions = emptyList(), subtitlesLoading = false, selectedSubtitleKey = SUBTITLE_OFF_KEY,
            canUsePictureInPicture = false, settings = AppSettings(), texts = defaultPlayerControlTexts,
        )
        return PlayerControllerBinding(
            state, onToggleSubscription = {}, onSelectedQualityKeyChange = {}, onSelectedSubtitleKeyChange = {},
            onCastSelection = { video, _ -> selected += video }, onEnterPictureInPicture = {},
            onSettingsChange = {}, onBack = {}, onRequestPlay = player::play, onPausePlayback = player::pause,
        )
    }
}
