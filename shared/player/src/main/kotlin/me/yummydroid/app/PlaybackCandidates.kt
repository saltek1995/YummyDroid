package me.yummydroid.app

import java.util.Locale
import me.yummydroid.app.data.*

fun playbackCandidates(
    requested: VideoVariant,
    allVideos: List<VideoVariant>,
    excludedSourceKeys: Set<String>,
    manualSourceKey: String?,
): List<VideoVariant> {
    val pool = allVideos.ifEmpty { listOf(requested) }.let { videos ->
        if (requested.isOfflineAvailable) videos else videos.map(VideoVariant::withoutLocalPlayback)
    }
    val sameEpisode = pool.filter { it.animeId == requested.animeId && it.isSameEpisodeAs(requested) }
        .ifEmpty { listOf(requested) }
    val sameVoice = sameEpisode.filter { it.hasSameVoiceAs(requested) }
    return sameVoice
        .ifEmpty { listOf(requested) }
        .filterNot { it.isExternalVideo || it.playbackSourceKey in excludedSourceKeys }
        .sortedForPlaybackSource(
            requested = requested,
            manualSourceKey = manualSourceKey,
        )
}

private fun VideoVariant.sourceQualityHeight(): Int =
    sourceQualities.mapNotNull { it.height?.validPlaybackQualityHeight() }.maxOrNull()
        ?: estimatedSourceMaxVideoHeight().validPlaybackQualityHeight() ?: 0

private fun Int.validPlaybackQualityHeight(): Int? = takeIf { it in MIN_PLAYBACK_QUALITY_HEIGHT..MAX_PLAYBACK_QUALITY_HEIGHT }

private const val MIN_PLAYBACK_QUALITY_HEIGHT = 100
private const val MAX_PLAYBACK_QUALITY_HEIGHT = 4320

fun VideoVariant.estimatedSourceMaxVideoHeight(): Int {
    val lowerPlayer = player.lowercase(Locale.ROOT)
    val lowerUrl = url.lowercase(Locale.ROOT)
    return when {
        "cvh" in lowerPlayer || "iframecvh" in lowerUrl -> 1080
        "alloha" in lowerPlayer || "alloha" in lowerUrl -> 1080
        "aksor" in lowerPlayer || "aksor" in lowerUrl -> 1080
        else -> SourceQualityHeightPattern.find(url)
            ?.groupValues
            ?.getOrNull(1)
            ?.toIntOrNull()
            ?: 0
    }
}

private val SourceQualityHeightPattern = Regex("""(?i)(2160|1440|1080|720|576|540|480|360|240|144)p""")

fun List<VideoVariant>.sortedForPlaybackSource(
    requested: VideoVariant,
    manualSourceKey: String?,
    cachedSourceKey: String? = null,
): List<VideoVariant> {
    return sortedWith(
        compareBy<VideoVariant> { if (it.matchesSourceSelectionKey(manualSourceKey)) 0 else 1 }
            .thenBy { if (it.isOfflineAvailable) 0 else 1 }
            .thenBy { sourceProviderRank(it.player) }
            .thenByDescending { it.sourceQualityHeight() }
            .thenBy {
                if (manualSourceKey == null && it.matchesSourceSelectionKey(cachedSourceKey)) 0 else 1
            }
            .thenBy { if (it.hasSamePlaybackSourceAs(requested)) 0 else 1 }
            .thenBy { it.index }
            .thenBy { it.id },
    )
}
