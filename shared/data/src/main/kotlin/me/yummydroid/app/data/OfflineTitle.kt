package me.yummydroid.app.data

/** One viewer's playable files for a title. The index supplies only committed recordings. */
class OfflineTitle(
    val anime: Anime,
    videos: List<VideoVariant>,
) {
    val downloadedVariants = videos.asSequence()
        .filter { it.animeId == anime.id }
        .mapNotNull { video ->
            val files = video.offlineFiles.filter { isCompletedVideoSize(it.bytes) }.uniquePlayableOfflineFilesByQuality()
            if (files.isEmpty()) return@mapNotNull null
            val primary = files.firstOrNull { it.playbackUrl == video.localPlaybackUrl } ?: files.first()
            video.copy(
                localPlaybackUrl = primary.playbackUrl, localMimeType = primary.mimeType,
                localBytes = primary.bytes, localFiles = files,
            )
        }
        .distinctBy { video -> video.localFiles.map { it.playbackUrl }.sorted() }
        .sortedWith(compareBy<VideoVariant> { it.storageEpisodeSortKey() }.thenBy { it.index })
        .toList()

    val downloadedVideos = downloadedVariants.distinctBy { it.storageEpisodeKey() }
    val files = downloadedVariants.flatMap { it.localFiles }.uniquePlayableOfflineFiles()
    val totalBytes = files.sumOf { it.bytes }
}

fun VideoVariant.storageEpisodeKey(): String {
    return matchingEpisodeKey.takeIf { it.isNotBlank() }
        ?: episode.trim().takeIf { it.isNotBlank() }
        ?: index.takeIf { it > 0 }?.let { "index:$it" }
        ?: "video:$id"
}

fun VideoVariant.storageEpisodeSortKey(): Double {
    return storageEpisodeKey().toDoubleOrNull()
        ?: index.takeIf { it > 0 }?.toDouble()
        ?: Double.MAX_VALUE
}

/** Legacy indexes can lack full details. Never request remote artwork or infer the series length from local files. */
fun Anime.offlineDetails() = AnimeDetails(
    id = id, title = title, otherTitles = emptyList(), description = description, posterUrl = "",
    backdropUrl = null, year = year, rating = rating, views = views, status = status, type = type,
    minAge = "", genreTags = emptyList(), genres = genres, episodeSummary = "", episodeAired = episodeAired,
    episodeCount = episodeCount, nextEpisodeText = "", durationSeconds = 0, ratingDetails = RatingDetails(),
    studios = emptyList(), creators = emptyList(), original = "", commentsCount = 0, listsCount = 0,
    translations = emptyList(), relatedAnime = emptyList(), screenshots = emptyList(), blockedIn = blockedIn,
)
