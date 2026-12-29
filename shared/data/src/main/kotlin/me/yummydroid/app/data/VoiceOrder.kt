package me.yummydroid.app.data

import java.util.Locale

// VideoDownloadVoices
val VideoVariant.downloadPlanVoiceKey: String
    get() = matchingVoiceKey.ifBlank { groupKey.lowercase(Locale.ROOT) }

val VideoVariant.downloadPlanVoiceTitle: String
    get() = matchingVoiceTitle
        .ifBlank { dubbing.cleanVideoSourceLabel() }
        .ifBlank { groupTitle }
        .ifBlank { player.cleanVideoSourceLabel() }
        .ifBlank { "Voice" }

fun List<VideoVariant>.siteDefaultVideo(): VideoVariant? {
    return minByOrNull { it.providerRank }
}

fun Iterable<VideoVariant>.siteOrderedVoiceKeys(): List<String> {
    val keys = LinkedHashSet<String>()
    forEach { video ->
        video.downloadPlanVoiceKey
            .takeIf { it.isNotBlank() }
            ?.let(keys::add)
    }
    return keys.toList()
}

fun Iterable<VideoVariant>.siteDefaultVoiceKey(): String? {
    return minByOrNull { it.providerRank }?.downloadPlanVoiceKey
}

fun Iterable<VideoVariant>.siteVoiceOrderIndex(): Map<String, Int> {
    return siteOrderedVoiceKeys()
        .withIndex()
        .associate { (index, key) -> key to index }
}
