package me.yummydroid.app.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Settings
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.flow.MutableStateFlow
import me.yummydroid.app.R
import me.yummydroid.app.data.PlayerSpeed
import me.yummydroid.app.data.SourceQuality
import me.yummydroid.app.data.VideoSkipKind
import me.yummydroid.app.data.VideoSkipSegment
import me.yummydroid.app.data.VideoVariant
import me.yummydroid.app.player.*
import me.yummydroid.app.ui.theme.YummyDroidTheme
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Render the same controls as the app, independent of the decoder or provider. */
@RunWith(AndroidJUnit4::class)
@OptIn(ExperimentalTestApi::class)
class PlayerSkipVisibilityTest {
    @get:Rule val compose = createComposeRule()
    private val engine = TestEngine()
    private var remote: PlayerRemote? = null
    private var skip = ""
    private var watch = ""
    private var more = ""
    private var speed = ""
    private var labels = listOf<String>()
    private var menuLabels = listOf<String>()
    private val seeks = mutableListOf<Long>()
    private val intents = mutableListOf<Boolean>()
    private val platformClicks = mutableListOf<Int>()
    private val segment = VideoSkipSegment(VideoSkipKind.Opening, 0L, 90_000L)

    @Test fun portraitTransport() = transport(360, 640)
    @Test fun landscapeTransport() = transport(640, 360)
    @Test fun televisionTransport() = transport(960, 540)
    @Test fun narrowPortraitWithEveryAction() = stableControls(320, 568)
    @Test fun shortLandscapeWithEveryAction() = stableControls(492, 246)
    @Test fun landscapeWithInlineAndOverflowActions() = stableControls(640, 320)

    @Test fun narrowPlayerOpensSpeedAboveMoreAndReturnsFocusOnBack() {
        show(DpSize(320.dp, 568.dp), withSkip = false, allActions = true)
        val button = compose.onNodeWithContentDescription(more)
        compose.onNodeWithContentDescription(speed).assertDoesNotExist()
        button.performSemanticsAction(SemanticsActions.RequestFocus)
            .assertIsFocused().performKeyInput { pressKey(Key.DirectionCenter) }
        compose.onNode(hasContentDescription(speed) and hasAnyAncestor(isPopup()))
            .performScrollTo().performClick()
        compose.assertPlayerMenuAbove(more)
        compose.onNode(hasText(PlayerSpeed.Normal.title) and hasAnyAncestor(isPopup())).assertIsSelected()
        InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK)
        compose.onNode(playerMenuPopup).assertDoesNotExist()
        button.assertIsDisplayed().assertIsFocused()
    }

    @Test fun errorWhileMoreIsOpenReturnsControlToRetry() {
        show(DpSize(320.dp, 568.dp), withSkip = false, allActions = true)
        compose.onNodeWithContentDescription(more).performSemanticsAction(SemanticsActions.RequestFocus)
            .performKeyInput { pressKey(Key.DirectionCenter) }
        compose.onNode(playerMenuPopup).assertIsDisplayed()
        compose.runOnIdle { engine.state.value = engine.state.value.copy(phase = VideoPhase.Failed) }
        compose.onNode(playerMenuPopup).assertDoesNotExist()
        compose.onNodeWithTag(PLAYER_SHELL_ERROR_RETRY_TAG).assertIsDisplayed().assertIsFocused()
    }

    private fun stableControls(width: Int, height: Int) {
        engine.state.value = engine.state.value.copy(durationMs = 0)
        show(DpSize(width.dp, height.dp), allActions = true)
        val direct = menuLabels.filter { compose.onAllNodesWithContentDescription(it).fetchSemanticsNodes().isNotEmpty() }
        if (width == 320) assertTrue(direct.isEmpty())
        if (width >= 492) assertTrue(direct.isNotEmpty())
        val buttons = (labels + direct + more).map {
            compose.onNodeWithContentDescription(it).assertIsDisplayed().assertHasClickAction()
        }
        val before = buttons.map { it.fetchSemanticsNode().boundsInRoot }
        val timeline = compose.onNode(SemanticsMatcher.keyIsDefined(SemanticsActions.SetProgress))
        timeline.assertDoesNotExist()
        compose.runOnIdle { engine.state.value = engine.state.value.copy(durationMs = 120_000L) }
        val track = timeline.assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val after = buttons.map { it.fetchSemanticsNode().boundsInRoot }
        assertEquals(before, after)
        assertTrue(after.all { it.top >= track.bottom - 1 })
        assertTrue(after.drop(labels.size).all { it.left >= after[4].right - 1 })
        for ((index, button) in after.withIndex()) {
            assertTrue(after.drop(index + 1).none { it.overlaps(button) })
        }
        compose.onNode(SemanticsMatcher.keyIsDefined(SemanticsProperties.HorizontalScrollAxisRange)).assertDoesNotExist()
        val moreButton = buttons.last()
        moreButton.performSemanticsAction(SemanticsActions.RequestFocus)
            .assertIsFocused().performKeyInput { pressKey(Key.DirectionCenter) }
        for (label in menuLabels - direct.toSet()) {
            compose.onNodeWithContentDescription(label).assertHasClickAction().performScrollTo().assertIsDisplayed()
        }
        compose.onNodeWithContentDescription("Platform 2").performScrollTo().performClick()
        compose.runOnIdle { assertEquals(listOf(2), platformClicks) }
        compose.onNode(isPopup()).assertDoesNotExist()
        val skipButton = compose.onNodeWithText(skip).assertIsDisplayed()
        val prompt = skipButton.fetchSemanticsNode().boundsInRoot
        val keep = compose.onNodeWithText(watch).assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        assertTrue("Skip and Watch must fit side by side: $prompt / $keep", prompt.right <= keep.left)
        assertTrue("Prompt group must align right: $prompt / $keep, $after",
            keep.right > after[4].center.x && keep.right <= after.last().right + 1)
        assertTrue("Prompt must sit just above the timeline: $prompt / $track",
            prompt.bottom <= track.top + 1 && track.top - prompt.bottom <= prompt.height)
        skipButton.performClick()
        compose.runOnIdle { assertEquals(listOf(segment.endMs), engine.seeks) }
    }

    private fun transport(width: Int, height: Int) {
        show(DpSize(width.dp, height.dp), withSkip = false)
        val nodes = labels.map { compose.onNodeWithContentDescription(it).assertIsDisplayed().assertHasClickAction() }
        val bounds = nodes.map { it.fetchSemanticsNode().boundsInRoot }
        bounds.zipWithNext().forEach { (l, r) ->
            assertTrue("Overlapping transport buttons: $l and $r", l.right <= r.left + 1)
            assertEquals(l.center.y, r.center.y, 1f)
        }
        assertEquals((bounds.first().left + bounds.last().right) / 2f, bounds[2].center.x, 1f)
        // The circular seek glyphs must draw real foreground inside the button, even unfocused.
        for (index in listOf(1, 3)) {
            assertSeekGlyph(nodes[index], width, height)
        }
        nodes[1].performClick()
        nodes[3].performClick()
        nodes[2].performClick().performClick()
        compose.runOnIdle {
            assertEquals(listOf(25_000L, 35_000L), seeks)
            assertEquals(seeks, engine.seeks)
            assertEquals(listOf(true, false), intents)
        }
    }

    private fun assertSeekGlyph(node: SemanticsNodeInteraction, width: Int, height: Int) {
        val pixels = node.captureToImage().toPixelMap()
        var iconPixels = 0
        for (x in pixels.width / 4 until pixels.width * 3 / 4) {
            for (y in pixels.height / 4 until pixels.height * 3 / 4) {
                val color = pixels[x, y]
                if (color.alpha > .7f && color.red > .8f && color.green > .8f && color.blue > .8f) iconPixels++
            }
        }
        assertTrue("Seek glyph missing at $width x $height", iconPixels > 5)
    }

    @Test fun hidingChromeKeepsManualSkipAvailableUntilTheSegmentEnds() {
        show()
        compose.runOnIdle { checkNotNull(remote).setPlaying(true) }
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(4_500)
        compose.onNodeWithContentDescription(labels[2]).assertDoesNotExist()
        compose.onNodeWithText(skip).assertIsDisplayed().performTouchInput { click() }
        compose.onNodeWithText(skip).assertDoesNotExist()
        compose.runOnIdle { assertEquals(listOf(segment.endMs), engine.seeks) }
    }

    @Test fun watchingAnOpeningCancelsOnlyItsCountdown() {
        show(auto = true)
        compose.runOnIdle { checkNotNull(remote).setPlaying(true) }
        compose.mainClock.advanceTimeBy(4_500)
        compose.onNodeWithText(watch).assertIsDisplayed().performClick()
        compose.mainClock.advanceTimeBy(9_000)
        compose.onNodeWithText(watch).assertDoesNotExist()
        compose.runOnIdle {
            assertTrue(engine.seeks.isEmpty())
            engine.state.value = engine.state.value.copy(positionMs = 100_000)
        }
        compose.onNodeWithText(watch).assertIsDisplayed()
    }

    @Test fun arrowStopsOnlyTheOpeningCountdownWithoutTakingFocus() {
        show(auto = true)
        compose.runOnIdle { engine.play() }
        val prompt = compose.onNodeWithText(skip, substring = true)
        prompt.performSemanticsAction(SemanticsActions.RequestFocus)
        prompt.assertIsFocused().performKeyInput { pressKey(Key.DirectionRight) }
        compose.onNodeWithText(watch).assertIsFocused()
        compose.onNodeWithText(skip).assertIsDisplayed()
        compose.mainClock.advanceTimeBy(9_000)
        compose.runOnIdle {
            assertTrue(engine.seeks.isEmpty())
            engine.state.value = engine.state.value.copy(positionMs = 100_000)
        }
        compose.onNodeWithText(skip, substring = true).assertIsDisplayed()
        compose.mainClock.advanceTimeBy(9_000)
        compose.runOnIdle { assertEquals(listOf(119_000L), engine.seeks) }
    }

    @Test fun openingTheMenuByTouchCancelsTheCountdownAndLeavesManualSkip() {
        show(auto = true)
        compose.runOnIdle { engine.play() }
        compose.onNodeWithContentDescription(speed).performTouchInput { click() }
        compose.onNode(isPopup()).performKeyInput { pressKey(Key.Back) }
        compose.mainClock.advanceTimeBy(9_000)
        compose.runOnIdle { assertTrue(engine.seeks.isEmpty()) }
        compose.onNodeWithText(skip).performClick()
        compose.runOnIdle { assertEquals(listOf(segment.endMs), engine.seeks) }
    }

    @Test fun mouseHoverKeepsCountingButPressingPauseAndResumingCancelsTheEnding() {
        show(auto = true, countdown = 5)
        compose.runOnIdle { engine.play() }
        val pause = compose.onNodeWithContentDescription(labels[2])
        pause.performMouseInput { moveTo(center) }
        compose.mainClock.advanceTimeBy(6_000)
        compose.runOnIdle {
            assertEquals(listOf(segment.endMs), engine.seeks)
            engine.state.value = engine.state.value.copy(positionMs = 100_000)
            checkNotNull(remote).show()
        }
        compose.onNodeWithText(skip, substring = true).assertIsDisplayed()
        pause.performMouseInput { click() }
        compose.runOnIdle { assertEquals(VideoPhase.Paused, engine.state.value.phase) }
        compose.onNodeWithText(skip).assertIsDisplayed()
        pause.performMouseInput { click() }
        compose.mainClock.advanceTimeBy(6_000)
        compose.runOnIdle {
            assertEquals(VideoPhase.Playing, engine.state.value.phase)
            assertEquals(listOf(segment.endMs), engine.seeks)
        }
    }

    @Test fun automaticSkipWaitsForPlaybackAndFiresOnce() {
        show(auto = true, countdown = 0)
        compose.runOnIdle {
            assertTrue(engine.seeks.isEmpty())
            engine.state.value = engine.state.value.copy(phase = VideoPhase.Playing)
        }
        compose.waitUntil(5_000) { engine.state.value.positionMs == segment.endMs }
        compose.runOnIdle { assertEquals(listOf(segment.endMs), engine.seeks) }
    }

    @Test fun replacingTheStreamDuringAnOpeningKeepsFocusAndRestartsOnlyTheActiveCountdown() {
        val next = TestEngine()
        val active = mutableStateOf(engine)
        val video = playbackItem(true, true, false, 4).video
        val events = PlayerEvents(
            back = {}, retry = {}, select = {}, progress = { _, _ -> }, ended = {}, bindControls = { remote = it },
        )
        engine.play()
        next.play()
        compose.setContent {
            val inputMode = LocalInputModeManager.current
            androidx.compose.runtime.LaunchedEffect(inputMode) { inputMode.requestInputMode(InputMode.Keyboard) }
            CompositionLocalProvider(LocalAppNavigationController provides remember { AppNavigationController() }) {
                YummyDroidTheme {
                    watch = uiText(R.string.player_watch)
                    val stream = active.value
                    val input = VideoInput(if (stream === engine) "video:2" else "video:2-hd")
                    val item = PlayerItem("Title", video, listOf(video), input, autoSkip = true, skipCountdownSeconds = 4)
                    ClientVideoPlayer(item, events, create = { stream }, surface = { _, modifier -> Box(modifier) })
                }
            }
        }
        compose.waitForIdle()
        compose.onNodeWithText(watch).performSemanticsAction(SemanticsActions.RequestFocus).assertIsFocused()
        compose.mainClock.advanceTimeBy(2_500)
        compose.runOnIdle { active.value = next }
        compose.onNodeWithText(watch).assertIsFocused()
        compose.runOnIdle { assertTrue(checkNotNull(remote).promptFocused) }
        compose.mainClock.advanceTimeBy(2_000)
        compose.runOnIdle {
            assertTrue(engine.seeks.isEmpty())
            assertTrue(next.seeks.isEmpty())
        }
        compose.mainClock.advanceTimeBy(2_500)
        compose.runOnIdle { assertEquals(listOf(segment.endMs), next.seeks) }
    }

    @Test fun promptFollowsSeekabilityAndReentry() {
        show()
        compose.onNodeWithText(skip).assertIsDisplayed()
        compose.runOnIdle { engine.state.value = engine.state.value.copy(seekable = false) }
        compose.onNodeWithText(skip).assertDoesNotExist()
        compose.runOnIdle { engine.state.value = engine.state.value.copy(seekable = true, positionMs = 95_000) }
        compose.onNodeWithText(skip).assertDoesNotExist()
        compose.runOnIdle { engine.state.value = engine.state.value.copy(positionMs = 12_000) }
        compose.onNodeWithText(skip).assertIsDisplayed()
    }

    @Test fun delayedTapAfterLeavingAnOpeningDoesNotSeekBack() {
        show()
        compose.onNodeWithText(skip).assertIsDisplayed()
        // The decoder advanced, but its last periodic snapshot still shows the opening.
        compose.runOnIdle { engine.actualPosition = 90_001L }
        compose.onNodeWithText(skip).performTouchInput { click() }
        compose.runOnIdle {
            assertTrue(engine.seeks.isEmpty())
            assertTrue(seeks.isEmpty())
        }
    }

    @Test fun remoteTraversesTheTransportRowThenMovesUpToTheTimeline() {
        show(withSkip = false)
        val middle = compose.onNodeWithContentDescription(labels[2])
        middle.performSemanticsAction(SemanticsActions.RequestFocus)
        var before = 2
        for (index in listOf(1, 0, 1, 2, 3, 4, 3, 2)) {
            compose.onNodeWithContentDescription(labels[before]).assertIsFocused().performKeyInput {
                pressKey(if (index < before) Key.DirectionLeft else Key.DirectionRight)
            }
            before = index
        }
        middle.performKeyInput { pressKey(Key.DirectionUp) }
        val timeline = compose.onNode(SemanticsMatcher.keyIsDefined(SemanticsActions.SetProgress))
        timeline.assertIsFocused().performKeyInput { pressKey(Key.DirectionDown) }
        middle.assertIsFocused()
    }

    private fun show(
        size: DpSize = DpSize(640.dp, 360.dp), withSkip: Boolean = true, auto: Boolean = false,
        allActions: Boolean = false, countdown: Int = 8,
    ) {
        val item = playbackItem(withSkip, auto, allActions, countdown)
        val events = PlayerEvents(
            back = {}, retry = {}, select = {}, progress = { _, _ -> }, ended = {},
            bindControls = { remote = it }, seek = { seeks += it }, intent = { intents += it },
            touchGestures = true,
            subtitles = if (allActions) ({}) else null,
            pictureInPicture = if (allActions) ({}) else null,
            platformActions = {
                List(if (allActions) 3 else 0) { index ->
                    PlayerTool(label = "Platform $index", icon = Icons.Default.Settings, invoke = { platformClicks += index })
                }
            },
        )
        compose.setContent {
            val input = LocalInputModeManager.current
            androidx.compose.runtime.LaunchedEffect(input) { input.requestInputMode(InputMode.Keyboard) }
            DeviceConfigurationOverride(DeviceConfigurationOverride.ForcedSize(size)) {
                CompositionLocalProvider(LocalAppNavigationController provides remember { AppNavigationController() }) {
                    YummyDroidTheme {
                        labels = listOf(
                            uiText(R.string.player_previous), uiText(R.string.player_seek_seconds, -10),
                            uiText(R.string.player_play_pause), uiText(R.string.player_seek_seconds, 10),
                            uiText(R.string.player_next),
                        )
                        skip = uiText(R.string.ui_skip)
                        watch = uiText(R.string.player_watch)
                        more = uiText(R.string.player_more)
                        speed = uiText(R.string.player_speed)
                        if (allActions) menuLabels = listOf(
                            uiText(R.string.ui_episodes), uiText(R.string.player_voice), uiText(R.string.player_source),
                            uiText(R.string.player_quality), speed, uiText(R.string.player_subtitles),
                            uiText(R.string.player_adjustments_volume), uiText(R.string.player_pip),
                            "Platform 0", "Platform 1", "Platform 2",
                        )
                        ClientVideoPlayer(item, events, create = { engine }, surface = { _, modifier -> Box(modifier) })
                    }
                }
            }
        }
        compose.waitForIdle()
    }

    private fun playbackItem(withSkip: Boolean, auto: Boolean, allActions: Boolean, countdown: Int): PlayerItem {
        val videos = (1..3).map { n ->
            VideoVariant(id = n.toLong(), animeId = 1L, player = "Test", dubbing = "Voice", episode = "$n",
                url = "https://example.invalid/$n", index = n, durationSeconds = 120, views = 0,
                skipSegments = if (withSkip) listOf(
                    segment.copy(endMs = 45_000L), segment.copy(startMs = 40_000L),
                    VideoSkipSegment(VideoSkipKind.Ending, 100_000L, 119_000L),
                ) else emptyList())
        }
        val options = if (allActions) listOf(
            videos[1].copy(id = 4L, player = "Mirror"),
            videos[1].copy(id = 5L, dubbing = "Alternative"),
        ) else emptyList()
        return PlayerItem(
            "Title", videos[1], videos + options, VideoInput("video:2"), playWhenReady = false, autoSkip = auto,
            skipCountdownSeconds = countdown,
            qualities = if (allActions) listOf(SourceQuality(720), SourceQuality(1080)) else emptyList(),
        )
    }

    private class TestEngine : VideoEngine {
        override val state = MutableStateFlow(VideoSnapshot(VideoPhase.Paused, 35_000, 120_000, seekable = true))
        val seeks = mutableListOf<Long>()
        var actualPosition: Long? = null
        override fun currentPositionMs() = actualPosition ?: state.value.positionMs
        override fun seekTo(positionMs: Long) {
            seeks += positionMs
            state.value = state.value.copy(positionMs = positionMs)
        }
        override fun play() { state.value = state.value.copy(phase = VideoPhase.Playing) }
        override fun pause() { state.value = state.value.copy(phase = VideoPhase.Paused) }
        override fun setVolume(percent: Int) = Unit
        override fun setSpeed(speed: Float) = Unit
        override fun close() = Unit
    }
}
