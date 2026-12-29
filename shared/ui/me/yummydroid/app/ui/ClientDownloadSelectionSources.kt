package me.yummydroid.app.ui

import me.yummydroid.app.DownloadTicketGroup
import me.yummydroid.app.data.PreferredQuality
import me.yummydroid.app.data.VideoVariant
import me.yummydroid.app.data.downloadPlanVoiceKey
import me.yummydroid.app.data.downloadPlanVoiceTitle
import me.yummydroid.app.data.hasDownloadedQuality
import me.yummydroid.app.downloadNumber
import me.yummydroid.app.downloadTicketGroups
import me.yummydroid.app.hasTicketQualityChoice
import me.yummydroid.app.parseDownloadEpisodeSelection
import me.yummydroid.app.unavailableDownloadIds

internal class DownloadVoiceChoice(group: DownloadTicketGroup, saved: Set<Long>) {
    val key = group.source.downloadPlanVoiceKey
    val label = group.source.downloadPlanVoiceTitle
    val episodes = group.episodes
    val available = group.available.mapTo(linkedSetOf(), VideoVariant::id)
    val variants = group.variants
    val downloaded by lazy {
        val numbers = variants.filter { it.id in saved }.mapTo(hashSetOf()) { it.downloadNumber }
        episodes.filter { it.downloadNumber in numbers }.mapTo(hashSetOf()) { it.id }
    }
    val hasLocalFiles = variants.any { it.isOfflineAvailable || it.id in saved }
    val hasQualityChoice = variants.any { it.hasTicketQualityChoice() || it.sourceQualities.isNotEmpty() }

    fun selected(ids: Set<Long>): List<VideoVariant> = episodes.filter { it.id in ids && it.id in available }

    // Only the representative appears in the grid. The probe and plan need every
    // unambiguous alternative for those exact episodes, including specials.
    fun selectedVariants(ids: Set<Long>): List<VideoVariant> {
        val numbers = selected(ids).mapTo(hashSetOf()) { it.downloadNumber }
        return variants.filter { it.downloadNumber in numbers }
    }

    // Match displayed episode numbers, never positions in a sparse list.
    // Even a range such as 1–2147483647 stays bounded by the catalog size.
    fun range(input: String): Set<Long>? {
        val parsed = parseDownloadEpisodeSelection(input, requireExplicitNumbers = true)
        if (parsed.error != null) return null
        return episodes.mapNotNullTo(linkedSetOf()) { video ->
            if (video.id !in available) return@mapNotNullTo null
            val number = video.downloadNumber.toIntOrNull()
            video.id.takeIf { number != null && parsed.selection.allows(number.toDouble()) }
        }
    }
}

internal fun downloadVoiceChoices(
    videos: List<VideoVariant>,
    selectedGroup: String?,
    downloaded: Set<Long>,
    queued: Set<Long> = emptySet(),
    onlyMissing: Boolean = true,
    quality: PreferredQuality = PreferredQuality.Auto,
): List<DownloadVoiceChoice> {
    val selectedVoice = videos.firstOrNull { it.groupKey == selectedGroup }?.downloadPlanVoiceKey ?: selectedGroup
    val saved = videos.filter { it.isOfflineAvailable && it.hasDownloadedQuality(quality) }
        .mapTo(downloaded.toMutableSet()) { it.id }
    val unavailable = unavailableDownloadIds(queued, saved, onlyMissing)
    return videos.downloadTicketGroups(unavailable, playerEpisodeOrder, selectedGroup)
        .sortedWith(compareBy<DownloadTicketGroup> { it.source.downloadPlanVoiceKey != selectedVoice }
            .thenBy { it.source.providerRank })
        .map { DownloadVoiceChoice(it, saved) }
}
