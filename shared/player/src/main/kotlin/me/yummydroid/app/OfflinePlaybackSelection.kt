package me.yummydroid.app

import me.yummydroid.app.data.*

/** Match the original provider even when the playback source is currently labelled "local". */
private fun VideoVariant.sameRecordingSource(other: VideoVariant): Boolean {
    if (!hasSamePlaybackContextAs(other)) return false
    // Saved download tickets deliberately omit the provider URL.
    if (url.isBlank() || other.url.isBlank()) return when {
        id > 0 && id == other.id -> true
        playerId > 0 && other.playerId > 0 -> playerId == other.playerId
        else -> matchingPlayerKey.isNotBlank() && matchingPlayerKey == other.matchingPlayerKey
    }
    return withoutLocalPlayback().hasSamePlaybackSourceAs(other.withoutLocalPlayback())
}

fun VideoVariant.offlinePlaybackCandidates(
    videos: List<VideoVariant>,
    quality: PreferredQuality,
    lockSource: Boolean = false,
    excludedSourceKeys: Set<String> = emptySet(),
    screenHeightPx: Int? = null,
): List<VideoVariant> = videos.asSequence()
    .filter { it.animeId == animeId && it.isSameEpisodeAs(this) && it.isOfflineAvailable }
    .filter { !lockSource || it.sameRecordingSource(this) }
    .filterNot { it.playbackSourceKey in excludedSourceKeys }
    .map { it.forOfflineQuality(quality, screenHeightPx) }
    .sortedWith(compareByDescending<VideoVariant> { it.id == id }
        .thenByDescending { it.hasSameVoiceAs(this) }
        .thenByDescending { it.sameRecordingSource(this) }
        .thenByDescending { it.primaryOfflineFile()?.qualityHeight()?.qualityPreferenceScore(quality, screenHeightPx) ?: 0 })
    .toList()

/** A queue entry may be a download, or a provider video with downloads attached. */
fun VideoVariant.episodePlaybackSource(
    videos: List<VideoVariant>,
    quality: PreferredQuality,
    manualSource: String?,
    offlineOnly: Boolean,
    screenHeightPx: Int? = null,
): VideoVariant {
    val local = offlinePlaybackCandidates(videos, quality, lockSource = true, screenHeightPx = screenHeightPx)
    if (offlineOnly || manualSource == "local") return local.firstOrNull() ?: this
    if (manualSource == null && isOfflineAvailable) {
        local.firstOrNull { it.primaryOfflineFile()?.matchesPreferredQuality(quality) == true }?.let { return it }
    }
    if (!isOfflineAvailable) return this
    // Separate records keep the provider metadata. A merged record carries its own online URL.
    return videos.firstOrNull {
        !it.isOfflineAvailable && it.url.isNotBlank() && !it.isExternalVideo && it.id == id && it.sameRecordingSource(this)
    } ?: withoutLocalPlayback().takeIf { it.url.isNotBlank() && !it.isExternalVideo }
        ?: local.firstOrNull() ?: this
}

/** Preserve engine track metadata when the same resolution also has a downloaded file. */
fun <T> mergePlaybackQualities(
    online: List<T>,
    local: List<T>,
    offlineOnly: Boolean,
    identity: (T) -> String,
    height: (T) -> Int,
    label: (T) -> String,
    withLocal: (T, T) -> T,
): List<T> {
    val result = linkedMapOf<String, T>()
    if (!offlineOnly) for (option in online) result.putIfAbsent(identity(option), option)
    for (file in local.distinctBy(identity)) {
        val key = identity(file)
        result[key] = withLocal(result[key] ?: file, file)
    }
    return result.values.sortedWith(compareByDescending<T> { height(it).coerceAtLeast(0) }.thenBy(label))
}

data class PlaybackQualityChoice(val quality: PreferredQuality, val video: VideoVariant)

/** Restrict a quality change to this episode, voice and provider. Auto keeps the current source. */
fun VideoVariant.playbackQualityChoices(
    videos: List<VideoVariant>,
    online: List<SourceQuality>,
    offlineOnly: Boolean,
): List<PlaybackQualityChoice> {
    val networkVideo = if (isOfflineAvailable) {
        videos.firstOrNull { !it.isOfflineAvailable && it.id == id && it.sameRecordingSource(this) }
            ?: withoutLocalPlayback()
    } else this
    val network = if (offlineOnly) emptyList() else online.ifEmpty { networkVideo.sourceQualities }
        .mapNotNull { PreferredQuality.fromHeight(it.height)?.takeIf { quality -> quality.height != null } }
        .map { PlaybackQualityChoice(it, networkVideo) }
    val local = offlinePlaybackCandidates(videos + this, PreferredQuality.Auto, lockSource = true)
        .flatMap { candidate ->
            candidate.offlineFiles.mapNotNull { file ->
                val quality = PreferredQuality.fromHeight(file.qualityHeight()) ?: return@mapNotNull null
                PlaybackQualityChoice(quality, candidate.forOfflineQuality(quality))
            }
        }
    return mergePlaybackQualities(
        network, local, offlineOnly, { it.quality.name }, { it.quality.height ?: 0 }, { it.quality.title },
    ) { _, downloaded -> downloaded }
}
