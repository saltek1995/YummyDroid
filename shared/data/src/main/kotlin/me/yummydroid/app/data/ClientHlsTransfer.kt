package me.yummydroid.app.data

import java.io.IOException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.Serializable

/** Only durable bytes count. The initialization map, when present, is part zero. */
@Serializable
data class HlsCheckpoint(
    val version: Int,
    val signature: String,
    val completed: Int,
    val bytes: Long,
    val total: Long,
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
        if (saved == null || saved.version != 1 || saved.signature != signature ||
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
        if (saved.bytes !in minimum..maximum) return false
        committed = saved.bytes
        completed = saved.completed
        return true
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
            if (size <= committed || size > fileLimit || size - committed > partLimit ||
                (expected != null && size - committed != expected)
            ) throw IOException("Incomplete media part")
            val checkpoint = HlsCheckpoint(1, signature, completed + 1, size, total)
            persist(checkpoint)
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
