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
    playableVideos.restoredPlaybackGroup(playbackSelection, offlineMode)?.let { restoredGroup ->
        return InitialVideoSelection(groupKey = restoredGroup, restoredGroupKey = restoredGroup)
    }
    return InitialVideoSelection(groupKey = playableVideos.siteDefaultVideo()?.groupKey, restoredGroupKey = null)
}

/** Only a history entry lacking both a known video and a group needs an initial source. */
internal fun InitialVideoSelection.withHistory(
    videos: List<VideoVariant>, history: PlaybackProgress?, offlineMode: Boolean,
): String? {
    if (restoredGroupKey != null) return restoredGroupKey
    val saved = history?.takeIf { it.animeId == videos.firstOrNull()?.animeId } ?: return groupKey
    val previous = videos.firstOrNull { saved.videoId > 0 && saved.videoId == it.id }?.groupKey
        ?: saved.groupKey.takeIf { it.isNotBlank() }
        ?: saved.resolveResumeTarget(videos)?.video?.groupKey
    return videos.retainedGroup(previous, offlineMode) ?: groupKey
}

private fun List<VideoVariant>.restoredPlaybackGroup(selection: PlaybackSelection?, offlineMode: Boolean): String? {
    val preferred = selection?.takeIf { it.animeId == firstOrNull()?.animeId } ?: return null
    val voice = filter { it.matchingVoiceKey == preferred.voiceKey }
    // A group identifies both the player and the voice. A title can still show the missing
    // group's episodes, but launching another provider now requires an explicit selection.
    return voice.firstOrNull { it.groupKey == preferred.groupKey }?.groupKey
        ?: voice.firstOrNull { it.matchesSourceSelectionKey(preferred.sourceKey) && !it.isOfflineAvailable }?.groupKey
        ?: preferred.groupKey.takeIf { !offlineMode && it.isNotBlank() }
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
    val currentGroup = videos.retainedGroup(currentGroupKey, offlineMode)
    val changedDuringRefresh = currentGroup?.takeIf { it != groupAtRefreshStart }
    return changedDuringRefresh
        ?: playableVideos.restoredPlaybackGroup(playbackSelection, offlineMode)
        ?: videos.retainedGroup(progressGroupKey, offlineMode)
        ?: currentGroup
}

private fun List<VideoVariant>.retainedGroup(key: String?, offlineMode: Boolean): String? =
    key?.takeIf { it.isNotBlank() && isNotEmpty() && (!offlineMode || any { video -> video.groupKey == key && video.isOfflineAvailable }) }

internal class PlaybackQualityPreferences {
    private val selections = mutableMapOf<Long, PreferredQuality>()

    fun clear() = selections.clear()

    fun forAnime(animeId: Long, defaultQuality: PreferredQuality): PreferredQuality =
        selections[animeId] ?: defaultQuality

    fun select(animeId: Long, quality: PreferredQuality) {
        if (animeId > 0L) selections[animeId] = quality
    }
}
