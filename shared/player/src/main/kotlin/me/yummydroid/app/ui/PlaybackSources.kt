package me.yummydroid.app.ui

import java.util.Locale
import me.yummydroid.app.data.*
import me.yummydroid.app.sourceSelectionKey

fun VideoVariant.shortEpisodeNumberLabel(): String {
    return episode.trim().takeIf { it.isNotBlank() }
        ?: index.takeIf { it > 0 }?.toString()
        ?: id.toString()
}

fun List<VideoVariant>.downloadedEpisodeRanges(): List<String> =
    filter { it.isOfflineAvailable }.episodeCoverage().segments

fun List<VideoVariant>.availableEpisodeLabel(totalEpisodeCount: Int): String {
    val coverage = episodeCoverage()
    return when {
        coverage.count == 1 && coverage.ranges != null -> "№ ${coverage.ranges}"
        coverage.count < totalEpisodeCount && coverage.segments.isNotEmpty() -> coverage.segments.joinToString(", ")
        else -> coverage.ranges ?: coverage.count.toString()
    }
}

// PlayerSourceOptions
data class SourceOption(
    val key: String,
    val label: String,
    val video: VideoVariant,
)

private data class SourceOptionLabelContext(
    val episodeLabelsBySource: Map<String, String>,
    val localEpisodeLabel: String,
    val sourceSubtitleSourceKeys: Set<String>,
    val sourceSubtitleSelectionKeys: Set<String>,
    val sourceSubtitleLabel: String,
)

fun List<VideoVariant>.sourceOptionsFor(
    currentVideo: VideoVariant,
    selectedVoiceKey: String?,
    sourceSubtitleSourceKeys: Set<String> = emptySet(),
    sourceSubtitleSelectionKeys: Set<String> = emptySet(),
    sourceSubtitleLabel: String = "Has subtitles",
): List<SourceOption> {
    val requestedVoiceKey = selectedVoiceKey?.takeIf { it.isNotBlank() } ?: currentVideo.matchingVoiceKey
    val voiceKey = sourceOptionVoiceKey(currentVideo, requestedVoiceKey)
    val voiceVideos = filter { candidate ->
        candidate.animeId == currentVideo.animeId &&
            candidate.matchingVoiceKey == voiceKey
    }
    val titleEpisodeCount = filter { it.animeId == currentVideo.animeId }.availableEpisodeCount()
    val episodeLabelsBySource = voiceVideos.groupBy { it.matchingSourceKey }
        .mapValues { (_, videos) -> videos.availableEpisodeLabel(titleEpisodeCount) }
    val localVideos = voiceVideos.filter { it.isOfflineAvailable }
        .ifEmpty { listOfNotNull(currentVideo.takeIf { it.isOfflineAvailable }) }
    val localEpisodeLabel = localVideos.availableEpisodeLabel(titleEpisodeCount)
    val labelContext = SourceOptionLabelContext(
        episodeLabelsBySource = episodeLabelsBySource,
        localEpisodeLabel = localEpisodeLabel,
        sourceSubtitleSourceKeys = sourceSubtitleSourceKeys,
        sourceSubtitleSelectionKeys = sourceSubtitleSelectionKeys,
        sourceSubtitleLabel = sourceSubtitleLabel,
    )

    return sourceOptionVideosFor(currentVideo, voiceKey).map { video ->
        video.sourceOptionFor(labelContext)
    }
}

private fun List<VideoVariant>.sourceOptionVoiceKey(
    currentVideo: VideoVariant,
    requestedVoiceKey: String?,
): String {
    return requestedVoiceKey
        .takeIf { key -> any { it.animeId == currentVideo.animeId && it.matchingVoiceKey == key } }
        ?: currentVideo.matchingVoiceKey
}

private fun List<VideoVariant>.sourceOptionVideosFor(
    currentVideo: VideoVariant,
    voiceKey: String?,
): List<VideoVariant> {
    return filter { candidate ->
        candidate.animeId == currentVideo.animeId &&
            candidate.isSameEpisodeAs(currentVideo) &&
            candidate.matchingVoiceKey == voiceKey
    }
        .ifEmpty { listOf(currentVideo) }
        .flatMap { video ->
            if (video.isOfflineAvailable) listOf(video, video.withoutLocalPlayback()) else listOf(video)
        }
        .sortedWith(
            compareBy<VideoVariant> { if (it.isOfflineAvailable) 0 else 1 }
                .thenBy { it.providerRank }
                .thenBy { it.playbackSourceLabel(false).lowercase(Locale.ROOT) }
                .thenBy { it.index }
                .thenBy { it.id },
        )
        .distinctBy { it.sourceSelectionKey }
}

private fun VideoVariant.sourceOptionFor(labelContext: SourceOptionLabelContext): SourceOption {
    if (isOfflineAvailable) {
        return SourceOption(key = sourceSelectionKey, label = "Local (${labelContext.localEpisodeLabel})", video = this)
    }
    val suffixParts = buildList {
        labelContext.episodeLabelsBySource[matchingSourceKey]?.let { add(it) }
        if (
            matchingSourceKey in labelContext.sourceSubtitleSourceKeys ||
            sourceSelectionKey in labelContext.sourceSubtitleSelectionKeys
        ) {
            add(labelContext.sourceSubtitleLabel)
        }
    }
    val suffix = suffixParts.takeIf { it.isNotEmpty() }?.joinToString(", ", prefix = " (", postfix = ")").orEmpty()
    return SourceOption(
        key = sourceSelectionKey,
        label = "${playbackSourceLabel(false)}$suffix" + if (isExternalVideo) " ↗" else "",
        video = this,
    )
}

// A downloaded copy can coexist with an online stream. The caller knows which one is playing.
fun VideoVariant.playbackSourceLabel(isLocalPlayback: Boolean): String {
    return if (isLocalPlayback) {
        "Local"
    } else {
        externalVideoService ?: player.cleanVideoSourceLabel().ifBlank { player }.ifBlank { "HLS" }
    }
}
