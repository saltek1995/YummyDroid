package me.yummydroid.app.ui

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.AudioOutput
import androidx.media3.exoplayer.audio.AudioOutputProvider
import androidx.media3.exoplayer.audio.ForwardingAudioOutput
import androidx.media3.exoplayer.audio.ForwardingAudioOutputProvider
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs

/** Checks only the synthetic fixtures. Inspect consumed PCM, without changing the buffer or the device volume. */
@OptIn(UnstableApi::class)
internal class PlaybackToneProbe {
    private enum class FormatChange { None, Requested, Sent, Rechecked }

    @Volatile private var formatChange = FormatChange.None
    private var samples = 0
    private var crossings = 0
    private var high = false
    private var rate = 0

    @Synchronized
    fun reset() {
        samples = 0
        crossings = 0
        high = false
    }

    @Synchronized
    fun heard(hz: Int): Boolean =
        rate > 0 && samples >= rate / 8 && abs(crossings * rate.toDouble() / samples - hz) < hz * 0.06

    fun requestFormatChange() {
        formatChange = FormatChange.Requested
    }

    val formatRechecked get() = formatChange == FormatChange.Rechecked

    fun decorate(provider: AudioOutputProvider): AudioOutputProvider =
        object : ForwardingAudioOutputProvider(provider) {
            private val listeners = mutableSetOf<AudioOutputProvider.Listener>()

            override fun addListener(listener: AudioOutputProvider.Listener) {
                super.addListener(listener)
                listeners.add(listener)
            }

            override fun removeListener(listener: AudioOutputProvider.Listener) {
                listeners.remove(listener)
                super.removeListener(listener)
            }

            override fun getFormatSupport(config: AudioOutputProvider.FormatConfig): AudioOutputProvider.FormatSupport {
                val support = super.getFormatSupport(config)
                if (formatChange == FormatChange.Sent && config.format.sampleMimeType == MimeTypes.AUDIO_AAC) {
                    formatChange = FormatChange.Rechecked
                }
                return support
            }

            override fun getAudioOutput(config: AudioOutputProvider.OutputConfig): AudioOutput {
                val output = super.getAudioOutput(config)
                check(config.encoding == C.ENCODING_PCM_16BIT)
                val stride = Integer.bitCount(config.channelMask) * Short.SIZE_BYTES
                return object : ForwardingAudioOutput(output) {
                    private var gain = 1f
                    private var playing = false

                    override fun setVolume(volume: Float) {
                        super.setVolume(volume)
                        gain = volume
                    }

                    override fun play() {
                        super.play()
                        playing = true
                    }

                    override fun pause() {
                        super.pause()
                        playing = false
                    }

                    override fun write(buffer: ByteBuffer, frames: Int, presentationTimeUs: Long): Boolean {
                        val start = buffer.position()
                        val complete = super.write(buffer, frames, presentationTimeUs)
                        if (playing && gain > 0f && buffer.position() > start) {
                            observe(buffer, start, config.sampleRate, stride)
                            // Deliver the route change on Media3's playback thread, after the new dub is audible.
                            if (formatChange == FormatChange.Requested && listeners.isNotEmpty()) {
                                formatChange = FormatChange.Sent
                                listeners.forEach { it.onFormatSupportChanged() }
                            }
                        }
                        return complete
                    }
                }
            }
        }

    @Synchronized
    private fun observe(buffer: ByteBuffer, start: Int, sampleRate: Int, stride: Int) {
        if (rate != sampleRate) {
            reset()
            rate = sampleRate
        }
        val pcm = buffer.duplicate().order(ByteOrder.nativeOrder())
        // Count rising edges on the first channel. Hysteresis excludes AAC noise around silence.
        for (index in start..buffer.position() - stride step stride) {
            val value = pcm.getShort(index).toInt()
            if (value < -256) high = false
            if (value > 256 && !high) {
                high = true
                crossings++
            }
            samples++
        }
    }
}
