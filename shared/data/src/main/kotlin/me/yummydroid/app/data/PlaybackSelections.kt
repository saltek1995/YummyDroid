package me.yummydroid.app.data

import kotlinx.serialization.Serializable

@Serializable
data class PlaybackSelection(
    val animeId: Long,
    val groupKey: String,
    val voiceKey: String,
    val sourceKey: String,
    val updatedAtMs: Long,
)

class PlaybackSelections(
    private val readString: (String) -> String?,
    private val writeString: (String, String) -> Unit,
) {
    // Keep existing viewer namespaces when upgrading an installation.
    private fun key(viewer: Long?, animeId: Long) = "viewer_${viewer ?: 0L}_anime_selection_$animeId"

    fun read(viewer: Long?, animeId: Long): PlaybackSelection? {
        if (animeId <= 0L) return null
        return readString(key(viewer, animeId))?.decodeAppJsonOrNull<PlaybackSelection>()
            ?.normalized()
            ?.takeIf { it.animeId == animeId && it.groupKey.isNotBlank() && it.sourceKey.isNotBlank() }
    }

    fun save(viewer: Long?, selection: PlaybackSelection) {
        val normalized = selection.normalized()
        if (normalized.animeId <= 0L || normalized.groupKey.isBlank() || normalized.sourceKey.isBlank()) return
        if (read(viewer, normalized.animeId)?.sameTargetAs(normalized) == true) return
        writeString(key(viewer, normalized.animeId), normalized.encodeAppJson())
    }

    private fun PlaybackSelection.normalized(): PlaybackSelection {
        return copy(
            groupKey = groupKey.trim(),
            voiceKey = voiceKey.trim(),
            sourceKey = sourceKey.trim(),
            updatedAtMs = updatedAtMs.coerceAtLeast(0L),
        )
    }

    private fun PlaybackSelection.sameTargetAs(other: PlaybackSelection): Boolean {
        return animeId == other.animeId &&
            groupKey == other.groupKey &&
            voiceKey == other.voiceKey &&
            sourceKey == other.sourceKey
    }
}
