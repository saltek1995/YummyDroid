package me.yummydroid.app

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import me.yummydroid.app.data.PreferredQuality
import me.yummydroid.app.data.VideoVariant

enum class DownloadTaskInterruption { Cancelled, Paused }

// Use the state actually accepted by the queue. A concurrent pause can
// supersede a completion attempt before its checkpoint is committed.
val DownloadTaskState.releasesDownload: Boolean
    get() = this == DownloadTaskState.Completed || this == DownloadTaskState.Cancelled

// The owner and title scope the plan. A mirror, refreshed video ID or quality
// label must never create another position within it.
@Serializable
data class DownloadPlanSlot(val episodeKey: String, val voiceKey: String)

val DownloadPlanItem.slot: DownloadPlanSlot
    get() = DownloadPlanSlot(episodeKey.removePrefix("index:"), voiceKey)

@Serializable
data class DownloadPlanMember(
    val planId: String,
    val slot: DownloadPlanSlot,
    val total: Int,
    val unavailable: Int,
) {
    init {
        require(planId.isNotBlank() && unavailable in 0 until total)
    }

    fun request(
        video: VideoVariant,
        quality: PreferredQuality,
        title: String,
        completed: Int,
        episodeTitle: String = video.episode,
        qualityTitle: String = quality.title,
        compatibleVideoIds: Set<Long> = emptySet(),
    ) = DownloadTaskRequest(
        animeId = video.animeId, videoId = video.id, title = title, episodeTitle = episodeTitle,
        qualityTitle = qualityTitle, groupKey = video.groupKey, preferredQualityName = quality.name,
        planId = planId, batchKey = planId, batchTotal = total, batchCompleted = completed,
        episodeKey = slot.episodeKey, voiceKey = slot.voiceKey, compatibleVideoIds = compatibleVideoIds,
    )
}

/** Durable outcomes are independent of whether the host keeps completed task rows. */
@Serializable
data class DownloadPlanResults(
    val completed: Set<DownloadPlanSlot> = emptySet(),
    val cancelled: Set<DownloadPlanSlot> = emptySet(),
) {
    val size get() = completed.size + cancelled.size

    operator fun contains(slot: DownloadPlanSlot) = slot in completed || slot in cancelled

    fun record(slot: DownloadPlanSlot, accepted: DownloadTaskState): DownloadPlanResults {
        if (slot in this) return this
        return when (accepted) {
            DownloadTaskState.Completed -> copy(completed = completed + slot)
            DownloadTaskState.Cancelled -> copy(cancelled = cancelled + slot)
            else -> this
        }
    }
}

data class DownloadBatchStatus(
    val total: Int,
    val completed: Int,
    val cancelled: Int,
    val failed: Int,
    val paused: Int,
    val state: DownloadTaskState,
) {
    val fraction: Float
        get() = if (total == 0) 1f else (completed + cancelled).toFloat() / total
}

/**
 * One slot per admitted target, regardless of provider changes or retries.
 * Unavailable episodes count as failures but never start a transfer.
 */
class DownloadPlanProgress internal constructor(
    val total: Int,
    private val initialErrors: Int = 0,
    private val planId: String = "",
    private val positions: List<DownloadPlanSlot> = emptyList(),
    private val previous: DownloadPlanResults = DownloadPlanResults(),
    private val initialState: DownloadTaskState = DownloadTaskState.Queued,
) {
    private val slots = Array(total - initialErrors - previous.size) { initialState }
    private val restored = mutableMapOf<DownloadPlanSlot, Entry>()
    private val counts = IntArray(DownloadTaskState.entries.size).apply {
        this[initialState.ordinal] = slots.size
        this[DownloadTaskState.Failed.ordinal] = initialErrors
        this[DownloadTaskState.Completed.ordinal] = previous.completed.size
        this[DownloadTaskState.Cancelled.ordinal] = previous.cancelled.size
    }
    private val current = MutableStateFlow(summary())
    val status = current.asStateFlow()

    inner class Entry internal constructor(private val index: Int, val member: DownloadPlanMember?) {
        val status get() = this@DownloadPlanProgress.status
        fun record(state: DownloadTaskState) = this@DownloadPlanProgress.record(index, state)
    }

    fun entry(index: Int): Entry {
        require(index in slots.indices)
        return Entry(index, positions.getOrNull(index)?.let { DownloadPlanMember(planId, it, total, initialErrors) })
    }

    // A partially readable directory may be scanned again. Only claim a pending
    // position once, even when two tickets survive an interrupted mirror switch.
    @Synchronized
    fun restoreEntry(member: DownloadPlanMember): Entry? {
        if (member.planId != planId || member.total != total || member.unavailable != initialErrors ||
            member.slot in previous || member.slot in restored || restored.size >= slots.size
        ) return null
        return Entry(restored.size, member).also { restored[member.slot] = it }
    }

    companion object {
        fun restore(member: DownloadPlanMember, results: DownloadPlanResults): DownloadPlanProgress {
            require(results.size <= member.total - member.unavailable)
            return DownloadPlanProgress(
                member.total, member.unavailable, member.planId, previous = results,
                initialState = DownloadTaskState.Interrupted,
            )
        }
    }

    @Synchronized
    fun record(index: Int, state: DownloadTaskState): DownloadBatchStatus {
        if (slots[index].releasesDownload) return current.value
        counts[slots[index].ordinal]--
        slots[index] = state
        counts[state.ordinal]++
        return summary().also { current.value = it }
    }

    // A worker pool can stop before it takes its last target. Never report
    // that missing work as a success or discard a plan that can be resumed.
    @Synchronized
    fun finish(interruption: DownloadTaskInterruption?): DownloadBatchStatus =
        summary(interruption, workersFinished = true).also { current.value = it }

    private fun summary(
        interruption: DownloadTaskInterruption? = null,
        workersFinished: Boolean = false,
    ): DownloadBatchStatus {
        val done = counts[DownloadTaskState.Completed.ordinal]
        val cancelled = counts[DownloadTaskState.Cancelled.ordinal]
        val errors = counts[DownloadTaskState.Failed.ordinal]
        val paused = counts[DownloadTaskState.Paused.ordinal] + counts[DownloadTaskState.Interrupted.ordinal]
        val pending = total - done - cancelled - errors - paused
        val state = when {
            interruption == DownloadTaskInterruption.Cancelled -> DownloadTaskState.Cancelled
            interruption == DownloadTaskInterruption.Paused -> DownloadTaskState.Paused
            pending > 0 && !workersFinished -> DownloadTaskState.Running
            paused > 0 -> DownloadTaskState.Paused
            errors > 0 || pending > 0 -> DownloadTaskState.Failed
            done == 0 && cancelled > 0 -> DownloadTaskState.Cancelled
            else -> DownloadTaskState.Completed
        }
        val failed = if (state == DownloadTaskState.Failed) errors + pending else errors
        return DownloadBatchStatus(total, done, cancelled, failed, paused, state)
    }
}
