package me.yummydroid.app.ui

import android.app.Application
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.TrackGroup
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.TrackGroupArray
import androidx.media3.exoplayer.upstream.DefaultBandwidthMeter
import androidx.media3.test.utils.FakeRenderer
import androidx.media3.test.utils.FakeTimeline
import kotlin.test.Test
import kotlin.test.assertEquals
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [28], manifest = Config.NONE)
@androidx.annotation.OptIn(UnstableApi::class)
class PlaybackTrackSelectorTest {
    @Test
    fun firstMediaSelectionIsFixedAtTheBestSupportedHeightEvenWithALowBandwidthEstimate() {
        val context = RuntimeEnvironment.getApplication()
        val selector = PlaybackTrackSelector(context)
        val timeline = FakeTimeline(1)
        val renderer = FakeRenderer(C.TRACK_TYPE_VIDEO)
        val formats = listOf(360, 720, 1080, 2160).map { height ->
            Format.Builder().setSampleMimeType("video/avc").setWidth(height * 16 / 9)
                .setHeight(height).setAverageBitrate(height * 5_000).build()
        }
        val tracks = TrackGroupArray(TrackGroup(*formats.toTypedArray()))
        selector.init(selector::onParametersActivated, DefaultBandwidthMeter.Builder(context).setInitialBitrateEstimate(100_000L).build())
        try {
            for ((screen, expected) in listOf(1080 to 1080, 960 to 720, 320 to 360, 2160 to 2160)) {
                selector.parameters = selector.buildUponParameters().setMaxVideoSize(Int.MAX_VALUE, screen).build()
                val selection = checkNotNull(selector.selectTracks(
                    arrayOf(renderer.capabilities), tracks, MediaSource.MediaPeriodId(timeline.getUidOfPeriod(0)), timeline,
                ).selections.single())
                assertEquals(1, selection.length())
                assertEquals(expected, selection.selectedFormat.height)
            }
        } finally {
            selector.release()
        }
    }
}
