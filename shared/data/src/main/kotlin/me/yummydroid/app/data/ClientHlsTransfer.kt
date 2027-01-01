package me.yummydroid.app.data

import java.io.IOException
import java.nio.channels.FileChannel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.Serializable
import okhttp3.OkHttpClient

/** Only durable bytes count. The initialization map, when present, is part zero. */
@Serializable
data class HlsCheckpoint(
    val version: Int,
    val signature: String,
    val completed: Int,
    val bytes: Long,
    val total: Long,
    val continuity: HlsContinuity? = null,
)

/** One cursor for segmented video and audio. Storage owns truncation and atomic checkpoint writes. */
class ClientHlsTransfer private constructor(
    val signature: String,
    private val parts: Int,
    private val hasInit: Boolean,
    private val partLimit: Long,
    private val fileLimit: Long,
    private val rangeAt: (Int) -> LongRange?,
) {
    constructor(plan: OfflineHlsPlan, partLimit: Long, fileLimit: Long) : this(
        plan.signature, plan.parts.size, plan.fragmentedMp4, partLimit, fileLimit, { plan.parts[it].range },
    )

    constructor(plan: HlsSingleFilePlan) : this(
        plan.signature(), plan.segments.size + (if (plan.initUrl == null) 0 else 1), plan.initUrl != null,
        Int.MAX_VALUE.toLong(), Long.MAX_VALUE,
        { index ->
            val media = index - if (plan.initUrl == null) 0 else 1
            if (media < 0) plan.initRange else {
                val segment = plan.segments[media]
                // The input range can differ from the size written to disk.
                segment.byteRange.takeIf { segment.encryption == null }
            }
        },
    )

    private val offset = if (hasInit) 1 else 0
    private var completed = 0
    private var continuity: HlsContinuity? = null
    var committed = 0L
        private set
    val nextSegmentIndex get() = mediaCount(completed)
    fun mediaCount(completedParts: Int): Int = (completedParts - offset).coerceAtLeast(0)
    val needsInit get() = hasInit && completed == 0
    val total: Long

    init {
        if (parts <= offset || fileLimit <= 0L || partLimit <= 0L) throw IOException("Empty media plan")
        var sum = 0L
        var known = true
        for (index in 0 until parts) {
            val size = length(index)
            if (size == null) known = false else {
                if (size > fileLimit - sum) throw IOException("Media size limit exceeded")
                sum += size
            }
        }
        total = if (known) sum else -1L
    }

    private fun length(index: Int): Long? {
        val range = rangeAt(index) ?: return null
        if (range.first < 0 || range.last < range.first || range.last - range.first >= partLimit) {
            throw IOException("Invalid media range")
        }
        return range.last - range.first + 1
    }

    /** Legacy line records count media segments separately from the initialization map. */
    fun legacyCheckpoint(initWritten: Boolean, segments: Int, bytes: Long): HlsCheckpoint? {
        if (!initWritten || segments !in 0..(parts - offset)) return null
        return HlsCheckpoint(1, signature, segments + offset, bytes, total)
    }

    fun restore(saved: HlsCheckpoint?, actualSize: Long): Boolean {
        completed = 0
        committed = 0
        continuity = null
        if (saved == null || saved.signature != signature || !validPrefix(saved, actualSize)) return false
        committed = saved.bytes
        completed = saved.completed
        continuity = saved.continuity?.takeIf { it.validFor(saved) }
        return true
    }

    private fun validPrefix(saved: HlsCheckpoint, actualSize: Long): Boolean {
        if (saved.version != 1 ||
            saved.completed !in 1..parts || saved.total != total ||
            saved.bytes !in 1L..minOf(actualSize, fileLimit)
        ) return false
        var minimum = 0L
        var maximum = 0L
        for (index in 0 until saved.completed) {
            val length = length(index)
            minimum += length ?: 1L
            maximum += minOf(length ?: partLimit, fileLimit - maximum)
        }
        return saved.bytes in minimum..maximum
    }

    private fun restoreUnchanged(saved: HlsCheckpoint?, actualSize: Long, renewal: HlsRenewal?): Boolean {
        val knownIdentity = saved?.continuity?.identity
        if (knownIdentity != null && renewal != null && knownIdentity != renewal.identity) return false
        if (restore(saved, actualSize)) return true
        // A temporary loss of provider metadata does not prove that the file changed.
        // Leave the durable checkpoint intact until a fresh session can verify it.
        if (renewal == null && saved?.hasVerifiablePrefix(actualSize) == true) {
            throw IOException("Cannot verify the renewed HLS playlist")
        }
        return false
    }

    private fun HlsCheckpoint.hasVerifiablePrefix(actualSize: Long): Boolean =
        continuity != null && version == 1 && completed >= 2 && bytes in 1L..actualSize && continuity.validFor(this)

    /** Storage must not truncate or replace the old prefix until verification returns. */
    suspend fun restoreForDownload(
        saved: HlsCheckpoint?,
        actualSize: Long,
        renewal: HlsRenewal?,
        client: OkHttpClient,
        stream: ResolvedVideoStream,
        limiter: DownloadBandwidthLimiter,
        openPartial: () -> FileChannel,
    ): Boolean {
        if (restoreUnchanged(saved, actualSize, renewal)) return true
        val compatible = renewal?.takeIf { hasInit && it.parts.size == parts }
        if (compatible != null && saved != null && saved.continuity?.identity == compatible.identity &&
            validPrefix(saved, actualSize)
        ) {
            val matches = compatible.matchesPrefix(saved, client, stream, limiter, openPartial)
            currentCoroutineContext().ensureActive()
            if (matches) return restore(saved.copy(signature = signature), actualSize)
        }
        restore(null, 0)
        continuity = compatible?.let { HlsContinuity(it.identity, 0, 0, 0) }
        return false
    }

    /** Append returns the new file length. Publish progress only after persisting the corresponding prefix. */
    suspend fun writeRemaining(
        append: suspend (part: Int, committed: Long) -> Long,
        persist: (HlsCheckpoint) -> Unit,
        onCommit: (HlsCheckpoint) -> Unit = {},
    ): Long {
        while (completed < parts) {
            currentCoroutineContext().ensureActive()
            val size = append(completed, committed)
            val expected = length(completed)
            if (size <= committed || size > fileLimit) throw IOException("Incomplete media part")
            val partSize = size - committed
            if (partSize > partLimit || (expected != null && partSize != expected)) {
                throw IOException("Incomplete media part")
            }
            val checkpoint = HlsCheckpoint(1, signature, completed + 1, size, total, continuity?.after(completed, committed, size))
            persist(checkpoint)
            continuity = checkpoint.continuity
            committed = size
            completed++
            onCommit(checkpoint)
        }
        currentCoroutineContext().ensureActive()
        return committed
    }

    fun requireComplete(actualSize: Long) {
        if (completed != parts || actualSize != committed) throw IOException("Incomplete media file")
    }
}
