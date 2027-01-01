package me.yummydroid.app.ui

import kotlin.math.floor
import me.yummydroid.app.PlayerEpisodeResumeChoice
import me.yummydroid.app.PlaybackQualityPreferences
import me.yummydroid.app.data.PlaybackProgress
import me.yummydroid.app.hasSameEpisodeProviderAs
import me.yummydroid.app.data.matchesPlaybackMetadataSource
import me.yummydroid.app.player.playerSelection
import me.yummydroid.app.data.VideoVariant
import me.yummydroid.app.data.episodeOrderValue
import me.yummydroid.app.data.matchingEpisodeKey
import me.yummydroid.app.data.forOfflineQuality
import me.yummydroid.app.data.PreferredQuality
import me.yummydroid.app.data.primaryOfflineFile
import me.yummydroid.app.data.qualityHeight
import me.yummydroid.app.data.selectForPreferredQuality
import me.yummydroid.app.data.withoutLocalPlayback
import me.yummydroid.app.offlinePlaybackCandidates
import me.yummydroid.app.player.PlaybackChangeKind
import me.yummydroid.app.player.PlayerSelection

internal data class ClientEpisodeQueue<T>(val episodes: List<T>, val startIndex: Int)

internal data class PlaybackChange(val change: PlayerSelection, val offer: PlayerEpisodeResumeChoice?)

internal fun VideoVariant.planPlaybackChange(
    request: PlayerSelection,
    videos: List<VideoVariant>,
    choicePending: Boolean,
    screenHeightPx: Int? = null,
    history: (Long) -> List<PlaybackProgress>,
): PlaybackChange? {
    if (choicePending || request.video.animeId != animeId) return null
    if (request.kind == PlaybackChangeKind.Episode && !request.video.hasSameEpisodeProviderAs(this)) return null
    if (request.video != this && videos.none { it.offersPlaybackSource(request.video) }) return null
    val change = request.withRecordingQuality(videos, screenHeightPx)
    return PlaybackChange(change, episodeResumeChoiceFor(change.video, change.quality, history))
}

private fun VideoVariant.offersPlaybackSource(requested: VideoVariant): Boolean =
    matchesPlaybackMetadataSource(requested) ||
        isOfflineAvailable && !requested.isOfflineAvailable && withoutLocalPlayback().matchesPlaybackMetadataSource(requested)

internal fun PlayerEpisodeResumeChoice.confirmEpisode(current: VideoVariant, position: Long, playing: Boolean) =
    current.playerSelection(video, 0, preferredQuality, playing).copy(positionMs = position.coerceAtLeast(0L))

/** Persist only explicit source and voice changes. */
internal fun PlayerSelection.rememberPlaybackChange(
    qualityPreferences: PlaybackQualityPreferences,
    rememberSource: (VideoVariant) -> Unit,
): Boolean {
    if (kind == PlaybackChangeKind.Quality) qualityPreferences.select(video.animeId, quality)
    if (kind != PlaybackChangeKind.Source && kind != PlaybackChangeKind.Voice) return false
    rememberSource(video)
    return true
}

/** The queue already chose the source. Pick a file only within an explicitly local queue. */
internal fun PlayerSelection.withRecordingQuality(
    videos: List<VideoVariant>, screenHeightPx: Int? = null,
): PlayerSelection {
    if (!video.isOfflineAvailable || kind == PlaybackChangeKind.Replay) return this
    // A concrete quality menu row already points to the exact file chosen by the viewer.
    if (kind == PlaybackChangeKind.Quality && quality.height != null) return this
    val selected = video.offlinePlaybackCandidates(
        videos, quality, screenHeightPx = screenHeightPx,
    ).firstOrNull() ?: video.forOfflineQuality(quality, screenHeightPx)
    return if (selected == video) this else copy(video = selected)
}

internal enum class EpisodeQueuePolicy {
    // The picker can display later episodes even if one in the middle is unavailable.
    ActiveSource,
    // A fixed transport must stop at the first missing episode or source change.
    FixedSource,
    // A saved position must identify one episode. That episode can have several file qualities.
    UniqueRecording,
}

internal fun playerEpisodeQueue(
    current: VideoVariant,
    available: List<VideoVariant>,
    selectedGroup: String? = current.groupKey,
    offlineOnly: Boolean = false,
): ClientEpisodeQueue<VideoVariant> {
    val local = offlineOnly || current.isOfflineAvailable
    // A provider row may also carry downloaded files. Expose only its active side.
    val variants = available.mapNotNull { video ->
        when {
            video.animeId != current.animeId -> null
            local -> video.takeIf { it.isOfflineAvailable }
            video.url.isBlank() || video.isExternalVideo -> null
            !video.isOfflineAvailable -> video
            video.url.startsWith("https://", true) || video.url.startsWith("http://", true) ->
                video.withoutLocalPlayback()
            else -> null
        }
    }
    return clientEpisodeQueue(current, variants, EpisodeQueuePolicy.ActiveSource, selectedGroup, video = { it })
}

internal fun findAdjacentPlayerVideo(
    currentVideo: VideoVariant,
    allVideos: List<VideoVariant>,
    selectedGroup: String?,
    forward: Boolean,
): VideoVariant? = findAdjacentPlayerVideos(currentVideo, allVideos, selectedGroup)
    .let { if (forward) it.second else it.first }

internal fun findAdjacentPlayerVideos(
    currentVideo: VideoVariant,
    allVideos: List<VideoVariant>,
    selectedGroup: String?,
    unavailableRecordings: List<VideoVariant> = emptyList(),
): Pair<VideoVariant?, VideoVariant?> {
    // The local picker can show later downloads. Stepping must not cross a missing position or provider.
    val (episodes, index) = if (currentVideo.isOfflineAvailable) {
        val saved = allVideos.filter { it.isOfflineAvailable && it.animeId == currentVideo.animeId }
        // A merged row can have another active file after a quality change.
        val variants = if (currentVideo in saved) saved else saved + currentVideo
        clientEpisodeQueue(
            currentVideo, variants + unavailableRecordings, EpisodeQueuePolicy.UniqueRecording,
            video = { it }, playable = { it.isOfflineAvailable },
        )
    } else playerEpisodeQueue(currentVideo, allVideos, selectedGroup)
    // Never jump over a missing numbered episode. It can still be selected explicitly later.
    val previous = episodes.getOrNull(index - 1)?.takeIf { it.canAdvanceTo(currentVideo) }
    val next = episodes.getOrNull(index + 1)?.takeIf { currentVideo.canAdvanceTo(it) }
    return previous to next
}

internal fun <T : Any> clientEpisodeQueue(
    current: T,
    available: List<T>,
    policy: EpisodeQueuePolicy,
    selectedGroup: String? = null,
    quality: PreferredQuality = PreferredQuality.Auto,
    screenHeightPx: Int? = null,
    video: (T) -> VideoVariant,
    playable: (T) -> Boolean = { true },
): ClientEpisodeQueue<T> {
    val single = ClientEpisodeQueue(listOf(current), 0)
    val selected = video(current)
    val flexible = policy == EpisodeQueuePolicy.ActiveSource
    val title = available.filter {
        val variant = video(it)
        variant.animeId == selected.animeId && (!flexible || !variant.isExternalVideo)
    }
    if (title.isEmpty()) return single
    if (!flexible && (selected.animeId <= 0 || current !in title)) return single
    val candidates = EpisodeQueueCandidates(
        current, selected, title, policy, selectedGroup, quality, screenHeightPx, video, playable,
    )
    val queue = if (flexible) candidates.activeQueue() else candidates.fixedQueue(title)
    return queue ?: single
}

private class EpisodeQueueCandidates<T : Any>(
    private val current: T,
    private val selected: VideoVariant,
    title: List<T>,
    policy: EpisodeQueuePolicy,
    selectedGroup: String?,
    private val quality: PreferredQuality,
    private val screenHeightPx: Int?,
    private val video: (T) -> VideoVariant,
    private val playable: (T) -> Boolean,
) {
    private val flexible = policy == EpisodeQueuePolicy.ActiveSource
    private val source = title.filter {
        val candidate = video(it)
        if (flexible) candidate.hasSameEpisodeProviderAs(selected)
        else candidate.sameQueueSourceAs(selected)
    }
    private val preferred = if (flexible && selectedGroup != null && selectedGroup != selected.groupKey) {
        source.firstOrNull { video(it).groupKey == selectedGroup }?.let(video) ?: selected
    } else selected
    private val byKey = source.groupBy { video(it).matchingEpisodeKey }
    private val recordingCounts = if (policy == EpisodeQueuePolicy.UniqueRecording) {
        source.distinctBy { item -> video(item).let { Triple(it.id, it.matchingEpisodeKey, it.episodeOrderValue()) } }
            .groupingBy { video(it).episodeOrderValue() }.eachCount()
    } else null

    private fun candidate(variants: List<T>): T? {
        if (recordingCounts != null) {
            val order = video(variants.first()).episodeOrderValue()
            if (recordingCounts[order] != 1 || variants.any { video(it).episodeOrderValue() != order }) return null
            val eligible = variants.filter(playable)
            if (current in eligible) return current
            return eligible.selectForPreferredQuality(
                quality, height = { video(it).primaryOfflineFile()?.qualityHeight() }, screenHeightPx = screenHeightPx,
            )
        }
        if (variants.size == 1) return variants.first().takeIf(playable)
        val eligible = variants.filter(playable)
        if (eligible.size <= 1) return eligible.singleOrNull()
        // Multiple recordings can refer to one episode of the same voice.
        val group = eligible.filter { video(it).groupKey == preferred.groupKey }.ifEmpty { eligible }
        val best = group.map(video).preferredEpisodeVariant(preferred.groupKey, null)
        return group.first { video(it) == best }
    }

    fun activeQueue(): ClientEpisodeQueue<T>? {
        val resolved = byKey.values.mapNotNullTo(ArrayList<T>(byKey.size), ::candidate)
        resolved.sortWith(compareBy(playerEpisodeOrder, video))
        val start = resolved.map(video).episodeIndexForKey(selected.matchingEpisodeKey) ?: return null
        resolved[start] = current
        return ClientEpisodeQueue(resolved, start)
    }

    // Retain unavailable positions in picker order so neither direction skips them.
    fun fixedQueue(title: List<T>): ClientEpisodeQueue<T>? {
        val order = EpisodeCatalog(title.map(video)).presentation(selected.groupKey).displayVideos
        val start = order.episodeIndexForKey(selected.matchingEpisodeKey) ?: return null
        fun at(index: Int): T? = byKey[order.episodeKeyAt(index)]?.let(::candidate)
        if (recordingCounts != null && at(start) != current) return null
        val episodes = ArrayDeque<T>()
        episodes.add(current)
        for (index in start - 1 downTo 0) {
            val previous = at(index) ?: break
            if (!video(previous).immediatelyPrecedes(video(episodes.first()))) break
            episodes.addFirst(previous)
        }
        val startIndex = episodes.lastIndex
        for (index in start + 1 until order.size) {
            val next = at(index) ?: break
            if (!video(episodes.last()).immediatelyPrecedes(video(next))) break
            episodes.addLast(next)
        }
        return ClientEpisodeQueue(episodes, startIndex)
    }
}

internal fun <T> List<T>.isConsistentFixedQueue(video: (T) -> VideoVariant?): Boolean {
    val keys = hashSetOf<String>()
    var previous: VideoVariant? = null
    for (item in this) {
        val next = video(item) ?: return false
        if (!keys.add(next.matchingEpisodeKey)) return false
        if (previous != null && (!previous.sameQueueSourceAs(next) || !previous.immediatelyPrecedes(next))) return false
        previous = next
    }
    return isNotEmpty()
}

private fun VideoVariant.sameQueueSourceAs(other: VideoVariant) =
    animeId == other.animeId && player == other.player && playerId == other.playerId && dubbing == other.dubbing

private fun VideoVariant.canAdvanceTo(next: VideoVariant): Boolean =
    episodeOrderValue() == null || next.episodeOrderValue() == null || immediatelyPrecedes(next)

private fun VideoVariant.immediatelyPrecedes(next: VideoVariant): Boolean {
    val from = episodeOrderValue() ?: return false
    val to = next.episodeOrderValue() ?: return false
    // Fractional extras can sit between episodes, but cannot take the place of a missing whole number.
    return from >= 0 && from < to && to <= floor(from) + 1
}
