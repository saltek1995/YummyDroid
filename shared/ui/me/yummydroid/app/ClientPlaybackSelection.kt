package me.yummydroid.app

import me.yummydroid.app.data.PreferredQuality
import me.yummydroid.app.data.PlaybackProgress
import me.yummydroid.app.data.PlaybackSelection
import me.yummydroid.app.data.PlaybackSelections
import me.yummydroid.app.data.VideoVariant
import me.yummydroid.app.data.matchingVoiceKey
import me.yummydroid.app.data.siteDefaultVideo
import me.yummydroid.app.ui.resolveResumeTarget

internal fun VideoVariant.toPlaybackSelection(updatedAtMs: Long): PlaybackSelection {
    return PlaybackSelection(
        animeId = animeId,
        groupKey = groupKey,
        voiceKey = matchingVoiceKey,
        sourceKey = sourceSelectionKey,
        updatedAtMs = updatedAtMs,
    )
}

internal fun PlaybackSelections.rememberSource(viewer: Long?, video: VideoVariant) {
    save(viewer, video.toPlaybackSelection(System.currentTimeMillis()))
}

internal fun PlaybackSelection.sourceFor(video: VideoVariant): String? =
    sourceKey.takeIf { animeId == video.animeId && (voiceKey.isBlank() || voiceKey == video.matchingVoiceKey) && it.isNotBlank() }

internal fun selectInitialVideoGroup(
    videos: List<VideoVariant>,
    offlineMode: Boolean,
    playbackSelection: PlaybackSelection? = null,
): String? = selectInitialVideoSelection(videos, offlineMode, playbackSelection).groupKey

internal data class InitialVideoSelection(
    val groupKey: String?,
    val restoredGroupKey: String?,
)

internal fun selectInitialVideoSelection(
    videos: List<VideoVariant>,
    offlineMode: Boolean,
    playbackSelection: PlaybackSelection?,
): InitialVideoSelection {
    val playableVideos = if (offlineMode) {
        videos.filter(VideoVariant::isOfflineAvailable)
    } else {
        videos
    }
    playableVideos.preferredPlaybackSelection(playbackSelection)?.groupKey?.let { restoredGroup ->
        return InitialVideoSelection(groupKey = restoredGroup, restoredGroupKey = restoredGroup)
    }
    return InitialVideoSelection(groupKey = playableVideos.siteDefaultVideo()?.groupKey, restoredGroupKey = null)
}

/** An explicit choice wins. Otherwise history supplies a voice, and site order supplies its source. */
internal fun InitialVideoSelection.withHistory(
    videos: List<VideoVariant>, history: PlaybackProgress?, offlineMode: Boolean,
): String? {
    if (restoredGroupKey != null) return restoredGroupKey
    val saved = history?.takeIf { it.animeId == videos.firstOrNull()?.animeId } ?: return groupKey
    val previous = videos.firstOrNull { saved.videoId > 0 && saved.videoId == it.id }
        ?: saved.resolveResumeTarget(videos)?.video
    return videos.automaticGroupForVoice(previous?.groupKey ?: saved.groupKey, offlineMode) ?: groupKey
}

internal fun List<VideoVariant>.preferredPlaybackSelection(selection: PlaybackSelection?): VideoVariant? {
    val preferred = selection?.takeIf { it.animeId == firstOrNull()?.animeId } ?: return null
    val voiceCandidates = if (preferred.voiceKey.isBlank()) {
        this
    } else {
        filter { it.matchingVoiceKey == preferred.voiceKey }
    }
    if (voiceCandidates.isEmpty()) return null
    return voiceCandidates.firstOrNull { it.matchesSourceSelectionKey(preferred.sourceKey) }
        ?: voiceCandidates.firstOrNull { it.groupKey == preferred.groupKey }
        ?: voiceCandidates.siteDefaultVideo()
}

internal fun resolveSelectedPlaybackGroup(
    videos: List<VideoVariant>,
    playbackSelection: PlaybackSelection?,
    progressGroupKey: String?,
    currentGroupKey: String?,
    groupAtRefreshStart: String? = currentGroupKey,
    offlineMode: Boolean = false,
): String? {
    val playableVideos = if (offlineMode) videos.filter(VideoVariant::isOfflineAvailable) else videos
    fun String?.validGroup(): String? = takeIf { key ->
        !key.isNullOrBlank() && playableVideos.any { it.groupKey == key }
    }

    val currentGroup = currentGroupKey.validGroup()
    val changedDuringRefresh = currentGroup?.takeIf { it != groupAtRefreshStart }
    return changedDuringRefresh
        ?: playableVideos.preferredPlaybackSelection(playbackSelection)?.groupKey
        ?: videos.automaticGroupForVoice(progressGroupKey, offlineMode)
        ?: videos.automaticGroupForVoice(currentGroup, offlineMode)
}

private fun List<VideoVariant>.automaticGroupForVoice(groupKey: String?, offlineMode: Boolean): String? {
    val previous = firstOrNull { it.groupKey == groupKey } ?: return null
    val available = filter { it.matchingVoiceKey == previous.matchingVoiceKey && (!offlineMode || it.isOfflineAvailable) }
    val best = available.siteDefaultVideo() ?: return null
    return if (previous.providerRank == best.providerRank && (!offlineMode || previous.isOfflineAvailable)) {
        previous.groupKey
    } else best.groupKey
}

internal class PlaybackQualityPreferences {
    private val selections = mutableMapOf<Long, PreferredQuality>()

    fun clear() = selections.clear()

    fun forAnime(animeId: Long, defaultQuality: PreferredQuality): PreferredQuality =
        selections[animeId] ?: defaultQuality

    fun select(animeId: Long, quality: PreferredQuality) {
        if (animeId > 0L) selections[animeId] = quality
    }
}
