package me.yummydroid.app.data

import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request

private fun File.segmentedTrack(index: Int, hls: Boolean) =
    File(parentFile, if (hls) "$name.hls-$index" else "$name.dash-$index")

private fun File.muxOutput(hls: Boolean) = File(parentFile, if (hls) "$name.hls.mux.part" else "$name.mux.part")

internal fun File.deleteSegmentedParts(hls: Boolean) {
    for (index in 0..1) {
        val temp = segmentedTrack(index, hls).partFile()
        temp.delete()
        temp.hlsStateFile().delete()
    }
    muxOutput(hls).delete()
}

internal suspend fun OkHttpClient.downloadDashVideo(
    storage: OfflineAnimeStorage,
    video: VideoVariant,
    stream: ResolvedVideoStream,
    preferredQuality: PreferredQuality,
    onProgress: (DownloadProgressInfo) -> Unit,
    isCancelled: () -> Boolean,
    deletePartialOnCancel: () -> Boolean,
    bandwidthLimiter: DownloadBandwidthLimiter,
    remux: suspend (File, File?, File, Int, Long?, () -> Boolean) -> Unit = ::remuxDash,
): File {
    stream.url.toHttpUrlOrNull()?.takeIf { it.username.isEmpty() && it.password.isEmpty() && it.fragment == null }
        ?: throw IOException("Invalid DASH URL")
    currentCoroutineContext().ensureActive()
    check(!isCancelled()) { "Download cancelled" }
    val voice = video.downloadVoiceTitle()
    fun cachedFile(quality: String): File? {
        val target = storage.targetFile(video, "mp4", quality)
        if (!target.isFile || !target.isCompletedDownloadFile()) return null
        target.deleteDownloadParts()
        onProgress(target.completedDownloadProgress(quality, voice))
        return target
    }
    // A known quality already identifies the local file. Auto still needs the MPD to choose one.
    preferredQuality.height?.let { cachedFile("${it}p") }?.let { return it }
    val client = newBuilder().followRedirects(false).build()
    val plan = client.fetchDashDownloadPlan(stream, preferredQuality)
    currentCoroutineContext().ensureActive()
    check(!isCancelled()) { "Download cancelled" }
    val quality = (preferredQuality.height ?: plan.height).toString() + "p"
    if (preferredQuality.height == null) cachedFile(quality)?.let { return it }
    val target = storage.targetFile(video, "mp4", quality)
    return client.downloadSegmentedMp4(
        target, plan, stream, quality, voice, onProgress, isCancelled,
        deletePartialOnCancel, bandwidthLimiter, remux, hls = false,
    )
}

internal suspend fun OkHttpClient.downloadSegmentedMp4(
    target: File,
    plan: SegmentedMp4Plan,
    stream: ResolvedVideoStream,
    quality: String,
    voice: String,
    onProgress: (DownloadProgressInfo) -> Unit,
    isCancelled: () -> Boolean,
    deletePartialOnCancel: () -> Boolean,
    bandwidthLimiter: DownloadBandwidthLimiter,
    remux: suspend (File, File?, File, Int, Long?, () -> Boolean) -> Unit,
    hls: Boolean,
): File {
    currentCoroutineContext().ensureActive()
    check(!isCancelled()) { "Download cancelled" }
    // Reuse the segmented download checkpoint format. Only the remuxed MP4 enters the offline index.
    val tracks = listOfNotNull(plan.video, plan.audio).mapIndexed { index, track ->
        HlsDownloadSession(target.segmentedTrack(index, hls), track, quality, voice)
    }
    val output = target.muxOutput(hls)
    val resources = tracks.sumOf { it.plan.segments.size }
    val started = System.currentTimeMillis()
    var received = 0L
    var completed = false
    var merging = false
    try {
        // Never publish the output of an interrupted remux if the next attempt produces no file.
        if (output.exists() && !output.delete()) throw IOException("Unable to clear stale MP4 output")
        tracks.forEachIndexed { index, track ->
            if (hls) track.prepareResume(plan.hlsRenewals?.get(index), this, stream, bandwidthLimiter)
            else track.prepareResume()
        }
        for (track in tracks) {
            RandomAccessFile(track.temp, "rw").use { file ->
                file.seek(file.length())
                suspend fun append(url: String, range: LongRange?, limit: Long, init: Boolean = false): Int {
                    val request = stream.downloadRequest(url, range)
                    val checkpoint = file.filePointer
                    return try {
                        appendMp4Resource(request, range, file, limit, bandwidthLimiter, isCancelled) { bytes, fraction ->
                            received += bytes
                            val finished = tracks.sumOf { it.nextSegmentIndex }
                            val progress = hlsSegmentDownloadProgress(
                                finished, resources, tracks.sumOf { it.temp.length() }, received,
                                System.currentTimeMillis() - started, quality, voice,
                            )
                            // Reserve the last step until both local tracks have been validated and written.
                            val part = if (init) 0f else fraction
                            onProgress(progress.copy(fraction = (finished + part) / (resources + 1)))
                        }
                    } catch (failure: Exception) {
                        // Keep only fully downloaded resources on a pause or failed range request.
                        runCatching { file.setLength(checkpoint) }.exceptionOrNull()?.let(failure::addSuppressed)
                        throw failure
                    }
                }
                track.writeRemaining { index ->
                    if (index == null) {
                        append(checkNotNull(track.plan.initUrl), track.plan.initRange, MAX_DASH_FRAGMENT_BYTES, init = true)
                    } else {
                        val segment = track.plan.segments[index]
                        val maximum = if (track.plan.initUrl == null) Int.MAX_VALUE.toLong() else MAX_DASH_FRAGMENT_BYTES
                        append(segment.url, segment.byteRange, maximum)
                    }
                }
            }
        }
        currentCoroutineContext().ensureActive()
        check(!isCancelled()) { "Download cancelled" }
        merging = true
        remux(tracks.first().temp, tracks.getOrNull(1)?.temp, output, plan.height, plan.durationUs, isCancelled)
        currentCoroutineContext().ensureActive()
        check(!isCancelled()) { "Download cancelled" }
        if (!output.isFile || !output.isCompletedDownloadFile()) throw IOException("Incomplete MP4 output")
        merging = false
        output.moveCompleteTo(target)
        completed = true
        onProgress(target.completedDownloadProgress(quality, voice))
        return target
    } finally {
        val cancelled = isCancelled() || !currentCoroutineContext().isActive
        if (completed || (cancelled && deletePartialOnCancel())) {
            target.deleteDownloadParts()
        } else if (merging && !cancelled) {
            target.deleteSegmentedParts(hls)
        } else output.delete()
    }
}

private suspend fun OkHttpClient.appendMp4Resource(
    request: Request,
    range: LongRange?,
    file: RandomAccessFile,
    maximum: Long,
    limiter: DownloadBandwidthLimiter,
    isCancelled: () -> Boolean,
    report: (Long, Float) -> Unit,
): Int {
    check(!isCancelled()) { "Download cancelled" }
    return withCancellableResponse(request) { response ->
        if (!response.isSuccessful) throw downloadHttpFailure(response.code)
        val type = response.body.contentType()
        if (type?.type == "text" || type?.subtype in listOf("json", "xml", "vnd.apple.mpegurl", "x-mpegurl") ||
            response.headers("Content-Encoding").any { !it.equals("identity", ignoreCase = true) }
        ) {
            throw IOException("Unexpected MP4 resource type or encoding")
        }
        val length = if (range != null) {
            if (response.code != 206 || parseDownloadContentRange(response.headers("Content-Range").singleOrNull()) != range) {
                throw IOException("Unexpected MP4 byte range")
            }
            range.last - range.first + 1
        } else {
            if (response.code != 200 || response.header("Content-Range") != null) {
                throw IOException("Unexpected MP4 media response " + response.code)
            }
            response.body.contentLength()
        }
        if (length > maximum || length == 0L) throw IOException("Invalid MP4 resource size")
        val input = response.body.byteStream()
        val buffer = ByteArray(64 * 1024)
        var size = 0L
        var lastReported = 0L
        while (true) {
            currentCoroutineContext().ensureActive()
            check(!isCancelled()) { "Download cancelled" }
            val count = input.read(buffer)
            if (count < 0) break
            size += count
            if (size > maximum || (length >= 0 && size > length)) throw IOException("MP4 payload exceeds expected size")
            limiter.throttle(count.toLong())
            file.write(buffer, 0, count)
            if (size - lastReported >= 512 * 1024) {
                report(size - lastReported, if (length > 0) size.toFloat() / length else 0f)
                lastReported = size
            }
        }
        if (size == 0L || (length >= 0 && size != length)) throw IOException("Incomplete MP4 payload")
        file.fd.sync()
        report(size - lastReported, 1f)
        size.toInt()
    }
}
