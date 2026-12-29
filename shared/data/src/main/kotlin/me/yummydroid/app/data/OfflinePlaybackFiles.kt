package me.yummydroid.app.data

import java.util.Locale

val VideoVariant.downloadVoiceSlotKey: String
    get() = listOf(
        animeId.toString(),
        matchingEpisodeKey,
        downloadPlanVoiceKey,
    ).joinToString("|") { it.trim().lowercase(Locale.ROOT) }

val VideoVariant.sourceSlotKey: String
    get() = listOf(
        animeId.toString(),
        matchingEpisodeKey,
        matchingPlayerKey,
        matchingVoiceKey,
    ).joinToString("|") { it.trim().lowercase(Locale.ROOT) }

/** Apply only this viewer’s recordings while retaining the online source and its order. */
fun List<VideoVariant>.withOfflineDownloads(
    offlineVideos: List<VideoVariant>,
): List<VideoVariant> {
    val availableOfflineVideos = offlineVideos.filter { it.isOfflineAvailable }
    if (availableOfflineVideos.isEmpty()) {
        return if (none { it.hasOfflineMetadata }) this else map { it.withoutLocalPlayback() }
    }
    val offlineByVoiceSlot = availableOfflineVideos.groupBy { it.downloadVoiceSlotKey }

    return map { video ->
        val offlineMatches = offlineByVoiceSlot[video.downloadVoiceSlotKey].orEmpty()
            .sortedBy { if (it.id == video.id) 0 else if (it.sourceSlotKey == video.sourceSlotKey) 1 else 2 }

        if (offlineMatches.isNotEmpty()) {
            val offlineFiles = offlineMatches
                .flatMap { it.offlineFiles }
                .uniquePlayableOfflineFilesByQuality()
            val primaryFile = offlineFiles.firstOrNull()
            val fallbackOffline = offlineMatches.first()
            video.copy(
                previewUrl = video.previewUrl.ifBlank { fallbackOffline.previewUrl },
                localPlaybackUrl = primaryFile?.playbackUrl ?: fallbackOffline.localPlaybackUrl,
                localMimeType = primaryFile?.mimeType ?: fallbackOffline.localMimeType,
                localBytes = primaryFile?.bytes ?: fallbackOffline.localBytes,
                localFiles = offlineFiles.ifEmpty { fallbackOffline.offlineFiles },
            )
        } else {
            video.withoutLocalPlayback()
        }
    }
}

private val VideoVariant.hasOfflineMetadata: Boolean
    get() = localPlaybackUrl.isNotEmpty() || localMimeType != null || localBytes != 0L || localFiles.isNotEmpty()

fun VideoVariant.withOfflineFile(file: OfflineVideoFile): VideoVariant {
    return copy(
        localPlaybackUrl = file.playbackUrl,
        localMimeType = file.mimeType,
        localBytes = file.bytes,
        localFiles = (offlineFiles + file).uniquePlayableOfflineFilesByQuality(),
    )
}

fun VideoVariant.forOfflineQuality(preferredQuality: PreferredQuality, screenHeightPx: Int? = null): VideoVariant {
    val file = offlineFiles.selectForPreferredQuality(
        preferredQuality, height = OfflineVideoFile::qualityHeight, screenHeightPx = screenHeightPx,
    )
        ?: return this
    return if (file.playbackUrl == localPlaybackUrl) this else withOfflineFile(file)
}

fun VideoVariant.primaryOfflineFile(): OfflineVideoFile? {
    val preferredUrl = localPlaybackUrl.takeIf { it.isNotBlank() }
    return offlineFiles.firstOrNull { it.playbackUrl == preferredUrl }
        ?: offlineFiles.maxWithOrNull(compareBy<OfflineVideoFile> { it.qualityHeight() }.thenBy { it.bytes })
}
