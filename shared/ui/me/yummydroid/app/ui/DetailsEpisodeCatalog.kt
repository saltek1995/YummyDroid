package me.yummydroid.app.ui

import me.yummydroid.app.data.PreferredQuality
import me.yummydroid.app.data.Anime
import me.yummydroid.app.data.WatchedPolicy
import me.yummydroid.app.data.UserAnimeMark
import me.yummydroid.app.PlayerEpisodeResumeChoice
import me.yummydroid.app.currentResume
import me.yummydroid.app.matchesShelfProgress
import me.yummydroid.app.PlaybackPosition
import me.yummydroid.app.selectInitialVideoSelection
import me.yummydroid.app.withHistory
import me.yummydroid.app.data.PlaybackSelection
import me.yummydroid.app.data.PlaybackProgress
import me.yummydroid.app.data.episodeOrderValue
import me.yummydroid.app.data.episodeCoverage
import me.yummydroid.app.data.VideoVariant
import me.yummydroid.app.data.isSameEpisodeAs
import me.yummydroid.app.data.matchingEpisodeKey
import me.yummydroid.app.data.matchingVoiceKey
import me.yummydroid.app.data.savedPlaybackVoiceKey
import me.yummydroid.app.data.siteDefaultVideo
import me.yummydroid.app.sourceSelectionKey
import me.yummydroid.app.player.preferredForVoice
import me.yummydroid.app.player.sourceChoicesForVoice

// PlayerVideoSelection
internal val VideoVariant.playerOrder: Double get() = episodeOrderValue() ?: Double.MAX_VALUE

internal val playerEpisodeOrder = compareBy<VideoVariant> { it.playerOrder }
    .thenBy { it.index.takeIf { index -> index > 0 } ?: Int.MAX_VALUE }
    .thenBy { if (it.isOfflineAvailable) 0 else 1 }
    .thenBy { it.id }

internal fun List<VideoVariant>.sortedForPlayer(): List<VideoVariant> = sortedWith(playerEpisodeOrder)

internal fun List<VideoVariant>.preferredEpisodeVariant(
    preferredGroupKey: String?,
    preferredVoiceKey: String?,
): VideoVariant? {
    // The empty key identifies an unnamed voice. Only null means no preference.
    val scoped = preferredVoiceKey?.let { key -> filter { it.matchingVoiceKey == key } }
        ?.takeIf { it.isNotEmpty() } ?: this
    return scoped.minWithOrNull(
        compareBy<VideoVariant> { if (it.groupKey == preferredGroupKey) 0 else 1 }
            .thenBy { if (it.isOfflineAvailable) 0 else 1 }
            .thenBy { it.providerRank }
            .thenBy { it.index }
            .thenBy { it.id },
    )
}

internal fun List<VideoVariant>.sortedForPlayer(
    preferredGroupKey: String?,
    preferredVoiceKey: String? = matchingVoiceKeyForGroup(preferredGroupKey),
): List<VideoVariant> {
    val scopedVideos = filter {
        (preferredGroupKey == null || it.groupKey == preferredGroupKey) &&
            (preferredVoiceKey == null || it.matchingVoiceKey == preferredVoiceKey)
    }
    return scopedVideos.groupBy { it.matchingEpisodeKey }
        .values
        .mapNotNull { variants -> variants.preferredEpisodeVariant(preferredGroupKey, null) }
        .sortedForPlayer()
}

internal fun List<VideoVariant>.matchingVoiceKeyForGroup(groupKey: String?): String? {
    return groupKey
        ?.takeIf { it.isNotBlank() }
        ?.let { key -> firstOrNull { it.groupKey == key }?.matchingVoiceKey }
        ?.takeIf { it.isNotBlank() }
}

// VideoPickerPresentation
private const val EpisodeProgressMinVisibleFraction = 0.08f

internal data class VideoPickerPresentation(
    val selectedSourceKey: String?,
    val selectedVoiceKey: String,
    val displayVideos: List<VideoVariant>,
    val episodeViewsByKey: Map<String, Long>,
)

internal fun List<VideoVariant>.pickerVoiceKey(selectedGroup: String?): String? {
    if (selectedGroup != null) {
        firstOrNull { it.groupKey == selectedGroup }?.let { return it.matchingVoiceKey }
        if (any { it.matchingVoiceKey == selectedGroup }) return selectedGroup
        val savedVoice = selectedGroup.savedPlaybackVoiceKey()
        if (any { it.matchingVoiceKey == savedVoice }) return savedVoice
    }
    return siteDefaultVideo()?.matchingVoiceKey
}

/** The API returns all sources together. Index once, even when switching voices. */
internal class EpisodeCatalog(val videos: List<VideoVariant>) {
    private val episodes = linkedMapOf<String, MutableList<VideoVariant>>()
    private val views = mutableMapOf<String, Long>()
    val episodeCount: Int get() = episodes.size
    // A provider can repeat the same dub for every episode. An unnamed track is still one choice.
    val voices by lazy { videos.groupBy(VideoVariant::matchingVoiceKey) }

    fun sourceChoicesForVoice(voice: String, currentGroup: String?): List<VideoVariant> {
        if (currentGroup == null) return emptyList()
        val variants = voices.getValue(voice)
        val current = videos.firstOrNull { it.groupKey == currentGroup }
            ?: return variants.distinctBy { it.groupKey }
        return variants.sourceChoicesForVoice(current).distinctBy { it.groupKey }
    }

    fun groupForVoice(voice: String, currentGroup: String?): String {
        val current = videos.firstOrNull { it.groupKey == currentGroup }
        return voices.getValue(voice).preferredForVoice(current).groupKey
    }

    init {
        val counted = hashSetOf<Long>()
        for (video in videos) {
            val key = video.matchingEpisodeKey
            episodes.getOrPut(key) { mutableListOf() }.add(video)
            if (counted.add(video.id)) views[key] = (views[key] ?: 0L) + video.views
        }
    }

    // Fractional extras (e.g. 1168.5) remain playable but cannot fill a gap in the aired series.
    fun availability(episodeAired: Int) = episodes.keys.let { keys ->
        val numbered = if (episodeAired > 0) keys.filter { (it.toIntOrNull() ?: 0) > 0 } else emptyList()
        numbered.ifEmpty { keys }.episodeCoverage({ it }, { episodes.getValue(it).first().episode })
    }

    fun initialGroup(
        history: PlaybackProgress?, selection: PlaybackSelection? = null, offline: Boolean = false,
    ): String? = selectInitialVideoSelection(videos, offline, selection).withHistory(videos, history, offline)

    /** A display row can stand in for a missing group, but it cannot silently start playback. */
    fun sourceChoicesFor(video: VideoVariant, selectedGroup: String?, offline: Boolean): List<VideoVariant> {
        if (selectedGroup == null || selectedGroup == video.groupKey || selectedGroup == video.matchingVoiceKey) {
            return emptyList()
        }
        val candidates = episodes[video.matchingEpisodeKey].orEmpty().filter {
            it.animeId == video.animeId && (!offline || it.isOfflineAvailable)
        }
        val voice = videos.pickerVoiceKey(selectedGroup)
        return candidates.filter { it.matchingVoiceKey == voice }.ifEmpty { candidates }
            .distinctBy { it.groupKey to it.sourceSelectionKey }
    }

    fun presentation(selectedGroup: String?): VideoPickerPresentation {
        val source = selectedGroup?.takeIf { key -> videos.any { it.groupKey == key } }
        val voice = checkNotNull(videos.pickerVoiceKey(selectedGroup))
        return VideoPickerPresentation(source, voice, EpisodeList(episodes.values, source, voice), views)
    }
}

/** Resolve sources only for pages being read. Ambiguous episode numbers and ties
 * need the selected variant earlier to preserve the player's exact ordering. */
internal class EpisodeChoice(private val variants: List<VideoVariant>, source: String?, voice: String?) {
    val episodeKey get() = variants.first().matchingEpisodeKey
    val selected by lazy { checkNotNull(variants.preferredEpisodeVariant(source, voice)) }
    private val order = variants.first().playerOrder.let { first ->
        if (variants.all { it.playerOrder.compareTo(first) == 0 }) first else selected.playerOrder
    }

    fun numberLabel(): String {
        val first = variants.first()
        return if (first.episode.isNotBlank() && variants.all { it.episode == first.episode }) {
            first.shortEpisodeNumberLabel()
        } else selected.shortEpisodeNumberLabel()
    }

    companion object {
        val ordering = compareBy<EpisodeChoice> { it.order }.thenComparator { a, b ->
            playerEpisodeOrder.compare(a.selected, b.selected)
        }
    }
}

private class EpisodeList(
    groups: Collection<List<VideoVariant>>,
    source: String?,
    voice: String,
) : AbstractList<VideoVariant>(), RandomAccess {
    private val ordered = groups.map { EpisodeChoice(it, source, voice) }.sortedWith(EpisodeChoice.ordering)

    override val size get() = ordered.size
    override fun get(index: Int) = ordered[index].selected
    fun numberAt(index: Int) = ordered[index].numberLabel()
    fun keyAt(index: Int) = ordered[index].episodeKey
}

// Looking up a saved episode must not resolve the preferred player for every earlier episode.
internal fun List<VideoVariant>.episodeKeyAt(index: Int): String =
    if (this is EpisodeList) keyAt(index) else get(index).matchingEpisodeKey

internal fun List<VideoVariant>.episodeIndexForKey(key: String?): Int? =
    if (key == null) null else indices.firstOrNull { episodeKeyAt(it) == key }

internal fun List<VideoVariant>.episodeNumberAt(index: Int): String =
    if (this is EpisodeList) numberAt(index) else get(index).shortEpisodeNumberLabel()

internal fun PlaybackProgress.watchProgressFraction(): Float {
    if (positionMs <= 0L) return 0f
    val duration = durationMs.takeIf { it > 0L } ?: return EpisodeProgressMinVisibleFraction
    return (positionMs.toFloat() / duration.toFloat())
        .coerceIn(EpisodeProgressMinVisibleFraction, 1f)
}

internal fun PlaybackProgress.safeResumePositionMs(): Long? =
    PlaybackPosition(positionMs, durationMs).safeResumePositionMs

// DetailsPlaybackPolicy
internal data class HeroResumeTarget(
    val video: VideoVariant,
    val positionMs: Long,
)

internal fun List<VideoVariant>.heroStartVideo(selectedGroup: String?): VideoVariant? {
    if (isEmpty()) return null
    val preferredGroup = selectedGroup ?: siteDefaultVideo()?.groupKey
    return asSequence()
        .filter { it.groupKey == preferredGroup }
        .groupBy(VideoVariant::matchingEpisodeKey)
        .values.asSequence()
        .map { EpisodeChoice(it, preferredGroup, null) }
        .minWithOrNull(EpisodeChoice.ordering)?.selected
}

internal fun VideoVariant.episodeResumeChoiceFor(
    target: VideoVariant,
    preferredQuality: PreferredQuality,
    readHistory: (Long) -> List<PlaybackProgress>,
): PlayerEpisodeResumeChoice? {
    if (animeId == target.animeId && isSameEpisodeAs(target)) return null
    val saved = readHistory(target.animeId).filter { target.matchesShelfProgress(it) }.progressFor(target) ?: return null
    val position = PlaybackPosition(saved.positionMs, saved.durationMs)
    if (!position.unfinished) return null
    return PlayerEpisodeResumeChoice(target, position.safeResumePositionMs ?: return null, preferredQuality)
}

internal fun PlaybackProgress?.resolveShelfResume(
    requested: PlaybackProgress,
    title: Anime,
    policy: WatchedPolicy,
    mark: UserAnimeMark?,
    videos: List<VideoVariant>,
    preferredGroupKey: String? = null,
): HeroResumeTarget? {
    val progress = currentResume(requested, title, policy, mark) ?: return null
    return progress.shelfTarget(videos, preferredGroupKey)
}

internal fun PlaybackProgress.shelfTarget(
    videos: List<VideoVariant>, preferredGroupKey: String? = null,
): HeroResumeTarget? = listOf(this).resolveLatestResumeTarget(
    videos.filter { it.matchesShelfProgress(this) }, preferredGroupKey,
)

internal fun PlaybackProgress?.resolveResumeTarget(
    videos: List<VideoVariant>,
): HeroResumeTarget? {
    val progress = this ?: return null
    if (videos.isEmpty()) return null
    val safePosition = progress.safeResumePositionMs() ?: return null
    val video = videos.firstOrNull { candidate ->
        candidate.matchesPlaybackProgress(progress, requireGroup = true)
    } ?: videos.firstOrNull { candidate ->
        candidate.matchesPlaybackProgress(progress, requireGroup = false)
    } ?: return null

    return HeroResumeTarget(video, safePosition)
}

internal fun Iterable<PlaybackProgress>.resolveLatestResumeTarget(
    videos: List<VideoVariant>,
    preferredGroupKey: String? = null,
): HeroResumeTarget? {
    if (videos.isEmpty()) return null
    // Keep the usual newest-history fast path; index only after repeated failed full scans.
    var fullScanMisses = 0
    var index: ResumeVideoIndex? = null
    val target = asSequence()
        .sortedByDescending { progress -> progress.updatedAtMs }
        .mapNotNull { progress ->
            if (progress.safeResumePositionMs() == null) return@mapNotNull null
            val candidates = if (fullScanMisses < 2) videos else {
                val prepared = index ?: ResumeVideoIndex(videos).also { index = it }
                prepared.candidates(progress)
            }
            progress.resolveResumeTarget(candidates).also { if (it == null) fullScanMisses++ }
        }
        .firstOrNull()
        ?: return null
    val group = preferredGroupKey ?: return target
    val preferred = videos.filter { it.isSameEpisodeAs(target.video) && it.groupKey == group }
        .preferredEpisodeVariant(group, null) ?: return null
    return target.copy(video = preferred)
}

/** Narrow the search in either direction without changing history order or source priority.
 * The original matcher still decides which of the candidates actually match. */
private class EpisodeMatchIndex<T>(
    private val items: List<T>,
    id: (T) -> Long,
    episode: (T) -> String,
    alias: ((T) -> String)? = null,
) {
    private val byId = mutableMapOf<Long, MutableList<Int>>()
    private val byEpisode = mutableMapOf<Any, MutableList<Int>>()

    init {
        items.forEachIndexed { index, item ->
            val videoId = id(item)
            if (videoId > 0) byId.getOrPut(videoId) { mutableListOf() }.add(index)
            val key = episodeKey(episode(item))
            val alternate = alias?.let { episodeKey(it(item)) }
            if (key != null) byEpisode.getOrPut(key) { mutableListOf() }.add(index)
            if (alternate != null && alternate != key) byEpisode.getOrPut(alternate) { mutableListOf() }.add(index)
        }
    }

    fun candidates(id: Long, episode: String, alias: String? = null): List<T> {
        if (items.isEmpty()) return emptyList()
        val positions = sortedSetOf<Int>()
        positions.addAll(byId[id].orEmpty())
        episodeKey(episode)?.let { positions.addAll(byEpisode[it].orEmpty()) }
        alias?.let(::episodeKey)?.let { positions.addAll(byEpisode[it].orEmpty()) }
        return positions.map(items::get)
    }

    private fun episodeKey(value: String): Any? {
        val trimmed = value.trim().ifEmpty { return null }
        val number = trimmed.replace(',', '.').toDoubleOrNull() ?: return trimmed
        return if (number == 0.0) 0.0 else number
    }
}

internal class ResumeVideoIndex(videos: List<VideoVariant>) {
    private val index = EpisodeMatchIndex(videos, VideoVariant::id, VideoVariant::episode, VideoVariant::matchingEpisodeKey)

    fun candidates(progress: PlaybackProgress) = index.candidates(progress.videoId, progress.episode)
}

internal class EpisodeProgressIndex(history: List<PlaybackProgress>) {
    private val index = EpisodeMatchIndex(history, PlaybackProgress::videoId, PlaybackProgress::episode)

    fun progressFor(video: VideoVariant) =
        index.candidates(video.id, video.episode, video.matchingEpisodeKey).progressFor(video)
}

internal fun List<PlaybackProgress>.progressFor(video: VideoVariant): PlaybackProgress? {
    return firstOrNull { progress -> video.matchesPlaybackProgress(progress, requireGroup = true) }
        ?: firstOrNull { progress -> video.matchesPlaybackProgress(progress, requireGroup = false) }
}

internal fun VideoVariant.matchesPlaybackProgress(
    progress: PlaybackProgress,
    requireGroup: Boolean,
): Boolean {
    if (matchesProgressVideoId(progress)) return true
    if (!matchesProgressSource(progress, requireGroup)) return false
    return matchesProgressEpisode(progress.episode)
}

private fun VideoVariant.matchesProgressVideoId(progress: PlaybackProgress): Boolean {
    return progress.videoId > 0L && id == progress.videoId
}

private fun VideoVariant.matchesProgressSource(
    progress: PlaybackProgress,
    requireGroup: Boolean,
): Boolean {
    return if (requireGroup) {
        progress.groupKey.isNotBlank() && groupKey == progress.groupKey
    } else {
        matchesProgressVoice(progress)
    }
}

private fun VideoVariant.matchesProgressEpisode(progressEpisode: String): Boolean {
    if (progressEpisode.isBlank()) return false
    return episode.matchesProgressEpisode(progressEpisode) ||
        matchingEpisodeKey.matchesProgressEpisode(progressEpisode)
}

private fun VideoVariant.matchesProgressVoice(progress: PlaybackProgress): Boolean {
    val progressVoiceKey = progress.groupKey.savedPlaybackVoiceKey()
    return progressVoiceKey.isBlank() || matchingVoiceKey == progressVoiceKey
}

internal enum class EpisodeMarkScope { Current, Earlier, ThroughCurrent, All }

internal val VideoVariant.hasSiteEpisodeActions: Boolean get() = animeId > 0L && id > 0L

private fun VideoVariant.sharesEpisodeMarkGroup(video: VideoVariant, selectedVoice: String): Boolean =
    hasSiteEpisodeActions && animeId == video.animeId && matchingVoiceKey == selectedVoice &&
        subscriptionVoiceKey == video.subscriptionVoiceKey

/** Preserve the visible player order, including specials and fractional episodes. */
internal fun episodeMarkTargets(
    video: VideoVariant,
    displayed: List<VideoVariant>,
    selectedVoice: String,
): Map<EpisodeMarkScope, List<VideoVariant>> = buildMap {
    if (!video.hasSiteEpisodeActions) return@buildMap
    put(EpisodeMarkScope.Current, listOf(video))
    // Missing episodes in a voice may be filled by another voice. Only allow a single edit there.
    if (video.matchingVoiceKey != selectedVoice) return@buildMap
    val group = displayed.filter { it.sharesEpisodeMarkGroup(video, selectedVoice) }.distinctBy { it.matchingEpisodeKey }
    val index = group.indexOfFirst { it.matchingEpisodeKey == video.matchingEpisodeKey }
    if (index < 0 || group.size < 2) return@buildMap
    if (index > 0) {
        put(EpisodeMarkScope.Earlier, group.take(index))
        put(EpisodeMarkScope.ThroughCurrent, group.take(index + 1))
    }
    put(EpisodeMarkScope.All, group)
}
