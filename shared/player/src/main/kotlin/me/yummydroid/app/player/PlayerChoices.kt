package me.yummydroid.app.player

import me.yummydroid.app.data.*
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

    val voices = variants.filterNot { it.isExternalVideo }.groupBy { it.matchingVoiceKey }.values.map { group ->
        group.preferredForVoice(current)
    }
    val sources = if (variants.isEmpty()) emptyList() else variants.sourceOptionsFor(current, current.matchingVoiceKey)
        .map { it.video }
        .filter { !offlineOnly || it.isOfflineAvailable }
        .sortedBy { it.sourceSelectionKey != current.sourceSelectionKey }
}

/** The same dub can be offered by several providers, each with a separate URL per episode. */
fun List<VideoVariant>.preferredForVoice(current: VideoVariant?): VideoVariant {
    if (current?.isOfflineAvailable == true) {
        firstOrNull { it.isOfflineAvailable }?.let { return it }
    } else if (current != null) {
        val player = current.matchingPlayerKey
        val online = filterNot { it.isOfflineAvailable }
        online.firstOrNull { it.matchingPlayerKey == player }?.let { return it }
        online.siteDefaultVideo()?.let { return it }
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
