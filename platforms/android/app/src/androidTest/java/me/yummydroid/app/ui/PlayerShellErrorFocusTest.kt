package me.yummydroid.app.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.flow.MutableStateFlow
import me.yummydroid.app.R
import me.yummydroid.app.data.PreferredQuality
import me.yummydroid.app.data.VideoVariant
import me.yummydroid.app.player.VideoEngine
import me.yummydroid.app.player.VideoInput
import me.yummydroid.app.player.VideoPhase
import me.yummydroid.app.player.VideoSnapshot
import me.yummydroid.app.ui.theme.YummyDroidTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Exercise the shared controls and gesture surface without a provider or media decoder. */
@OptIn(ExperimentalTestApi::class)
abstract class ClientPlayerDeviceFixture {
    @get:Rule val compose = createComposeRule()

    protected val primary = video(1, "Primary")
    protected val mirror = video(2, "Mirror")
    protected val message = mutableStateOf<String?>(null)
    private lateinit var labels: Map<Int, String>
    protected val retry get() = labels.getValue(R.string.ui_retry)
    protected val episodes get() = labels.getValue(R.string.ui_episodes)
    protected val source get() = labels.getValue(R.string.player_source)
    protected val voice get() = labels.getValue(R.string.player_voice)
    protected val more get() = labels.getValue(R.string.player_more)
    protected val playPause get() = labels.getValue(R.string.player_play_pause)
    protected val speed get() = labels.getValue(R.string.player_speed)
    internal var controls: PlayerRemote? = null

    internal fun showPlayer(
        engine: VideoEngine? = null,
        video: VideoVariant = primary,
        videos: List<VideoVariant> = listOf(video, mirror),
        surface: @Composable (VideoEngine, Modifier) -> Unit = { _, modifier -> Box(modifier) },
        onRetry: () -> Unit = {},
        onSelect: (VideoVariant, Long, PreferredQuality) -> Unit = { _, _, _ -> },
    ) {
        val input = engine?.let { VideoInput("video:1", startMs = RESUME_MS) }
        val events = PlayerEvents(
            back = {}, retry = onRetry, select = { onSelect(it.video, it.positionMs, it.quality) }, progress = { _, _ -> }, ended = {},
            bindControls = { controls = it },
            touchGestures = true,
        )
        compose.setContent {
            val mode = LocalInputModeManager.current
            LaunchedEffect(mode) { mode.requestInputMode(InputMode.Keyboard) }
            CompositionLocalProvider(LocalAppNavigationController provides remember { AppNavigationController() }) {
                YummyDroidTheme {
                    labels = buildMap {
                        for (id in controlLabels) put(id, uiText(id))
                    }
                    ClientVideoPlayer(
                        item = PlayerItem(
                            title = "Focus test", video = video, videos = videos,
                            input = input, resumeMs = RESUME_MS, error = message.value,
                            preferredQuality = PreferredQuality.P720, playWhenReady = false,
                        ),
                        events = events,
                        create = { checkNotNull(engine) },
                        surface = surface,
                    )
                }
            }
        }
        compose.waitForIdle()
    }

    internal class FakeEngine(phase: VideoPhase) : VideoEngine {
        override val state = MutableStateFlow(
            VideoSnapshot(phase, positionMs = RESUME_MS, durationMs = 120_000L, seekable = true),
        )
        val seeks = mutableListOf<Long>()
        override fun seekTo(positionMs: Long) {
            seeks += positionMs
            state.value = state.value.copy(positionMs = positionMs)
        }
        override fun play() { state.value = state.value.copy(phase = VideoPhase.Playing) }
        override fun pause() {
            if (state.value.phase != VideoPhase.Failed) state.value = state.value.copy(phase = VideoPhase.Paused)
        }
        override fun setVolume(percent: Int) = Unit
        override fun setSpeed(speed: Float) { state.value = state.value.copy(speed = speed) }
        override fun close() = Unit
    }

    protected companion object {
        private val controlLabels = listOf(
            R.string.ui_retry, R.string.ui_episodes, R.string.player_source, R.string.player_voice,
            R.string.player_more, R.string.player_play_pause, R.string.player_speed,
        )
        const val RESUME_MS = 30_000L
        fun video(id: Long, player: String) = VideoVariant(
            id = id, animeId = 1L, player = player, dubbing = "Dub", episode = "1",
            url = "https://example.invalid/$id", index = 1, durationSeconds = 120, views = 0,
        )
    }
}

@RunWith(AndroidJUnit4::class)
@OptIn(ExperimentalTestApi::class)
class PlayerShellErrorFocusTest : ClientPlayerDeviceFixture() {
    @Test
    fun retryAcceptsConfirmAndFocusMovesToBottomControlsAndBack() {
        var retries = 0
        val next = primary.copy(id = 4, episode = "2", index = 2, url = "https://example.invalid/4")
        showPlayer(videos = listOf(primary, mirror, primary.copy(id = 3, dubbing = "Other dub"), next), onRetry = { retries++ })
        for (label in listOf(episodes, voice, source)) {
            compose.onNodeWithContentDescription(label).assertIsDisplayed().assertIsEnabled()
        }
        compose.onNodeWithContentDescription(playPause).assertDoesNotExist()
        compose.onNodeWithContentDescription(speed).assertDoesNotExist()
        val button = compose.onNodeWithText(retry)
        button.assertIsFocused().performKeyInput { pressKey(Key.Enter) }
        compose.runOnIdle { assertEquals(1, retries) }

        button.assertIsFocused().performKeyInput { pressKey(Key.DirectionDown) }
        // The closest button depends on the available width and text scale.
        val bottom = hasContentDescription(episodes) or hasContentDescription(voice) or hasContentDescription(source)
        compose.onNode(bottom and isFocused()).assertIsDisplayed().performKeyInput { pressKey(Key.DirectionUp) }
        button.assertIsFocused()
    }

    @Test
    fun sourcePickerAfterResolutionFailureKeepsTheEpisodePositionAndQuality() {
        val selections = mutableListOf<Triple<VideoVariant, Long, PreferredQuality>>()
        showPlayer(onSelect = { video, position, quality -> selections.add(Triple(video, position, quality)) })
        compose.onNodeWithContentDescription(episodes).assertDoesNotExist()
        compose.onNodeWithContentDescription(source).performSemanticsAction(SemanticsActions.RequestFocus)
            .assertIsFocused().performKeyInput { pressKey(Key.DirectionCenter) }

        compose.onNode(hasText(primary.player) and hasAnyAncestor(isPopup()))
            .assertIsFocused().performKeyInput { pressKey(Key.DirectionDown) }
        compose.onNodeWithText(mirror.player).assertIsFocused().performKeyInput { pressKey(Key.DirectionCenter) }

        compose.onNode(playerMenuPopup).assertDoesNotExist()
        compose.onNodeWithText(retry).assertIsFocused()
        compose.runOnIdle { assertEquals(listOf(Triple(mirror, RESUME_MS, PreferredQuality.P720)), selections) }
    }

    @Test
    fun replacingErrorMessageKeepsRetryFocused() {
        message.value = "Source unavailable"
        showPlayer()
        compose.onNodeWithText(retry).assertIsFocused()
        compose.onNodeWithText("Source unavailable").assertIsDisplayed()
        compose.runOnIdle { message.value = "Mirror unavailable" }
        compose.onNodeWithText("Mirror unavailable").assertIsDisplayed()
        compose.onNodeWithText(retry).assertIsFocused()
    }

    @Test
    fun retryRestoresTimelineAndPlayFocusWhenEngineRecovers() {
        val engine = FakeEngine(VideoPhase.Failed)
        showPlayer(engine, onRetry = { engine.state.value = engine.state.value.copy(phase = VideoPhase.Paused) })
        val timeline = compose.onNode(SemanticsMatcher.keyIsDefined(SemanticsActions.SetProgress))
        timeline.assertDoesNotExist()
        compose.onNodeWithText(retry).assertIsFocused().performKeyInput { pressKey(Key.Enter) }

        compose.onNodeWithText(retry).assertDoesNotExist()
        timeline.assertIsDisplayed().assertIsEnabled()
        compose.onNodeWithText("00:30").assertIsDisplayed()
        compose.onNodeWithContentDescription(playPause).assertIsFocused()
    }

    @Test
    fun horizontalDragPreviewsPositionAndSeeksOnceOnRelease() {
        val engine = FakeEngine(VideoPhase.Paused)
        showPlayer(engine)
        compose.runOnIdle { checkNotNull(controls).hide() }
        compose.onNodeWithContentDescription(playPause).assertDoesNotExist()
        val surface = compose.onRoot()
        surface.performTouchInput {
            down(Offset(width * .25f, centerY))
            moveTo(Offset(width * .75f, centerY), 200)
        }
        // Half a 120-second clip advances the preview by 60 seconds from the 30-second start.
        compose.onNodeWithText("01:30").assertIsDisplayed()
        compose.runOnIdle { assertEquals(emptyList<Long>(), engine.seeks) }
        surface.performTouchInput { up() }
        compose.runOnIdle { assertEquals(listOf(90_000L), engine.seeks) }
        compose.onNodeWithContentDescription(playPause).assertIsDisplayed()
    }
}
