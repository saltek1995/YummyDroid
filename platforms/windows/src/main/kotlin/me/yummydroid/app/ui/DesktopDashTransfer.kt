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
import me.yummydroid.app.data.fetchDashDownloadPlan
import me.yummydroid.app.media.ProgressiveMp4
import me.yummydroid.app.media.TrackKind
import me.yummydroid.app.media.readFragmentedMp4
import okhttp3.OkHttpClient

private fun dashTracks(target: Path) = listOf("video", "audio").map { kind ->
    HlsFiles(target.resolveSibling("${target.fileName}.dash-$kind"))
}

internal fun discardDesktopDashPartial(target: Path) = dashTracks(target).forEach { it.discard() }

internal fun desktopDashPartialProgress(target: Path): Pair<Long, Long>? = try {
    if (Files.exists(target, NOFOLLOW_LINKS)) null else {
        val saved = dashTracks(target).mapNotNull { it.saved() }
        val total = if (saved.size == 2 && saved.all { it.total > 0 }) saved.sumOf { it.total } else -1L
        if (saved.isEmpty()) null else saved.sumOf { it.bytes } to total
    }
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
    val files = dashTracks(target)
    files.forEach { it.checkScratch() }
    val transport = if (client.followRedirects) client.newBuilder().followRedirects(false).build() else client
    val plan = try {
        transport.fetchDashDownloadPlan(stream, quality)
    } catch (failure: InvalidDashManifest) {
        throw InvalidHlsMedia(failure)
    }
    val tracks = listOfNotNull(plan.video, plan.audio).map { it.desktopParts(plan.durationUs) }
    val parts = tracks.flatMap { it.parts }
    val total = if (parts.any { it.range == null }) -1L else parts.sumOf { part ->
        val range = checkNotNull(part.range)
        range.last - range.first + 1
    }
    if (total > downloadLimit) throw IOException("Превышен размер файла загрузки.")
    val sizes = LongArray(tracks.size)
    var received = 0L
    val mux = files.first().mux
    try {
        for ((index, track) in tracks.withIndex()) {
            sizes[index] = files[index].download(track, stream, transport, limiter) { bytes, _ ->
                if (received + bytes > downloadLimit) throw InvalidHlsMedia(IOException("DASH size limit exceeded"))
                onProgress(received + bytes, total)
            }
            received += sizes[index]
        }
        onProgress(received, 0L)
        currentCoroutineContext().ensureActive()
        val staging = FileChannel.open(mux, CREATE_NEW, WRITE, NOFOLLOW_LINKS)
        try {
            staging.use { output ->
                FileChannel.open(files[0].partial, READ, NOFOLLOW_LINKS).use { video ->
                    val second = if (plan.audio != null) FileChannel.open(files[1].partial, READ, NOFOLLOW_LINKS) else null
                    second.use { audio ->
                        if (video.size() != sizes[0] || (audio != null && audio.size() != sizes[1])) {
                            throw IOException("Изменился размер файла загрузки.")
                        }
                        indexDesktopDash(video, audio, output, plan.height, plan.durationUs)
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
    } catch (failure: InvalidHlsMedia) {
        currentCoroutineContext().ensureActive()
        files.forEach { it.discard() }
        throw failure
    }
    files.forEach { it.discard() }
    onProgress(received, received)
    return target.toFile()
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
