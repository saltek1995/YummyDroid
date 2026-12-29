package me.yummydroid.app.ui

import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.channels.OverlappingFileLockException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.StandardOpenOption.CREATE
import java.nio.file.StandardOpenOption.CREATE_NEW
import java.nio.file.StandardOpenOption.WRITE
import java.nio.file.attribute.BasicFileAttributes
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import me.yummydroid.app.data.ClientDirectTransfer
import me.yummydroid.app.data.ResolvedPlayback
import me.yummydroid.app.data.DownloadBandwidthLimiter
import me.yummydroid.app.data.downloadQualityInfo
import me.yummydroid.app.data.isHlsStream
import me.yummydroid.app.data.isDashStream
import me.yummydroid.app.data.PlaybackUrlPolicy
import me.yummydroid.app.data.DirectTransferCheckpoint
import me.yummydroid.app.data.DirectTransferPlan
import me.yummydroid.app.data.directVideoHeader
import me.yummydroid.app.data.InvalidDirectTransfer
import me.yummydroid.app.data.PreferredQuality
import me.yummydroid.app.data.VideoVariant
import me.yummydroid.app.data.withDownloadSession
import okhttp3.OkHttpClient
import okhttp3.Response

private const val checkpointInterval = 8L * 1024 * 1024

private class Mp4Files(video: VideoVariant, downloads: File, storageQuality: PreferredQuality) {
    val directory = downloads.toPath()
    private val name = desktopMp4FileName(video, storageQuality)
    val target = directory.resolve(name)
    val partial = directory.resolve("$name.part")
    private val identity = directory.resolve("$name.part.identity")
    private val staging = directory.resolve("$name.part.identity.tmp")

    fun checkDirectory() {
        val attributes = Files.readAttributes(directory, BasicFileAttributes::class.java, NOFOLLOW_LINKS)
        if (!attributes.isDirectory || attributes.isOther) throw IOException("Не удалось открыть папку загрузок.")
    }

    inline fun <T> locked(action: () -> T): T {
        checkDirectory()
        // Each transfer owns a byte range of one persistent lock file. Removing the lock file
        // after use could allow two processes to lock different files for the same episode.
        val lockFile = directory.resolve(".yummydroid-mp4.lock")
        FileChannel.open(lockFile, CREATE, WRITE, NOFOLLOW_LINKS).use { channel ->
            val lock = try {
                channel.tryLock(name.hashCode().toLong() and 0xffffffffL, 1, false)
            } catch (_: OverlappingFileLockException) {
                null
            } ?: throw IOException("Загрузка занята другим экземпляром YummyDroid.")
            lock.use {
                for (path in listOf(partial, identity, staging)) {
                    if (!Files.notExists(path, NOFOLLOW_LINKS) && !Files.isRegularFile(path, NOFOLLOW_LINKS)) {
                        throw IOException("Не удалось открыть файл загрузки.")
                    }
                }
                return action()
            }
        }
    }

    fun discard() {
        Files.deleteIfExists(identity)
        Files.deleteIfExists(partial)
        Files.deleteIfExists(staging)
    }

    fun partialSize(): Long = if (Files.notExists(partial, NOFOLLOW_LINKS)) 0L
        else Files.readAttributes(partial, BasicFileAttributes::class.java, NOFOLLOW_LINKS).size()

    fun saved(): DirectTransferCheckpoint? {
        if (!Files.isRegularFile(identity, NOFOLLOW_LINKS) || !Files.isRegularFile(partial, NOFOLLOW_LINKS)) {
            return null
        }
        val raw = Files.newInputStream(identity, NOFOLLOW_LINKS).use { it.readNBytes(4097) }
        if (raw.size > 4096) return null
        val saved = try {
            Json.decodeFromString<DirectTransferCheckpoint>(raw.decodeToString())
        } catch (_: IllegalArgumentException) {
            return null
        }
        return saved.takeIf {
            it.isUsable() && it.bytes >= 16 && partialSize() >= it.bytes && hasDesktopMp4Header(partialHeader(), it.total)
        }
    }

    fun partialHeader(): ByteArray =
        Files.newInputStream(partial, NOFOLLOW_LINKS).use { it.directVideoHeader() }

    fun saveCheckpoint(channel: FileChannel, saved: DirectTransferCheckpoint) {
        // Commit the bytes first. After a crash we can drop a tail newer than the last checkpoint.
        channel.force(true)
        Files.deleteIfExists(staging)
        Files.writeString(staging, Json.encodeToString(saved), CREATE_NEW, WRITE, NOFOLLOW_LINKS)
        replaceDesktopFile(staging, identity)
    }

    fun hasCheckpoint(): Boolean = Files.isRegularFile(identity, NOFOLLOW_LINKS)
}

internal fun discardDesktopMp4Partial(
    video: VideoVariant, downloads: File, storageQuality: PreferredQuality = PreferredQuality.Auto,
) {
    val files = Mp4Files(video, downloads, storageQuality)
    if (!Files.notExists(files.directory, NOFOLLOW_LINKS)) files.locked {
        files.discard()
        discardDesktopHlsPartial(files.target)
        discardDesktopDashPartial(files.target)
    }
}

internal fun desktopMp4PartialProgress(
    video: VideoVariant, downloads: File, storageQuality: PreferredQuality = PreferredQuality.Auto,
): Pair<Long, Long>? {
    val files = Mp4Files(video, downloads, storageQuality)
    return try {
        // A pause and a queue refresh may read the same atomic checkpoint concurrently.
        // Never take the writer lock for a preview. The actual transfer revalidates
        // both the file and its identity under that lock before appending anything.
        files.checkDirectory()
        if (Files.exists(files.target, NOFOLLOW_LINKS)) null
        else files.saved()?.let { it.bytes to it.total } ?: desktopHlsPartialProgress(files.target)
            ?: desktopDashPartialProgress(files.target)
    } catch (_: IOException) {
        null
    }
}

internal suspend fun transferResolvedDesktopMp4(
    playback: ResolvedPlayback,
    downloads: File,
    client: OkHttpClient,
    quality: PreferredQuality,
    limiter: DownloadBandwidthLimiter,
    onProgress: (Long, Long) -> Unit,
): File = withContext(Dispatchers.IO) {
    val (video, resolved) = playback
    if (!canDownloadDesktopVideo(video)) throw IOException("Нет подходящей ссылки для загрузки.")
    val source = desktopWebUri(resolved.url)?.takeUnless {
        resolved.isBrowserFrame || PlaybackUrlPolicy.isAdvertising(resolved.url, declaredMedia = true)
    } ?: throw IOException("Нет подходящей ссылки для загрузки.")
    val stream = resolved
    val files = Mp4Files(video, downloads, DesktopDownloadTickets.transferQuality(downloads, video, quality))
    Files.createDirectories(files.directory)
    files.locked {
        if (Files.exists(files.target, NOFOLLOW_LINKS)) throw IOException("Видео уже загружено.")
        client.withDownloadSession(stream) {
            if (!stream.isDashStream()) discardDesktopDashPartial(files.target)
            if (stream.isHlsStream()) {
                files.discard()
                return@withDownloadSession transferDesktopHlsLocked(
                    source, files.target, this, onProgress, quality, limiter, stream,
                ) { input, output, fragmented, duration, segmentStarts ->
                    onProgress(input.size(), 0L)
                    indexDesktopVideo(input, output, fragmented, duration, segmentStarts)
                }
            }
            discardDesktopHlsPartial(files.target)
            if (stream.isDashStream()) {
                files.discard()
                return@withDownloadSession transferDesktopDashLocked(stream, files.target, this, quality, limiter, onProgress)
            }
            if (stream.mimeType != "video/mp4" && !source.path.endsWith(".mp4", ignoreCase = true)) {
                throw IOException("Нет подходящей ссылки для загрузки.")
            }
            stream.downloadQualityInfo().requireExact(quality)
            val transfer = ClientDirectTransfer(source.toString(), stream.headers, checkpoint = files.saved())
            transfer.saved?.let { saved ->
                FileChannel.open(files.partial, WRITE, NOFOLLOW_LINKS).use { it.truncate(saved.bytes) }
            }
            try {
                val size = transfer.download(this, files::discard, files::partialSize, files::partialHeader) { response, plan ->
                    files.copyResponse(response, plan, limiter, onProgress)
                }.bytes
                ensureActive()
                Files.move(files.partial, files.target)
                onProgress(size, size)
                files.target.toFile()
            } finally {
                if (!files.hasCheckpoint() || Files.exists(files.target, NOFOLLOW_LINKS)) files.discard()
            }
        }
    }
}

private suspend fun Mp4Files.copyResponse(
    response: Response,
    plan: DirectTransferPlan,
    limiter: DownloadBandwidthLimiter,
    onProgress: (Long, Long) -> Unit,
): Long {
    val prefix = plan.startingBytes
    val total = plan.totalBytes
    val checkpoint = plan.checkpoint
    val input = response.body.byteStream()
    val channel = if (prefix == 0L) FileChannel.open(partial, CREATE_NEW, WRITE, NOFOLLOW_LINKS)
        else FileChannel.open(partial, WRITE, NOFOLLOW_LINKS)
    channel.use {
        if (channel.size() != prefix) throw InvalidDirectTransfer()
        channel.position(prefix)
        var written = prefix
        var committed = prefix
        val buffer = ByteBuffer.allocate(64 * 1024)
        var nextUpdate = prefix
        try {
            return plan.copyBody(
                input = input,
                buffer = buffer.array(),
                write = { _, count ->
                    limiter.throttle(count.toLong())
                    channel.writeFully(buffer.clear().limit(count))
                },
                onProgress = { _, size ->
                    written = size
                    if (checkpoint != null && written - committed >= checkpointInterval) {
                        saveCheckpoint(channel, checkpoint.copy(bytes = written))
                        committed = written
                    }
                    if (written >= nextUpdate && (total < 0 || written < total)) {
                        onProgress(written, total)
                        nextUpdate = written + 1024 * 1024
                    }
                },
            )
        } finally {
            if (checkpoint != null && written > committed) saveCheckpoint(channel, checkpoint.copy(bytes = written))
        }
    }
}

private fun FileChannel.writeFully(buffer: ByteBuffer) {
    while (buffer.hasRemaining()) write(buffer)
}
