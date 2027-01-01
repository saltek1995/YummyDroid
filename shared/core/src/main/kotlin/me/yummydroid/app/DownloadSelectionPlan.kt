package me.yummydroid.app

import java.util.Locale
import java.util.UUID
import kotlinx.serialization.Serializable
import me.yummydroid.app.data.DownloadEpisodeSlot
import me.yummydroid.app.data.EpisodeCoverage
import me.yummydroid.app.data.PreferredQuality
import me.yummydroid.app.data.VideoVariant
import me.yummydroid.app.data.canMaybeProvideDownloadQuality
import me.yummydroid.app.data.cleanVideoSourceLabel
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
import me.yummydroid.app.data.isPlaybackOnlySource
import me.yummydroid.app.data.matchingEpisodeKey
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
    val playerId: Long? = null,
    val animeId: Long? = null,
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
        return items.singleOrNull { item ->
            item.videoId == task.videoId && (item.animeId == null || item.animeId == animeId) &&
                item.matchesEpisode(task) && item.matchesProvider(task) && task.preferredQualityName == item.qualityName
        }
    }

    private fun DownloadPlanItem.matchesEpisode(task: DownloadTaskIdentity) =
        (task.episodeKey.isBlank() || task.episodeKey.removePrefix("index:") == slot.episodeKey) &&
            (task.voiceKey.isBlank() || task.voiceKey == voiceKey) &&
            (task.groupKey.isBlank() || task.groupKey == groupKey)

    private fun DownloadPlanItem.matchesProvider(task: DownloadTaskIdentity) =
        (task.playerId == null || playerId == null || playerId == task.playerId) &&
            (task.sourceKey.isBlank() || sourceKeys.isEmpty() || task.sourceKey in sourceKeys)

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

// Legacy requests identify only a group. An ambiguous group cannot identify a provider.
fun List<VideoVariant>.selectDownloadAllTargets(preferredGroupKey: String): List<VideoVariant> {
    val candidates = filter { it.groupKey == preferredGroupKey && it.id > 0 }
    if (candidates.any { it.isPlaybackOnlySource } || candidates.distinctBy { it.playerId to it.downloadSourceKey }.size != 1) return emptyList()
    val priority = downloadSourcePriority(preferredGroupKey).thenBy(VideoVariant::index)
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
        first.takeIf { it.id > 0 && consistent && copies.none { video -> video.isPlaybackOnlySource } }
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
    return videos.filterNot { it.isPlaybackOnlySource }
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
    val quality = PreferredQuality.fromName(qualityName) ?: return null
    val video = sourceCandidates(videos).singleOrNull() ?: return null
    if (quality == PreferredQuality.Auto && video.hasTicketQualityChoice()) return null
    return video.takeIf { canProvide(it, quality) }
}

fun DownloadPlanItem.sourceCandidates(videos: List<VideoVariant>): List<VideoVariant> {
    if (videoId <= 0L) return emptyList()
    val matches = videos.filter { it.id == videoId && (animeId == null || it.animeId == animeId) }
    val first = matches.firstOrNull() ?: return emptyList()
    if (sourceKeys.size != 1 && first.player.cleanVideoSourceLabel().isBlank()) return emptyList()
    val consistent = matches.all { acceptsEpisode(it) && acceptsProvider(it, first) }
    return if (consistent) listOf(first) else emptyList()
}

private fun DownloadPlanItem.acceptsEpisode(video: VideoVariant) =
    !video.isPlaybackOnlySource && video.groupKey == groupKey &&
        video.downloadPlanVoiceKey == voiceKey && video.downloadEpisodeKey == normalizedEpisodeKey

private fun DownloadPlanItem.acceptsProvider(video: VideoVariant, first: VideoVariant) =
    video.playerId == first.playerId && video.downloadSourceKey == first.downloadSourceKey &&
        video.animeId == first.animeId && (playerId == null || video.playerId == playerId) &&
        (sourceKeys.isEmpty() || video.downloadSourceKey in sourceKeys)

private fun List<VideoVariant>.selectDownloadPlanCandidate(
    preferredQuality: PreferredQuality,
    canProvide: (VideoVariant, PreferredQuality) -> Boolean,
    sourceComparator: Comparator<VideoVariant>,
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
    val draft = DownloadPlanDraft(animeId, animeTitle, onlyMissing)
    val quality = acceptableQualities.distinct().singleOrNull() ?: return draft.missingQuality(videos)
    val orderedVoices = voiceOrder
        .filter { it in selectedVoiceKeys }
        .distinct()
    val matchingTitle = videos.filter { it.animeId == animeId && !it.isPlaybackOnlySource }
    val videosByEpisode = matchingTitle.groupBy(VideoVariant::downloadEpisodeKey)
    val episodeSlots = matchingTitle.sortedDownloadEpisodeSlots()
    val context = DownloadPlanBuildContext(
        quality = quality,
        orderedVoices = orderedVoices,
        onlyMissing = onlyMissing,
        episodeSelectionsByVoice = episodeSelectionsByVoice,
        providers = matchingTitle.planProviders(orderedVoices, selectedSourcesByVoice),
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
        plan = draft.create(listOf(quality), accumulator.items),
        totalCoverage = episodeSlots.episodeSlotCoverage(),
        selectedVoiceCount = orderedVoices.size,
    )
}

// Resolve each source once for the whole plan, before checking availability by episode.
private fun List<VideoVariant>.planProviders(
    orderedVoices: List<String>,
    selectedSourcesByVoice: Map<String, Set<String>>,
): Map<String, VideoVariant?> {
    val byVoice = groupBy(VideoVariant::downloadPlanVoiceKey)
    return orderedVoices.associateWith { voice ->
        val requested = selectedSourcesByVoice[voice]
        byVoice[voice].orEmpty()
            .filter { requested == null || requested.singleOrNull() == it.downloadSourceKey }
            .minWithOrNull(downloadPlanSourceComparator())
    }
}

private class DownloadPlanDraft(
    private val animeId: Long,
    private val animeTitle: String,
    private val onlyMissing: Boolean,
) {
    fun create(qualityOrder: List<PreferredQuality>, items: List<DownloadPlanItem>) = DownloadPlan(
        id = UUID.randomUUID().toString(),
        animeId = animeId,
        animeTitle = animeTitle,
        preferredQualityName = qualityOrder.firstOrNull()?.name ?: PreferredQuality.Auto.name,
        qualityNames = qualityOrder.map { it.name },
        onlyMissing = onlyMissing,
        items = items,
    )

    fun missingQuality(videos: List<VideoVariant>): DownloadPlanBuildResult {
        val totalCoverage = videos.episodeCoverage()
        val emptyCoverage = emptyList<DownloadEpisodeSlot>().episodeSlotCoverage()
        return DownloadPlanBuildResult(
            plan = create(emptyList(), emptyList()),
            totalCoverage = totalCoverage,
            scheduledCoverage = emptyCoverage,
            selectedVoiceCount = 0,
            downloadedCoverage = emptyCoverage,
            missingVoiceCoverage = emptyCoverage,
            missingQualityCoverage = totalCoverage,
            excludedCoverage = emptyCoverage,
        )
    }
}

private data class DownloadPlanBuildContext(
    val quality: PreferredQuality,
    val orderedVoices: List<String>,
    val onlyMissing: Boolean,
    val episodeSelectionsByVoice: Map<String, DownloadEpisodeSelection>,
    val providers: Map<String, VideoVariant?>,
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

    val voice = context.orderedVoices.firstOrNull { key ->
        context.episodeSelectionsByVoice[key]?.allows(episodeOrder) ?: true
    } ?: return DownloadEpisodePlanDecision.ExcludedBySelection
    val provider = context.providers[voice] ?: return DownloadEpisodePlanDecision.MissingVoice
    val candidates = episodeVideos.filter {
        it.downloadPlanVoiceKey == voice && it.playerId == provider.playerId &&
            it.downloadSourceKey == provider.downloadSourceKey
    }
    if (candidates.isEmpty()) return DownloadEpisodePlanDecision.MissingVoice
    if (context.onlyMissing && candidates.any { it.hasDownloadedQuality(context.quality) }) {
        return DownloadEpisodePlanDecision.AlreadyDownloaded
    }
    val candidate = candidates.selectDownloadPlanCandidate(context.quality, context.canProvide, context.sourceComparator)
        ?: return if (context.quality.height != null) DownloadEpisodePlanDecision.MissingQuality
        else DownloadEpisodePlanDecision.MissingVoice
    return DownloadEpisodePlanDecision.Schedule(candidate.toDownloadPlanItem(episodeKey, context.quality))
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
        sourceKeys = setOf(downloadSourceKey),
        playerId = playerId,
        animeId = animeId,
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
fun VideoVariant.hasTicketQualityChoice() = directDownloadUrl()?.mimeTypeFromUrl() != "video/mp4" ||
    sourceQualities.mapNotNull { it.height }.distinct().size > 1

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
        val candidates = item.sourceCandidates(byEpisode[item.normalizedEpisodeKey].orEmpty())
        if (candidates.any { it.downloadPlanVoiceKey == item.voiceKey && it.id in reserved }) return@forEach
        if (onlyMissing && candidates.any { it.hasDownloadedQuality(item.preferredQuality) }) return@forEach
        val video = item.resolveVideo(candidates, canProvide)
        if (video == null) unavailable += item else targets += ResolvedDownloadPlanItem(item, video)
    }
    return DownloadPlanExecution(targets, unavailable, id, results)
}
