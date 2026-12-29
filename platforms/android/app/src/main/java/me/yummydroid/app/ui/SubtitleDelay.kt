package me.yummydroid.app.ui

import android.content.Context
import android.os.Looper
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.Timeline
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.ForwardingRenderer
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.RendererConfiguration
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.SampleStream
import androidx.media3.exoplayer.text.TextOutput
import androidx.media3.exoplayer.text.TextRenderer

/** Positive delays make a cue appear later. Use media time, so pauses and speed changes stay in sync. */
internal fun subtitlePositionUs(positionUs: Long, delayMs: Int): Long =
    positionUs - delayMs.coerceIn(subtitleDelayRangeMs) * 1_000L

@OptIn(UnstableApi::class)
internal open class SubtitleDelayRenderersFactory(context: Context) : DefaultRenderersFactory(context) {
    override fun buildTextRenderers(
        context: Context,
        output: TextOutput,
        outputLooper: Looper,
        extensionRendererMode: Int,
        out: ArrayList<Renderer>,
    ) {
        val start = out.size
        super.buildTextRenderers(context, output, outputLooper, extensionRendererMode, out)
        for (index in start until out.size) {
            val text = out[index] as? TextRenderer ?: continue
            out[index] = DelayedTextRenderer(text)
        }
    }
}

@OptIn(UnstableApi::class)
internal fun ExoPlayer.subtitleRenderers(): List<DelayedTextRenderer> =
    (0 until rendererCount).mapNotNull { getRenderer(it) as? DelayedTextRenderer }

@OptIn(UnstableApi::class)
internal class DelayedTextRenderer(private val text: TextRenderer) : ForwardingRenderer(text) {
    @Volatile var delayMs: Int = 0
    private var currentTimeline = Timeline.EMPTY
    private var periodUid: Any? = null
    private var offsetUs = 0L
    private var endUs = C.TIME_UNSET

    override fun enable(
        configuration: RendererConfiguration,
        formats: Array<out Format>,
        stream: SampleStream,
        positionUs: Long,
        joining: Boolean,
        mayRenderStartOfStream: Boolean,
        startPositionUs: Long,
        offsetUs: Long,
        mediaPeriodId: MediaSource.MediaPeriodId,
    ) {
        super.enable(configuration, formats, stream, positionUs, joining, mayRenderStartOfStream,
            startPositionUs, offsetUs, mediaPeriodId)
        updatePeriod(mediaPeriodId, offsetUs)
    }

    override fun replaceStream(
        formats: Array<out Format>,
        stream: SampleStream,
        startPositionUs: Long,
        offsetUs: Long,
        mediaPeriodId: MediaSource.MediaPeriodId,
    ) {
        super.replaceStream(formats, stream, startPositionUs, offsetUs, mediaPeriodId)
        updatePeriod(mediaPeriodId, offsetUs)
    }

    private fun updatePeriod(id: MediaSource.MediaPeriodId, offset: Long) {
        periodUid = id.periodUid
        offsetUs = offset
        updateEnd()
    }

    override fun setTimeline(timeline: Timeline) {
        super.setTimeline(timeline)
        currentTimeline = timeline
        updateEnd()
    }

    private fun updateEnd() {
        val index = periodUid?.let(currentTimeline::getIndexOfPeriod) ?: C.INDEX_UNSET
        val duration = if (index == C.INDEX_UNSET) C.TIME_UNSET else currentTimeline.getPeriod(index, Timeline.Period()).durationUs
        endUs = if (duration == C.TIME_UNSET) C.TIME_UNSET else offsetUs + duration
    }

    override fun render(positionUs: Long, elapsedRealtimeUs: Long) {
        // Media3 only forwards the final end position to unwrapped TextRenderers. Never let a
        // delayed final caption hold the episode open after the audio and video have finished.
        if (isCurrentStreamFinal && endUs != C.TIME_UNSET && positionUs >= endUs) {
            text.setFinalStreamEndPositionUs(endUs)
            super.render(positionUs, elapsedRealtimeUs)
        } else {
            super.render(subtitlePositionUs(positionUs, delayMs), elapsedRealtimeUs)
        }
    }
}
