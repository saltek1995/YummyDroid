package me.yummydroid.app.ui

import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.channels.OverlappingFileLockException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardOpenOption.CREATE
import java.nio.file.StandardOpenOption.CREATE_NEW
import java.nio.file.StandardOpenOption.WRITE
import java.nio.file.attribute.BasicFileAttributes
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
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

// Both queue previews and transfers run on Dispatchers.IO. Read the bounded identity
// in one open so a concurrent atomic replacement cannot mix checkpoint versions.
internal inline fun <reified T> readDesktopCheckpoint(identity: Path, partial: Path): T? {
    if (!Files.isRegularFile(identity, NOFOLLOW_LINKS) || !Files.isRegularFile(partial, NOFOLLOW_LINKS)) {
        return null
    }
    val raw = identity.readDesktopMetadata(4096) ?: return null
    return try {
        Json.decodeFromString<T>(raw.decodeToString())
    } catch (_: IllegalArgumentException) {
        null
    }
}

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

    fun discardAll() {
        discard()
        discardSegmentedPartials()
    }

    fun discardSegmentedPartials() {
        discardDesktopHlsPartial(target)
        discardDesktopDashPartial(target)
    }

    fun partialSize(): Long = if (Files.notExists(partial, NOFOLLOW_LINKS)) 0L
        else Files.readAttributes(partial, BasicFileAttributes::class.java, NOFOLLOW_LINKS).size()

    fun saved(): DirectTransferCheckpoint? {
        val saved = readDesktopCheckpoint<DirectTransferCheckpoint>(identity, partial) ?: return null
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
        files.discardAll()
    }
}

// Preview only transfers that might have a saved checkpoint. MP4, HLS and both
// separate DASH tracks store their identity beside the recording. The actual
// preview still validates the files and a resume rechecks them under the lock.
internal fun desktopCheckpointTargets(entries: Array<File>): Set<String> {
    val targets = sortedSetOf(String.CASE_INSENSITIVE_ORDER)
    for (entry in entries) {
        val name = entry.name
        if (!name.endsWith(".identity", ignoreCase = true)) continue
        val suffix = name.indexOf(".mp4.", ignoreCase = true)
        if (suffix > 0) targets.add(name.substring(0, suffix + ".mp4".length))
    }
    return targets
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
    val stream = resolved.requireDesktopDownloadFormat()
    val files = Mp4Files(video, downloads, DesktopDownloadTickets.transferQuality(downloads, video, quality))
    Files.createDirectories(files.directory)
    files.locked {
        if (Files.exists(files.target, NOFOLLOW_LINKS)) throw IOException("Видео уже загружено.")
        client.withDownloadSession(stream) {
            if (stream.isHlsStream()) {
                return@withDownloadSession transferDesktopHlsLocked(
                    source, files.target, this, onProgress, quality, limiter, stream,
                ) { input, output, fragmented, duration, segmentStarts ->
                    onProgress(input.size(), 0L)
                    indexDesktopVideo(input, output, fragmented, duration, segmentStarts)
                }
            }
            if (stream.isDashStream()) {
                return@withDownloadSession transferDesktopDashLocked(stream, files.target, this, quality, limiter, onProgress)
            }
            stream.downloadQualityInfo().requireExact(quality)
            val transfer = ClientDirectTransfer(source.toString(), stream.headers, checkpoint = files.saved())
            files.transferDirect(transfer, this, limiter, onProgress)
        }.also {
            // A refreshed link can change format. Keep each resumable input until one file is published.
            // Direct transfers already clean their own checkpoint in finally.
            if (stream.isHlsStream() || stream.isDashStream()) files.discardAll()
            else files.discardSegmentedPartials()
        }
    }
}

private suspend fun Mp4Files.transferDirect(
    transfer: ClientDirectTransfer,
    client: OkHttpClient,
    limiter: DownloadBandwidthLimiter,
    onProgress: (Long, Long) -> Unit,
): File {
    transfer.saved?.let { saved ->
        FileChannel.open(partial, WRITE, NOFOLLOW_LINKS).use { it.truncate(saved.bytes) }
    }
    try {
        val size = transfer.download(client, ::discard, ::partialSize, ::partialHeader) { response, plan ->
            copyResponse(response, plan, limiter, onProgress)
        }.bytes
        currentCoroutineContext().ensureActive()
        Files.move(partial, target)
        onProgress(size, size)
        return target.toFile()
    } finally {
        if (!hasCheckpoint() || Files.exists(target, NOFOLLOW_LINKS)) discard()
    }
}

private class DirectProgress(
    plan: DirectTransferPlan,
    private val persist: (DirectTransferCheckpoint) -> Unit,
    private val onProgress: (Long, Long) -> Unit,
) {
    private val checkpoint = plan.checkpoint
    private val total = plan.totalBytes
    private var written = plan.startingBytes
    private var committed = written
    private var nextUpdate = written

    fun update(size: Long) {
        written = size
        if (checkpoint != null && written - committed >= checkpointInterval) flush()
        if (written >= nextUpdate && (total < 0 || written < total)) {
            onProgress(written, total)
            nextUpdate = written + 1024 * 1024
        }
    }

    fun flush() {
        if (checkpoint != null && written > committed) {
            persist(checkpoint.copy(bytes = written))
            committed = written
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
    val input = response.body.byteStream()
    val channel = if (prefix == 0L) FileChannel.open(partial, CREATE_NEW, WRITE, NOFOLLOW_LINKS)
        else FileChannel.open(partial, WRITE, NOFOLLOW_LINKS)
    channel.use {
        if (channel.size() != prefix) throw InvalidDirectTransfer()
        channel.position(prefix)
        val progress = DirectProgress(plan, { saveCheckpoint(channel, it) }, onProgress)
        val buffer = ByteBuffer.allocate(64 * 1024)
        try {
            return plan.copyBody(
                input = input,
                buffer = buffer.array(),
                write = { _, count ->
                    limiter.throttle(count.toLong())
                    channel.writeFully(buffer.clear().limit(count))
                },
                onProgress = { _, size -> progress.update(size) },
            )
        } finally {
            progress.flush()
        }
    }
}

private fun FileChannel.writeFully(buffer: ByteBuffer) {
    while (buffer.hasRemaining()) write(buffer)
}
