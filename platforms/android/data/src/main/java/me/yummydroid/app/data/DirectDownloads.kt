package me.yummydroid.app.data

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import okhttp3.OkHttpClient
import okhttp3.Response

// DirectDownloadSession
internal class DirectDownloadSession(
    val target: File,
    val qualityTitle: String,
    val voiceTitle: String,
    val temp: File = target.partFile(),
    private val startedAtMs: Long = System.currentTimeMillis(),
    private val nowMs: () -> Long = System::currentTimeMillis,
) {
    private var downloadedBytes = 0L

    fun progressAfterRead(
        readBytes: Long,
        readTotal: Long,
        totalBytes: Long,
    ): DownloadProgressInfo {
        downloadedBytes += readBytes
        val elapsedMs = (nowMs() - startedAtMs).coerceAtLeast(1L)
        val speed = (downloadedBytes * 1000L / elapsedMs).coerceAtLeast(0L)
        val fraction = if (totalBytes > 0L) {
            (readTotal.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f)
        } else {
            0f
        }
        return DownloadProgressInfo(
            fraction = fraction,
            downloadedBytes = readTotal,
            totalBytes = totalBytes,
            bytesPerSecond = speed,
            qualityTitle = qualityTitle,
            voiceTitle = voiceTitle,
        )
    }
}

// DirectVideoDownload
internal fun VideoVariant.downloadVoiceTitle(): String {
    return matchingDisplayVoiceTitle
}

internal fun File.isCompletedDownloadFile(): Boolean {
    // DASH checks its temporary mux output before moving it to the final media name.
    return isFile && isCompletedVideoSize(length()) && !extension.equals("m3u8", ignoreCase = true)
}

internal suspend fun YummyAnimeRepository.downloadDirectVideo(
    storage: OfflineAnimeStorage,
    video: VideoVariant,
    stream: ResolvedVideoStream,
    preferredQuality: PreferredQuality,
    onProgress: (DownloadProgressInfo) -> Unit,
    isCancelled: () -> Boolean,
    deletePartialOnCancel: () -> Boolean,
    bandwidthLimiter: DownloadBandwidthLimiter,
): File {
    stream.downloadQualityInfo().requireExact(preferredQuality)
    val qualityTitle = stream.qualityTitle()
    val target = storage.targetFile(video, stream.directDownloadExtension(), qualityTitle.ifBlank { "auto" })
    val voiceTitle = video.downloadVoiceTitle()
    if (target.isCompletedDownloadFile() && target.hasDirectHeader(target.extension, target.length())) {
        onProgress(target.completedDownloadProgress(target.downloadQualityTitle(), voiceTitle))
        return target
    }
    return downloadDirectVideoRuntime(
        target = target,
        stream = stream,
        qualityTitle = qualityTitle,
        voiceTitle = voiceTitle,
        onProgress = onProgress,
        isCancelled = isCancelled,
        deletePartialOnCancel = deletePartialOnCancel,
        bandwidthLimiter = bandwidthLimiter,
    )
}

internal fun File.completedDownloadProgress(
    qualityTitle: String,
    voiceTitle: String,
): DownloadProgressInfo {
    val completedBytes = length().coerceAtLeast(0L)
    return DownloadProgressInfo(
        fraction = 1f,
        downloadedBytes = completedBytes,
        totalBytes = completedBytes,
        bytesPerSecond = 0L,
        qualityTitle = qualityTitle,
        voiceTitle = voiceTitle,
    )
}

// DirectVideoDownloadAttempt
internal suspend fun YummyAnimeRepository.downloadDirectVideoAttempt(
    session: DirectDownloadSession,
    stream: ResolvedVideoStream,
    onProgress: (DownloadProgressInfo) -> Unit,
    isCancelled: () -> Boolean,
    bandwidthLimiter: DownloadBandwidthLimiter,
): Boolean = downloadClient.downloadDirectVideoAttempt(session, stream, onProgress, isCancelled, bandwidthLimiter)

internal suspend fun OkHttpClient.downloadDirectVideoAttempt(
    session: DirectDownloadSession,
    stream: ResolvedVideoStream,
    onProgress: (DownloadProgressInfo) -> Unit,
    isCancelled: () -> Boolean,
    bandwidthLimiter: DownloadBandwidthLimiter,
): Boolean {
    check(!isCancelled()) { "Download cancelled" }
    val transfer = ClientDirectTransfer(
        stream.url, stream.headers, session.readDirectDownloadIdentity(), session.target.extension,
    )
    val result = transfer.download(
        client = this,
        discard = session::discardDirectDownloadPartial,
        partialSize = session.temp::length,
        partialHeader = { session.temp.inputStream().use { it.directVideoHeader() } },
    ) { response, plan ->
        if (plan.startingBytes == 0L || plan.totalBytes != transfer.saved?.total) {
            plan.checkpoint?.let { checkpoint ->
                session.directDownloadIdentityFile().writeText(
                    "${checkpoint.request}\n${checkpoint.etag}\n${checkpoint.resource}\n${checkpoint.total}",
                )
            }
        }
        response.writeDirectDownloadBody(session, plan, onProgress, isCancelled, bandwidthLimiter)
    }
    check(!isCancelled()) { "Download cancelled" }
    session.temp.moveCompleteTo(session.target)
    session.directDownloadIdentityFile().delete()
    return !result.alreadyComplete
}

// DirectVideoDownloadEntry
internal suspend fun YummyAnimeRepository.downloadDirectVideoRuntime(
    target: File,
    stream: ResolvedVideoStream,
    qualityTitle: String,
    voiceTitle: String,
    onProgress: (DownloadProgressInfo) -> Unit,
    isCancelled: () -> Boolean,
    deletePartialOnCancel: () -> Boolean,
    bandwidthLimiter: DownloadBandwidthLimiter,
): File {
    val session = DirectDownloadSession(target, qualityTitle, voiceTitle)
    val shouldReportCompletion = try {
        downloadDirectVideoAttempt(session, stream, onProgress, isCancelled, bandwidthLimiter)
    } catch (failure: Exception) {
        if (isDirectDownloadCancelled(failure, isCancelled) && deletePartialOnCancel()) {
            session.discardDirectDownloadPartial()
        }
        throw failure
    }
    if (shouldReportCompletion) {
        onProgress(target.completedDownloadProgress(qualityTitle, voiceTitle))
    }
    return target
}

private fun DirectDownloadSession.directDownloadIdentityFile() = File(temp.parentFile, "${temp.name}.identity")

private fun DirectDownloadSession.discardDirectDownloadPartial() {
    // Invalidate first: failed deletion must never leave reusable metadata for old bytes.
    val metadata = directDownloadIdentityFile()
    if (metadata.exists() && !metadata.delete()) throw IOException("Cannot remove download identity")
    if (temp.exists() && !temp.delete()) throw IOException("Cannot remove partial download")
}

private fun DirectDownloadSession.readDirectDownloadIdentity(): DirectTransferCheckpoint? {
    val lines = try {
        directDownloadIdentityFile().readLines()
    } catch (_: IOException) {
        return null
    }
    // Older identities contain the two fingerprints and the ETag, without an expected size.
    val total = when (lines.size) {
        3 -> -1L
        4 -> lines[3].toLongOrNull() ?: return null
        else -> return null
    }
    if (!temp.isFile || !temp.hasDirectHeader(target.extension, total)) return null
    return DirectTransferCheckpoint(1, lines[0], lines[2], lines[1], total, temp.length())
}

private fun File.hasDirectHeader(extension: String, total: Long): Boolean =
    inputStream().use { hasDirectVideoHeader(it.directVideoHeader(), total, extension) }

private fun isDirectDownloadCancelled(
    throwable: Throwable,
    isCancelled: () -> Boolean,
): Boolean = isCancelled() || throwable.message.equals("Download cancelled", ignoreCase = true)

// DirectVideoResponseWriter
private suspend fun Response.writeDirectDownloadBody(
    session: DirectDownloadSession,
    plan: DirectTransferPlan,
    onProgress: (DownloadProgressInfo) -> Unit,
    isCancelled: () -> Boolean,
    bandwidthLimiter: DownloadBandwidthLimiter,
): Long = FileOutputStream(session.temp, plan.startingBytes > 0L).use { output ->
    body.byteStream().use { input ->
        plan.copyBody(
            input = input,
            isCancelled = isCancelled,
            write = { buffer, count ->
                bandwidthLimiter.throttle(count.toLong())
                output.write(buffer, 0, count)
            },
            onProgress = { count, written ->
                onProgress(session.progressAfterRead(count.toLong(), written, plan.totalBytes))
            },
        )
    }
}
