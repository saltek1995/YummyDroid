package me.yummydroid.app.player

import me.yummydroid.app.data.*
import me.yummydroid.app.hasSamePlaybackProviderAs
import me.yummydroid.app.sourceSelectionKey
import me.yummydroid.app.ui.sourceOptionsFor

/** A source switch never changes the episode. A different episode starts at its own position. */
class PlayerChoices(
    val current: VideoVariant,
    available: List<VideoVariant>,
    offlineOnly: Boolean = false,
    allowExternal: Boolean = false,
) {
    private val variants = (listOf(current) + available).filter {
        it.animeId == current.animeId && it.isSameEpisodeAs(current) &&
            (!offlineOnly || it.isOfflineAvailable) &&
            (!it.isExternalVideo || allowExternal && !offlineOnly && it.externalVideoUrl() != null)
    }.distinctBy { it.id to it.sourceSelectionKey }

    private val byVoice = variants.filterNot { it.isExternalVideo }.groupBy { it.matchingVoiceKey }
    val voices = byVoice.values.map { group ->
        group.preferredForVoice(current)
    }
    fun sourceChoicesForVoice(voice: VideoVariant): List<VideoVariant> =
        byVoice[voice.matchingVoiceKey].orEmpty().sourceChoicesForVoice(current)

    val sources = if (variants.isEmpty()) emptyList() else variants.sourceOptionsFor(current, current.matchingVoiceKey)
        .map { it.video }
        .filter { !offlineOnly || it.isOfflineAvailable }
        .sortedBy { it.sourceSelectionKey != current.sourceSelectionKey }
}

/** The voice menu has one row per dub. Picking a different provider is a separate action. */
fun List<VideoVariant>.sourceChoicesForVoice(current: VideoVariant): List<VideoVariant> =
    if (any { it.keepsVoiceSource(current) }) emptyList()
    else distinctBy { it.groupKey to it.sourceSelectionKey }

private fun VideoVariant.keepsVoiceSource(current: VideoVariant): Boolean =
    isOfflineAvailable == current.isOfflineAvailable && hasSamePlaybackProviderAs(current)

/** Representative for the voice label. A different provider still needs explicit confirmation. */
fun List<VideoVariant>.preferredForVoice(current: VideoVariant?): VideoVariant {
    if (current != null) {
        firstOrNull { it.keepsVoiceSource(current) }?.let { return it }
        filter { it.isOfflineAvailable == current.isOfflineAvailable }.siteDefaultVideo()?.let { return it }
    }
    return checkNotNull(siteDefaultVideo())
}

fun playerClock(ms: Long): String {
    val total = ms.coerceAtLeast(0) / 1000
    val hours = total / 3600
    val minutes = (total / 60 % 60).toString().padStart(2, '0')
    val seconds = (total % 60).toString().padStart(2, '0')
    return if (hours > 0) "$hours:$minutes:$seconds" else "$minutes:$seconds"
}

fun VideoSnapshot.seekTarget(requestedMs: Long): Long? =
    if (!seekable || durationMs <= 0) null else requestedMs.coerceIn(0L, durationMs)
