package me.yummydroid.app.ui

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.*
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.SilenceMediaSource
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import me.yummydroid.app.InputAction
import me.yummydroid.app.InputActionEvent
import me.yummydroid.app.data.VideoSkipKind
import me.yummydroid.app.data.VideoSkipSegment
import me.yummydroid.app.player.VideoPhase
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
@OptIn(ExperimentalTestApi::class)
@androidx.annotation.OptIn(UnstableApi::class)
class PlayerTouchDeviceTest : ClientPlayerDeviceFixture() {
    @Test fun remotePauseReleasesTheDisplayAndResumeReacquiresIt() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val player = compose.runOnIdle {
            ExoPlayer.Builder(context).build().apply {
                volume = 0f
                setMediaSource(SilenceMediaSource.Factory().setDurationUs(120_000_000L).createMediaSource())
                prepare()
            }
        }
        lateinit var view: YummyPlayerView
        try {
            val engine = AndroidMedia3Engine(player)
            showPlayer(engine, surface = { _, modifier ->
                AndroidView(modifier = modifier, factory = {
                    inflateYummyPlayerView(it).also { target ->
                        view = target
                        target.player = player
                    }
                })
            })
            compose.waitUntil(5_000) { compose.runOnIdle { player.playbackState == Player.STATE_READY } }
            compose.runOnIdle {
                engine.refresh()
                val input = androidPlayerInput({ controls }, pip = false, failed = false) {}
                assertFalse(view.useController)
                assertFalse(view.keepScreenOn)
                assertTrue(input.handleInput(InputActionEvent(InputAction.Play)))
                assertTrue(view.keepScreenOn)
                assertTrue(input.handleInput(InputActionEvent(InputAction.Pause)))
                assertFalse(view.keepScreenOn)
                view.updateScreenAwakePolicy(isRemotePlayback = false)
                assertFalse(view.keepScreenOn)
                assertTrue(input.handleInput(InputActionEvent(InputAction.PlayPause)))
                assertTrue(view.keepScreenOn)
                view.player = null
                assertFalse(view.keepScreenOn)
            }
        } finally {
            compose.runOnIdle { player.release() }
        }
    }

    private fun startHidden(withSkip: Boolean = false): FakeEngine {
        val engine = FakeEngine(VideoPhase.Paused)
        showPlayer(engine, video = if (withSkip) primary.copy(
            skipSegments = listOf(VideoSkipSegment(VideoSkipKind.Opening, 0, 60_000)),
        ) else primary)
        compose.runOnIdle {
            engine.setSpeed(1.25f)
            checkNotNull(controls).setPlaying(true)
            checkNotNull(controls).hide()
        }
        compose.onNodeWithContentDescription(playPause).assertDoesNotExist()
        return engine
    }

    @Test fun holdChangesSpeedAndRestoresOnReleaseAndCancel() {
        val engine = startHidden()
        val surface = compose.onRoot()
        for (cancelGesture in listOf(false, true)) {
            surface.performTouchInput { down(center) }
            compose.mainClock.advanceTimeBy(800)
            compose.runOnIdle { assertEquals(2f, engine.state.value.speed) }
            surface.performTouchInput { moveTo(Offset(width * .6f, centerY)) }
            compose.runOnIdle { assertEquals(2.5f, engine.state.value.speed) }
            surface.performTouchInput { if (cancelGesture) cancel() else up() }
            compose.mainClock.advanceTimeBy(400)
            compose.runOnIdle {
                assertEquals(1.25f, engine.state.value.speed)
                assertEquals(VideoPhase.Playing, engine.state.value.phase)
                assertTrue(engine.seeks.isEmpty())
            }
        }
    }

    @Test fun hiddenControlsRequireAFirstTapBeforePausing() = verifyTaps(.5f)
    @Test fun skipPromptAloneDoesNotMakeATapPausePlayback() = verifyTaps(.25f, withSkip = true)
    @Test fun singleEdgeTapChecksControlsBeforeAndAfterDoubleTapTimeout() = verifyTaps(.9f)

    private fun verifyTaps(x: Float, withSkip: Boolean = false) {
        val engine = startHidden(withSkip)
        fun tap() {
            compose.onRoot().performTouchInput { click(Offset(width * x, height * .32f)) }
            compose.mainClock.advanceTimeBy(400)
        }
        tap()
        compose.onNodeWithContentDescription(playPause).assertIsDisplayed()
        compose.runOnIdle { assertEquals(VideoPhase.Playing, engine.state.value.phase) }
        tap()
        compose.runOnIdle {
            assertEquals(VideoPhase.Paused, engine.state.value.phase)
            assertTrue(engine.seeks.isEmpty())
        }
    }

    @Test fun doubleTapsOnlySeekWithHiddenOrVisibleControls() {
        val engine = startHidden()
        for (side in listOf(.9f, .9f, .1f)) {
            compose.onRoot().performTouchInput { doubleClick(Offset(width * side, height * .32f)) }
            compose.mainClock.advanceTimeBy(400)
            compose.onNodeWithContentDescription(playPause).assertIsDisplayed()
        }
        compose.runOnIdle {
            assertEquals(listOf(40_000L, 50_000L, 40_000L), engine.seeks)
            assertEquals(VideoPhase.Playing, engine.state.value.phase)
        }
    }

    @Test fun cancelledDragDiscardsPreviewAndKeepsPlaying() {
        val engine = startHidden()
        val surface = compose.onRoot()
        surface.performTouchInput {
            down(Offset(width * .25f, centerY))
            moveTo(Offset(width * .75f, centerY), 200)
        }
        compose.onNodeWithText("01:30").assertIsDisplayed()
        surface.performTouchInput { cancel() }
        compose.onNodeWithText("01:30").assertDoesNotExist()
        compose.runOnIdle {
            assertTrue(engine.seeks.isEmpty())
            assertEquals(VideoPhase.Playing, engine.state.value.phase)
        }
    }

    @Test fun swipeUpRevealsControlsWithoutChangingPlayback() {
        val engine = startHidden()
        compose.onRoot().performTouchInput { swipeUp() }
        compose.onNodeWithContentDescription(playPause).assertIsDisplayed()
        compose.runOnIdle {
            assertTrue(engine.seeks.isEmpty())
            assertEquals(VideoPhase.Playing, engine.state.value.phase)
        }
    }
}
