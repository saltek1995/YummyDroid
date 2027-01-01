package me.yummydroid.app.data

import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.os.Build
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.nio.ByteBuffer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

private const val MAX_SAMPLE_BYTES = 16 * 1024 * 1024
private const val DURATION_TOLERANCE_US = 2_000_000L

private fun validTrack(condition: Boolean) {
    if (!condition) throw IOException("Unsupported, incomplete or protected DASH track")
}

private fun MediaExtractor.selectClearTrack(file: File, kind: String): MediaFormat {
    FileInputStream(file).use { setDataSource(it.fd) }
    validTrack(drmInitData == null)
    val index = (0 until trackCount).singleOrNull {
        getTrackFormat(it).getString(MediaFormat.KEY_MIME).orEmpty().startsWith("$kind/")
    } ?: throw IOException("DASH requires one clear $kind track")
    val format = getTrackFormat(index)
    validTrack(format.getString(MediaFormat.KEY_MIME) in setOf("video/avc", "video/hevc", "audio/mp4a-latm"))
    selectTrack(index)
    validTrack(sampleTrackIndex == index && sampleTime >= 0L)
    return format
}

/** Read local file descriptors only. No codec, licensing or decryption session is created. */
suspend fun remuxDash(
    video: File,
    audio: File?,
    output: File,
    height: Int,
    durationUs: Long?,
    isCancelled: () -> Boolean,
) {
    val destination = output.canonicalFile
    require(destination != video.canonicalFile)
    require(destination != audio?.canonicalFile)
    val picture = MediaExtractor()
    val sound = MediaExtractor()
    try {
        val videoFormat = picture.selectClearTrack(video, "video")
        val audioFormat = sound.selectClearTrack(audio ?: video, "audio")
        validTrack(videoFormat.getInteger(MediaFormat.KEY_HEIGHT) == height)
        validTrack(picture.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC != 0)
        val muxer = MediaMuxer(output.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        try {
            val videoTrack = muxer.addTrack(videoFormat)
            val audioTrack = muxer.addTrack(audioFormat)
            muxer.start()
            muxer.interleaveSamples(picture, sound, videoTrack, audioTrack, durationUs, isCancelled)
            muxer.stop()
        } finally {
            muxer.release()
        }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (failure: RuntimeException) {
        if (isCancelled()) throw IllegalStateException("Download cancelled", failure)
        throw IOException("Unable to combine DASH tracks", failure)
    } finally {
        sound.release()
        picture.release()
    }
}

private suspend fun MediaMuxer.interleaveSamples(
    picture: MediaExtractor,
    sound: MediaExtractor,
    videoTrack: Int,
    audioTrack: Int,
    durationUs: Long?,
    isCancelled: () -> Boolean,
) {
    val samples = DashSampleBuffer()
    val context = currentCoroutineContext()
    val origin = minOf(picture.sampleTime, sound.sampleTime)
    val video = DashRemuxTrack(picture, videoTrack)
    val audio = DashRemuxTrack(sound, audioTrack)
    while (video.pending || audio.pending) {
        context.ensureActive()
        check(!isCancelled()) { "Download cancelled" }
        val next = if (video.precedes(audio)) video else audio
        next.writeNext(this, samples, origin)
    }
    validateDashDurations(video.lastTime, audio.lastTime, durationUs)
}

private class DashRemuxTrack(private val source: MediaExtractor, private val index: Int) {
    var pending = true
        private set
    var lastTime = -1L
        private set

    fun precedes(other: DashRemuxTrack): Boolean =
        !other.pending || (pending && source.sampleTime <= other.source.sampleTime)

    fun writeNext(muxer: MediaMuxer, samples: DashSampleBuffer, origin: Long) {
        val time = source.sampleTime - origin
        samples.writeTo(muxer, source, index, time)
        lastTime = maxOf(time, lastTime)
        pending = source.advance()
    }
}

private class DashSampleBuffer {
    private val info = MediaCodec.BufferInfo()
    private var buffer = ByteBuffer.allocateDirect(if (Build.VERSION.SDK_INT >= 28) 512 * 1024 else MAX_SAMPLE_BYTES)
    private val unsupportedFlags = if (Build.VERSION.SDK_INT >= 26) {
        MediaExtractor.SAMPLE_FLAG_ENCRYPTED or MediaExtractor.SAMPLE_FLAG_PARTIAL_FRAME
    } else MediaExtractor.SAMPLE_FLAG_ENCRYPTED

    private fun prepareBuffer(source: MediaExtractor) {
        if (Build.VERSION.SDK_INT >= 28) {
            val size = source.sampleSize
            validTrack(size in 1L..MAX_SAMPLE_BYTES.toLong())
            if (size > buffer.capacity()) buffer = ByteBuffer.allocateDirect(size.toInt())
        }
        buffer.clear()
    }

    fun writeTo(muxer: MediaMuxer, source: MediaExtractor, track: Int, time: Long) {
        val flags = source.sampleFlags
        validTrack(time >= 0 && flags and unsupportedFlags == 0)
        prepareBuffer(source)
        val size = source.readSampleData(buffer, 0)
        validTrack(size in 1..buffer.capacity())
        val sync = flags and MediaExtractor.SAMPLE_FLAG_SYNC != 0
        info.set(0, size, time, if (sync) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0)
        muxer.writeSampleData(track, buffer, info)
    }
}

private fun validateDashDurations(lastVideo: Long, lastAudio: Long, durationUs: Long?) {
    validTrack(lastVideo >= 0 && lastAudio >= 0 && kotlin.math.abs(lastVideo - lastAudio) <= DURATION_TOLERANCE_US)
    durationUs?.let { expected ->
        val tolerance = minOf(DURATION_TOLERANCE_US, expected / 10 + 100_000)
        validTrack(kotlin.math.abs(lastVideo - expected) <= tolerance)
        validTrack(kotlin.math.abs(lastAudio - expected) <= tolerance)
    }
}
