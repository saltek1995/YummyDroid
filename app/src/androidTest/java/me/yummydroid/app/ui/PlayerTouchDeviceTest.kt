package me.yummydroid.app.ui

import android.os.SystemClock
import android.view.ContextThemeWrapper
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.widget.FrameLayout
import android.widget.TextView
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.SilenceMediaSource
import androidx.media3.ui.R as Media3R
import androidx.test.ext.junit.runners.AndroidJUnit4
import me.yummydroid.app.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Real Media3 timeline, no network, no external playback or account. */
@RunWith(AndroidJUnit4::class)
@androidx.annotation.OptIn(UnstableApi::class)
class PlayerTouchDeviceTest {
    @get:Rule val compose = createComposeRule()
    private lateinit var player: ExoPlayer
    private lateinit var view: YummyPlayerView
    private var downTime = 0L

    private fun withPlayer(test: () -> Unit) {
        compose.setContent {
            AndroidView(modifier = Modifier.fillMaxSize(), factory = {
                val themed = ContextThemeWrapper(it, R.style.Theme_YummyDroid_Player)
                view = LayoutInflater.from(themed).inflate(
                    R.layout.yummy_player_view, FrameLayout(themed), false,
                ) as YummyPlayerView
                player = ExoPlayer.Builder(themed).build().apply {
                    volume = 0f
                    setMediaSource(SilenceMediaSource.Factory().setDurationUs(120_000_000L).createMediaSource())
                    prepare()
                    seekTo(60_000L)
                    setPlaybackSpeed(1.25f)
                }
                view.player = player
                view.setControllerAnimationEnabled(false)
                view.installVideoZoomGestures("fixture")
                view.hideController()
                view
            })
        }
        try {
            compose.waitUntil(5_000) { compose.runOnIdle { player.playbackState == Player.STATE_READY } }
            test()
        } finally {
            compose.runOnIdle {
                view.touchGestures?.cancel()
                view.player = null
                player.release()
            }
        }
    }

    private fun send(action: Int, x: Float, y: Float = 0.35f) {
        val now = SystemClock.uptimeMillis()
        if (action == MotionEvent.ACTION_DOWN) downTime = now
        val event = MotionEvent.obtain(downTime, now, action, view.width * x, view.height * y, 0)
        try {
            assertTrue(view.dispatchTouchEvent(event))
        } finally {
            event.recycle()
        }
    }

    private fun tap(x: Float) {
        send(MotionEvent.ACTION_DOWN, x)
        send(MotionEvent.ACTION_UP, x)
    }

    private fun feedback() = view.findViewById<View>(R.id.yummy_player_gesture_feedback)

    @Test
    fun holdChangesSpeedAndRestoresOnReleaseAndCancel() = withPlayer {
        for (end in listOf(MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL)) {
            compose.runOnIdle { send(MotionEvent.ACTION_DOWN, 0.5f) }
            SystemClock.sleep(ViewConfiguration.getLongPressTimeout() + 120L)
            compose.runOnIdle {
                assertEquals(2f, player.playbackParameters.speed)
                assertEquals("2×", feedback().contentDescription)
                assertTrue(feedback().y < view.height / 3f)
                assertTrue(feedback().isShown)
                send(MotionEvent.ACTION_MOVE, 0.70f)
                assertEquals(3f, player.playbackParameters.speed)
                send(MotionEvent.ACTION_MOVE, 0.40f)
                assertEquals(1.5f, player.playbackParameters.speed)
                send(end, 0.40f)
                assertEquals(1.25f, player.playbackParameters.speed)
                assertEquals(View.GONE, feedback().visibility)
                assertEquals(60_000L, player.currentPosition)
            }
        }
    }

    @Test
    fun hiddenControlsRequireAFirstTapBeforePausing() = withPlayer {
        compose.runOnIdle {
            player.play()
            view.hidePlayerControls()
            tap(0.5f)
            assertTrue(view.hasVisiblePlayerControls())
            assertTrue(player.playWhenReady)
            tap(0.5f)
            assertTrue(!player.playWhenReady)
            assertTrue(view.hasVisiblePlayerControls())
            tap(0.5f)
            assertTrue(player.playWhenReady)
            assertTrue(!view.hasVisiblePlayerControls())
        }
    }

    @Test
    fun skipPromptAloneDoesNotMakeATapPausePlayback() = withPlayer {
        compose.runOnIdle {
            player.play()
            view.showPlayerControls()
            view.setSkipOnlyControllerMode(true)
            tap(0.5f)
            assertTrue(player.playWhenReady)
            assertTrue(view.hasVisiblePlayerControls())
            assertTrue(!view.isSkipOnlyControllerMode())
        }
    }

    @Test
    fun singleEdgeTapChecksControlsBeforeAndAfterDoubleTapTimeout() = withPlayer {
        compose.runOnIdle {
            player.play()
            view.hidePlayerControls()
            tap(0.9f)
            view.showPlayerControls()
        }
        SystemClock.sleep(ViewConfiguration.getDoubleTapTimeout() + 100L)
        compose.runOnIdle {
            assertTrue(player.playWhenReady)
            tap(0.1f)
            view.hidePlayerControls()
        }
        SystemClock.sleep(ViewConfiguration.getDoubleTapTimeout() + 100L)
        compose.runOnIdle {
            assertTrue(player.playWhenReady)
            assertTrue(view.hasVisiblePlayerControls())
            tap(0.85f)
        }
        SystemClock.sleep(ViewConfiguration.getDoubleTapTimeout() + 100L)
        compose.runOnIdle { assertTrue(!player.playWhenReady) }
    }

    @Test
    fun doubleTapsOnlySeekWithHiddenOrVisibleControls() = withPlayer {
        compose.runOnIdle {
            view.hidePlayerControls()
            tap(0.9f)
            tap(0.9f)
            assertEquals(75_000L, player.currentPosition)
            assertTrue(feedback().isShown)
            assertTrue(!player.playWhenReady)
            tap(0.1f)
            tap(0.1f)
            assertEquals(60_000L, player.currentPosition)
            assertTrue(!player.playWhenReady)
        }
    }

    @Test
    fun edgeTapsAccumulateAndExpireWithoutPausing() = withPlayer {
        compose.runOnIdle {
            view.hidePlayerControls()
            repeat(2) { tap(0.9f) }
            assertEquals(75_000L, player.currentPosition)
            tap(0.9f)
            assertEquals(90_000L, player.currentPosition)
            tap(0.9f)
            assertEquals(105_000L, player.currentPosition)
            assertTrue(feedback().contentDescription.startsWith("01:45 (+45"))
            repeat(3) { tap(0.1f) }
            assertEquals(75_000L, player.currentPosition)
            assertTrue(feedback().contentDescription.startsWith("01:15 (−30"))
            assertTrue(!player.playWhenReady)
        }
        SystemClock.sleep(GESTURE_FEEDBACK_MS + 120L)
        compose.runOnIdle {
            assertEquals(View.GONE, feedback().visibility)
            tap(0.1f)
        }
        SystemClock.sleep(ViewConfiguration.getDoubleTapTimeout() + 100L)
        compose.runOnIdle {
            assertTrue(view.hasVisiblePlayerControls())
            assertTrue(!player.playWhenReady)
        }
    }

    @Test
    fun movingPreviewStaysAboveThumbDuringPlaybackAndRestoresOnCancel() = withPlayer {
        compose.runOnIdle {
            send(MotionEvent.ACTION_DOWN, 0.5f)
            send(MotionEvent.ACTION_MOVE, 0.75f)
            player.play()
        }
        SystemClock.sleep(1_200L)
        compose.runOnIdle {
            val bar = view.findViewById<View>(Media3R.id.exo_progress)
            val label = feedback()
            val bounds = android.graphics.Rect(0, 0, bar.width, bar.height)
            view.offsetDescendantRectToMyCoords(bar, bounds)
            assertTrue(bar.isShown)
            assertEquals("01:30", view.findViewById<TextView>(Media3R.id.exo_position).text.toString())
            assertEquals("01:30 (+00:30)", label.contentDescription)
            assertTrue(label.y + label.height <= bounds.centerY())
            val inset = view.resources.getDimensionPixelSize(R.dimen.yummy_player_drag_thumb) / 2f
            val thumb = bounds.left + inset + (bounds.width() - 2 * inset) * 0.75f
            assertEquals(thumb, label.x + label.width / 2f, 2f)
            assertTrue(label.background == null)
            assertTrue(player.currentPosition in 60_000L..70_000L)
            send(MotionEvent.ACTION_MOVE, 0f)
        }
        compose.runOnIdle {
            assertTrue(feedback().x >= 0)
            assertTrue(feedback().contentDescription.startsWith("00:00"))
            send(MotionEvent.ACTION_MOVE, 1f)
        }
        compose.runOnIdle {
            assertTrue(feedback().x + feedback().width <= view.width)
            assertTrue(feedback().contentDescription.startsWith("02:00"))
            send(MotionEvent.ACTION_CANCEL, 1f)
            assertEquals(View.GONE, feedback().visibility)
            assertTrue(player.currentPosition in 60_000L..70_000L)
            assertTrue(view.findViewById<TextView>(Media3R.id.exo_position).text.startsWith("01:0"))
        }
    }

    @Test
    fun swipeUpRevealsControlsWithoutChangingPlayback() = withPlayer {
        compose.runOnIdle {
            view.hidePlayerControls()
            val playing = player.playWhenReady
            send(MotionEvent.ACTION_DOWN, 0.5f, 0.65f)
            send(MotionEvent.ACTION_MOVE, 0.5f, 0.4f)
            send(MotionEvent.ACTION_UP, 0.5f, 0.15f)
            assertTrue(view.hasVisiblePlayerControls())
            assertEquals(playing, player.playWhenReady)
            assertEquals(60_000L, player.currentPosition)
        }
    }

    @Test
    fun horizontalDragPreviewsThenCommitsAndVerticalDragDoesNotSeek() = withPlayer {
        compose.runOnIdle {
            send(MotionEvent.ACTION_DOWN, 0.5f)
            send(MotionEvent.ACTION_MOVE, 0.75f)
            assertTrue(feedback().isShown)
            assertEquals(60_000L, player.currentPosition)
            send(MotionEvent.ACTION_UP, 0.75f)
            assertEquals(90_000L, player.currentPosition)
            send(MotionEvent.ACTION_DOWN, 0.5f)
            send(MotionEvent.ACTION_MOVE, 0.1f)
            send(MotionEvent.ACTION_CANCEL, 0.1f)
            assertEquals(90_000L, player.currentPosition)
            send(MotionEvent.ACTION_DOWN, 0.5f)
            send(MotionEvent.ACTION_MOVE, 0.51f, 0.75f)
            send(MotionEvent.ACTION_UP, 0.51f, 0.75f)
            assertEquals(90_000L, player.currentPosition)
            assertTrue(!player.playWhenReady)
            send(MotionEvent.ACTION_DOWN, 0.75f)
            send(MotionEvent.ACTION_MOVE, 0.25f)
            send(MotionEvent.ACTION_UP, 0.25f)
            assertEquals(30_000L, player.currentPosition)
        }
    }
}
