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
        var expectedOutputBytes: Long? = if (mp4) expectedBytes else null
        val tracks = withLocalExtractor(input.fd, probeVideo = mp4) { extractor, formats ->
            val signature = formats.trackSignature()
            if (!mp4) {
                // Never silently discard a subtitle or voice that MP4 cannot represent.
                if (formats.any { it.mime() !in remuxCodecs } || formats.count { it.mime().startsWith("video/") } != 1) {
                    throw ExportFailure(ExportProblem.Unsupported)
                }
                val format = MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4
                if (Build.VERSION.SDK_INT >= 26) {
                    extractor.remuxMp4(formats, MediaMuxer(output.fd, format), report)
                } else {
                    expectedOutputBytes = remuxViaCache(cacheDir, expectedBytes, output, report) { file, onMuxed ->
                        extractor.remuxMp4(formats, MediaMuxer(file.absolutePath, format), onMuxed)
                    }
                }
            }
            signature
        }
        if (mp4) {
            // A byte-for-byte export also preserves embedded subtitles, chapters and alternate tracks.
            input.channel.position(0)
            copyOfflineVideo(input, output, expectedBytes, report)
        }
        currentCoroutineContext().ensureActive()
        output.fd.sync()
        val written = output.channel.size()
        if (written == 0L || expectedOutputBytes != null && written != expectedOutputBytes) {
            throw ExportFailure(ExportProblem.Destination)
        }
        Os.lseek(output.fd, 0L, OsConstants.SEEK_SET)
        withLocalExtractor(output.fd) { _, formats ->
            if (formats.trackSignature() != tracks) throw ExportFailure(ExportProblem.Unsupported)
        }
        currentCoroutineContext().ensureActive()
        progress(100)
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
    val header = ByteBuffer.allocate(16)
    fun readHeader(offset: Long, length: Int): ByteBuffer {
        header.clear()
        header.limit(length)
        while (header.hasRemaining()) {
            if (read(header, offset + header.position()) <= 0) throw ExportFailure(ExportProblem.Source)
        }
        header.flip()
        return header
    }
    val length = size()
    if (length < 16 || readHeader(0, 12).getInt(4) != 0x66747970) return false // ftyp
    val brand = String(header.array(), 8, 4, Charsets.US_ASCII)
    if (!brand.startsWith("iso") && brand !in setOf("mp41", "mp42", "M4V ", "avc1", "dash", "cmfc", "cmfs")) {
        return false
    }
    var offset = 0L
    var movie = false
    var media = false
    val context = currentCoroutineContext()
    while (offset < length) {
        context.ensureActive()
        val shortSize = readHeader(offset, 8).int.toLong() and 0xffffffffL
        val type = header.int
        val headerSize = if (shortSize == 1L) 16 else 8
        val bytes = when (shortSize) {
            0L -> length - offset
            1L -> readHeader(offset + 8, 8).long
            else -> shortSize
        }
        if (bytes < headerSize || bytes > length - offset) throw ExportFailure(ExportProblem.Source)
        if (bytes > headerSize) when (type) {
            0x6d6f6f76 -> movie = true // moov
            0x6d646174 -> media = true // mdat
        }
        offset += bytes
    }
    if (!movie || !media) throw ExportFailure(ExportProblem.Source)
    return true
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

private suspend fun MediaExtractor.remuxMp4(
    formats: List<MediaFormat>,
    muxer: MediaMuxer,
    report: (Long) -> Unit,
) {
    try {
        val video = formats.first { it.mime().startsWith("video/") }
        val tracks = formats.mapIndexed { index, format ->
            // Select every track before fetching a sample so preroll audio is not skipped.
            selectTrack(index)
            muxer.addTrack(format)
        }
        muxer.setOrientationHint(video.integer(MediaFormat.KEY_ROTATION))
        muxer.start()
        val info = MediaCodec.BufferInfo()
        val initialSize = if (Build.VERSION.SDK_INT >= 28) 1024 * 1024 else 8 * 1024 * 1024
        var buffer = ByteBuffer.allocateDirect(initialSize)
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
            if (flags and unsupportedFlags != 0 ||
                time < 0 || (time < last[index] && (formats[index] !== video || last[index] - time > 2_000_000L))
            ) throw ExportFailure(ExportProblem.Unsupported)
            if (Build.VERSION.SDK_INT >= 28) {
                val size = sampleSize
                if (size !in 1..MAX_SAMPLE_BYTES.toLong()) throw ExportFailure(ExportProblem.Unsupported)
                if (size > buffer.capacity()) buffer = ByteBuffer.allocateDirect(size.toInt())
            }
            buffer.clear()
            val size = readSampleData(buffer, 0)
            if (size <= 0 || size > buffer.capacity()) throw ExportFailure(ExportProblem.Unsupported)
            val sync = flags and MediaExtractor.SAMPLE_FLAG_SYNC != 0
            if (formats[index] === video && last[index] < 0 && !sync) throw ExportFailure(ExportProblem.Unsupported)
            info.set(0, size, time, if (sync) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0)
            muxer.writeSampleData(tracks[index], buffer, info)
            last[index] = maxOf(last[index], time)
            bytes += size
            report(bytes)
            if (!advance()) break
        }
        if (last.any { it < 0 }) throw ExportFailure(ExportProblem.Unsupported)
        muxer.stop()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (failure: RuntimeException) {
        throw ExportFailure(ExportProblem.Unsupported, failure)
    } finally {
        muxer.release()
    }
}
