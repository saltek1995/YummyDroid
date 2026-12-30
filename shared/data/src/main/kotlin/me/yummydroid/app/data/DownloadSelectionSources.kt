package me.yummydroid.app.data

import java.util.Locale
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

val VideoVariant.downloadSourceKey: String
    get() = player.cleanVideoSourceLabel().trim().lowercase(Locale.ROOT)
        .ifBlank { url.toHttpUrlOrNull()?.host ?: "unknown" }

class DownloadSourceCoolingDown(val retryAtMs: Long, statusCode: Int? = null) :
    DownloadTransferFailure("Download source is temporarily restricted", statusCode)

fun VideoVariant.withoutLocalPlayback(): VideoVariant {
    if (localPlaybackUrl.isEmpty() && localMimeType == null && localBytes == 0L && localFiles.isEmpty()) return this
    return copy(localPlaybackUrl = "", localMimeType = null, localBytes = 0L, localFiles = emptyList())
}

fun OfflineVideoFile.matchesPreferredQuality(preferredQuality: PreferredQuality): Boolean {
    val preferredHeight = preferredQuality.height ?: return true
    return qualityHeight() == preferredHeight
}

// DownloadQualitySelection
fun Iterable<VideoVariant>.downloadCoverageQualityTitles(
    resolvedQualities: List<PreferredQuality>,
): List<String> {
    val resolvedHeights = resolvedQualities.mapNotNull { it.height }
    val knownHeights = knownSourceQualityHeights()
    return (resolvedHeights + knownHeights)
        .distinct()
        .sortedDescending()
        .map { "${it}p" }
}

// A frame may now expose a different fixed file, or only an interactive player.
internal val VideoVariant.cachedDownloadQualities: List<SourceQuality>
    get() {
        if (sourceQualities.isEmpty() || isPlaybackOnlySource) return emptyList()
        return when (playbackRequest()?.route) {
            PlaybackRoute.YummyFrame, PlaybackRoute.Sibnet, PlaybackRoute.Vk -> emptyList()
            else -> sourceQualities
        }
    }

fun Iterable<VideoVariant>.knownSourceQualityHeights(): List<Int> {
    return flatMap { it.cachedDownloadQualities }
        .mapNotNull { it.height.validVideoQualityHeight() }
        .distinct()
        .sortedDescending()
}

fun VideoVariant.hasDownloadedQuality(preferredQuality: PreferredQuality): Boolean {
    return offlineFiles.any { it.isCompletedDownload(preferredQuality) }
}

fun OfflineVideoFile.isCompletedDownload(preferredQuality: PreferredQuality): Boolean {
    return playbackUrl.isNotBlank() && bytes > 0L && matchesPreferredQuality(preferredQuality)
}

fun VideoVariant.maxKnownSourceQualityHeight(): Int {
    return listOf(this).knownSourceQualityHeights().maxOrNull() ?: 0
}

fun List<VideoVariant>.downloadQualitySamples(): List<VideoVariant> =
    groupBy { it.downloadPlanVoiceKey to it.downloadSourceKey }
        .values.mapNotNull { it.selectDownloadQualitySampleCandidate() }

fun List<VideoVariant>.selectDownloadQualitySampleCandidate(): VideoVariant? {
    return filterNot { it.isPlaybackOnlySource }.minWithOrNull(downloadSampleComparator())
}

private fun downloadSampleComparator(): Comparator<VideoVariant> {
    return compareByDescending<VideoVariant> { it.maxKnownSourceQualityHeight() > 0 }
        .thenByDescending { it.maxKnownSourceQualityHeight() }
        .thenByDescending { it.episodeOrderValue() ?: Double.NEGATIVE_INFINITY }
        .thenBy { it.index }
        .thenBy { it.id }
}
