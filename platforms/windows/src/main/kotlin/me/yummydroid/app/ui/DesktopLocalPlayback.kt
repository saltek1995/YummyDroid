package me.yummydroid.app.ui

import me.yummydroid.app.data.offlineDetails
import me.yummydroid.app.data.OfflineAnimeEntry
import me.yummydroid.app.data.OfflineTitle
import me.yummydroid.app.data.OfflineVideoFile
import me.yummydroid.app.data.withOfflineFile
import me.yummydroid.app.data.withOfflineDownloads
import me.yummydroid.app.data.forOfflineQuality
import me.yummydroid.app.PlaybackPosition
import me.yummydroid.app.data.Anime
import me.yummydroid.app.data.PlaybackProgress
import me.yummydroid.app.data.PreferredQuality
import me.yummydroid.app.data.VideoVariant
import me.yummydroid.app.data.withoutLocalPlayback
import me.yummydroid.app.episodePlaybackSource
import me.yummydroid.app.offlinePlaybackCandidates
import me.yummydroid.app.sourceSelectionKey
import me.yummydroid.app.hasSamePlaybackContextAs
import me.yummydroid.app.data.toAnimeSummary
import me.yummydroid.app.ui.DesktopDownloads.Recording

internal fun List<Recording>.savedTitles(): List<OfflineTitle> =
    filter { it.ticket != null }.groupBy { checkNotNull(it.ticket).video.animeId }.map { (id, recordings) ->
        val anime = Anime(
            id = id, title = recordings.first().displayTitle, description = "", posterUrl = "", animeUrl = "",
            year = null, rating = null, views = 0, status = "", type = "", genres = emptyList(), blockedIn = emptyList(),
        )
        val videos = recordings.mapNotNull { it.offlineVideo() }.groupBy { it.withoutLocalPlayback() }
        OfflineTitle(anime, videos.map { (video, copies) ->
            copies.fold(video) { result, copy -> result.withOfflineFile(copy.offlineFiles.single()) }
                .forOfflineQuality(PreferredQuality.Auto)
        })
    }

// Only the picker and planner see this projection. A mirror may be the only remaining
// source of an episode, while the viewer's original download still covers that voice.
internal fun DesktopDownloads.downloadCatalog(animeId: Long, videos: List<VideoVariant>): List<VideoVariant> {
    val saved = savedTitles.firstOrNull { it.anime.id == animeId }?.downloadedVariants.orEmpty()
    return videos.filter { it.animeId == animeId }.withOfflineDownloads(saved)
}

internal fun List<OfflineTitle>.asCatalogEntries(history: List<DesktopProgress>): List<OfflineAnimeEntry> {
    if (isEmpty()) return emptyList()
    val summaries = history.associateBy { it.anime.id }
    return mapNotNull { title ->
        val variants = title.downloadedVariants
        if (variants.isEmpty()) return@mapNotNull null
        val anime = summaries[title.anime.id]?.anime ?: title.anime
        val modified = variants.maxOf { video -> video.localFiles.maxOfOrNull { it.createdAtMs } ?: 0L }
        OfflineAnimeEntry(anime, anime.offlineDetails(), variants, modified)
    }
}

internal fun Recording.playbackUri(): String? {
    // File.toURI() checks isDirectory(), which would access a UNC share before local validation.
    val path = file.absoluteFile.invariantSeparatorsPath
    if (path.startsWith("//")) return null
    return java.net.URI("file", null, if (path.startsWith('/')) path else "/$path", null).toString()
}

internal fun Recording.offlineVideo(): VideoVariant? {
    val saved = ticket ?: return null
    val uri = playbackUri() ?: return null
    val video = saved.video
    return video.withoutLocalPlayback().withOfflineFile(
        OfflineVideoFile(
            playbackUrl = uri, mimeType = "video/mp4", bytes = bytes,
            qualityTitle = saved.quality.takeIf { it.height != null }?.title.orEmpty(),
            voiceTitle = video.dubbing, player = video.player, createdAtMs = modified,
        ),
    )
}

internal data class DesktopLocalChoice(
    val file: Recording,
    val position: DesktopLocalPosition,
)

private fun List<Recording>.playbackFiles(animeId: Long): Map<VideoVariant, Recording> = buildMap {
    for (recording in this@playbackFiles) {
        if (recording.ticket?.video?.animeId != animeId) continue
        recording.offlineVideo()?.let { put(it, recording) }
    }
}

internal fun DesktopDownloads.downloadedEpisode(
    video: VideoVariant, quality: PreferredQuality, lockSource: Boolean = false, screenHeightPx: Int? = null,
): Recording? {
    val files = recordings.orEmpty().playbackFiles(video.animeId)
    return video.offlinePlaybackCandidates(files.keys.toList(), quality, lockSource, screenHeightPx = screenHeightPx)
        .firstNotNullOfOrNull(files::get)
}

/** Network variants and the viewer's matching downloads share one player and history transaction. */
internal data class DesktopEpisodePlayback(
    val queue: DesktopEpisodeQueue,
    val files: Map<VideoVariant, Recording>,
)

internal fun List<Recording>.episodePlayback(
    requested: VideoVariant, videos: List<VideoVariant>, quality: PreferredQuality, manualSource: String?,
    screenHeightPx: Int? = null,
): DesktopEpisodePlayback {
    val network = videos.filter { it.animeId == requested.animeId }
        .map { if (it.isOfflineAvailable) it.withoutLocalPlayback() else it }
    val selected = network.firstOrNull { it.id == requested.id } ?: requested.withoutLocalPlayback()
    val byId = (network + selected).associateBy { it.id }
    val files = playbackFiles(requested.animeId).mapKeys { (saved, _) ->
        byId[saved.id]?.takeIf { it.hasSamePlaybackContextAs(saved) }
            ?.withOfflineFile(saved.offlineFiles.single()) ?: saved
    }
    val variants = (network + selected + files.keys).distinct()
    val initial = selected.episodePlaybackSource(
        variants, quality, if (requested.isOfflineAvailable) requested.sourceSelectionKey else manualSource, offlineOnly = false,
        screenHeightPx = screenHeightPx,
    )
    return DesktopEpisodePlayback(DesktopEpisodeQueue(variants, variants.indexOf(initial)), files)
}

internal fun DesktopDownloads.downloadedEpisode(progress: PlaybackProgress): Recording? {
    val target = progress.shelfTarget(recordings.orEmpty().mapNotNull { it.ticket?.video }) ?: return null
    return recordings.orEmpty().firstOrNull { it.ticket?.video == target.video }
}

internal fun Recording.progressEntry(position: DesktopLocalPosition, known: Anime?): DesktopProgress? =
    ticket?.let { position.shelfEntry(it.video, known, it.title) }

internal fun PlaybackPosition.shelfEntry(
    video: VideoVariant,
    known: Anime?,
    fallbackTitle: String = "",
): DesktopProgress? {
    val anime = known?.takeIf { it.id == video.animeId }
    val row = toProgress(video, anime?.title ?: fallbackTitle, anime?.posterUrl.orEmpty()) ?: return null
    return DesktopProgress(
        anime ?: row.toAnimeSummary(), row.videoId, row.episode, row.groupKey, row.positionMs, row.durationMs, row.updatedAtMs,
    )
}
