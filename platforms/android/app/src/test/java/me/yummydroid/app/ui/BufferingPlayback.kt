package me.yummydroid.app.ui

import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.Clock
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.exoplayer.source.LoadEventInfo
import androidx.media3.exoplayer.source.MediaLoadData
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.test.utils.FakeClock
import androidx.media3.test.utils.FakeRenderer
import androidx.media3.test.utils.TestExoPlayerBuilder
import androidx.media3.test.utils.robolectric.TestPlayerRunHelper
import java.io.Closeable
import java.io.IOException
import kotlin.test.assertEquals
import me.yummydroid.app.data.ResolvedVideoStream
import org.robolectric.RuntimeEnvironment

internal fun boundedLoadControl() = DefaultLoadControl.Builder()
    .setBufferDurationsMs(1_000, 4_000, 250, 500)
    .setPrioritizeTimeOverSizeThresholds(true).build()

internal fun withProviderPlayback(
    stream: ResolvedVideoStream,
    hls: Boolean,
    clock: FakeClock,
    loadControl: DefaultLoadControl,
    block: BufferingPlayback.() -> Unit,
) {
    fixtureClientBuilder().build().useFixtureClient { client ->
        val dataSources = StreamHttpDataSourceFactory(client, stream)
        try {
            dataSources.update(stream)
            val policy = PlaybackLoadErrorHandlingPolicy(stream.provider)
            val factory: MediaSource.Factory = if (hls) {
                HlsMediaSource.Factory(dataSources).setLoadErrorHandlingPolicy(policy)
            } else {
                ProgressiveMediaSource.Factory(dataSources)
                    .setContinueLoadingCheckIntervalBytes(4_096).setLoadErrorHandlingPolicy(policy)
            }
            BufferingPlayback(clock, factory, loadControl).use(block)
        } finally {
            dataSources.close()
        }
    }
}

/** Real Media3 queues with an audio renderer and optional video renderer. */
internal class BufferingPlayback(
    clock: Clock,
    factory: MediaSource.Factory,
    loadControl: DefaultLoadControl,
    video: FakeRenderer? = null,
) : Closeable {
    val audio = FakeRenderer(C.TRACK_TYPE_AUDIO)
    val player = TestExoPlayerBuilder(RuntimeEnvironment.getApplication())
        .setClock(clock)
        .apply { if (video == null) setRenderers(audio) else setRenderers(video, audio) }
        .setMediaSourceFactory(factory)
        .setLoadControl(loadControl)
        .build()

    var transitions = 0
        private set
    var discontinuities = 0
        private set
    var loadingStarts = 0
        private set
    var loadErrors = 0
        private set
    var rebufferCount = 0
        private set
    private var playing = false
    var onLoading: (Boolean) -> Unit = {}
    var onFailure: (AnalyticsListener.EventTime, IOException, Boolean) -> Unit = { _, _, _ -> }

    init {
        player.addListener(object : Player.Listener {
            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) { transitions++ }

            override fun onPositionDiscontinuity(
                oldPosition: Player.PositionInfo, newPosition: Player.PositionInfo, reason: Int,
            ) { discontinuities++ }

            override fun onIsLoadingChanged(isLoading: Boolean) {
                if (isLoading) loadingStarts++
                onLoading(isLoading)
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                if (playing && playbackState == Player.STATE_BUFFERING) rebufferCount++
            }
        })
        player.addAnalyticsListener(object : AnalyticsListener {
            override fun onLoadError(
                eventTime: AnalyticsListener.EventTime, loadEventInfo: LoadEventInfo,
                mediaLoadData: MediaLoadData, error: IOException, wasCanceled: Boolean,
            ) {
                loadErrors++
                onFailure(eventTime, error, wasCanceled)
            }
        })
    }

    fun prepare(uri: String) {
        player.setMediaItem(MediaItem.fromUri(uri))
        player.prepare()
    }

    // Only the player clock advances. The socket never has to idle for 30 seconds.
    fun advanceWhilePaused(clock: FakeClock) {
        clock.advanceTime(30_000L)
        TestPlayerRunHelper.advance(player).untilPendingCommandsAreFullyHandled()
        assertEquals(0L, player.currentPosition)
    }

    fun play() {
        playing = true
        player.play()
    }

    override fun close() = player.release()
}
