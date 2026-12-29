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
    require(output.canonicalFile != video.canonicalFile && output.canonicalFile != audio?.canonicalFile)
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
            val info = MediaCodec.BufferInfo()
            var buffer = ByteBuffer.allocateDirect(if (Build.VERSION.SDK_INT >= 28) 512 * 1024 else MAX_SAMPLE_BYTES)
            val context = currentCoroutineContext()
            val origin = minOf(picture.sampleTime, sound.sampleTime)
            var lastVideo = -1L
            var lastAudio = -1L
            var hasVideo = true
            var hasAudio = true
            val unsupportedFlags = if (Build.VERSION.SDK_INT >= 26) {
                MediaExtractor.SAMPLE_FLAG_ENCRYPTED or MediaExtractor.SAMPLE_FLAG_PARTIAL_FRAME
            } else MediaExtractor.SAMPLE_FLAG_ENCRYPTED
            while (hasVideo || hasAudio) {
                context.ensureActive()
                check(!isCancelled()) { "Download cancelled" }
                val isVideo = !hasAudio || (hasVideo && picture.sampleTime <= sound.sampleTime)
                val source = if (isVideo) picture else sound
                val time = source.sampleTime - origin
                val flags = source.sampleFlags
                validTrack(time >= 0 && flags and unsupportedFlags == 0)
                if (Build.VERSION.SDK_INT >= 28) {
                    val size = source.sampleSize
                    validTrack(size in 1L..MAX_SAMPLE_BYTES.toLong())
                    if (size > buffer.capacity()) buffer = ByteBuffer.allocateDirect(size.toInt())
                }
                buffer.clear()
                val size = source.readSampleData(buffer, 0)
                validTrack(size in 1..buffer.capacity())
                val sync = flags and MediaExtractor.SAMPLE_FLAG_SYNC != 0
                info.set(0, size, time, if (sync) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0)
                muxer.writeSampleData(if (isVideo) videoTrack else audioTrack, buffer, info)
                if (isVideo) {
                    lastVideo = maxOf(time, lastVideo)
                    hasVideo = picture.advance()
                } else {
                    lastAudio = maxOf(time, lastAudio)
                    hasAudio = sound.advance()
                }
            }
            validTrack(lastVideo >= 0 && lastAudio >= 0 && kotlin.math.abs(lastVideo - lastAudio) <= DURATION_TOLERANCE_US)
            durationUs?.let { expected ->
                val tolerance = minOf(DURATION_TOLERANCE_US, expected / 10 + 100_000)
                validTrack(kotlin.math.abs(lastVideo - expected) <= tolerance)
                validTrack(kotlin.math.abs(lastAudio - expected) <= tolerance)
            }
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
