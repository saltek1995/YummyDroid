package me.yummydroid.app.data

import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Response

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

internal suspend fun OfflineVideoTransfer.downloadDashVideo(): File {
    stream.url.toHttpUrlOrNull()?.takeIf { it.username.isEmpty() && it.password.isEmpty() && it.fragment == null }
        ?: throw IOException("Invalid DASH URL")
    ensureDownloadActive(isCancelled)
    fun cachedFile(quality: String): File? {
        val target = storage.targetFile(video, "mp4", quality)
        if (!target.isCompletedDownloadFile()) return null
        return reuseCompleted(target, quality)
    }
    // A known quality already identifies the local file. Auto still needs the MPD to choose one.
    preferredQuality.height?.let { cachedFile("${it}p") }?.let { return it }
    val dashClient = client.newBuilder().followRedirects(false).build()
    val plan = dashClient.fetchDashDownloadPlan(stream, preferredQuality)
    ensureDownloadActive(isCancelled)
    val quality = (preferredQuality.height ?: plan.height).toString() + "p"
    if (preferredQuality.height == null) cachedFile(quality)?.let { return it }
    val target = storage.targetFile(video, "mp4", quality)
    return downloadSegmentedMp4(dashClient, target, plan, quality, hls = false)
}

internal suspend fun OfflineVideoTransfer.downloadSegmentedMp4(
    mediaClient: OkHttpClient,
    target: File,
    plan: SegmentedMp4Plan,
    quality: String,
    hls: Boolean,
): File {
    ensureDownloadActive(isCancelled)
    // Reuse the segmented download checkpoint format. Only the remuxed MP4 enters the offline index.
    val picture = HlsDownloadSession(target.segmentedTrack(0, hls), plan.video, quality, voiceTitle)
    val audio = plan.audio?.let { HlsDownloadSession(target.segmentedTrack(1, hls), it, quality, voiceTitle) }
    val output = target.muxOutput(hls)
    val writer = Mp4TrackWriter(mediaClient, stream, bandwidthLimiter, isCancelled)
    var stage = Mp4Stage.Download
    try {
        // Never publish the output of an interrupted remux if the next attempt produces no file.
        output.deleteIfPresent("Unable to clear stale MP4 output")
        writer.download(picture, audio, hls, plan.hlsRenewals, onProgress)
        ensureDownloadActive(isCancelled)
        stage = Mp4Stage.Remux
        remux(picture.temp, audio?.temp, output, plan.height, plan.durationUs, isCancelled)
        ensureDownloadActive(isCancelled)
        if (!output.isCompletedDownloadFile()) throw IOException("Incomplete MP4 output")
        stage = Mp4Stage.Publish
        output.moveCompleteTo(target)
        stage = Mp4Stage.Complete
        onProgress(target.completedDownloadProgress(quality, voiceTitle))
        return target
    } finally {
        val cancelled = isCancelled() || !currentCoroutineContext().isActive
        stage.cleanup(target, output, hls, cancelled, deletePartialOnCancel)
    }
}

private enum class Mp4Stage {
    Download, Remux, Publish, Complete;

    fun cleanup(target: File, output: File, hls: Boolean, cancelled: Boolean, deletePartialOnCancel: () -> Boolean) {
        when {
            this == Complete -> target.deleteDownloadParts()
            cancelled -> cleanupCancelled(target, output, deletePartialOnCancel())
            // A failed remux invalidates the tracks. A failed move can retry with the same tracks.
            this == Remux -> target.deleteSegmentedParts(hls)
            else -> output.delete()
        }
    }

    private fun cleanupCancelled(target: File, output: File, discard: Boolean) {
        if (discard) target.deleteDownloadParts() else output.delete()
    }
}

private suspend fun ensureDownloadActive(isCancelled: () -> Boolean) {
    currentCoroutineContext().ensureActive()
    check(!isCancelled()) { "Download cancelled" }
}

private class Mp4TrackWriter(
    private val client: OkHttpClient,
    private val stream: ResolvedVideoStream,
    private val limiter: DownloadBandwidthLimiter,
    private val isCancelled: () -> Boolean,
) {
    private val started = System.currentTimeMillis()
    private val buffer = ByteArray(64 * 1024)

    suspend fun download(
        video: HlsDownloadSession,
        audio: HlsDownloadSession?,
        hls: Boolean,
        renewals: HlsTrackRenewals?,
        onProgress: (DownloadProgressInfo) -> Unit,
    ) {
        if (hls) {
            video.prepareResume(renewals?.get(0), client, stream, limiter)
            audio?.prepareResume(renewals?.get(1), client, stream, limiter)
        } else {
            video.prepareResume()
            audio?.prepareResume()
        }
        val resources = video.plan.segments.size + (audio?.plan?.segments?.size ?: 0)
        // Reserve the last step until both local tracks have been validated and written.
        val progress = SegmentDownloadProgress(resources + 1, video.qualityTitle, video.voiceTitle)
        val restored = video.committedBytes + (audio?.committedBytes ?: 0L)
        var received = 0L
        fun report(bytes: Long, fraction: Float) {
            received += bytes
            val finished = video.nextSegmentIndex + (audio?.nextSegmentIndex ?: 0)
            val elapsed = System.currentTimeMillis() - started
            onProgress(progress.snapshot(finished + fraction, restored + received, received, elapsed))
        }
        writeTrack(video, ::report)
        if (audio != null) writeTrack(audio, ::report)
    }

    private suspend fun writeTrack(track: HlsDownloadSession, report: (Long, Float) -> Unit) {
        RandomAccessFile(track.temp, "rw").use { file ->
            file.seek(file.length())
            val plan = track.plan
            val maximum = if (plan.initUrl == null) Int.MAX_VALUE.toLong() else MAX_DASH_FRAGMENT_BYTES
            track.writeRemaining { index ->
                if (index == null) {
                    appendMp4Resource(file, checkNotNull(plan.initUrl), plan.initRange, MAX_DASH_FRAGMENT_BYTES) { bytes, _ ->
                        report(bytes, 0f)
                    }
                } else {
                    val segment = plan.segments[index]
                    appendMp4Resource(file, segment.url, segment.byteRange, maximum, report)
                }
            }
        }
    }

    private suspend fun appendMp4Resource(
        file: RandomAccessFile,
        url: String,
        range: LongRange?,
        maximum: Long,
        report: (Long, Float) -> Unit,
    ): Int {
        val request = stream.downloadRequest(url, range)
        val checkpoint = file.filePointer
        return try {
            check(!isCancelled()) { "Download cancelled" }
            client.withCancellableResponse(request) { response ->
                response.validateMp4Response()
                val payload = Mp4Payload(response.mp4ResourceLength(range), maximum, report)
                writePayload(response, file, payload)
            }
        } catch (failure: Exception) {
            // Keep only fully downloaded resources on a pause or failed range request.
            runCatching { file.setLength(checkpoint) }.exceptionOrNull()?.let(failure::addSuppressed)
            throw failure
        }
    }

    private suspend fun writePayload(
        response: Response,
        file: RandomAccessFile,
        payload: Mp4Payload,
    ): Int {
        val input = response.body.byteStream()
        while (true) {
            ensureDownloadActive(isCancelled)
            val count = input.read(buffer)
            if (count < 0) break
            payload.checkCapacity(count)
            limiter.throttle(count.toLong())
            file.write(buffer, 0, count)
            payload.record(count)
        }
        return payload.finish(file)
    }
}

private class Mp4Payload(
    private val length: Long,
    maximum: Long,
    private val report: (Long, Float) -> Unit,
) {
    private val allowed = if (length < 0L) 1L..maximum else length..length
    private var size = 0L
    private var lastReported = 0L

    init {
        if (length > maximum || length == 0L) throw IOException("Invalid MP4 resource size")
    }

    fun checkCapacity(count: Int) {
        if (size + count > allowed.last) throw IOException("MP4 payload exceeds expected size")
    }

    fun record(count: Int) {
        size += count
        if (size - lastReported >= 512 * 1024) {
            report(size - lastReported, if (length > 0) size.toFloat() / length else 0f)
            lastReported = size
        }
    }

    fun finish(file: RandomAccessFile): Int {
        if (size !in allowed) throw IOException("Incomplete MP4 payload")
        file.fd.sync()
        report(size - lastReported, 1f)
        return size.toInt()
    }
}

private fun Response.validateMp4Response() {
    if (!isSuccessful) throw downloadHttpFailure(code)
    if (hasUnexpectedMp4Type() || headers("Content-Encoding").any { !it.equals("identity", ignoreCase = true) }) {
        throw IOException("Unexpected MP4 resource type or encoding")
    }
}

private fun Response.hasUnexpectedMp4Type(): Boolean {
    val type = body.contentType()
    return type?.type == "text" || type?.subtype in listOf("json", "xml", "vnd.apple.mpegurl", "x-mpegurl")
}

private fun Response.mp4ResourceLength(range: LongRange?): Long {
    if (range != null) return validatedMp4RangeLength(range)
    if (code != 200 || header("Content-Range") != null) throw IOException("Unexpected MP4 media response $code")
    return body.contentLength()
}

private fun Response.validatedMp4RangeLength(range: LongRange): Long {
    if (code != 206 || parseDownloadContentRange(headers("Content-Range").singleOrNull()) != range) {
        throw IOException("Unexpected MP4 byte range")
    }
    return range.last - range.first + 1
}
