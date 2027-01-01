package me.yummydroid.app

import me.yummydroid.app.data.PreferredQuality
import me.yummydroid.app.data.VideoVariant
import me.yummydroid.app.data.matchingVoiceKey

internal fun planEpisode(
    id: Long,
    episode: String = "1",
    player: String = "CVH",
    dubbing: String = "Voice A",
    quality: Int = 1080,
) = downloadPlanTestVideo(id, player, dubbing, episode, quality)

internal fun testDownloadPlan(
    videos: List<VideoVariant>,
    voices: List<VideoVariant>,
    qualities: List<PreferredQuality> = listOf(PreferredQuality.P1080),
    onlyMissing: Boolean = false,
    episodeSelectionsByVoice: Map<String, DownloadEpisodeSelection> = emptyMap(),
): DownloadPlanBuildResult {
    val order = voices.map { it.matchingVoiceKey }
    return buildDownloadPlan(
        animeId = 100,
        animeTitle = "Anime",
        videos = videos,
        acceptableQualities = qualities,
        selectedVoiceKeys = order.toSet(),
        voiceOrder = order,
        onlyMissing = onlyMissing,
        episodeSelectionsByVoice = episodeSelectionsByVoice,
    )
}
