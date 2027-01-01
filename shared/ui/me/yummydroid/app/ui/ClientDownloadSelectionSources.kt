package me.yummydroid.app.ui

import me.yummydroid.app.DownloadTicketGroup
import me.yummydroid.app.data.PreferredQuality
import me.yummydroid.app.data.VideoVariant
import me.yummydroid.app.data.downloadPlanVoiceKey
import me.yummydroid.app.data.cleanVideoSourceLabel
import me.yummydroid.app.data.downloadSourceKey
import me.yummydroid.app.data.matchingDubbingTitle
import me.yummydroid.app.data.hasDownloadedQuality
import me.yummydroid.app.downloadNumber
import me.yummydroid.app.downloadTicketGroups
import me.yummydroid.app.hasTicketQualityChoice
import me.yummydroid.app.parseDownloadEpisodeSelection
import me.yummydroid.app.unavailableDownloadIds

internal data class DownloadProviderKey(val playerId: Long, val source: String)

internal val VideoVariant.downloadProvider: DownloadProviderKey
    get() = DownloadProviderKey(playerId, downloadSourceKey)

internal class DownloadVoiceChoice(group: DownloadTicketGroup, saved: Set<Long>) {
    val key = group.source.downloadPlanVoiceKey
    val label = group.source.matchingDubbingTitle
    val provider = group.source.downloadProvider
    val providerLabel = group.source.player.cleanVideoSourceLabel().ifBlank { provider.source }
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

    fun selectedVariants(ids: Set<Long>): List<VideoVariant> = selected(ids)

    // Start from the validated catalogue, so a conflicting ID cannot reappear after filtering.
    fun providers(
        downloaded: Set<Long>,
        queued: Set<Long>,
        onlyMissing: Boolean,
        quality: PreferredQuality,
    ): List<DownloadVoiceChoice> = variants.groupBy { it.downloadProvider }.values.map { group ->
        downloadVoiceChoices(group, null, downloaded, queued, onlyMissing, quality).single()
    }.sortedBy { it.episodes.first().providerRank }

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

// Disambiguation belongs to the displayed provider list, independent of episode selection.
internal fun DownloadVoiceChoice.sourceTitle(others: List<DownloadVoiceChoice>): String =
    if (others.count { it.providerLabel == providerLabel } > 1) "$providerLabel · ${provider.playerId}" else providerLabel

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
