package me.yummydroid.app.ui

import android.app.Activity
import android.app.Application
import android.os.Looper
import android.view.ContextThemeWrapper
import android.view.KeyEvent
import android.view.View
import android.widget.SeekBar
import androidx.media3.common.DeviceInfo
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import me.yummydroid.app.R
import me.yummydroid.app.data.AppSettings
import me.yummydroid.app.data.OfflineVideoFile
import me.yummydroid.app.data.PlayerSpeed
import me.yummydroid.app.data.PreferredQuality
import me.yummydroid.app.data.ResolvedVideoStream
import me.yummydroid.app.data.VideoVariant
import me.yummydroid.app.data.matchingEpisodeKey
import me.yummydroid.app.data.matchingVoiceKey
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
@androidx.annotation.OptIn(UnstableApi::class)
class PlayerCastControllerActionsTest {
    private val player = Receiver()
    private val session = PlayerCastSession.localOnly(player)
    private val selected = mutableListOf<Pair<VideoVariant, PreferredQuality?>>()
    private val settings = mutableListOf<AppSettings>()
    private val choices = mutableListOf<List<VideoVariant>>()
    private val current = VideoVariant(
        12, 4, "Direct", playerId = 1, dubbing = "Studio", episode = "2",
        url = "https://example.invalid/2.mp4", index = 2, durationSeconds = 100, views = 0,
    )
    private val previous = current.copy(id = 11, index = 1, episode = "1", url = "https://example.invalid/1.mp4")
    private val next = current.copy(id = 13, index = 3, episode = "3", url = "https://example.invalid/3.mp4")
    private val alternate = current.copy(id = 14, player = "VK", playerId = 2)
    private val voice = current.copy(id = 15, dubbing = "Another studio")
    private val otherVoice = alternate.copy(id = 16, dubbing = "Third studio")
    private val webOnly = current.copy(id = 17, player = "Yummy", dubbing = "Browser")
    private val external = current.copy(id = 18, player = "YouTube", dubbing = "External")

    @After
    fun releaseSession() = session.release()

    @Test
    fun episodeIndexRefreshesAfterQueueChangesAndRejectsRemovedEpisodeCommands() {
        val original = state()
        val index = session.episodeIndexFor(controls(original))
        assertSame(index, session.episodeIndexFor(controls(original.copy(selectionPending = true))))
        val originalMenu = menu(original)
        val episodes = requireNotNull(originalMenu.selectionState.episodes)
        assertEquals(current.matchingEpisodeKey, episodes.selectedKey)
        assertEquals(listOf(previous, current, next).map { it.matchingEpisodeKey }, episodes.options.map { it.key })
        originalMenu.onSelectEpisode(previous.matchingEpisodeKey)
        originalMenu.onNext()
        originalMenu.onPrevious()
        assertEquals(listOf(previous, next, previous), selected.map { it.first })
        selected.clear()

        val reduced = original.copy(
            groups = mapOf(current.matchingVoiceKey to listOf(current)), previousVideo = null, nextVideo = null,
        )
        assertNotSame(index, session.episodeIndexFor(controls(reduced)))
        val refreshed = menu(reduced)
        assertNull(refreshed.selectionState.episodes)
        refreshed.onSelectEpisode(next.matchingEpisodeKey)
        refreshed.onNext()
        refreshed.onPrevious()
        assertTrue(selected.isEmpty())
    }

    @Test
    fun receiverOmitsExternalAndBrowserChoicesAndAsksBeforeChangingVoiceProvider() {
        val controls = menu(state())
        val menu = controls.selectionState
        assertEquals(listOf("primary", "alternate"), menu.source.options.map { it.key })
        assertEquals(setOf(current.matchingVoiceKey, voice.matchingVoiceKey, otherVoice.matchingVoiceKey),
            menu.voice.options.map { it.key }.toSet())
        controls.onSelectSource("browser")
        controls.onSelectSource("external")
        controls.onSelectVoice("unknown")
        assertTrue(selected.isEmpty())
        controls.onSelectVoice(voice.matchingVoiceKey)
        controls.onSelectVoice(otherVoice.matchingVoiceKey)
        assertEquals(listOf(otherVoice), choices.single())
        assertEquals(voice, selected.single().first)
        controls.onSelectSource("alternate")
        assertEquals(alternate, selected.last().first)
    }

    @Test
    fun qualityMenuDropsStaleFilesAndDuplicateHeightsButKeepsTheExactRecording() {
        val recording = OfflineVideoFile("file:///cache/current.mp4", "video/mp4", 123, "720p")
        val stale = recording.copy(playbackUrl = "file:///cache/previous.mp4", qualityTitle = "480p")
        val video = current.copy(localFiles = listOf(recording))
        val options = listOf(
            quality(480, stale), quality(720, recording), quality(720), quality(1080), quality(999),
        )
        val controls = menu(state().copy(
            currentVideo = video, selectedVideo = video, isLocalPlayback = true,
            requestedQuality = PreferredQuality.P720, qualityOptions = options, selectedQualityKey = "height:720",
        ))
        val menu = controls.selectionState.quality
        assertEquals(listOf("auto", "height:1080", "local:height:720"), menu.options.map { it.key })
        assertEquals("local:height:720", menu.selectedKey)
        assertEquals("720p", menu.controlText)
        controls.onSelectQuality("height:480")
        assertTrue(selected.isEmpty())
        controls.onSelectQuality("local:height:720")
        assertEquals(recording.playbackUrl, selected.single().first.localPlaybackUrl)
        assertEquals(PreferredQuality.P720, selected.single().second)
        controls.onSelectQuality("height:1080")
        assertFalse(selected.last().first.isOfflineAvailable)
        assertEquals(PreferredQuality.P1080, selected.last().second)
        controls.onSelectQuality("auto")
        assertEquals(video to PreferredQuality.Auto, selected.last())
    }

    @Test
    fun receiverOfferingAResolutionDoesNotConfirmItIsPlaying() {
        val controls = menu(state().copy(
            qualityOptions = listOf(quality(1080), quality(720)),
            requestedQuality = PreferredQuality.P720,
            selectedQualityKey = null,
            stream = state().stream.copy(selectedVideoHeight = null),
        ))
        val quality = controls.selectionState.quality
        assertEquals(null, quality.selectedKey)
        assertEquals(quality.title, quality.controlText)
        controls.onSelectQuality("height:720")
        assertEquals(current to PreferredQuality.P720, selected.single())
    }

    @Test
    fun qualityMenuSharesAutoAndResolvedModeWithThePhone() {
        val playing = state().copy(
            qualityOptions = listOf(quality(720), quality(480), quality(360)), selectedQualityKey = "height:720",
            stream = state().stream.copy(selectedVideoHeight = 720),
        )
        val automatic = menu(playing).selectionState.quality
        assertEquals("auto", automatic.selectedKey)
        assertEquals("Auto", automatic.controlText)
        val fixed = menu(playing.copy(requestedQuality = PreferredQuality.P1080))
        val group = fixed.selectionState.quality
        assertEquals(listOf("auto", "height:720", "height:480", "height:360"), group.options.map { it.key })
        assertEquals("height:720", group.selectedKey)
        assertEquals("720p", group.controlText)
        fixed.onSelectQuality("auto")
        assertEquals(current to PreferredQuality.Auto, selected.single())
    }

    @Test
    fun replacingAnEpisodeDropsPreviousQualitiesUntilTheNewStreamIsReady() {
        val target = next.copy(sourceQualities = listOf(me.yummydroid.app.data.SourceQuality(480)))
        val controls = menu(state().copy(
            selectedVideo = target, selectionPending = true, requestedQuality = PreferredQuality.P1080,
            qualityOptions = listOf(quality(1080)), selectedQualityKey = "height:1080",
        ))
        val group = controls.selectionState.quality
        assertEquals(listOf("auto", "height:480"), group.options.map { it.key })
        assertEquals(null, group.selectedKey)
        assertEquals(group.title, group.controlText)
        controls.onSelectQuality("height:1080")
        assertTrue(selected.isEmpty())
    }

    @Test
    fun speedCommandsRespectReceiverCapabilitiesAndRetainOtherPreferences() {
        val original = state()
        player.speedAvailable = false
        assertTrue(menu(original).selectionState.speed.options.isEmpty())
        player.speedAvailable = true
        val controls = menu(original)
        assertEquals(PlayerSpeed.entries.map { it.name }, controls.selectionState.speed.options.map { it.key })
        controls.onSelectSpeed("invalid")
        assertTrue(settings.isEmpty())
        controls.onSelectSpeed(PlayerSpeed.X15.name)
        assertEquals(original.settings.copy(playerSpeed = PlayerSpeed.X15), settings.single())
    }

    @Test
    fun remoteKeysUseTheConfiguredStepAndStopDismissesOnlyOnce() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup()
        val context = ContextThemeWrapper(activity.get(), R.style.Theme_YummyDroid_MediaRouteDialog)
        val actions = mutableListOf<String>()
        val binding = menu(state())
        val controller = PlayerCastController(context, player, "TV", binding,
            onStopCasting = { actions += "stop" }, onDismissed = { actions += "dismiss" })
        val main = shadowOf(Looper.getMainLooper())
        try {
            controller.show()
            main.idle()
            val dialog = ShadowDialog.getLatestDialog()
            val seek = dialog.findViewById<SeekBar>(R.id.cast_controller_seek)
            val toggle = dialog.findViewById<View>(R.id.cast_controller_play_pause)
            toggle.performClick()
            assertFalse(player.playWhenReady)
            seek.press(KeyEvent.KEYCODE_DPAD_RIGHT)
            assertEquals(50_000L, player.currentPosition)
            seek.press(KeyEvent.KEYCODE_DPAD_LEFT)
            assertEquals(35_000L, player.currentPosition)
            controller.updateBinding(binding.copy(selectionPending = true))
            assertFalse(seek.isEnabled)
            toggle.performClick()
            assertTrue(player.playWhenReady)
            dialog.findViewById<View>(R.id.cast_controller_stop).performClick()
            main.idle()
            controller.dismiss()
            assertEquals(listOf("stop", "dismiss"), actions)
            assertFalse(dialog.isShowing)
        } finally {
            controller.dismiss()
            main.idle()
            activity.pause().stop().destroy()
        }
    }

    private fun SeekBar.press(code: Int) {
        assertTrue(dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, code)))
        assertTrue(dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, code)))
    }

    private fun quality(height: Int, file: OfflineVideoFile? = null) =
        QualityOption(null, 0, "${height}p", height, 0, "track:$height", localFile = file)

    private fun menu(state: PlayerControllerState) =
        controls(state).toCastControllerBinding(RuntimeEnvironment.getApplication()) { choices += it }

    private fun controls(state: PlayerControllerState) = PlayerControllerBinding(
        state = state, onCastSelection = { video, quality -> selected += video to quality },
        onSettingsChange = { settings += it }, onRequestPlay = player::play, onPausePlayback = player::pause,
        onEnterPictureInPicture = {}, onBack = {}, onToggleSubscription = {},
        onSelectedSubtitleKeyChange = {}, onSelectedQualityKeyChange = {},
    )

    private fun state() = PlayerControllerState(
        player = player, playbackPlayer = player, castSession = session, isRemotePlayback = true,
        animeTitle = "Series", stream = ResolvedVideoStream(current.url, "video/mp4", emptyMap()),
        currentVideo = current, previousVideo = previous, nextVideo = next, isLocalPlayback = false,
        groups = listOf(previous, current, next, alternate, voice, otherVoice, webOnly, external)
            .groupBy { it.matchingVoiceKey },
        selectedKey = current.matchingVoiceKey, voiceOptions = emptyList(),
        selectedSourceKey = "primary", sourceOptions = listOf(
            SourceOption("primary", "Direct", current), SourceOption("alternate", "VK", alternate),
            SourceOption("browser", "Yummy", webOnly), SourceOption("external", "YouTube", external),
        ),
        settings = AppSettings(seekSeconds = 15), texts = defaultPlayerControlTexts,
        subtitleOptions = emptyList(), selectedSubtitleKey = SUBTITLE_OFF_KEY, subtitlesLoading = false,
        qualityOptions = emptyList(), selectedQualityKey = null,
        allowSubscription = false, subscriptionActive = false, canUsePictureInPicture = false,
    )

    private class Receiver : ForwardingPlayer(TestTransportPlayer()) {
        var speedAvailable = true
        override fun getDeviceInfo() = DeviceInfo.Builder(DeviceInfo.PLAYBACK_TYPE_REMOTE).build()
        override fun isCommandAvailable(command: Int) =
            if (command == Player.COMMAND_SET_SPEED_AND_PITCH) speedAvailable else super.isCommandAvailable(command)
    }
}
