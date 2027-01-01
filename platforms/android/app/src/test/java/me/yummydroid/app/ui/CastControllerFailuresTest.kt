package me.yummydroid.app.ui

import android.app.Activity
import android.app.Application
import android.app.Dialog
import android.net.Uri
import android.os.Looper
import android.view.ContextThemeWrapper
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import android.widget.ListView
import android.widget.SeekBar
import android.widget.TextView
import androidx.media3.common.DeviceInfo
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import com.google.android.gms.cast.CastStatusCodes
import com.google.android.gms.cast.framework.CastSession
import com.google.android.gms.cast.framework.SessionManager
import com.google.android.gms.cast.framework.SessionManagerListener
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import me.yummydroid.app.CastEpisode
import me.yummydroid.app.R
import me.yummydroid.app.YummyCastPlaybackPayload
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowDialog

@RunWith(RobolectricTestRunner::class)
@Config(
    sdk = [28], application = Application::class,
    shadows = [
        CastSessionLifecycleTest.PlayServices::class, CastSessionLifecycleTest.CastSdk::class,
        CastSessionLifecycleTest.SessionState::class,
        CastSessionLifecycleTest.Receiver::class, CastSessionLifecycleTest.Device::class,
    ],
)
@androidx.annotation.OptIn(UnstableApi::class)
class CastControllerFailuresTest {
    @get:Rule val folder = TemporaryFolder()
    private val app = RuntimeEnvironment.getApplication()
    private val main = shadowOf(Looper.getMainLooper())
    private val payload = YummyCastPlaybackPayload(
        animeTitle = "Series", video = CastEpisode(41, 12, "Direct", "Studio", "2", emptyList()),
    )
    private val actions = mutableListOf<String>()
    private val sources = CastSelectionGroup(
        "Sources", listOf(CastSelectionOption("a", "First"), CastSelectionOption("b", "Second")), "a",
    )
    private val empty = CastSelectionGroup("", emptyList())
    private val binding = PlayerCastControllerBinding(
        title = "Series", subtitle = "Episode 2", hasPrevious = true, hasNext = true,
        onPrevious = { actions += "previous" }, onNext = { actions += "next" },
        selectionState = CastSelectionState(voice = empty, source = sources, quality = empty),
        onSelectVoice = {}, onSelectSource = { actions += "source $it" }, onSelectQuality = {},
    )

    @After
    fun disconnectSdk() {
        CastSessionLifecycleTest.CastSdk.manager = null
    }

    @Test
    fun failedPlayerAttachmentKeepsTheOriginalTimelineAndHidesTheRoute() {
        val local = object : LocalOwner() {
            var rejectFirstListener = true
            override fun addListener(listener: Player.Listener) {
                if (rejectFirstListener) {
                    rejectFirstListener = false
                    error("Player is changing outputs")
                }
                super.addListener(listener)
            }
        }
        val sender = PlayerCastSession.create(app, local, payload)
        try {
            assertFalse(local.rejectFirstListener)
            assertFalse(sender.available)
            assertSame(local, sender.playbackPlayer)
            sender.startObserving()
            val button = YummyCastRouteButton(routeContext(), null)
            sender.bind(button, binding)
            assertEquals(View.GONE, button.visibility)
            assertNull(button.onConnectedClick)
            assertTrue(local.playWhenReady)
            sender.playbackPlayer.seekTo(42_000L)
            assertEquals(42_000L, local.currentPosition)
        } finally {
            sender.release()
        }
        assertEquals(listOf(false), local.playWhenReleased)
    }

    @Test
    fun unavailableSessionManagerLeavesLocalControlsUsableAndReleasesThePlayerOnce() {
        CastSessionLifecycleTest.CastSdk.manager = null
        val local = LocalOwner()
        val sender = PlayerCastSession.create(app, local, payload)
        try {
            assertTrue(sender.available)
            sender.startObserving()
            sender.stopCasting()
            assertFalse(sender.connectionPending.value)
            assertFalse(sender.isRemotePlayback.value)
            sender.playbackPlayer.pause()
            assertFalse(local.playWhenReady)
            sender.playbackPlayer.play()
            assertTrue(local.playWhenReady)
        } finally {
            sender.release()
        }
        assertEquals(listOf(false), local.playWhenReleased)
    }

    @Test
    @Config(shadows = [FailingRemoval::class])
    fun sdkFailureDuringListenerRemovalStillPausesAndReleasesThePlayer() {
        val manager = Shadow.newInstanceOf(SessionManager::class.java)
        val sessions = Shadow.extract<FailingRemoval>(manager)
        CastSessionLifecycleTest.CastSdk.manager = manager
        val local = LocalOwner()
        val sender = PlayerCastSession.create(app, local, payload)
        try {
            sender.startObserving()
            assertNotNull(sessions.registered)
            sender.release()
            assertNull(sessions.registered)
            assertEquals(listOf(false), local.playWhenReleased)
        } finally {
            if (local.playWhenReleased.isEmpty()) sender.playbackPlayer.release()
        }
    }

    @Test
    @Config(shadows = [CastSessionLifecycleTest.Sessions::class])
    fun queuedCommandsFromAnEndedReceiverCannotNavigateOrStopItsReplacement() {
        val manager = Shadow.newInstanceOf(SessionManager::class.java)
        val sessions = Shadow.extract<CastSessionLifecycleTest.Sessions>(manager)
        CastSessionLifecycleTest.CastSdk.manager = manager
        val first = Shadow.newInstanceOf(CastSession::class.java)
        val oldReceiver = Shadow.extract<CastSessionLifecycleTest.Receiver>(first)
        oldReceiver.connected = true
        sessions.current = first
        val sender = PlayerCastSession.create(app, TestTransportPlayer(), payload)
        try {
            sender.startObserving()
            val button = YummyCastRouteButton(routeContext(), null, 0)
            sender.bind(button, binding)
            main.idle()
            val events = assertNotNull(sessions.listener)
            val next = """{"type":"episode-navigation","direction":"next"}"""
            val select = """{"type":"playback-selection","selectionType":"source","key":"b"}"""
            val stop = """{"type":"receiver-stopping"}"""
            oldReceiver.receive(next)
            oldReceiver.receive(select)
            oldReceiver.receive(stop)
            oldReceiver.connected = false
            events.onSessionEnding(first)
            events.onSessionEnded(first, CastStatusCodes.SUCCESS)
            assertNull(oldReceiver.callback)

            val second = Shadow.newInstanceOf(CastSession::class.java)
            val replacement = Shadow.extract<CastSessionLifecycleTest.Receiver>(second)
            sessions.current = second
            replacement.connected = true
            events.onSessionStarted(second, "replacement")
            sender.bind(button, binding.copy(onNext = { actions += "replacement next" }))
            main.idle()
            assertTrue(actions.isEmpty(), "Ended receiver changed the replacement's selection: $actions")
            assertTrue(sessions.stopRequests.isEmpty(), "Ended receiver stopped its replacement")

            replacement.receive(next)
            replacement.receive(select)
            replacement.receive(stop)
            main.idle()
            assertEquals(listOf("replacement next", "source b"), actions)
            assertEquals(listOf(false), sessions.stopRequests)
        } finally {
            sender.release()
        }
    }

    @Test
    @Config(shadows = [CastSessionLifecycleTest.Sessions::class])
    fun resumingTheSameReceiverDoesNotReplayItsPendingOrLateCommands() {
        val manager = Shadow.newInstanceOf(SessionManager::class.java)
        val sessions = Shadow.extract<CastSessionLifecycleTest.Sessions>(manager)
        CastSessionLifecycleTest.CastSdk.manager = manager
        val session = Shadow.newInstanceOf(CastSession::class.java)
        val receiver = Shadow.extract<CastSessionLifecycleTest.Receiver>(session)
        receiver.connected = true
        sessions.current = session
        val sender = PlayerCastSession.create(app, TestTransportPlayer(), payload)
        try {
            sender.startObserving()
            sender.bind(YummyCastRouteButton(routeContext(), null, 0), binding)
            val events = assertNotNull(sessions.listener)
            val stale = assertNotNull(receiver.callback)
            val stop = """{"type":"receiver-stopping"}"""
            receiver.receive(stop)
            receiver.connected = false
            events.onSessionSuspended(session, CastStatusCodes.NETWORK_ERROR)
            events.onSessionResuming(session, "resume")
            receiver.connected = true
            events.onSessionResumed(session, true)
            stale.onMessageReceived(checkNotNull(session.castDevice), "urn:x-cast:me.yummydroid.control", stop)
            receiver.receive("""{"type":"episode-navigation","direction":"next"}""")
            main.idle()
            assertEquals(listOf("next"), actions)
            assertTrue(sessions.stopRequests.isEmpty())
        } finally {
            sender.release()
        }
    }

    @Test
    fun draggingPreviewsLongPositionsAndCommitsOnlyWhileTheReceiverCanSeek() {
        withController { dialog, controller, player ->
            val bar = dialog.findViewById<SeekBar>(R.id.cast_controller_seek)
            val forward = dialog.findViewById<View>(R.id.cast_controller_seek_forward)
            val position = dialog.findViewById<TextView>(R.id.cast_controller_position)
            assertEquals("2:00:00", dialog.findViewById<TextView>(R.id.cast_controller_duration).text.toString())
            assertFalse(bar.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_A)))
            val drag = assertNotNull(shadowOf(bar).onSeekBarChangeListener)
            fun preview(progress: Int) {
                drag.onStartTrackingTouch(bar)
                assertFalse(forward.isEnabled)
                bar.progress = progress
                drag.onProgressChanged(bar, progress, true)
            }
            preview(bar.max * 3 / 4)
            assertEquals("1:30:00", position.text.toString())
            assertEquals(35_000L, player.currentPosition)
            controller.updateBinding(binding.copy(selectionPending = true))
            drag.onStopTrackingTouch(bar)
            assertEquals(35_000L, player.currentPosition)
            assertEquals("0:35", position.text.toString())
            assertFalse(bar.isEnabled)

            controller.updateBinding(binding)
            preview(bar.max / 2)
            player.remote = false
            drag.onStopTrackingTouch(bar)
            assertEquals(35_000L, player.currentPosition)
            assertFalse(bar.isEnabled)

            player.remote = true
            controller.updateBinding(binding.copy(selectionPending = true))
            controller.updateBinding(binding)
            assertTrue(bar.isEnabled)
            preview(bar.max / 100)
            drag.onStopTrackingTouch(bar)
            assertEquals(72_000L, player.currentPosition)
            assertEquals("1:12", position.text.toString())
            assertTrue(forward.isEnabled)
        }
    }

    @Test
    fun sourcePopupOpensAboveTheControllerButtonAndRestoresFocusWithoutDimming() {
        withController { dialog, _, _ ->
            val source = dialog.findViewById<View>(R.id.cast_controller_source)
            dialog.findViewById<View>(R.id.cast_controller_play_pause).requestFocusFromTouch()
            assertTrue(source.performClick())
            main.idle()
            val popup = assertNotNull(shadowOf(app).latestPopupWindow)
            val params = popup.contentView.rootView.layoutParams as WindowManager.LayoutParams
            val button = IntArray(2)
            source.getLocationInWindow(button)
            assertTrue(params.y + popup.height <= button[1])
            assertEquals(0, params.flags and WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            assertEquals(0, assertNotNull(dialog.window).attributes.flags and WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            assertTrue(popup.isOutsideTouchable)
            popup.dismiss()
            main.idle()
            assertTrue(source.hasFocus())
            assertTrue(dialog.isShowing)
            assertTrue(actions.isEmpty())
        }
    }

    @Test
    fun movingCastSourceFocusKeepsTheOriginalCheckmarkUntilExplicitSelection() {
        withController { dialog, _, _ ->
            val source = dialog.findViewById<View>(R.id.cast_controller_source)
            assertTrue(source.performClick())
            val popup = assertNotNull(shadowOf(app).latestPopupWindow)
            val list = popup.contentView as ListView
            try {
                fun layoutSelection(index: Int) {
                    list.setSelection(index)
                    list.measure(
                        View.MeasureSpec.makeMeasureSpec(popup.width, View.MeasureSpec.EXACTLY),
                        View.MeasureSpec.makeMeasureSpec(popup.height, View.MeasureSpec.EXACTLY),
                    )
                    list.layout(0, 0, popup.width, popup.height)
                    main.idle()
                }
                layoutSelection(0)
                assertEquals(2, list.childCount)
                layoutSelection(1)
                val first = list.getChildAt(0) as android.view.ViewGroup
                val second = list.getChildAt(1) as android.view.ViewGroup
                assertFalse(first.isActivated)
                assertEquals(1, list.selectedItemPosition)
                assertTrue(second.isActivated)
                assertEquals(1f, first.getChildAt(0).alpha)
                assertEquals(0f, second.getChildAt(0).alpha)
                assertTrue(actions.isEmpty())
                layoutSelection(0)
                assertTrue(list.getChildAt(0).isActivated)
                assertFalse(list.getChildAt(1).isActivated)
                assertTrue(actions.isEmpty())
            } finally {
                popup.dismiss()
            }
        }
    }

    @Test
    fun openSourceMenuRechecksAvailabilityAndPreviousDismissesOnlyTheController() {
        withController { dialog, controller, _ ->
            val source = dialog.findViewById<View>(R.id.cast_controller_source)
            fun pickSecond(afterOpen: () -> Unit) {
                assertTrue(source.performClick())
                val popup = assertNotNull(shadowOf(app).latestPopupWindow)
                val list = popup.contentView as ListView
                val row = list.adapter.getView(1, null, list)
                assertEquals("Second", row.contentDescription.toString())
                afterOpen()
                assertTrue(list.performItemClick(row, 1, list.adapter.getItemId(1)))
                assertFalse(popup.isShowing)
            }
            pickSecond {
                controller.updateBinding(binding.copy(selectionState = binding.selectionState.copy(source = empty)))
            }
            assertTrue(actions.isEmpty())
            assertEquals(View.GONE, source.visibility)
            controller.updateBinding(binding)
            pickSecond { controller.updateBinding(binding.copy(onSelectSource = { actions += "new $it" })) }
            assertEquals(listOf("new b"), actions)
            assertTrue(dialog.isShowing)
            assertTrue(dialog.findViewById<View>(R.id.cast_controller_previous).performClick())
            main.idle()
            assertEquals(listOf("new b", "previous", "dismiss"), actions)
            assertFalse(dialog.isShowing)
        }
    }

    @Test
    fun localFileRangesRecoverFromInvalidOffsetsAndUnknownFormatsUseAVideoType() {
        fun source(name: String): LocalCastMediaSource {
            val file = folder.newFile(name).apply { writeText("abcd") }
            return LocalCastMediaSource.create(app, Uri.fromFile(file), "application/octet-stream")
        }
        val webm = source("Episode.WEBM")
        assertEquals("video/webm", webm.mimeType)
        assertFailsWith<IllegalArgumentException> { webm.open(-1L).close() }
        assertEquals("cd", webm.open(2L).use { it.readBytes().decodeToString() })
        assertEquals("video/mp4", source("recording.unknown").mimeType)
    }

    private fun routeContext() = ContextThemeWrapper(app, R.style.Theme_YummyDroid_MediaRouteDialog)

    private fun withController(test: (Dialog, PlayerCastController, ReceiverPlayer) -> Unit) {
        val activity = Robolectric.buildActivity(Activity::class.java).setup()
        val context = ContextThemeWrapper(activity.get(), R.style.Theme_YummyDroid_MediaRouteDialog)
        val player = ReceiverPlayer()
        val controller = PlayerCastController(
            context, player, "TV", binding, onStopCasting = { actions += "stop" }, onDismissed = { actions += "dismiss" },
        )
        try {
            controller.show()
            main.idle()
            test(ShadowDialog.getLatestDialog(), controller, player)
        } finally {
            controller.dismiss()
            main.idle()
            player.release()
            activity.pause().stop().destroy()
        }
    }

    private open class LocalOwner : ForwardingPlayer(TestTransportPlayer()) {
        val playWhenReleased = mutableListOf<Boolean>()
        override fun release() {
            playWhenReleased += playWhenReady
            super.release()
        }
    }

    private class ReceiverPlayer : ForwardingPlayer(TestTransportPlayer()) {
        var remote = true
        override fun getDuration() = 7_200_000L
        override fun getDeviceInfo() = if (remote) {
            DeviceInfo.Builder(DeviceInfo.PLAYBACK_TYPE_REMOTE).build()
        } else DeviceInfo.UNKNOWN
    }

    @Implements(value = SessionManager::class, isInAndroidSdk = false)
    class FailingRemoval {
        var registered: SessionManagerListener<CastSession>? = null

        @Implementation fun getCurrentCastSession(): CastSession? = null

        @Implementation
        fun addSessionManagerListener(listener: SessionManagerListener<CastSession>, type: Class<CastSession>) {
            assertEquals(CastSession::class.java, type)
            registered = listener
        }

        @Implementation
        fun removeSessionManagerListener(listener: SessionManagerListener<CastSession>, type: Class<CastSession>) {
            assertEquals(CastSession::class.java, type)
            assertSame(registered, listener)
            registered = null
            error("Cast service disconnected during cleanup")
        }
    }
}
