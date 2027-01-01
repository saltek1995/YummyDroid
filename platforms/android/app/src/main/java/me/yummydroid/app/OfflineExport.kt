package me.yummydroid.app

import android.content.ContentResolver
import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.net.Uri
import android.os.Build
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.system.Os
import android.system.OsConstants
import java.io.File
import java.io.FileDescriptor
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import me.yummydroid.app.data.OfflineAnimeStorage
import me.yummydroid.app.data.OfflineVideoFile
import me.yummydroid.app.data.completedExportSource

internal suspend fun exportOfflineVideo(
    context: Context,
    animeId: Long,
    download: OfflineVideoFile,
    destination: Uri,
    progress: (Int) -> Unit,
) = withContext(Dispatchers.IO) {
    val resolver = context.contentResolver
    if (destination.scheme != ContentResolver.SCHEME_CONTENT) throw ExportFailure(ExportProblem.Destination)
    var created = false
    try {
        writeOfflineDocument(context, animeId, download, destination, progress) {
            created = true
        }
    } catch (failure: Exception) {
        if (created && !runCatching { DocumentsContract.deleteDocument(resolver, destination) }.getOrDefault(false)) {
            throw ExportFailure(ExportProblem.Incomplete, failure)
        }
        when (failure) {
            is CancellationException, is ExportFailure -> throw failure
            else -> throw ExportFailure(ExportProblem.Destination, failure)
        }
    }
}

internal suspend fun writeOfflineDocument(
    context: Context,
    animeId: Long,
    download: OfflineVideoFile,
    destination: Uri,
    progress: (Int) -> Unit,
    onEmptyDocument: () -> Unit = {},
) {
    // Never truncate an existing document, even if a provider returns one for CREATE_DOCUMENT.
    val output = context.contentResolver.openFileDescriptor(destination, "rw")
        ?: throw ExportFailure(ExportProblem.Destination)
    ParcelFileDescriptor.AutoCloseOutputStream(output).use { stream ->
        if (output.statSize != 0L) throw ExportFailure(ExportProblem.Destination)
        onEmptyDocument()
        val source = download.completedExportSource(OfflineAnimeStorage.contentRoot(context), animeId)
            ?: throw ExportFailure(ExportProblem.Source)
        writeOfflineMp4(source, download.bytes, stream, context.cacheDir, progress)
    }
}

internal suspend fun writeOfflineMp4(
    source: File,
    expectedBytes: Long,
    output: FileOutputStream,
    cacheDir: File? = null,
    progress: (Int) -> Unit,
) {
    currentCoroutineContext().ensureActive()
    if (output.channel.size() != 0L) throw ExportFailure(ExportProblem.Destination)
    val input = try {
        FileInputStream(source)
    } catch (failure: IOException) {
        throw ExportFailure(ExportProblem.Source, failure)
    }
    input.use {
        if (input.channel.size() != expectedBytes || expectedBytes <= 0) throw ExportFailure(ExportProblem.Source)
        var previous = -1
        val report = { processed: Long ->
            val percent = (processed.toDouble() * 100 / expectedBytes).toInt().coerceIn(0, 99)
            if (percent > previous) {
                previous = percent
                progress(percent)
            }
        }
        report(0)
        val mp4 = input.channel.isOfflineMp4()
        val expected = withLocalExtractor(input.fd, probeVideo = mp4) { extractor, formats ->
            val signature = formats.trackSignature()
            val bytes = if (mp4) expectedBytes else extractor.exportTracks(formats, output, cacheDir, expectedBytes, report)
            ExportExpectation(signature, bytes)
        }
        if (mp4) {
            // A byte-for-byte export also preserves embedded subtitles, chapters and alternate tracks.
            input.channel.position(0)
            copyOfflineVideo(input, output, expectedBytes, report)
        }
        expected.verify(output)
        currentCoroutineContext().ensureActive()
        progress(100)
    }
}

private class ExportExpectation(val tracks: List<String>, val bytes: Long?) {
    suspend fun verify(output: FileOutputStream) {
        currentCoroutineContext().ensureActive()
        output.fd.sync()
        val written = output.channel.size()
        if (written == 0L || bytes != null && written != bytes) throw ExportFailure(ExportProblem.Destination)
        Os.lseek(output.fd, 0L, OsConstants.SEEK_SET)
        withLocalExtractor(output.fd) { _, formats ->
            if (formats.trackSignature() != tracks) throw ExportFailure(ExportProblem.Unsupported)
        }
    }
}

private suspend fun MediaExtractor.exportTracks(
    formats: List<MediaFormat>,
    output: FileOutputStream,
    cacheDir: File?,
    sourceBytes: Long,
    report: (Long) -> Unit,
): Long? {
    // Never silently discard a subtitle or voice that MP4 cannot represent.
    if (formats.any { it.mime() !in remuxCodecs } || formats.count { it.mime().startsWith("video/") } != 1) {
        throw ExportFailure(ExportProblem.Unsupported)
    }
    val format = MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4
    if (Build.VERSION.SDK_INT >= 26) {
        remuxMp4(formats, MediaMuxer(output.fd, format), report)
        return null
    }
    return remuxViaCache(cacheDir, sourceBytes, output, report) { file, onMuxed ->
        remuxMp4(formats, MediaMuxer(file.absolutePath, format), onMuxed)
    }
}

/** Android 7 only accepts a path for MediaMuxer. Copy to SAF once the muxer has finalized the file. */
internal suspend fun remuxViaCache(
    cacheDir: File?,
    sourceBytes: Long,
    output: OutputStream,
    report: (Long) -> Unit,
    remux: suspend (File, (Long) -> Unit) -> Unit,
): Long {
    val temporary = File.createTempFile("offline-export-", ".mp4", cacheDir)
    try {
        val halfway = sourceBytes / 2
        remux(temporary) { report(it.coerceAtMost(sourceBytes) / 2) }
        currentCoroutineContext().ensureActive()
        val size = temporary.length()
        if (size <= 0L) throw ExportFailure(ExportProblem.Unsupported)
        temporary.inputStream().use { input ->
            copyOfflineVideo(input, output, size) { copied ->
                report(halfway + (copied.toDouble() / size * (sourceBytes - halfway)).toLong())
            }
        }
        return size
    } finally {
        temporary.delete()
    }
}

internal suspend fun copyOfflineVideo(
    input: InputStream,
    output: OutputStream,
    expectedBytes: Long,
    report: (Long) -> Unit,
) {
    val buffer = ByteArray(256 * 1024)
    var written = 0L
    val context = currentCoroutineContext()
    while (true) {
        context.ensureActive()
        val count = input.read(buffer)
        if (count < 0) break
        if (count == 0 || count > expectedBytes - written) throw ExportFailure(ExportProblem.Source)
        output.write(buffer, 0, count)
        written += count
        report(written)
    }
    if (written != expectedBytes) throw ExportFailure(ExportProblem.Source)
    output.flush()
}

/** An extractor may expose a cached first frame even if the final media box is truncated. */
internal suspend fun FileChannel.isOfflineMp4(): Boolean {
    val boxes = Mp4BoxReader(this)
    if (!boxes.hasMp4Brand()) return false
    boxes.verifyMovieAndMedia()
    return true
}

private class Mp4BoxReader(private val channel: FileChannel) {
    private val header = ByteBuffer.allocate(16)
    private val length = channel.size()

    private fun readHeader(offset: Long, length: Int): ByteBuffer {
        header.clear()
        header.limit(length)
        while (header.hasRemaining()) {
            if (channel.read(header, offset + header.position()) <= 0) throw ExportFailure(ExportProblem.Source)
        }
        header.flip()
        return header
    }

    fun hasMp4Brand(): Boolean {
        if (length < 16 || readHeader(0, 12).getInt(4) != 0x66747970) return false // ftyp
        val brand = String(header.array(), 8, 4, Charsets.US_ASCII)
        return brand.startsWith("iso") || brand in setOf("mp41", "mp42", "M4V ", "avc1", "dash", "cmfc", "cmfs")
    }

    private fun boxSize(offset: Long, shortSize: Long, headerSize: Int): Long {
        val bytes = when (shortSize) {
            0L -> length - offset
            1L -> readHeader(offset + 8, 8).long
            else -> shortSize
        }
        if (bytes < headerSize || bytes > length - offset) throw ExportFailure(ExportProblem.Source)
        return bytes
    }

    suspend fun verifyMovieAndMedia() {
        var offset = 0L
        var movie = false
        var media = false
        val context = currentCoroutineContext()
        while (offset < length) {
            context.ensureActive()
            val shortSize = readHeader(offset, 8).int.toLong() and 0xffffffffL
            val type = header.int
            val headerSize = if (shortSize == 1L) 16 else 8
            val bytes = boxSize(offset, shortSize, headerSize)
            if (bytes > headerSize) when (type) {
                0x6d6f6f76 -> movie = true // moov
                0x6d646174 -> media = true // mdat
            }
            offset += bytes
        }
        if (!movie || !media) throw ExportFailure(ExportProblem.Source)
    }
}

private suspend fun <T> withLocalExtractor(
    descriptor: FileDescriptor,
    probeVideo: Boolean = true,
    action: suspend (MediaExtractor, List<MediaFormat>) -> T,
): T {
    val extractor = MediaExtractor()
    try {
        val formats = try {
            extractor.setDataSource(descriptor)
            val tracks = List(extractor.trackCount) { extractor.getTrackFormat(it) }
            val video = tracks.indexOfFirst { it.mime().startsWith("video/") }
            if (video < 0 || extractor.drmInitData != null) throw ExportFailure(ExportProblem.Unsupported)
            if (probeVideo) {
                extractor.selectTrack(video)
                if (extractor.sampleTrackIndex != video || extractor.sampleTime < 0 ||
                    extractor.sampleFlags and MediaExtractor.SAMPLE_FLAG_ENCRYPTED != 0
                ) throw ExportFailure(ExportProblem.Unsupported)
            }
            tracks
        } catch (failure: Exception) {
            throw ExportFailure(ExportProblem.Unsupported, failure)
        }
        return action(extractor, formats)
    } finally {
        extractor.release()
    }
}

private fun MediaFormat.mime(): String = getString(MediaFormat.KEY_MIME).orEmpty()
private fun MediaFormat.integer(key: String): Int = if (containsKey(key)) getInteger(key) else 0

private fun List<MediaFormat>.trackSignature(): List<String> = map { format ->
    val dimensions = if (format.mime().startsWith("video/")) {
        listOf(MediaFormat.KEY_WIDTH, MediaFormat.KEY_HEIGHT, MediaFormat.KEY_ROTATION)
    } else listOf(MediaFormat.KEY_SAMPLE_RATE, MediaFormat.KEY_CHANNEL_COUNT)
    format.mime() + dimensions.joinToString { format.integer(it).toString() }
}.sorted()

private const val MAX_SAMPLE_BYTES = 32 * 1024 * 1024
private val remuxCodecs = setOf("video/avc", "video/hevc", "video/mp4v-es", "audio/mp4a-latm")

private class SampleBuffer {
    private val initialSize = if (Build.VERSION.SDK_INT >= 28) 1024 * 1024 else 8 * 1024 * 1024
    var data: ByteBuffer = ByteBuffer.allocateDirect(initialSize)
        private set

    fun read(extractor: MediaExtractor): Int {
        if (Build.VERSION.SDK_INT >= 28) {
            val size = extractor.sampleSize
            if (size !in 1..MAX_SAMPLE_BYTES.toLong()) throw ExportFailure(ExportProblem.Unsupported)
            if (size > data.capacity()) data = ByteBuffer.allocateDirect(size.toInt())
        }
        data.clear()
        val size = extractor.readSampleData(data, 0)
        if (size <= 0 || size > data.capacity()) throw ExportFailure(ExportProblem.Unsupported)
        return size
    }
}

private fun validateSampleTime(time: Long, last: Long, video: Boolean) {
    if (time < 0) throw ExportFailure(ExportProblem.Unsupported)
    if (time >= last) return
    // Video frames may arrive out of presentation order. Audio must remain monotonic.
    if (!video || last - time > 2_000_000L) throw ExportFailure(ExportProblem.Unsupported)
}

private suspend fun MediaExtractor.remuxMp4(
    formats: List<MediaFormat>,
    muxer: MediaMuxer,
    report: (Long) -> Unit,
) {
    try {
        val videoIndex = formats.indexOfFirst { it.mime().startsWith("video/") }
        val video = formats[videoIndex]
        val tracks = formats.mapIndexed { index, format ->
            // Select every track before fetching a sample so preroll audio is not skipped.
            selectTrack(index)
            muxer.addTrack(format)
        }
        muxer.setOrientationHint(video.integer(MediaFormat.KEY_ROTATION))
        muxer.start()
        writeSamples(muxer, tracks, videoIndex, report)
        muxer.stop()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (failure: RuntimeException) {
        throw ExportFailure(ExportProblem.Unsupported, failure)
    } finally {
        muxer.release()
    }
}

private suspend fun MediaExtractor.writeSamples(
    muxer: MediaMuxer,
    tracks: List<Int>,
    videoIndex: Int,
    report: (Long) -> Unit,
) {
    val info = MediaCodec.BufferInfo()
    val buffer = SampleBuffer()
    val context = currentCoroutineContext()
    val origin = sampleTime
    val last = LongArray(tracks.size) { -1 }
    val unsupportedFlags = if (Build.VERSION.SDK_INT >= 26) {
        MediaExtractor.SAMPLE_FLAG_ENCRYPTED or MediaExtractor.SAMPLE_FLAG_PARTIAL_FRAME
    } else MediaExtractor.SAMPLE_FLAG_ENCRYPTED
    var bytes = 0L
    while (sampleTrackIndex >= 0) {
        context.ensureActive()
        val index = sampleTrackIndex
        val time = sampleTime - origin
        val flags = sampleFlags
        if (flags and unsupportedFlags != 0) throw ExportFailure(ExportProblem.Unsupported)
        validateSampleTime(time, last[index], index == videoIndex)
        val size = buffer.read(this)
        val keyFrame = sampleFrameFlag(flags, index == videoIndex, last[index])
        info.set(0, size, time, keyFrame)
        muxer.writeSampleData(tracks[index], buffer.data, info)
        last[index] = maxOf(last[index], time)
        bytes += size
        report(bytes)
        if (!advance()) break
    }
    if (last.any { it < 0 }) throw ExportFailure(ExportProblem.Unsupported)
}

private fun sampleFrameFlag(flags: Int, video: Boolean, last: Long): Int {
    val sync = flags and MediaExtractor.SAMPLE_FLAG_SYNC != 0
    if (video && last < 0 && !sync) throw ExportFailure(ExportProblem.Unsupported)
    return if (sync) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0
}
