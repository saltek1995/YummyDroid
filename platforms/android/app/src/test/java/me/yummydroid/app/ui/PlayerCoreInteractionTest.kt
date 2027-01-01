package me.yummydroid.app.ui

import android.app.Application
import androidx.annotation.OptIn
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.ByteArrayDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.test.utils.FakeClock
import androidx.media3.test.utils.robolectric.TestPlayerRunHelper
import java.io.IOException
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import me.yummydroid.app.data.PlaybackRuntimeSession
import me.yummydroid.app.data.PlaybackRuntimeState
import me.yummydroid.app.data.PlaybackSessionDescriptor
import me.yummydroid.app.data.ResolvedVideoStream
import okhttp3.OkHttpClient
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [28], manifest = Config.NONE)
@LooperMode(LooperMode.Mode.PAUSED)
@OptIn(UnstableApi::class)
class PlayerCoreInteractionTest {
    private val sessions = mutableListOf<RecordingSession>()
    private val stream = ResolvedVideoStream(
        "memory://episode/original.m4a", "audio/mp4", emptyMap(),
        selectedVideoHeight = 720, providerAudioId = "dub",
        sessionDescriptor = object : PlaybackSessionDescriptor {
            override fun open(client: OkHttpClient) = RecordingSession().also(sessions::add)
        },
    )

    @Test fun pausedResumeDoesNotCountAsASeekAndUserSeekClearsOnReadiness() = withPausedEpisode { session ->
        assertEquals(1_500L, session.states.first().positionMs)
        assertFalse(session.states.first().playWhenReady)
        assertTrue(session.seeks.isEmpty())
        player.seekTo(11_500)
        TestPlayerRunHelper.advance(player).untilState(Player.STATE_READY)
        // Media3 dispatches the batched onEvents that clears seeking after announcing READY.
        TestPlayerRunHelper.advance(player).untilPendingCommandsAreFullyHandled()

        assertEquals(listOf(11_500L), session.seeks)
        assertTrue(session.states.any { it.isSeeking && it.positionMs == 11_500L })
        val paused = session.states.last()
        assertFalse(paused.isSeeking)
        assertFalse(paused.playWhenReady)
        assertFalse(paused.isPlaying)
        assertTrue(paused.durationMs > paused.positionMs)
        TestPlayerRunHelper.play(player).untilState(Player.STATE_ENDED)
        assertTrue(session.states.any { it.playWhenReady && it.isPlaying })
        assertFalse(session.states.last().playWhenReady)
        assertEquals(1, session.completions)
    }

    @Test fun failedSourceSwitchKeepsOriginalEpisodeAndItsSubtitleSession() = withPausedEpisode { original ->
        val unavailable = stream.copy(
            url = "memory://episode/replacement.m4a", selectedVideoHeight = 1080, providerAudioId = "other",
            sessionDescriptor = object : PlaybackSessionDescriptor {
                override fun open(client: OkHttpClient): PlaybackRuntimeSession = throw IOException("Unavailable")
            },
        )
        assertFailsWith<IOException> {
            load(player, unavailable, MediaMetadata.EMPTY, "replacement", 0, true)
        }
        player.setPlaybackSpeed(1.5f)
        updateProviderState()
        val state = original.states.last()
        assertEquals(stream.url, state.manifestUrl)
        assertEquals("dub", state.providerAudioId)
        assertEquals(720, state.qualityHeight)
        assertEquals(1.5f, state.speed)
        assertFalse(state.playWhenReady)
        assertEquals("original", player.currentMediaItem?.mediaId)
        assertSame(original, subtitleSession(stream))
        assertNull(subtitleSession(unavailable))
        assertEquals(0, original.closes)
    }

    @Test fun localHandoffReopensOnceAtThePausedPositionWithSelectedSpeedAndAudio() = withPausedEpisode { old ->
        closeProviderSession()
        assertEquals(1, old.closes)
        assertNull(providerSessionDiagnostics())
        val retiredUpdates = old.states.size
        player.seekTo(6_000)
        player.setPlaybackSpeed(1.25f)
        TestPlayerRunHelper.advance(player).untilState(Player.STATE_READY)
        prepareLocalProviderSession(player)
        prepareLocalProviderSession(player)

        assertEquals(2, sessions.size)
        assertEquals(retiredUpdates, old.states.size)
        val restored = sessions.last()
        assertSame(restored, subtitleSession(stream))
        assertEquals("active", providerSessionDiagnostics())
        val state = restored.states.single()
        assertEquals(6_000L, state.positionMs)
        assertFalse(state.playWhenReady)
        assertEquals(1.25f, state.speed)
        assertEquals("720", state.providerResolution)
        assertEquals("dub", state.providerAudioId)
        assertEquals(stream.url, state.manifestUrl)
    }

    private fun withPausedEpisode(block: ReusableVideoPlayer.(RecordingSession) -> Unit) {
        val audio = mediaFixture("cvh-20s-aac.m4a")
        val media = SubtitleMediaSourceFactory(DataSource.Factory { ByteArrayDataSource(audio) })
        BufferingPlayback(FakeClock(true), media, boundedLoadControl()).use { playback ->
            fixtureClientBuilder().build().useFixtureClient { client ->
                val requests = StreamHttpDataSourceFactory(client, stream)
                val core = ReusableVideoPlayer(playback.player, requests, media, PlaybackNetworkProgress())
                try {
                    core.load(core.player, stream, MediaMetadata.EMPTY, "original", 1_500, false)
                    TestPlayerRunHelper.advance(core.player).untilState(Player.STATE_READY)
                    core.block(sessions.single())
                } finally {
                    core.closeProviderSession()
                }
            }
        }
    }

    private class RecordingSession : PlaybackRuntimeSession {
        val states = mutableListOf<PlaybackRuntimeState>()
        val seeks = mutableListOf<Long>()
        var completions = 0
        var closes = 0

        override fun diagnostics() = "active"
        override fun requestHeaders(url: String): Map<String, String> = error("Unexpected network request")
        override fun update(state: PlaybackRuntimeState) { states += state }
        override fun seek(positionMs: Long) { seeks += positionMs }
        override fun ended() { completions++ }
        override fun close() { closes++ }
    }
}
