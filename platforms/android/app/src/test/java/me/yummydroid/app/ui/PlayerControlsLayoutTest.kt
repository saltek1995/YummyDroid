package me.yummydroid.app.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.flow.MutableStateFlow
import me.yummydroid.app.InputAction
import me.yummydroid.app.InputActionEvent
import me.yummydroid.app.data.*
import me.yummydroid.app.player.*
import me.yummydroid.app.ui.theme.YummyDroidTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.math.abs

// Exercise the actual client route. Only the decoder and native surface are substituted.
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = ComposeTestApplication::class, qualifiers = "w1000dp-h1000dp-mdpi")
abstract class ClientPlayerFixture {
    @get:Rule val compose = createComposeRule()
    val current = VideoVariant(2, 9, "Primary", dubbing = "Studio", episode = "2",
        url = "https://primary.invalid/2", index = 2, durationSeconds = 120, views = 0)
    val first = current.copy(id = 1, index = 1, episode = "1")
    val next = current.copy(id = 3, index = 3, episode = "3")
    val mirror = current.copy(id = 4, player = "Mirror", url = "https://other.invalid/2")
    val voice = current.copy(id = 5, dubbing = "Dub")
    val local = current.copy(localPlaybackUrl = "file:///download.mp4")
    val videos = mutableStateOf(listOf(first, current, next, mirror, voice))
    var activeVideo by mutableStateOf(current)
    var activeHeight by mutableStateOf<Int?>(null)
    val dimensions = mutableStateOf(360 to 640)
    val stepSeconds = mutableIntStateOf(DEFAULT_SEEK_SECONDS)
    val pip = mutableStateOf(false)
    val selections = mutableListOf<Pair<VideoVariant, Long>>()
    val seeks = mutableListOf<Long>()
    val requestedQualities = mutableListOf<PreferredQuality>()
    val snapshot = MutableStateFlow(VideoSnapshot(VideoPhase.Paused, 32_000L, 120_000L, seekable = true))
    var subtitleOpens = 0
    var back = 0
    var engineCount = 0
    internal var boundControls: PlayerRemote? = null
        private set
    val positions = mutableListOf<Pair<Long, Long>>()
    internal val engine: VideoEngine = object : VideoEngine {
        override val state = snapshot
        override fun play() { state.value = state.value.copy(phase = VideoPhase.Playing) }
        override fun pause() { state.value = state.value.copy(phase = VideoPhase.Paused) }
        override fun seekTo(positionMs: Long) {
            seeks += positionMs
            state.value = state.value.copy(positionMs = positionMs)
        }
        override fun setVolume(percent: Int) = Unit
        override fun setSpeed(speed: Float) = Unit
        override fun close() = Unit
    }

    fun show(
        selected: VideoVariant = current, offlineOnly: Boolean = false,
        qualities: List<SourceQuality> = emptyList(), fontScale: Float = 1f, keyboard: Boolean = false,
        preferred: PreferredQuality = PreferredQuality.Auto, resolvedHeight: Int? = null,
    ) {
        activeVideo = selected
        activeHeight = resolvedHeight
        val events = PlayerEvents(
            back = { back++ }, retry = {}, select = { change ->
                selections += change.video to change.positionMs
                requestedQualities += change.quality
            },
            bindControls = { boundControls = it },
            touchGestures = true,
            progress = { position, duration -> positions += position to duration }, ended = {}, pictureInPicture = { pip.value = true },
            subtitles = { subtitleOpens++ },
        )
        compose.setContent {
            if (keyboard) {
                val mode = androidx.compose.ui.platform.LocalInputModeManager.current
                LaunchedEffect(mode) { mode.requestInputMode(androidx.compose.ui.input.InputMode.Keyboard) }
            }
            CompositionLocalProvider(
                LocalAppNavigationController provides remember { AppNavigationController() },
                LocalUiLanguage provides ContentLanguage.English,
                LocalDensity provides Density(1.125f, fontScale),
            ) {
                YummyDroidTheme {
                    val (width, height) = dimensions.value
                    Box(Modifier.size(width.dp, height.dp)) {
                        val input = remember(activeVideo.animeId, activeVideo.id) {
                            VideoInput("video:${activeVideo.id}", startMs = snapshot.value.positionMs)
                        }
                        ClientVideoPlayer(
                            PlayerItem(
                                "An exceptionally long title ".repeat(10), activeVideo, videos.value, input,
                                preferredQuality = preferred, resolvedHeight = activeHeight,
                                seekSeconds = stepSeconds.intValue, qualities = qualities, showControls = !pip.value, playWhenReady = false, offlineOnly = offlineOnly,
                            ),
                            events, create = { engineCount++; engine }, surface = { _, modifier -> Box(modifier) },
                        )
                    }
                }
            }
        }
        compose.waitForIdle()
    }

    fun button(label: String) = compose.onNodeWithContentDescription(label)
    fun clickOption(label: String) {
        val option = button(label)
        if (compose.onAllNodesWithContentDescription(label).fetchSemanticsNodes().isEmpty()) {
            button("More").assertIsDisplayed().performClick()
            option.performScrollTo()
        }
        option.assertIsDisplayed().assertIsEnabled().performClick()
    }
}

class PlayerControlsLayoutTest : ClientPlayerFixture() {
    @Test fun dedicatedRemotePlayReplaysTheSameEpisodeAtTheSelectedQuality() {
        show(keyboard = true, preferred = PreferredQuality.P720)
        val input = androidPlayerInput({ boundControls }, pip = false, failed = false) { error("Unexpected retry") }
        compose.runOnIdle { assertTrue(input.handleInput(InputActionEvent(InputAction.Play))) }
        compose.waitForIdle()
        assertTrue(selections.isEmpty())
        snapshot.value = snapshot.value.copy(phase = VideoPhase.Ended, positionMs = 120_000L)
        compose.runOnIdle { assertTrue(input.handleInput(InputActionEvent(InputAction.Play))) }
        compose.waitForIdle()
        assertEquals(listOf(current to 0L), selections)
        assertEquals(listOf(PreferredQuality.P720), requestedQualities)
    }

    @Test fun focusedSpaceReplaysTheEndedEpisode() {
        dimensions.value = 860 to 540
        show(keyboard = true)
        val play = button("Play or pause")
        play.performClick()
        compose.waitForIdle()
        snapshot.value = snapshot.value.copy(phase = VideoPhase.Ended, positionMs = 120_000L)
        compose.waitForIdle()
        play.performSemanticsAction(SemanticsActions.RequestFocus)
        compose.waitForIdle()
        play.assertIsFocused().performKeyInput { pressKey(Key.Spacebar) }
        compose.waitForIdle()
        assertEquals(listOf(current to 0L), selections)
    }

    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Test fun narrowTimelineKeepsBothClocksAboveTheSeekBar() {
        dimensions.value = 240 to 480
        snapshot.value = snapshot.value.copy(positionMs = 4_190_000, durationMs = 7_472_000)
        show(fontScale = 2f)
        val bar = compose.onNode(SemanticsMatcher.keyIsDefined(SemanticsActions.SetProgress))
            .assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        assertTrue(bar.width >= 160 * 1.125f, bar.toString())
        val clocks = listOf("1:09:50", "2:04:32").map {
            compose.onNodeWithText(it).assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        }
        assertTrue(clocks[0].right < clocks[1].left && clocks.all { it.bottom <= bar.top }, "$clocks, bar=$bar")
    }

    @Test fun oneEpisodeWithOtherVoicesAndSourcesHasNoEpisodeMenu() {
        dimensions.value = 860 to 540
        videos.value = listOf(current, mirror, voice)
        show()
        button("Episodes").assertDoesNotExist()
        button("Source").assertIsDisplayed()
        button("Play or pause").assertIsDisplayed()
        compose.runOnIdle { videos.value = videos.value + next }
        button("Episodes").assertIsDisplayed().performClick()
        compose.runOnIdle { videos.value = listOf(current, mirror, voice) }
        button("Episodes").assertDoesNotExist()
        button("Play or pause").assertIsDisplayed()
    }

    @Test fun singleDownloadedEpisodeDoesNotGainAnEpisodeMenuFromOnlineVariants() {
        videos.value = listOf(local, first, next, mirror)
        show(local, offlineOnly = true)
        button("More").performClick()
        button("Episodes").assertDoesNotExist()
        button("Subtitles").assertExists()
    }

    @Test fun bothSeekArrowsDisplayAndApplyTheConfiguredStep() {
        show()
        for (seconds in PLAYER_SEEK_CHOICES) {
            compose.runOnIdle { stepSeconds.intValue = seconds }
            compose.onAllNodesWithText(seconds.toString(), useUnmergedTree = true).assertCountEquals(2)
            button("-$seconds s").performClick()
            button("$seconds s").performClick()
            compose.runOnIdle { assertEquals(listOf(32_000L - seconds * 1000, 32_000L), seeks.takeLast(2)) }
        }
    }


    @OptIn(ExperimentalTestApi::class)
    @Test fun mouseMovementRestartsIdleTimerAndHoverKeepsControlsVisible() {
        show()
        val play = button("Play or pause")
        play.performClick()
        val position = play.fetchSemanticsNode().boundsInRoot.center
        val root = compose.onAllNodes(isRoot()).onFirst()
        root.performMouseInput { moveTo(position.copy(y = position.y / 2)) }
        compose.mainClock.advanceTimeBy(3_000)
        root.performMouseInput { moveTo(position.copy(y = position.y / 3)) }
        compose.mainClock.advanceTimeBy(2_000)
        play.assertIsDisplayed()
        root.performMouseInput { moveTo(position) }
        compose.mainClock.advanceTimeBy(5_000)
        play.assertIsDisplayed()
        root.performMouseInput { moveTo(position.copy(y = position.y / 2)) }
        compose.mainClock.advanceTimeBy(4_200)
        play.assertDoesNotExist()
        root.performMouseInput { moveTo(position.copy(y = position.y / 3)) }
        compose.mainClock.advanceTimeBy(100)
        button("Play or pause").assertIsDisplayed()
    }

    @Test fun sharedClockSamplesPlayingVideoAndSavesAPauseImmediately() {
        show()
        button("Play or pause").performClick()
        compose.waitForIdle()
        compose.runOnIdle {
            positions.clear()
            snapshot.value = snapshot.value.copy(positionMs = 47_100L)
        }
        compose.mainClock.advanceTimeBy(15_100L)
        compose.runOnIdle {
            assertEquals(listOf(47_100L to 120_000L), positions)
            snapshot.value = snapshot.value.copy(positionMs = 47_850L, phase = VideoPhase.Paused)
        }
        compose.mainClock.advanceTimeBy(16_000L)
        compose.runOnIdle { assertEquals(listOf(47_100L to 120_000L, 47_850L to 120_000L), positions) }
    }

    @Test fun leavingCapturesTheExactSubsecondPositionBeforeTheSessionCanClose() {
        show()
        button("Play or pause").performClick()
        compose.waitForIdle()
        compose.runOnIdle {
            positions.clear()
            snapshot.value = snapshot.value.copy(positionMs = 32_417L)
            val remote = checkNotNull(boundControls)
            remote.saveBeforeExit()
            assertEquals(listOf(32_417L to 120_000L), positions)
            remote.saveBeforeExit()
            snapshot.value = snapshot.value.copy(positionMs = 33_500L)
        }
        compose.runOnIdle { assertEquals(listOf(32_417L to 120_000L), positions) }
    }

    @Test fun secondToggleCancelsPlayWhileBuffering() {
        show()
        val toggle = button("Play or pause")
        toggle.performClick()
        compose.runOnIdle {
            assertEquals(VideoPhase.Playing, snapshot.value.phase)
            snapshot.value = snapshot.value.copy(phase = VideoPhase.Buffering)
        }
        toggle.performClick()
        compose.runOnIdle { assertEquals(VideoPhase.Paused, snapshot.value.phase) }
    }

    @Test fun changingFromAutoToAnExplicitQualityPreservesTheCurrentPosition() {
        show(qualities = listOf(SourceQuality(height = 144), SourceQuality(height = 360)))
        for (quality in listOf(PreferredQuality.P144, PreferredQuality.P360)) {
            clickOption("Quality")
            compose.onNodeWithText(quality.title).performClick()
            assertEquals(current to 32_000L, selections.last())
        }
        assertEquals(listOf(PreferredQuality.P144, PreferredQuality.P360), requestedQualities)
    }

    @Test fun fractionalDensityCentersTransportUntilToolsNeedTheSpace() {
        show()
        for ((w, h) in listOf(320 to 640, 740 to 320, 420 to 500, 320 to 640)) {
            compose.runOnIdle { dimensions.value = w to h }
            val row = listOf("Previous episode", "-10 s", "Play or pause", "10 s", "Next episode")
                .map { button(it).assertIsDisplayed().fetchSemanticsNode().boundsInRoot }
            assertTrue(row.zipWithNext().all { (left, right) -> left.right <= right.left + 1f }, row.toString())
            val center = w * 1.125f / 2
            val firstTool = button(if (w < 360) "More" else "Episodes")
                .assertIsDisplayed().fetchSemanticsNode().boundsInRoot
            assertTrue(row[2].center.x < center && row.first().left >= 0)
            assertTrue(abs(firstTool.left - row.last().right - 8 * 1.125f) <= 1f)
            assertTrue(row.all { abs(it.center.y - row[2].center.y) < 2 })
            button("Back").assertDoesNotExist()
            val title = compose.onNodeWithText("An exceptionally", substring = true).fetchSemanticsNode().boundsInRoot
            val metadata = compose.onNodeWithText("Studio • Primary • Episode 2 of 3")
                .assertIsDisplayed().fetchSemanticsNode().boundsInRoot
            assertEquals(16 * 1.125f, title.left)
            assertTrue(title.bottom <= metadata.top + 1f)
            val timeline = compose.onNode(SemanticsMatcher.keyIsDefined(SemanticsActions.SetProgress))
                .assertIsDisplayed().fetchSemanticsNode().boundsInRoot
            assertTrue(metadata.bottom < timeline.top && row.all { it.top >= timeline.bottom - 1f })
            assertTrue(row[2].center.y > h * 1.125f * .75f, "height=$h $row")
            compose.onNode(SemanticsMatcher.keyIsDefined(SemanticsProperties.HorizontalScrollAxisRange)).assertDoesNotExist()
            if (w < 480) {
                val more = button("More").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
                assertTrue(row.last().right <= more.left + 1f && abs(more.center.y - row[2].center.y) < 2)
                button("PiP").assertDoesNotExist()
            }
        }
        assertEquals(1, engineCount)
    }

    @Test fun veryNarrowWindowKeepsEpisodeNavigationAndMoreBesidePlay() {
        dimensions.value = 260 to 460
        show()
        val row = listOf("Previous episode", "Play or pause", "Next episode", "More")
            .map { button(it).assertIsDisplayed().assertIsEnabled().fetchSemanticsNode().boundsInRoot }
        assertTrue(row.zipWithNext().all { (left, right) -> left.right <= right.left + 1f }, row.toString())
        assertTrue(row[1].center.x < 260 * 1.125f / 2)
        assertTrue(abs(row[3].left - row[2].right - 8 * 1.125f) <= 1f, row.toString())
        button("-10 s").assertDoesNotExist()
        button("10 s").assertDoesNotExist()
        clickOption("Subtitles")
        assertEquals(1, subtitleOpens)
    }

    @Test fun changingEpisodesAndSeekingUseTheActiveTimeline() {
        show()
        button("-10 s").performClick()
        button("10 s").performClick()
        assertEquals(listOf(22_000L, 32_000L), seeks)
        button("Previous episode").performClick()
        button("Next episode").performClick()
        assertEquals(listOf(first to 0L, next to 0L), selections)
    }

    @Test fun pipHidesAllAppControlsAndReturningRestoresOnlyOnePanel() {
        show()
        repeat(2) {
            clickOption("PiP")
            button("Play or pause").assertDoesNotExist()
            button("Source").assertDoesNotExist()
            button("More").assertDoesNotExist()
            button("PiP").assertDoesNotExist()
            compose.runOnIdle { pip.value = false }
            button("Play or pause").assertIsDisplayed()
            button("More").assertIsDisplayed()
        }
        assertEquals(1, engineCount)
    }
}
