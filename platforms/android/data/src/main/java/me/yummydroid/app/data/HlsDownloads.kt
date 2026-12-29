package me.yummydroid.app.data

import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.RandomAccessFile
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

// FileSize
fun File.totalSizeBytes(): Long {
    return runCatching {
        when {
            !exists() -> 0L
            isFile -> length().coerceAtLeast(0L)
            isDirectory -> listFiles().orEmpty().sumOf { child -> child.totalSizeBytes() }
            else -> 0L
        }
    }.getOrDefault(0L)
}

// HlsDownloadPlanResolver
internal data class ResolvedHlsDownloadPlan(
    val plan: HlsSingleFilePlan,
    val qualityTitle: String,
)

internal suspend fun YummyAnimeRepository.resolveHlsDownloadPlan(
    stream: ResolvedVideoStream,
    preferredQuality: PreferredQuality,
): ResolvedHlsDownloadPlan {
    val mediaPlaylist = downloadClient.downloadMediaPlaylist(stream, preferredQuality)
    val selectedVariant = mediaPlaylist.variant
    val plan = mediaPlaylist.text.toHlsSingleFilePlan(mediaPlaylist.url, selectedVariant?.bandwidth ?: 0)
    if (plan.segments.isEmpty()) {
        throw IOException("HLS playlist does not contain segments to download")
    }
    return ResolvedHlsDownloadPlan(
        plan = plan,
        qualityTitle = selectedVariant?.qualityTitle() ?: stream.qualityTitle(),
    )
}

// HlsDownloadProgress
internal fun hlsSegmentDownloadProgress(
    nextSegmentIndex: Int,
    segmentCount: Int,
    downloadedBytes: Long,
    sessionDownloadedBytes: Long,
    elapsedMs: Long,
    qualityTitle: String,
    voiceTitle: String,
): DownloadProgressInfo {
    val speed = (sessionDownloadedBytes * 1000L / elapsedMs.coerceAtLeast(1L)).coerceAtLeast(0L)
    val fraction = if (segmentCount > 0) {
        (nextSegmentIndex.toFloat() / segmentCount.toFloat()).coerceIn(0f, 1f)
    } else {
        0f
    }
    return DownloadProgressInfo(
        fraction = fraction,
        downloadedBytes = downloadedBytes,
        totalBytes = -1L,
        bytesPerSecond = speed,
        qualityTitle = qualityTitle,
        voiceTitle = voiceTitle,
    )
}

// HlsDownloadSession
internal class HlsDownloadSession(
    val target: File,
    val plan: HlsSingleFilePlan,
    val qualityTitle: String,
    val voiceTitle: String,
    private val startedAtMs: Long = System.currentTimeMillis(),
    private val nowMs: () -> Long = System::currentTimeMillis,
) {
    val temp: File = target.partFile()
    private val stateFile = temp.hlsStateFile()
    private val transfer = ClientHlsTransfer(plan)
    private var startBytes = 0L
    val nextSegmentIndex get() = transfer.nextSegmentIndex

    fun prepareResume() {
        val saved = stateFile.readHlsResumeState(transfer.signature)?.let {
            transfer.legacyCheckpoint(it.initWritten, it.nextSegmentIndex, it.committedBytes)
        }
        val resume = transfer.restore(saved, if (temp.isFile) temp.length() else 0L)
        startBytes = transfer.committed
        if (temp.exists()) RandomAccessFile(temp, "rw").use { it.setLength(startBytes) }
        if (!resume) stateFile.delete()
    }

    fun pendingInitUrl(): String? = plan.initUrl?.takeIf { transfer.needsInit }

    /** A null index denotes the initialization map. Return only after the output is durable. */
    suspend fun writeRemaining(
        onProgress: (DownloadProgressInfo) -> Unit = {},
        append: suspend (mediaIndex: Int?) -> Int,
    ) {
        transfer.writeRemaining(
            append = { _, prefix ->
                val bytes = append(if (transfer.needsInit) null else nextSegmentIndex)
                val size = temp.length()
                if (size - prefix != bytes.toLong()) throw IOException("Incomplete media write")
                size
            },
            persist = { saved ->
                stateFile.writeHlsResumeState(saved.signature, true, transfer.mediaCount(saved.completed), saved.bytes)
            },
            onCommit = { saved ->
                if (nextSegmentIndex > 0) onProgress(hlsSegmentDownloadProgress(
                    nextSegmentIndex, plan.segments.size, saved.bytes, saved.bytes - startBytes,
                    nowMs() - startedAtMs, qualityTitle, voiceTitle,
                ))
            },
        )
        requireComplete()
    }

    fun requireComplete() = transfer.requireComplete(temp.length())

    fun complete() {
        requireComplete()
        temp.moveCompleteTo(target)
        stateFile.delete()
    }

    fun deletePartial() {
        temp.delete()
        stateFile.delete()
    }
}

// HlsDownloadWriter
internal suspend fun YummyAnimeRepository.writeHlsDownload(
    session: HlsDownloadSession,
    stream: ResolvedVideoStream,
    onProgress: (DownloadProgressInfo) -> Unit,
    isCancelled: () -> Boolean,
    bandwidthLimiter: DownloadBandwidthLimiter,
) {
    val keyCache = mutableMapOf<String, ByteArray>()
    FileOutputStream(session.temp, true).use { output ->
        session.writeRemaining(onProgress) { index ->
            check(!isCancelled()) { "Download cancelled" }
            val payload = if (index == null) {
                downloadUrlBytes(checkNotNull(session.plan.initUrl), stream, bandwidthLimiter, session.plan.initRange)
            } else {
                downloadHlsSegmentPayload(session.plan.segments[index], index, session.plan, stream, keyCache, bandwidthLimiter)
            }
            output.write(payload)
            output.flush()
            output.fd.sync()
            payload.size
        }
    }
}

private suspend fun YummyAnimeRepository.downloadHlsSegmentPayload(
    segment: HlsMediaSegment,
    index: Int,
    plan: HlsSingleFilePlan,
    stream: ResolvedVideoStream,
    keyCache: MutableMap<String, ByteArray>,
    bandwidthLimiter: DownloadBandwidthLimiter,
): ByteArray {
    val bytes = downloadUrlBytes(segment.url, stream, bandwidthLimiter, segment.byteRange)
    val encryption = segment.encryption ?: return bytes
    return decryptHlsSegment(
        bytes = bytes,
        encryption = encryption,
        sequenceNumber = plan.mediaSequence + index,
        stream = stream,
        keyCache = keyCache,
        bandwidthLimiter = bandwidthLimiter,
    )
}

internal suspend fun YummyAnimeRepository.decryptHlsSegment(
    bytes: ByteArray,
    encryption: HlsEncryption,
    sequenceNumber: Long,
    stream: ResolvedVideoStream,
    keyCache: MutableMap<String, ByteArray>,
    bandwidthLimiter: DownloadBandwidthLimiter,
): ByteArray {
    if (!encryption.method.equals("AES-128", ignoreCase = true)) {
        throw IOException("HLS ${encryption.method} is not supported for offline downloading")
    }
    val keyUrl = encryption.keyUrl ?: throw IOException("HLS encryption key was not found")
    val key = keyCache[keyUrl] ?: downloadUrlBytes(keyUrl, stream, bandwidthLimiter).also { keyCache[keyUrl] = it }
    if (key.size != 16) throw IOException("Invalid HLS encryption key")
    val iv = encryption.iv ?: sequenceNumber.toAesIv()
    val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
    cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
    return cipher.doFinal(bytes)
}

// HlsResourceDownload
internal suspend fun YummyAnimeRepository.downloadUrlBytes(
    url: String,
    stream: ResolvedVideoStream,
    bandwidthLimiter: DownloadBandwidthLimiter,
    byteRange: LongRange? = null,
): ByteArray {
    val request = stream.downloadRequest(url, byteRange)
    return downloadClient.withCancellableResponse(request) { response ->
        if (!response.isSuccessful) throw downloadHttpFailure(response.code)
        val body = response.body
        val expectedBytes = byteRange?.let { range ->
            val received = try {
                parseDownloadContentRange(response.header("Content-Range"))
            } catch (failure: IOException) {
                throw InvalidHlsRangeResponse(failure)
            }
            if (response.code != 206 || received != range) {
                throw InvalidHlsRangeResponse()
            }
            range.last - range.first + 1
        }
        body.byteStream().use { input ->
            input.readBytes(bandwidthLimiter, expectedBytes)
        }
    }
}

private class InvalidHlsRangeResponse(cause: IOException? = null) :
    IOException("HLS server returned an unexpected byte range", cause)

private suspend fun InputStream.readBytes(
    bandwidthLimiter: DownloadBandwidthLimiter,
    expectedBytes: Long?,
): ByteArray = ByteArrayOutputStream().use { output ->
    val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
    while (true) {
        val read = read(buffer)
        if (read <= 0) break
        if (expectedBytes != null && output.size().toLong() + read > expectedBytes) throw InvalidHlsRangeResponse()
        bandwidthLimiter.throttle(read.toLong())
        output.write(buffer, 0, read)
    }
    if (expectedBytes != null && output.size().toLong() != expectedBytes) throw EOFException("Incomplete HLS byte range")
    output.toByteArray()
}

// HlsVideoDownloadEntry
internal suspend fun YummyAnimeRepository.downloadHlsAsSingleVideoFile(
    storage: OfflineAnimeStorage,
    video: VideoVariant,
    stream: ResolvedVideoStream,
    preferredQuality: PreferredQuality,
    onProgress: (DownloadProgressInfo) -> Unit,
    isCancelled: () -> Boolean,
    deletePartialOnCancel: () -> Boolean,
    bandwidthLimiter: DownloadBandwidthLimiter,
): File {
    val resolved = resolveHlsDownloadPlan(stream, preferredQuality)
    val startedAtMs = System.currentTimeMillis()
    val voiceTitle = video.downloadVoiceTitle()
    val target = storage.targetFile(
        video,
        resolved.plan.outputExtension,
        resolved.qualityTitle.ifBlank { "auto" },
    )
    if (target.isCompletedDownloadFile()) {
        onProgress(target.completedDownloadProgress(target.downloadQualityTitle(), voiceTitle))
        return target
    }

    val session = HlsDownloadSession(
        target = target,
        plan = resolved.plan,
        qualityTitle = resolved.qualityTitle,
        voiceTitle = voiceTitle,
        startedAtMs = startedAtMs,
    )
    session.prepareResume()
    runHlsDownloadSession(
        session = session,
        stream = stream,
        onProgress = onProgress,
        isCancelled = isCancelled,
        deletePartialOnCancel = deletePartialOnCancel,
        bandwidthLimiter = bandwidthLimiter,
    )

    onProgress(target.completedDownloadProgress(resolved.qualityTitle, voiceTitle))
    return target
}

private suspend fun YummyAnimeRepository.runHlsDownloadSession(
    session: HlsDownloadSession,
    stream: ResolvedVideoStream,
    onProgress: (DownloadProgressInfo) -> Unit,
    isCancelled: () -> Boolean,
    deletePartialOnCancel: () -> Boolean,
    bandwidthLimiter: DownloadBandwidthLimiter,
) {
    try {
        writeHlsDownload(session, stream, onProgress, isCancelled, bandwidthLimiter)
        session.complete()
    } catch (throwable: Throwable) {
        handleHlsDownloadFailure(throwable, session, isCancelled, deletePartialOnCancel)
    }
}

private fun handleHlsDownloadFailure(
    throwable: Throwable,
    session: HlsDownloadSession,
    isCancelled: () -> Boolean,
    deletePartialOnCancel: () -> Boolean,
): Nothing {
    throwable.throwIfCancellation()
    val cancelled = isCancelled() || throwable.message.equals("Download cancelled", ignoreCase = true)
    if (cancelled && deletePartialOnCancel()) session.deletePartial()
    throw throwable
}

// VideoDownloadFiles
internal fun ResolvedVideoStream.withSourceSubtitleVideo(video: VideoVariant): ResolvedVideoStream {
    val sourceKey = video.matchingSourceKey.takeIf { it.isNotBlank() && hasResolvedSubtitles } ?: return this
    return copy(sourceSubtitleSourceKeys = sourceSubtitleSourceKeys + sourceKey)
}

internal fun File.partFile(): File {
    return File(parentFile, "$name.part")
}

internal fun File.hlsStateFile(): File {
    return File(parentFile, "$name.state")
}

internal data class HlsResumeState(
    val initWritten: Boolean,
    val nextSegmentIndex: Int,
    val committedBytes: Long,
)

internal fun File.readHlsResumeState(signature: String): HlsResumeState? {
    if (!exists()) return null
    val lines = runCatching { readLines() }.getOrNull() ?: return null
    val stored = lines.firstOrNull() ?: return null
    // Older checkpoints contain the original (unhashed) playlist signature.
    if (stored != signature && stored.checkpointSignature() != signature) return null
    return HlsResumeState(
        initWritten = lines.getOrNull(1)?.toBooleanStrictOrNull() ?: return null,
        nextSegmentIndex = lines.getOrNull(2)?.toIntOrNull()?.takeIf { it >= 0 } ?: return null,
        committedBytes = lines.getOrNull(3)?.toLongOrNull()?.takeIf { it >= 0L } ?: return null,
    )
}

internal fun File.writeHlsResumeState(
    signature: String,
    initWritten: Boolean,
    nextSegmentIndex: Int,
    committedBytes: Long,
) {
    parentFile?.mkdirs()
    writeTextAtomically(
        listOf(signature, initWritten.toString(), nextSegmentIndex.toString(), committedBytes.toString())
            .joinToString("\n"),
    )
}

internal fun File.moveCompleteTo(target: File) {
    target.replaceAtomicallyWith(this)
}

internal fun String.parseContentRangeTotal(): Long? {
    return substringAfter('/', "")
        .takeIf { it.isNotBlank() && it != "*" }
        ?.toLongOrNull()
}

internal fun ResolvedVideoStream.qualityTitle(): String {
    return selectedVideoHeight?.takeIf { it > 0 }?.let { "${it}p" }
        ?: maxVideoHeight?.takeIf { it > 0 }?.let { "${it}p" }
        ?: url.detectDownloadQualityHeight()?.let { "${it}p" }
        ?: ""
}

internal fun HlsVariant.qualityTitle(): String {
    return height.validVideoQualityHeight()?.let { "${it}p" }.orEmpty()
}

fun List<VideoVariant>.downloadVoiceOptions(selectedVideo: VideoVariant?): List<VideoVariant> {
    val siteVoiceOrder = siteVoiceOrderIndex()
    return groupBy { it.downloadPlanVoiceKey }
        .values
        .mapNotNull { group ->
            group.minWithOrNull(
                compareBy<VideoVariant> { if (selectedVideo != null && it.groupKey == selectedVideo.groupKey) 0 else 1 }
                    .thenBy { it.providerRank }
                    .thenByDescending { it.isOfflineAvailable }
                    .thenBy { it.index }
                    .thenBy { it.id },
            )
        }
        .sortedWith(
            compareBy<VideoVariant> {
                if (selectedVideo != null && it.downloadPlanVoiceKey == selectedVideo.downloadPlanVoiceKey) 0 else 1
            }
                .thenBy { siteVoiceOrder[it.downloadPlanVoiceKey] ?: Int.MAX_VALUE }
                .thenBy { it.downloadPlanVoiceTitle },
        )
}

fun VideoVariant.downloadVoiceEpisodeCount(videos: List<VideoVariant>): Int {
    return videos
        .asSequence()
        .filter { it.downloadPlanVoiceKey == downloadPlanVoiceKey }
        .map { it.matchingEpisodeKey }
        .distinct()
        .count()
        .coerceAtLeast(1)
}

fun VideoVariant.downloadedVoiceEpisodeCount(videos: List<VideoVariant>): Int {
    return downloadedEpisodeCountForVoice(videos)
}

fun VideoVariant.downloadedQualityEpisodeCount(
    videos: List<VideoVariant>,
    quality: PreferredQuality,
): Int {
    return videos
        .asSequence()
        .filter { it.downloadPlanVoiceKey == downloadPlanVoiceKey }
        .filter { candidate -> candidate.hasDownloadedQuality(quality) }
        .map { it.matchingEpisodeKey }
        .distinct()
        .count()
}
