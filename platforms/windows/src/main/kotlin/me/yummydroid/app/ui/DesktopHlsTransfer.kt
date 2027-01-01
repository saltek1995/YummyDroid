package me.yummydroid.app.ui

import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.URI
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardOpenOption.CREATE_NEW
import java.nio.file.StandardOpenOption.READ
import java.nio.file.StandardOpenOption.WRITE
import java.nio.file.attribute.BasicFileAttributes
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import me.yummydroid.app.data.ClientHlsTransfer
import me.yummydroid.app.data.DownloadBandwidthLimiter
import me.yummydroid.app.data.HlsCheckpoint
import me.yummydroid.app.data.HlsRenewal
import kotlinx.serialization.json.Json
import me.yummydroid.app.data.OfflineHlsPart
import me.yummydroid.app.data.OfflineHlsPlan
import me.yummydroid.app.data.PreferredQuality
import me.yummydroid.app.data.downloadHttpFailure
import me.yummydroid.app.data.ResolvedVideoStream
import me.yummydroid.app.data.downloadRequest
import me.yummydroid.app.data.downloadMediaPlaylist
import me.yummydroid.app.data.offlineHlsPlan
import me.yummydroid.app.data.offlineHlsVariants
import me.yummydroid.app.data.parseDownloadContentRange
import me.yummydroid.app.data.renewalFor
import me.yummydroid.app.data.withCancellableResponse
import okhttp3.OkHttpClient
import okhttp3.Response

private const val partLimit = 64L * 1024 * 1024
internal const val downloadLimit = 32L * 1024 * 1024 * 1024
private val hlsSignature = Regex("sha256:[0-9a-f]{64}")

internal class InvalidHlsMedia(cause: Throwable) : IOException("Не удалось собрать видео. Выберите другой источник.", cause)

private fun requireHls(valid: Boolean) {
    if (!valid) throw IOException("Источник не вернул корректное видео HLS.")
}

internal class HlsFiles(target: Path) {
    val partial = target.resolveSibling("${target.fileName}.hls.part")
    val mux = target.resolveSibling("${target.fileName}.hls.mux")
    private val identity = target.resolveSibling("${target.fileName}.hls.identity")
    private val boundaries = target.resolveSibling("${target.fileName}.hls.offsets")
    private val offsets = linkedSetOf<Long>()
    val segmentStarts: Set<Long> get() = offsets
    private val staged = target.resolveSibling("${target.fileName}.hls.identity.tmp")

    fun checkScratch() {
        for (path in listOf(partial, identity, staged, mux, boundaries)) {
            if (!Files.notExists(path, NOFOLLOW_LINKS) && !Files.isRegularFile(path, NOFOLLOW_LINKS)) {
                throw IOException("Не удалось открыть файл загрузки.")
            }
        }
    }

    fun discard() {
        checkScratch()
        Files.deleteIfExists(boundaries)
        Files.deleteIfExists(identity)
        Files.deleteIfExists(partial)
        Files.deleteIfExists(staged)
        Files.deleteIfExists(mux)
    }

    fun saved(): HlsCheckpoint? {
        val saved = readDesktopCheckpoint<HlsCheckpoint>(identity, partial) ?: return null
        if (saved.version != 1 || !hlsSignature.matches(saved.signature)) return null
        if (saved.completed < 1 || saved.bytes !in 1L..downloadLimit) return null
        if (saved.total != -1L && saved.total !in saved.bytes..downloadLimit) return null
        val size = Files.readAttributes(partial, BasicFileAttributes::class.java, NOFOLLOW_LINKS).size()
        return saved.takeIf { size >= it.bytes }
    }

    fun save(channel: FileChannel, checkpoint: HlsCheckpoint) {
        // A crash between these two commits leaves an uncommitted tail that can be truncated.
        channel.force(true)
        FileChannel.open(staged, CREATE_NEW, WRITE, NOFOLLOW_LINKS).use {
            it.writeHlsBytes(ByteBuffer.wrap(Json.encodeToString(checkpoint).encodeToByteArray()))
            it.force(true)
        }
        replaceDesktopFile(staged, identity)
    }

    // MPEG-TS continuity counters may restart at a segment boundary. Keep byte offsets
    // beside the checkpoint so a resumed download is indexed exactly like a fresh one.
    private fun restoreOffsets(saved: HlsCheckpoint): Boolean {
        if (saved.completed == 1) return true
        if (!Files.isRegularFile(boundaries, NOFOLLOW_LINKS)) return false
        val data = ByteBuffer.allocate((saved.completed - 1) * Long.SIZE_BYTES)
        FileChannel.open(boundaries, READ, NOFOLLOW_LINKS).use { input ->
            while (data.hasRemaining()) if (input.read(data) < 0) return false
        }
        data.flip()
        var last = 0L
        while (data.hasRemaining()) {
            val value = data.long
            if (value <= last || value >= saved.bytes) return false
            offsets.add(value)
            last = value
        }
        return true
    }

    private fun recordOffset(index: Int, start: Long) {
        FileChannel.open(boundaries, java.nio.file.StandardOpenOption.CREATE, WRITE, NOFOLLOW_LINKS).use { file ->
            file.position((index - 1) * Long.SIZE_BYTES.toLong())
            file.writeHlsBytes(ByteBuffer.allocate(Long.SIZE_BYTES).putLong(start).flip())
            file.force(true)
        }
        offsets.add(start)
    }

    private suspend fun openPartial(
        transfer: ClientHlsTransfer,
        fragmentedMp4: Boolean,
        stream: ResolvedVideoStream,
        client: OkHttpClient,
        limiter: DownloadBandwidthLimiter,
        renewal: HlsRenewal?,
    ): FileChannel {
        val previous = saved()
        // A crash during remux can leave a staged output beside a checkpoint.
        // Never take over an unrelated output if there was no such download.
        if (previous == null && !Files.notExists(mux, NOFOLLOW_LINKS)) throw IOException("Файл загрузки уже занят.")
        // saved() has checked the actual file length without following links.
        val resume = transfer.restoreForDownload(previous, previous?.bytes ?: 0L, renewal, client, stream, limiter) {
            FileChannel.open(partial, READ, NOFOLLOW_LINKS)
        } && (fragmentedMp4 || restoreOffsets(checkNotNull(previous)))
        currentCoroutineContext().ensureActive()
        if (!resume) {
            offsets.clear()
            if (!fragmentedMp4) transfer.restore(null, 0L)
            discard()
            return FileChannel.open(partial, CREATE_NEW, WRITE, NOFOLLOW_LINKS)
        }
        Files.deleteIfExists(staged)
        Files.deleteIfExists(mux)
        return FileChannel.open(partial, WRITE, NOFOLLOW_LINKS)
    }

    suspend fun download(
        plan: OfflineHlsPlan,
        stream: ResolvedVideoStream,
        client: OkHttpClient,
        limiter: DownloadBandwidthLimiter,
        renewal: HlsRenewal? = null,
        onProgress: (Long, Long) -> Unit,
    ): Long {
        val transfer = ClientHlsTransfer(plan, partLimit, downloadLimit)
        val total = transfer.total
        val channel = openPartial(transfer, plan.fragmentedMp4, stream, client, limiter, renewal)
        return try {
            channel.use {
                val prefix = transfer.committed
                requireHls(channel.size() >= prefix)
                channel.truncate(prefix).position(prefix)
                if (prefix > 0) onProgress(prefix, total)
                val buffer = ByteBuffer.allocate(64 * 1024)
                val size = transfer.writeRemaining(
                    append = { index, committed ->
                        val end = client.copyHlsPart(stream, plan.parts[index], channel, buffer, committed, total, limiter, onProgress)
                        if (!plan.fragmentedMp4 && index > 0) recordOffset(index, committed)
                        end
                    },
                    persist = { save(channel, it) },
                    onCommit = { onProgress(it.bytes, total) },
                )
                transfer.requireComplete(channel.size())
                size
            }
        } finally {
            Files.deleteIfExists(staged)
            if (transfer.committed == 0L) Files.deleteIfExists(partial)
        }
    }
}

internal fun desktopHlsPartialProgress(target: Path): Pair<Long, Long>? = try {
    if (Files.exists(target, NOFOLLOW_LINKS)) null else HlsFiles(target).saved()?.let { it.bytes to it.total }
        ?: desktopTrackProgress(target, hls = true)
} catch (_: IOException) {
    null
}

internal fun discardDesktopHlsPartial(target: Path) {
    HlsFiles(target).discard()
    discardDesktopHlsTracks(target)
}

/** The caller owns the per-episode lock throughout the transfer and remux. */
internal suspend fun transferDesktopHlsLocked(
    source: URI,
    target: Path,
    client: OkHttpClient,
    onProgress: (Long, Long) -> Unit,
    quality: PreferredQuality = PreferredQuality.Auto,
    limiter: DownloadBandwidthLimiter,
    stream: ResolvedVideoStream = ResolvedVideoStream(source.toString(), "application/x-mpegURL", emptyMap()),
    remux: suspend (input: FileChannel, output: FileChannel, fragmentedMp4: Boolean, durationMs: Long, segmentStarts: Set<Long>) -> Unit,
): File {
    val files = HlsFiles(target)
    files.checkScratch()
    if (!Files.notExists(target, NOFOLLOW_LINKS)) throw IOException("Видео уже загружено.")
    val media = client.downloadMediaPlaylist(
        stream, quality,
        variants = { text, base ->
            parseHls { offlineHlsVariants(text, base, allowSeparate = true, audioId = stream.providerAudioId) }
        },
        validateUrl = { if (desktopWebUri(it) == null) throw IOException("Недоступный адрес видео.") },
    )
    media.separateTracks?.let { plan ->
        return transferSegmentedMp4Locked(stream, target, client, plan, limiter, onProgress, hls = true)
    }
    val plan = parseHls { offlineHlsPlan(media.text, media.url) }
    requireHls(plan.parts.all { desktopWebUri(it.url) != null })
    val size = files.download(plan, stream, client, limiter, media.renewalFor(stream, plan), onProgress)
    currentCoroutineContext().ensureActive()
    val staged = FileChannel.open(files.mux, CREATE_NEW, READ, WRITE, NOFOLLOW_LINKS)
    try {
        staged.use { output ->
            FileChannel.open(files.partial, READ, NOFOLLOW_LINKS).use { input ->
                requireHls(input.size() == size)
                remux(input, output, plan.fragmentedMp4, plan.durationMs, files.segmentStarts)
            }
            currentCoroutineContext().ensureActive()
            output.validateMuxedMp4()
            output.force(true)
        }
        currentCoroutineContext().ensureActive()
        Files.move(files.mux, target)
    } catch (failure: InvalidHlsMedia) {
        currentCoroutineContext().ensureActive()
        files.discard()
        throw failure
    } finally {
        Files.deleteIfExists(files.mux)
    }
    files.discard()
    onProgress(size, size)
    return target.toFile()
}

private fun FileChannel.validateMuxedMp4() {
    val header = ByteBuffer.allocate(16)
    position(0)
    while (header.hasRemaining() && read(header) > 0) { /* read the complete header */ }
    if (header.hasRemaining() || size() > downloadLimit || !hasDesktopMp4Header(header.array(), size())) {
        throw InvalidHlsMedia(IOException("Некорректный заголовок MP4."))
    }
}

private inline fun <T> parseHls(parse: () -> T): T = try {
    parse()
} catch (failure: IOException) {
    throw InvalidHlsMedia(failure)
}

private fun LongRange.lengthBytes(): Long = last - first + 1L

private fun Response.validateHlsRange(range: LongRange?) {
    if (code != 200 && code != 206) throw downloadHttpFailure(code)
    requireHls(headers("Content-Encoding").all { it.equals("identity", ignoreCase = true) })
    val ranges = headers("Content-Range")
    if (range == null) requireHls(code == 200 && ranges.isEmpty())
    else requireHls(code == 206 && parseDownloadContentRange(ranges.singleOrNull()) == range)
}

private fun Response.hlsLength(range: LongRange?, limit: Long): Long {
    validateHlsRange(range)
    val length = body.contentLength()
    val lengths = headers("Content-Length")
    requireHls(lengths.isEmpty() || (length >= 0 && lengths.singleOrNull()?.toLongOrNull() == length))
    val expected = range?.lengthBytes() ?: length
    requireHls((expected == -1L || expected in 1..limit) && (length == -1L || length == expected))
    return expected
}

private fun Response.hlsMediaStream(): InputStream {
    // Login pages and error responses can echo a signed URL. Never checkpoint them as media.
    val type = body.contentType()
    requireHls(type?.type != "text" && type?.subtype !in listOf("json", "xml", "vnd.apple.mpegurl", "x-mpegurl"))
    return body.byteStream()
}

private suspend fun OkHttpClient.copyHlsPart(
    stream: ResolvedVideoStream,
    part: OfflineHlsPart,
    channel: FileChannel,
    buffer: ByteBuffer,
    prefix: Long,
    total: Long,
    limiter: DownloadBandwidthLimiter,
    onProgress: (Long, Long) -> Unit,
): Long = withCancellableResponse(stream.downloadRequest(part.url, part.range)) { response ->
    val limit = minOf(partLimit, downloadLimit - prefix)
    val length = response.hlsLength(part.range, limit)
    val maximum = if (length < 0) limit else length
    val input = response.hlsMediaStream()
    var copied = 0L
    var nextUpdate = 1024 * 1024L
    while (true) {
        currentCoroutineContext().ensureActive()
        val count = input.read(buffer.array())
        if (count < 0) break
        copied += count
        requireHls(copied <= maximum)
        limiter.throttle(count.toLong())
        channel.writeHlsBytes(buffer.clear().limit(count))
        if (copied >= nextUpdate && copied != length) {
            onProgress(prefix + copied, total)
            nextUpdate = copied + 1024 * 1024L
        }
    }
    requireHls(copied > 0 && (length < 0 || copied == length))
    prefix + copied
}

private fun FileChannel.writeHlsBytes(buffer: ByteBuffer) {
    while (buffer.hasRemaining()) write(buffer)
}
