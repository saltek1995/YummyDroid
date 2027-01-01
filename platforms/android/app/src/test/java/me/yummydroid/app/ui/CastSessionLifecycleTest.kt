package me.yummydroid.app.ui

import android.app.Activity
import android.app.Application
import android.content.Context
import android.os.Looper
import android.view.ContextThemeWrapper
import android.view.View
import android.widget.TextView
import androidx.appcompat.widget.PopupMenu
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.media3.common.DeviceInfo
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import com.google.android.gms.cast.Cast
import com.google.android.gms.cast.CastDevice
import com.google.android.gms.cast.CastStatusCodes
import com.google.android.gms.cast.framework.CastContext
import com.google.android.gms.cast.framework.CastSession
import com.google.android.gms.cast.framework.Session
import com.google.android.gms.cast.framework.SessionManager
import com.google.android.gms.cast.framework.SessionManagerListener
import com.google.android.gms.common.ConnectionResult
import com.google.android.gms.common.GoogleApiAvailability
import com.google.android.gms.common.api.PendingResult
import com.google.android.gms.common.api.Status
import com.google.android.gms.tasks.TaskCompletionSource
import java.io.IOException
import java.util.concurrent.Executor
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import me.yummydroid.app.CastEpisode
import me.yummydroid.app.R
import me.yummydroid.app.YummyCastExpandedControlsActivity
import me.yummydroid.app.YummyCastPlaybackPayload
import org.json.JSONObject
import org.junit.After
import org.junit.Test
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
import org.robolectric.shadows.ShadowToast

@RunWith(RobolectricTestRunner::class)
@Config(
    sdk = [28], application = Application::class,
    shadows = [
        CastSessionLifecycleTest.PlayServices::class, CastSessionLifecycleTest.CastSdk::class,
        CastSessionLifecycleTest.Sessions::class, CastSessionLifecycleTest.SessionState::class,
        CastSessionLifecycleTest.Receiver::class, CastSessionLifecycleTest.Device::class,
    ],
)
@androidx.annotation.OptIn(UnstableApi::class)
class CastSessionLifecycleTest {
    private val app = RuntimeEnvironment.getApplication()
    private val main = shadowOf(Looper.getMainLooper())
    private val manager = Shadow.newInstanceOf(SessionManager::class.java)
    private val sessions = Shadow.extract<Sessions>(manager)
    private val session = Shadow.newInstanceOf(CastSession::class.java)
    private val receiver = Shadow.extract<Receiver>(session)
    private val payload = YummyCastPlaybackPayload(
        animeTitle = "Series", video = CastEpisode(41, 12, "Direct", "Studio", "1", emptyList()),
    )
    private val group = CastSelectionGroup(
        "Sources", listOf(CastSelectionOption("a", "First"), CastSelectionOption("b", "Second")), "a",
    )
    private val calls = mutableListOf<String>()
    private val binding = PlayerCastControllerBinding(
        title = "Series", subtitle = "Episode 1", hasNext = true, hasPrevious = false,
        onNext = { calls += "next" }, onPrevious = { calls += "previous" },
        selectionState = CastSelectionState(voice = group, source = group, quality = group),
        onSelectVoice = {}, onSelectSource = { calls += "source $it" }, onSelectQuality = {},
    )
    private var active: PlayerCastSession? = null

    @After
    fun release() {
        active?.release()
        CastSdk.manager = null
    }

    @Test
    fun receiverRequestsCurrentOptionsAndQueuedCommandsFollowTheLatestBinding() {
        val sender = start()
        val button = route(app)
        sender.bind(button, binding)
        assertEquals(false, button.onConnectedClick?.invoke())
        assertTrue(receiver.outgoing.isEmpty())
        val events = assertNotNull(sessions.listener)
        events.onSessionStarting(session)
        assertTrue(sender.connectionPending.value)
        sessions.current = session
        receiver.connected = true
        events.onSessionStarted(session, "first")
        assertFalse(sender.connectionPending.value)
        assertEquals("selection-state", JSONObject(receiver.outgoing.single()).getString("type"))
        sender.bind(button, binding.copy())
        assertEquals(1, receiver.outgoing.size)
        receiver.receive("""{"type":"selection-state-request"}""")
        assertEquals(receiver.outgoing.first(), receiver.outgoing[1])

        val next = """{"type":"episode-navigation","direction":"next"}"""
        receiver.receive(next, "urn:x-cast:another.sender")
        receiver.receive("malformed")
        receiver.receive(next)
        receiver.receive("""{"type":"playback-selection","selectionType":"source","key":"b"}""")
        assertTrue(calls.isEmpty())
        sender.bind(button, binding.copy(
            onNext = { calls += "new next" },
            selectionState = binding.selectionState.copy(seekSeconds = 30),
        ))
        main.idle()
        assertEquals(listOf("new next", "source b"), calls)
        assertEquals(30, JSONObject(receiver.outgoing.last()).getInt("seekSeconds"))

        receiver.receive(next)
        receiver.receive("""{"type":"receiver-stopping"}""")
        sender.release()
        active = null
        main.idle()
        assertEquals(listOf("new next", "source b"), calls)
        assertTrue(sessions.stopRequests.isEmpty())
        assertNull(sessions.listener)
        assertNull(receiver.callback)
    }

    @Test
    fun aPermissionGrantBelongsToTheReceiverRegistrationThatRequestedIt() {
        sessions.current = session
        receiver.connected = true
        val sender = start()
        val events = assertNotNull(sessions.listener)
        val choices = mutableListOf<Int>()
        val pending = assertNotNull(sender.forCurrentReceiver { choices += 1 })

        receiver.connected = false
        events.onSessionSuspended(session, CastStatusCodes.NETWORK_ERROR)
        assertNull(sender.forCurrentReceiver { choices += 2 })
        receiver.connected = true
        events.onSessionResumed(session, true)
        pending()
        assertTrue(choices.isEmpty())
        assertNotNull(sender.forCurrentReceiver { choices += 3 }).invoke()
        assertEquals(listOf(3), choices)
        val last = assertNotNull(sender.forCurrentReceiver { choices += 4 })
        events.onSessionEnding(session)
        last()
        assertEquals(listOf(3), choices)
    }

    @Test
    fun suspensionDetachesTheChannelAndResumePublishesOnlyTheLatestSelection() {
        sessions.current = session
        receiver.connected = true
        val sender = start()
        val button = route(app)
        sender.bind(button, binding)
        val events = assertNotNull(sessions.listener)
        receiver.connected = false
        events.onSessionSuspended(session, CastStatusCodes.NETWORK_ERROR)
        assertNull(receiver.callback)
        events.onSessionResuming(session, "first")
        assertTrue(sender.connectionPending.value)
        sender.bind(button, binding.copy(selectionState = binding.selectionState.copy(subtitle = "Episode 2")))
        assertEquals(1, receiver.outgoing.size)
        receiver.connected = true
        events.onSessionResumed(session, true)
        assertFalse(sender.connectionPending.value)
        assertEquals("Episode 2", JSONObject(receiver.outgoing[1]).getString("subtitle"))
        receiver.receive("""{"type":"receiver-stopping"}""")
        main.idle()
        assertEquals(listOf(false), sessions.stopRequests)
        events.onSessionEnding(session)
        assertNull(receiver.callback)
        events.onSessionEnded(session, CastStatusCodes.SUCCESS)
        assertFalse(sender.connectionPending.value)
    }

    @Test
    fun failedStartsAndResumesClearPendingStateAndNotifyTheViewer() {
        sessions.rejectRegistration = true
        val sender = start()
        assertNull(sessions.listener)
        sessions.rejectRegistration = false
        sender.startObserving()
        val events = assertNotNull(sessions.listener)
        events.onSessionStarting(session)
        events.onSessionStartFailed(session, CastStatusCodes.APPLICATION_NOT_FOUND)
        assertFalse(sender.connectionPending.value)
        assertEquals(app.getString(R.string.player_cast_connection_failed), ShadowToast.getTextOfLatestToast())
        events.onSessionResuming(session, "second")
        assertTrue(sender.connectionPending.value)
        events.onSessionResumeFailed(session, CastStatusCodes.TIMEOUT)
        assertFalse(sender.connectionPending.value)
        assertEquals(2, ShadowToast.shownToastCount())
        assertFalse(sender.isRemotePlayback.value)
    }

    @Test
    fun controlChannelFailuresAllowAReconnectAndRetryWithoutChangingPlayback() {
        val sender = start()
        sender.bind(route(app), binding)
        val events = assertNotNull(sessions.listener)
        sessions.current = session
        for (failure in listOf(IOException("lost channel"), IllegalStateException("closing"))) {
            receiver.channelFailure = failure
            events.onSessionStarting(session)
            events.onSessionStarted(session, "retry")
            assertNull(receiver.callback)
            events.onSessionSuspended(session, CastStatusCodes.NETWORK_ERROR)
            assertFalse(sender.connectionPending.value)
        }
        receiver.channelFailure = null
        receiver.connected = true
        receiver.rejectSend = true
        events.onSessionResumed(session, true)
        assertTrue(receiver.outgoing.isEmpty())
        receiver.rejectSend = false
        receiver.receive("""{"type":"selection-state-request"}""")
        assertEquals(encodeCastSelectionState(binding.selectionState), receiver.outgoing.single())
        assertTrue(sender.playbackPlayer.playWhenReady)
    }

    @Test
    fun stopFromTheControllerReturnsThePausedPositionToLocalPlaybackOnce() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup()
        val clock = TestTransportPlayer()
        var remote = false
        val player = object : ForwardingPlayer(clock) {
            override fun getDeviceInfo() = if (remote) {
                DeviceInfo.Builder(DeviceInfo.PLAYBACK_TYPE_REMOTE).build()
            } else DeviceInfo.UNKNOWN
        }
        val restored = mutableListOf<Long>()
        try {
            val sender = start(player)
            sender.setLocalPlaybackRestoredHandler { restored += it }
            val button = route(activity.get())
            sender.bind(button, binding)
            val events = assertNotNull(sessions.listener)
            sessions.current = session
            receiver.connected = true
            events.onSessionStarted(session, "connected")
            remote = true
            player.pause()
            main.idle()
            assertTrue(sender.isRemotePlayback.value)
            assertTrue(button.performClick())
            val dialog = ShadowDialog.getLatestDialog()
            assertEquals("Living room", dialog.findViewById<TextView>(R.id.cast_controller_device).text.toString())
            dialog.findViewById<View>(R.id.cast_controller_stop).performClick()
            assertEquals(listOf(true), sessions.stopRequests)
            events.onSessionEnding(session)
            events.onSessionEnded(session, CastStatusCodes.SUCCESS)
            remote = false
            player.seekTo(500L)
            player.play()
            clock.transition(Player.STATE_IDLE)
            main.idle()
            assertFalse(sender.isRemotePlayback.value)
            assertEquals(35_000L, player.currentPosition)
            assertFalse(player.playWhenReady)
            assertEquals(1, restored.size)
            assertFalse(dialog.isShowing)
        } finally {
            activity.pause().stop().destroy()
        }
    }

    @Test
    fun queuedEpisodesKeepTheirOwnPayloadAndOnlyTheSenderRestoresPrivateTags() {
        val converter = LocalCastMediaItemConverter(app, payload)
        fun item(number: Int) = MediaItem.Builder().setUri("https://media.invalid/$number.mp4")
            .setMimeType("video/mp4").setTag(Any()).build()
        val first = item(1)
        val queue = converter.toMediaQueueItem(first)
        converter.updatePayload(payload.copy(video = payload.video.copy(id = 42, episode = "2")))
        val second = converter.toMediaQueueItem(item(2))
        fun episode(item: com.google.android.gms.cast.MediaQueueItem) =
            checkNotNull(item.media?.customData).getJSONObject("yummydroid").getJSONObject("video").getLong("id")
        assertEquals(41L, episode(queue))
        assertEquals(42L, episode(second))
        assertSame(first.localConfiguration?.tag, converter.toMediaItem(queue).localConfiguration?.tag)
        val resumed = LocalCastMediaItemConverter(app, payload).toMediaItem(queue)
        assertEquals(first.localConfiguration?.uri, resumed.localConfiguration?.uri)
        assertNull(resumed.localConfiguration?.tag)
    }

    @Test
    fun expandedControlsRestoreImmersiveModeAndExposeOneRouteAction() {
        val controls = Robolectric.buildActivity(YummyCastExpandedControlsActivity::class.java).get()
        val window = controls.window
        val bars = WindowCompat.getInsetsController(window, window.decorView)
        controls.onWindowFocusChanged(false)
        controls.onWindowFocusChanged(true)
        assertEquals(WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE, bars.systemBarsBehavior)
        val menu = PopupMenu(controls, window.decorView).menu
        assertTrue(controls.onCreateOptionsMenu(menu))
        assertEquals(1, menu.size())
        assertEquals(R.id.cast_media_route, menu.getItem(0).itemId)
    }

    private fun route(context: Context) = YummyCastRouteButton(
        ContextThemeWrapper(context, R.style.Theme_YummyDroid_MediaRouteDialog),
    )

    private fun start(player: Player = TestTransportPlayer()): PlayerCastSession {
        CastSdk.manager = manager
        return PlayerCastSession.create(app, player, payload).also {
            active = it
            assertTrue(it.available)
            it.startObserving()
            main.idle()
        }
    }

    @Implements(value = GoogleApiAvailability::class, isInAndroidSdk = false)
    class PlayServices {
        @Implementation fun isGooglePlayServicesAvailable(context: Context) = ConnectionResult.SUCCESS
    }

    @Implements(value = CastContext::class, isInAndroidSdk = false)
    class CastSdk {
        @Implementation fun getSessionManager() = checkNotNull(manager)

        companion object {
            var manager: SessionManager? = null

            @JvmStatic @Implementation
            fun getSharedInstance(context: Context): CastContext = Shadow.newInstanceOf(CastContext::class.java)

            // Keep Media3 discovery offline. The sender receives SDK events through the synchronous API above.
            @JvmStatic @Implementation
            fun getSharedInstance(context: Context, executor: Executor) = TaskCompletionSource<CastContext>().task
        }
    }

    @Implements(value = SessionManager::class, isInAndroidSdk = false)
    class Sessions {
        var current: CastSession? = null
        var listener: SessionManagerListener<CastSession>? = null
        var rejectRegistration = false
        val stopRequests = mutableListOf<Boolean>()

        @Implementation fun getCurrentCastSession() = current

        @Implementation
        fun addSessionManagerListener(value: SessionManagerListener<CastSession>, type: Class<CastSession>) {
            check(!rejectRegistration)
            assertEquals(CastSession::class.java, type)
            assertNull(listener)
            listener = value
        }

        @Implementation
        fun removeSessionManagerListener(value: SessionManagerListener<CastSession>, type: Class<CastSession>) {
            assertEquals(CastSession::class.java, type)
            assertSame(listener, value)
            listener = null
        }

        @Implementation fun endCurrentSession(stop: Boolean) { stopRequests += stop }
    }

    @Implements(value = Session::class, isInAndroidSdk = false)
    open class SessionState {
        var connected = false
        @Implementation fun isConnected() = connected
    }

    @Implements(value = CastSession::class, isInAndroidSdk = false)
    class Receiver : SessionState() {
        private val device = Shadow.newInstanceOf(CastDevice::class.java)
        private val namespace = "urn:x-cast:me.yummydroid.control"
        var callback: Cast.MessageReceivedCallback? = null
        var channelFailure: Exception? = null
        var rejectSend = false
        val outgoing = mutableListOf<String>()

        fun receive(message: String, channel: String = namespace) {
            assertNotNull(callback).onMessageReceived(device, channel, message)
        }

        @Implementation fun getCastDevice(): CastDevice = device

        @Implementation
        fun setMessageReceivedCallbacks(channel: String, handler: Cast.MessageReceivedCallback) {
            assertEquals(namespace, channel)
            channelFailure?.let { throw it }
            callback = handler
        }

        @Implementation
        fun removeMessageReceivedCallbacks(channel: String) {
            assertEquals(namespace, channel)
            channelFailure?.let { throw it }
            callback = null
        }

        @Implementation
        fun sendMessage(channel: String, message: String): PendingResult<Status>? {
            assertEquals(namespace, channel)
            check(!rejectSend)
            outgoing += message
            return null
        }
    }

    @Implements(value = CastDevice::class, isInAndroidSdk = false)
    class Device {
        @Implementation fun getFriendlyName() = "Living room"
    }
}
