package me.yummydroid.app

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import me.yummydroid.app.data.PlaybackProgress

/** A dismissal applies to the whole title through the saved position's timestamp. */
abstract class ResumeVisibility {
    protected abstract fun readString(key: String): String?
    protected abstract fun writeString(key: String, value: String?)

    /** Emit once on subscription and again whenever the stored value changes. */
    protected abstract fun changes(key: String): Flow<Unit>

    private fun key(viewer: Long?) = viewer?.let { "profile_$it" } ?: "guest"

    fun observe(viewer: Long?): Flow<Map<Long, Long>> =
        changes(key(viewer)).conflate().map { read(viewer) }.distinctUntilChanged().flowOn(Dispatchers.IO)

    fun read(viewer: Long?): Map<Long, Long> = buildMap {
        readString(key(viewer)).orEmpty().splitToSequence(',').forEach { record ->
            val id = record.substringBefore(':').toLongOrNull() ?: return@forEach
            val time = record.substringAfter(':', "").toLongOrNull() ?: return@forEach
            if (id > 0) put(id, time)
        }
    }

    fun hide(viewer: Long?, progress: PlaybackProgress) {
        if (progress.animeId <= 0) return
        // Move a title dismissed again to the end so undo follows dismissal order.
        val entries = read(viewer) - progress.animeId
        save(viewer, entries + (progress.animeId to progress.updatedAtMs))
    }

    fun undo(viewer: Long?) {
        val entries = read(viewer)
        val last = entries.keys.lastOrNull() ?: return
        save(viewer, entries - last)
    }

    fun reset(viewer: Long?) = writeString(key(viewer), null)

    private fun save(viewer: Long?, entries: Map<Long, Long>) {
        val value = entries.takeIf { it.isNotEmpty() }?.entries?.joinToString(",") { "${it.key}:${it.value}" }
        writeString(key(viewer), value)
    }
}

fun PlaybackProgress.hiddenOnHome(entries: Map<Long, Long>): Boolean =
    entries[animeId]?.let { updatedAtMs <= it } == true
