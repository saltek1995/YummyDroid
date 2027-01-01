package me.yummydroid.app.ui

import java.io.File
import java.io.IOException
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardOpenOption.CREATE_NEW
import java.nio.file.StandardOpenOption.READ
import java.nio.file.StandardOpenOption.WRITE
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import me.yummydroid.app.data.DownloadBandwidthLimiter
import me.yummydroid.app.data.HlsSingleFilePlan
import me.yummydroid.app.data.InvalidDashManifest
import me.yummydroid.app.data.OfflineHlsPart
import me.yummydroid.app.data.OfflineHlsPlan
import me.yummydroid.app.data.PreferredQuality
import me.yummydroid.app.data.ResolvedVideoStream
import me.yummydroid.app.data.SegmentedMp4Plan
import me.yummydroid.app.data.fetchDashDownloadPlan
import me.yummydroid.app.media.ProgressiveMp4
import me.yummydroid.app.media.TrackKind
import me.yummydroid.app.media.readFragmentedMp4
import okhttp3.OkHttpClient

private class SegmentedFiles(private val target: Path, hls: Boolean) {
    private val format = if (hls) "hls" else "dash"
    val video = HlsFiles(target.resolveSibling("${target.fileName}.$format-video"))
    val audio = HlsFiles(target.resolveSibling("${target.fileName}.$format-audio"))

    fun checkScratch() {
        video.checkScratch()
        audio.checkScratch()
    }

    fun discard() {
        video.discard()
        audio.discard()
    }

    fun progress(): Pair<Long, Long>? {
        val saved = listOfNotNull(video.saved(), audio.saved())
        val total = if (saved.size == 2 && saved.all { it.total > 0 }) saved.sumOf { it.total } else -1L
        return if (saved.isEmpty()) null else saved.sumOf { it.bytes } to total
    }

    suspend fun publish(plan: SegmentedMp4Plan, videoSize: Long, audioSize: Long?) {
        currentCoroutineContext().ensureActive()
        val mux = video.mux
        val staging = FileChannel.open(mux, CREATE_NEW, WRITE, NOFOLLOW_LINKS)
        try {
            staging.use { output ->
                FileChannel.open(video.partial, READ, NOFOLLOW_LINKS).use { picture ->
                    val second = if (audioSize != null) FileChannel.open(audio.partial, READ, NOFOLLOW_LINKS) else null
                    second.use { sound ->
                        if (picture.size() != videoSize || (sound != null && sound.size() != audioSize)) {
                            throw IOException("Изменился размер файла загрузки.")
                        }
                        indexDesktopDash(picture, sound, output, plan.height, plan.durationUs)
                    }
                }
                if (output.size() > downloadLimit) throw InvalidHlsMedia(IOException("MP4 size limit exceeded"))
                output.force(true)
            }
            currentCoroutineContext().ensureActive()
            Files.move(mux, target)
        } finally {
            Files.deleteIfExists(mux)
        }
    }
}

internal fun discardDesktopDashPartial(target: Path) = SegmentedFiles(target, hls = false).discard()
internal fun discardDesktopHlsTracks(target: Path) = SegmentedFiles(target, hls = true).discard()

internal fun desktopDashPartialProgress(target: Path) = desktopTrackProgress(target, hls = false)

internal fun desktopTrackProgress(target: Path, hls: Boolean): Pair<Long, Long>? = try {
    if (Files.exists(target, NOFOLLOW_LINKS)) null else SegmentedFiles(target, hls).progress()
} catch (_: IOException) {
    null
}

private fun HlsSingleFilePlan.desktopParts(durationUs: Long?): OfflineHlsPlan {
    val parts = buildList {
        initUrl?.let { add(OfflineHlsPart(it, initRange, 0L)) }
        for (segment in segments) add(OfflineHlsPart(segment.url, segment.byteRange, 0L))
    }
    if (parts.any { desktopWebUri(it.url) == null }) throw IOException("Недоступный адрес видео.")
    return OfflineHlsPlan(parts, initUrl != null, (durationUs ?: 0L) / 1000, signature())
}

/** Reuse the segmented download checkpoints under the caller's per-episode lock. */
internal suspend fun transferDesktopDashLocked(
    stream: ResolvedVideoStream,
    target: Path,
    client: OkHttpClient,
    quality: PreferredQuality,
    limiter: DownloadBandwidthLimiter,
    onProgress: (Long, Long) -> Unit,
): File {
    if (!Files.notExists(target, NOFOLLOW_LINKS)) throw IOException("Видео уже загружено.")
    if (desktopWebUri(stream.url) == null) throw IOException("Недоступный адрес видео.")
    val transport = if (client.followRedirects) client.newBuilder().followRedirects(false).build() else client
    val plan = try {
        transport.fetchDashDownloadPlan(stream, quality)
    } catch (failure: InvalidDashManifest) {
        throw InvalidHlsMedia(failure)
    }
    return transferSegmentedMp4Locked(stream, target, transport, plan, limiter, onProgress, hls = false)
}

internal suspend fun transferSegmentedMp4Locked(
    stream: ResolvedVideoStream,
    target: Path,
    transport: OkHttpClient,
    plan: SegmentedMp4Plan,
    limiter: DownloadBandwidthLimiter,
    onProgress: (Long, Long) -> Unit,
    hls: Boolean,
): File {
    val files = SegmentedFiles(target, hls)
    files.checkScratch()
    val video = plan.video.desktopParts(plan.durationUs)
    val audio = plan.audio?.desktopParts(plan.durationUs)
    val total = segmentedSize(video, audio)
    var received = 0L
    val progress = { bytes: Long, _: Long ->
        if (received + bytes > downloadLimit) throw InvalidHlsMedia(IOException("MP4 size limit exceeded"))
        onProgress(received + bytes, total)
    }
    try {
        val videoSize = files.video.download(video, stream, transport, limiter, plan.hlsRenewals?.get(0), progress)
        received = videoSize
        val audioSize = audio?.let {
            files.audio.download(it, stream, transport, limiter, plan.hlsRenewals?.get(1), progress)
        }
        received += audioSize ?: 0L
        onProgress(received, 0L)
        files.publish(plan, videoSize, audioSize)
    } catch (failure: InvalidHlsMedia) {
        currentCoroutineContext().ensureActive()
        files.discard()
        throw failure
    }
    files.discard()
    onProgress(received, received)
    return target.toFile()
}

private fun segmentedSize(video: OfflineHlsPlan, audio: OfflineHlsPlan?): Long {
    val parts = video.parts + audio?.parts.orEmpty()
    if (parts.any { it.range == null }) return -1L
    val total = parts.sumOf { part ->
        val range = checkNotNull(part.range)
        range.last - range.first + 1
    }
    if (total > downloadLimit) throw IOException("Превышен размер файла загрузки.")
    return total
}

internal suspend fun indexDesktopDash(
    video: FileChannel,
    audio: FileChannel?,
    output: FileChannel,
    height: Int,
    durationUs: Long?,
) {
    val context = currentCoroutineContext()
    context.ensureActive()
    try {
        val writer = ProgressiveMp4(output) { context.ensureActive() }
        readFragmentedMp4(video, writer, if (audio == null) null else TrackKind.VIDEO)
        if (audio != null) readFragmentedMp4(audio, writer, TrackKind.AUDIO)
        context.ensureActive()
        writer.finish(durationUs?.div(1000L), height)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (failure: RuntimeException) {
        context.ensureActive()
        throw InvalidHlsMedia(failure)
    }
}
