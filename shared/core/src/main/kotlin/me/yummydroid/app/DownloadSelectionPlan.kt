package me.yummydroid.app

import java.util.Locale
import java.util.UUID
import kotlinx.serialization.Serializable
import me.yummydroid.app.data.DownloadEpisodeSlot
import me.yummydroid.app.data.EpisodeCoverage
import me.yummydroid.app.data.PreferredQuality
import me.yummydroid.app.data.VideoVariant
import me.yummydroid.app.data.canMaybeProvideDownloadQuality
import me.yummydroid.app.data.compactEpisodeNumberRanges
import me.yummydroid.app.data.directDownloadUrl
import me.yummydroid.app.data.downloadCoverageQualityTitles
import me.yummydroid.app.data.downloadEpisodeKey
import me.yummydroid.app.data.downloadPlanVoiceKey
import me.yummydroid.app.data.downloadPlanVoiceTitle
import me.yummydroid.app.data.downloadSourceKey
import me.yummydroid.app.data.episodeCoverage
import me.yummydroid.app.data.episodeSlotCoverage
import me.yummydroid.app.data.hasDownloadedQuality
import me.yummydroid.app.data.matchingEpisodeKey
import me.yummydroid.app.data.matchingVoiceKey
import me.yummydroid.app.data.maxKnownSourceQualityHeight
import me.yummydroid.app.data.mimeTypeFromUrl
import me.yummydroid.app.data.normalizedDownloadQualities
import me.yummydroid.app.data.qualityHeight
import me.yummydroid.app.data.siteVoiceOrderIndex
import me.yummydroid.app.data.sortedDownloadEpisodeSlots

// DownloadPlanItem
@Serializable
data class DownloadPlanItem(
    val episodeKey: String,
    val episodeTitle: String,
    val videoId: Long,
    val voiceKey: String,
    val voiceTitle: String,
    val groupKey: String,
    val qualityName: String = PreferredQuality.Auto.name,
    val sourceKeys: Set<String> = emptySet(),
)

val DownloadPlanItem.preferredQuality: PreferredQuality
    get() = PreferredQuality.fromName(qualityName) ?: PreferredQuality.Auto

// DownloadPlanModel
@Serializable
data class DownloadPlan(
    val id: String,
    val animeId: Long,
    val animeTitle: String,
    val preferredQualityName: String = PreferredQuality.Auto.name,
    val qualityNames: List<String> = emptyList(),
    val onlyMissing: Boolean,
    val items: List<DownloadPlanItem>,
    val createdAtMs: Long = System.currentTimeMillis(),
    val results: DownloadPlanResults = DownloadPlanResults(),
) {
    val total get() = items.size + results.size

    fun pendingProgress() = DownloadPlanProgress(
        total, planId = id, positions = items.map { it.slot }, previous = results,
    )

    fun itemFor(task: DownloadTaskIdentity): DownloadPlanItem? {
        if (task.animeId != animeId || task.planId != id) return null
        if (task.episodeKey.isBlank()) return items.singleOrNull { it.videoId == task.videoId }
        val episode = task.episodeKey.removePrefix("index:")
        val matches = items.filter { it.slot.episodeKey == episode && (task.voiceKey.isBlank() || task.voiceKey == it.voiceKey) }
        return matches.singleOrNull() ?: matches.singleOrNull { it.videoId == task.videoId }
    }

    fun reconcile(tasks: List<DownloadTaskUi>): DownloadPlan? {
        var plan = this
        for (task in tasks) {
            if (task.planId != id || task.animeId != animeId || !task.state.releasesDownload) continue
            if (task.isBatchSummary) return null
            val item = plan.itemFor(task.identity) ?: continue
            plan = plan.record(item.slot, task.state)
        }
        return plan
    }

    fun record(slot: DownloadPlanSlot, accepted: DownloadTaskState): DownloadPlan {
        if (!accepted.releasesDownload || items.none { it.slot == slot }) return this
        return copy(items = items.filterNot { it.slot == slot }, results = results.record(slot, accepted))
    }

    val preferredQuality: PreferredQuality
        get() = acceptableQualities.firstOrNull() ?: PreferredQuality.Auto

    val acceptableQualities: List<PreferredQuality>
        get() = normalizedDownloadQualities(
            qualityNames.mapNotNull(PreferredQuality::fromName)
                .ifEmpty { listOf(PreferredQuality.fromName(preferredQualityName) ?: PreferredQuality.Auto) },
        )

    val qualityTitle: String
        get() = acceptableQualities.joinToString(", ") { it.title }
}

data class DownloadPlanBuildResult(
    val plan: DownloadPlan,
    val totalCoverage: EpisodeCoverage,
    val scheduledCoverage: EpisodeCoverage,
    val selectedVoiceCount: Int,
    val downloadedCoverage: EpisodeCoverage,
    val missingVoiceCoverage: EpisodeCoverage,
    val missingQualityCoverage: EpisodeCoverage,
    val excludedCoverage: EpisodeCoverage,
) {
    val missingInSelectedVoices: Int get() = missingVoiceCoverage.count
    val missingSelectedQuality: Int get() = missingQualityCoverage.count
    val excludedByEpisodeSelection: Int get() = excludedCoverage.count
    val totalEpisodes: Int get() = totalCoverage.count
    val alreadyDownloaded: Int get() = downloadedCoverage.count
    val scheduledCount: Int
        get() = plan.items.size
}

data class DownloadVoiceCoverage(
    val voiceKey: String,
    val title: String,
    val episodeCoverage: EpisodeCoverage,
    val downloadedCoverage: EpisodeCoverage,
    val availableEpisodeRanges: List<IntRange>,
    val qualities: List<String>,
) {
    val ranges: List<String> get() = episodeCoverage.segments
    val episodeCount: Int get() = episodeCoverage.count
    val downloadedCount: Int get() = downloadedCoverage.count
}

private fun downloadSourcePriority(preferredGroupKey: String? = null): Comparator<VideoVariant> =
    compareByDescending<VideoVariant> { it.isOfflineAvailable }
        .thenByDescending { preferredGroupKey != null && it.groupKey == preferredGroupKey }
        .thenBy { it.providerRank }

fun downloadPlanSourceComparator(): Comparator<VideoVariant> {
    return downloadSourcePriority()
        .thenByDescending { it.maxKnownSourceQualityHeight() }
        .thenByDescending { it.offlineFiles.maxOfOrNull { file -> file.qualityHeight() } ?: 0 }
        .thenBy { it.index }
        .thenBy { it.id }
}

// A saved or queued alternative already covers the episode within this voice.
// Otherwise select a single representative using the source's priority order.
private fun List<VideoVariant>.episodeRepresentatives(
    key: (VideoVariant) -> String,
    order: Comparator<VideoVariant>,
    unavailable: Set<Long> = emptySet(),
): List<VideoVariant> = groupBy(key).values.map { choices ->
    choices.firstOrNull { it.id in unavailable } ?: choices.minWith(order)
}

// Legacy requests persist only the player group. Other players may supply
// missing episodes of the requested voice, but never substitute another voice.
fun List<VideoVariant>.selectDownloadAllTargets(preferredGroupKey: String): List<VideoVariant> {
    val voice = firstOrNull { it.groupKey == preferredGroupKey }?.matchingVoiceKey
    val candidates = if (voice == null) this else filter { it.matchingVoiceKey == voice }
    val priority = downloadSourcePriority(preferredGroupKey.takeIf { voice != null && it.isNotBlank() })
        .thenBy(VideoVariant::index)
    return candidates.episodeRepresentatives(VideoVariant::matchingEpisodeKey, priority)
        .sortedWith(compareBy<VideoVariant> { it.matchingEpisodeKey.toDoubleOrNull() ?: Double.MAX_VALUE }
            .thenBy { it.matchingEpisodeKey })
}

// Ticket selection displays a missing episode number as its positive index.
// Keep that identity for range selection, duplicate detection and admission.
val VideoVariant.downloadNumber: String
    get() = downloadEpisodeKey

class DownloadTicketGroup internal constructor(
    val source: VideoVariant,
    val episodes: List<VideoVariant>,
    val variants: List<VideoVariant>,
    unavailable: Set<Long>,
) {
    val available = episodes.filterNot { it.id in unavailable }
}

fun List<VideoVariant>.downloadTicketGroups(
    unavailable: Set<Long>,
    episodeOrder: Comparator<VideoVariant>,
    preferredGroup: String? = null,
): List<DownloadTicketGroup> {
    // A ticket identifies a file by video ID alone. Reject ambiguous IDs before merging voices.
    val unique = groupBy(VideoVariant::id).values.mapNotNull { copies ->
        val first = copies.first()
        val consistent = copies.all { video ->
            video.downloadNumber == first.downloadNumber && video.playerId == first.playerId &&
                video.player == first.player && video.dubbing == first.dubbing
        }
        first.takeIf { it.id > 0 && consistent }
    }
    val order = downloadSourcePriority(preferredGroup).then(downloadPlanSourceComparator())
    return unique.groupBy(VideoVariant::downloadPlanVoiceKey).values.map { group ->
        val episodes = group.episodeRepresentatives(VideoVariant::downloadNumber, order, unavailable)
        DownloadTicketGroup(group.minWith(order), episodes.sortedWith(episodeOrder), group, unavailable)
    }
}

// DownloadVoiceCoverage
fun buildDownloadVoiceCoverages(
    videos: List<VideoVariant>,
    acceptableQualities: Collection<PreferredQuality>,
    selectedVoiceKey: String? = null,
    resolvedQualitiesByVoice: Map<String, List<PreferredQuality>> = emptyMap(),
): List<DownloadVoiceCoverage> {
    val qualityOrder = normalizedDownloadQualities(acceptableQualities)
    val selectedKey = selectedVoiceKey?.takeIf { it.isNotBlank() }
    val siteVoiceOrder = videos.siteVoiceOrderIndex()
    return videos
        .groupBy { it.downloadPlanVoiceKey }
        .mapNotNull { (voiceKey, voiceVideos) ->
            val episodes = voiceVideos
                .sortedDownloadEpisodeSlots()
            val first = voiceVideos.minWithOrNull(downloadPlanSourceComparator()) ?: return@mapNotNull null
            val downloaded = voiceVideos
                .filter { video -> qualityOrder.any { video.hasDownloadedQuality(it) } }
                .episodeCoverage()
            DownloadVoiceCoverage(
                voiceKey = voiceKey,
                title = first.downloadPlanVoiceTitle,
                episodeCoverage = episodes.episodeSlotCoverage(),
                downloadedCoverage = downloaded,
                availableEpisodeRanges = episodes.compactEpisodeNumberRanges(),
                qualities = voiceVideos.downloadCoverageQualityTitles(
                    resolvedQualities = resolvedQualitiesByVoice[voiceKey].orEmpty(),
                ),
            )
        }
        .sortedWith(
            compareBy<DownloadVoiceCoverage> { if (selectedKey != null && it.voiceKey == selectedKey) 0 else 1 }
                .thenBy { siteVoiceOrder[it.voiceKey] ?: Int.MAX_VALUE }
                .thenByDescending { it.episodeCount }
                .thenBy { it.title.lowercase(Locale.ROOT) },
        )
}

// Old plans saved unnamed episodes as index:N. New plans use the same key as the grid.
private val DownloadPlanItem.normalizedEpisodeKey get() = episodeKey.removePrefix("index:")

fun DownloadPlanItem.resolveVideo(
    videos: List<VideoVariant>,
    canProvide: (VideoVariant, PreferredQuality) -> Boolean = VideoVariant::canMaybeProvideDownloadQuality,
): VideoVariant? {
    val quality = preferredQuality
    val allowed = sourceCandidates(videos)
    return allowed.firstOrNull { it.id == videoId && canProvide(it, quality) }
        ?: allowed.selectDownloadPlanCandidate(quality, canProvide)
}

fun DownloadPlanItem.sourceCandidates(videos: List<VideoVariant>): List<VideoVariant> =
    videos.filter {
        it.downloadEpisodeKey == normalizedEpisodeKey && it.downloadPlanVoiceKey == voiceKey &&
            (sourceKeys.isEmpty() || it.downloadSourceKey in sourceKeys)
    }

private fun List<VideoVariant>.selectDownloadPlanCandidate(
    preferredQuality: PreferredQuality,
    canProvide: (VideoVariant, PreferredQuality) -> Boolean,
    sourceComparator: Comparator<VideoVariant> = downloadPlanSourceComparator(),
): VideoVariant? = asSequence()
    .filter { canProvide(it, preferredQuality) }
    .minWithOrNull(sourceComparator)

// DownloadPlanBuilder
fun buildDownloadPlan(
    animeId: Long,
    animeTitle: String,
    videos: List<VideoVariant>,
    acceptableQualities: Collection<PreferredQuality>,
    selectedVoiceKeys: Set<String>,
    voiceOrder: List<String>,
    onlyMissing: Boolean,
    episodeSelectionsByVoice: Map<String, DownloadEpisodeSelection> = emptyMap(),
    selectedSourcesByVoice: Map<String, Set<String>> = emptyMap(),
    canProvide: (VideoVariant, PreferredQuality) -> Boolean = VideoVariant::canMaybeProvideDownloadQuality,
): DownloadPlanBuildResult {
    if (acceptableQualities.isEmpty()) {
        return buildEmptyQualityDownloadPlanResult(
            animeId = animeId,
            animeTitle = animeTitle,
            videos = videos,
            onlyMissing = onlyMissing,
        )
    }
    val qualityOrder = normalizedDownloadQualities(acceptableQualities)
    val orderedVoices = voiceOrder
        .filter { it in selectedVoiceKeys }
        .distinct()
    val matchingTitle = videos.filter { it.animeId == animeId }
    val videosByEpisode = matchingTitle.groupBy(VideoVariant::downloadEpisodeKey)
    val episodeSlots = matchingTitle.sortedDownloadEpisodeSlots()
    val context = DownloadPlanBuildContext(
        qualityOrder = qualityOrder,
        orderedVoices = orderedVoices,
        onlyMissing = onlyMissing,
        episodeSelectionsByVoice = episodeSelectionsByVoice,
        selectedSourcesByVoice = selectedSourcesByVoice,
        canProvide = canProvide,
    )
    val accumulator = DownloadPlanAccumulator()

    episodeSlots.forEach { episode ->
        accumulator.record(
            episode,
            planDownloadEpisode(
                episodeKey = episode.key,
                episodeOrder = episode.order,
                episodeVideos = videosByEpisode[episode.key].orEmpty(),
                context = context,
            ),
        )
    }

    return accumulator.toBuildResult(
        plan = createDownloadPlan(
            animeId = animeId,
            animeTitle = animeTitle,
            qualityOrder = qualityOrder,
            onlyMissing = onlyMissing,
            items = accumulator.items,
        ),
        totalCoverage = episodeSlots.episodeSlotCoverage(),
        selectedVoiceCount = orderedVoices.size,
    )
}

private fun buildEmptyQualityDownloadPlanResult(
    animeId: Long,
    animeTitle: String,
    videos: List<VideoVariant>,
    onlyMissing: Boolean,
): DownloadPlanBuildResult {
    val totalCoverage = videos.episodeCoverage()
    val emptyCoverage = emptyList<DownloadEpisodeSlot>().episodeSlotCoverage()
    return DownloadPlanBuildResult(
        plan = createDownloadPlan(
            animeId = animeId,
            animeTitle = animeTitle,
            qualityOrder = emptyList(),
            onlyMissing = onlyMissing,
            items = emptyList(),
        ),
        totalCoverage = totalCoverage,
        scheduledCoverage = emptyCoverage,
        selectedVoiceCount = 0,
        downloadedCoverage = emptyCoverage,
        missingVoiceCoverage = emptyCoverage,
        missingQualityCoverage = totalCoverage,
        excludedCoverage = emptyCoverage,
    )
}

private data class DownloadPlanBuildContext(
    val qualityOrder: List<PreferredQuality>,
    val orderedVoices: List<String>,
    val onlyMissing: Boolean,
    val episodeSelectionsByVoice: Map<String, DownloadEpisodeSelection>,
    val selectedSourcesByVoice: Map<String, Set<String>>,
    val canProvide: (VideoVariant, PreferredQuality) -> Boolean,
    val sourceComparator: Comparator<VideoVariant> = downloadPlanSourceComparator(),
)

private sealed interface DownloadEpisodePlanDecision {
    data class Schedule(val item: DownloadPlanItem) : DownloadEpisodePlanDecision
    data object AlreadyDownloaded : DownloadEpisodePlanDecision
    data object MissingVoice : DownloadEpisodePlanDecision
    data object MissingQuality : DownloadEpisodePlanDecision
    data object ExcludedBySelection : DownloadEpisodePlanDecision
}

private class DownloadPlanAccumulator {
    val items = mutableListOf<DownloadPlanItem>()
    private val scheduled = mutableListOf<DownloadEpisodeSlot>()
    private val downloaded = mutableListOf<DownloadEpisodeSlot>()
    private val missingInSelectedVoices = mutableListOf<DownloadEpisodeSlot>()
    private val missingSelectedQuality = mutableListOf<DownloadEpisodeSlot>()
    private val excludedByEpisodeSelection = mutableListOf<DownloadEpisodeSlot>()

    fun record(episode: DownloadEpisodeSlot, decision: DownloadEpisodePlanDecision) {
        when (decision) {
            is DownloadEpisodePlanDecision.Schedule -> {
                items += decision.item
                scheduled += episode
            }
            DownloadEpisodePlanDecision.AlreadyDownloaded -> downloaded += episode
            DownloadEpisodePlanDecision.MissingVoice -> missingInSelectedVoices += episode
            DownloadEpisodePlanDecision.MissingQuality -> missingSelectedQuality += episode
            DownloadEpisodePlanDecision.ExcludedBySelection -> excludedByEpisodeSelection += episode
        }
    }

    fun toBuildResult(
        plan: DownloadPlan,
        totalCoverage: EpisodeCoverage,
        selectedVoiceCount: Int,
    ): DownloadPlanBuildResult {
        return DownloadPlanBuildResult(
            plan = plan,
            totalCoverage = totalCoverage,
            scheduledCoverage = scheduled.episodeSlotCoverage(),
            selectedVoiceCount = selectedVoiceCount,
            downloadedCoverage = downloaded.episodeSlotCoverage(),
            missingVoiceCoverage = missingInSelectedVoices.episodeSlotCoverage(),
            missingQualityCoverage = missingSelectedQuality.episodeSlotCoverage(),
            excludedCoverage = excludedByEpisodeSelection.episodeSlotCoverage(),
        )
    }
}

private fun planDownloadEpisode(
    episodeKey: String,
    episodeOrder: Double?,
    episodeVideos: List<VideoVariant>,
    context: DownloadPlanBuildContext,
): DownloadEpisodePlanDecision {
    if (context.orderedVoices.isEmpty()) {
        return DownloadEpisodePlanDecision.MissingVoice
    }

    val allowedVoices = context.orderedVoices.filter { voiceKey ->
        context.episodeSelectionsByVoice[voiceKey]?.allows(episodeOrder) ?: true
    }
    if (allowedVoices.isEmpty()) {
        return DownloadEpisodePlanDecision.ExcludedBySelection
    }

    if (context.onlyMissing && episodeVideos.hasDownloadedPlanQuality(context.qualityOrder, allowedVoices)) {
        return DownloadEpisodePlanDecision.AlreadyDownloaded
    }

    val candidatesByVoice = episodeVideos
        .filter { video -> context.selectedSourcesByVoice[video.downloadPlanVoiceKey]?.contains(video.downloadSourceKey) != false }
        .groupBy { it.downloadPlanVoiceKey }
    val selectedCandidate = selectDownloadPlanCandidate(
        allowedVoices = allowedVoices,
        candidatesByVoice = candidatesByVoice,
        qualityOrder = context.qualityOrder,
        sourceComparator = context.sourceComparator,
        canProvide = context.canProvide,
    )
    if (selectedCandidate != null) {
        val (candidate, quality) = selectedCandidate
        return DownloadEpisodePlanDecision.Schedule(candidate.toDownloadPlanItem(episodeKey, quality).copy(
            sourceKeys = context.selectedSourcesByVoice[candidate.downloadPlanVoiceKey].orEmpty(),
        ))
    }

    val hasSelectedVoice = allowedVoices.any { candidatesByVoice[it].orEmpty().isNotEmpty() }
    return if (hasSelectedVoice && context.qualityOrder.any { it.height != null }) {
        DownloadEpisodePlanDecision.MissingQuality
    } else {
        DownloadEpisodePlanDecision.MissingVoice
    }
}

private fun selectDownloadPlanCandidate(
    allowedVoices: List<String>,
    candidatesByVoice: Map<String, List<VideoVariant>>,
    qualityOrder: List<PreferredQuality>,
    sourceComparator: Comparator<VideoVariant>,
    canProvide: (VideoVariant, PreferredQuality) -> Boolean,
): Pair<VideoVariant, PreferredQuality>? {
    allowedVoices.forEach { voiceKey ->
        val voiceVideos = candidatesByVoice[voiceKey].orEmpty()
        qualityOrder.forEach { quality ->
            val candidate = voiceVideos.selectDownloadPlanCandidate(quality, canProvide, sourceComparator)
            if (candidate != null) {
                return candidate to quality
            }
        }
    }
    return null
}

private fun VideoVariant.toDownloadPlanItem(
    episodeKey: String,
    quality: PreferredQuality,
): DownloadPlanItem {
    return DownloadPlanItem(
        episodeKey = episodeKey,
        episodeTitle = episodeTitle,
        videoId = id,
        voiceKey = downloadPlanVoiceKey,
        voiceTitle = downloadPlanVoiceTitle,
        groupKey = groupKey,
        qualityName = quality.name,
    )
}

private fun List<VideoVariant>.hasDownloadedPlanQuality(
    qualityOrder: List<PreferredQuality>,
    allowedVoices: List<String>,
): Boolean {
    return any { video -> video.downloadPlanVoiceKey in allowedVoices && qualityOrder.any { video.hasDownloadedQuality(it) } }
}

private fun createDownloadPlan(
    animeId: Long,
    animeTitle: String,
    qualityOrder: List<PreferredQuality>,
    onlyMissing: Boolean,
    items: List<DownloadPlanItem>,
): DownloadPlan {
    return DownloadPlan(
        id = UUID.randomUUID().toString(),
        animeId = animeId,
        animeTitle = animeTitle,
        preferredQualityName = qualityOrder.firstOrNull()?.name ?: PreferredQuality.Auto.name,
        qualityNames = qualityOrder.map { it.name },
        onlyMissing = onlyMissing,
        items = items,
    )
}

data class ResolvedDownloadPlanItem(val item: DownloadPlanItem, val video: VideoVariant) {
    val quality get() = item.preferredQuality
}

data class DownloadPlanExecution(
    val targets: List<ResolvedDownloadPlanItem>,
    val unavailable: List<DownloadPlanItem>,
    val planId: String,
    val results: DownloadPlanResults,
) {
    val total: Int get() = targets.size + unavailable.size + results.size

    fun start() = DownloadPlanProgress(total, unavailable.size, planId, targets.map { it.item.slot }, results)
}

// A file ticket for a fixed MP4 cannot request another rendition. Manifests
// and player pages support a choice. A saved episode plan, in contrast,
// already contains a validated preference for each selected source.
fun VideoVariant.hasTicketQualityChoice() = directDownloadUrl()?.mimeTypeFromUrl() != "video/mp4"

/** An unfinished transfer reserves its episode independently of the missing-files filter. */
fun unavailableDownloadIds(queued: Set<Long>, downloaded: Set<Long>, onlyMissing: Boolean): Set<Long> =
    if (onlyMissing) queued + downloaded else queued

fun DownloadPlan.resolveExecution(
    videos: List<VideoVariant>,
    occupied: Set<Long> = emptySet(),
    downloadedWithoutQuality: Set<Long> = emptySet(),
    canProvide: (VideoVariant, PreferredQuality) -> Boolean = VideoVariant::canMaybeProvideDownloadQuality,
): DownloadPlanExecution {
    val reserved = unavailableDownloadIds(occupied, downloadedWithoutQuality, onlyMissing)
    val byEpisode = videos.filter { it.animeId == animeId }.groupBy(VideoVariant::downloadEpisodeKey)
    val targets = mutableListOf<ResolvedDownloadPlanItem>()
    val unavailable = mutableListOf<DownloadPlanItem>()
    items.distinctBy { it.slot }.forEach { item ->
        if (item.slot in results) return@forEach
        val candidates = byEpisode[item.normalizedEpisodeKey].orEmpty()
        if (candidates.any { it.downloadPlanVoiceKey == item.voiceKey && it.id in reserved }) return@forEach
        if (onlyMissing && candidates.hasDownloadedPlanQuality(listOf(item.preferredQuality), listOf(item.voiceKey))) return@forEach
        val video = item.resolveVideo(candidates, canProvide)
        if (video == null) unavailable += item else targets += ResolvedDownloadPlanItem(item, video)
    }
    return DownloadPlanExecution(targets, unavailable, id, results)
}
