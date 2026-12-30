package me.yummydroid.app.data

import java.util.Locale
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

fun String.mimeTypeFromFileName(): String? {
    val lower = lowercase()
    return when {
        lower.endsWith(".m3u8") -> "application/x-mpegURL"
        lower.endsWith(".mpd") -> "application/dash+xml"
        lower.endsWith(".mp4") || lower.endsWith(".m4v") -> "video/mp4"
        lower.endsWith(".m4s") -> "video/mp4"
        lower.endsWith(".ts") -> "video/mp2t"
        lower.endsWith(".mkv") -> "video/x-matroska"
        lower.endsWith(".webm") -> "video/webm"
        else -> null
    }
}

enum class DownloadSourcePolicy {
    /** Classify an already absolute file or manifest URL without resolving a provider. */
    DirectMedia,
    /** Keep the original media container when saving a direct file. */
    ProviderResolver,
    /** The writer accepts only MP4 files and HLS/DASH manifests as direct inputs. */
    Mp4ProviderResolver,
}

fun VideoVariant.supportsDownload(policy: DownloadSourcePolicy): Boolean {
    if (isPlaybackOnlySource) return false
    if (policy == DownloadSourcePolicy.DirectMedia) return directDownloadUrl() != null
    val request = playbackRequest() ?: return false
    if (publicWebUri(request.url) == null || PlaybackUrlPolicy.isAdvertising(request.url, declaredMedia = true)) {
        return false
    }
    return when (request.route) {
        PlaybackRoute.YummyFrame -> false
        PlaybackRoute.Direct -> if (policy == DownloadSourcePolicy.Mp4ProviderResolver) {
            copy(url = request.url).directDownloadUrl() != null
        } else {
            request.url.mimeTypeFromUrl() != null
        }
        else -> true
    }
}

/** Both clients can inspect a player page through the same provider resolver. */
fun VideoVariant.supportsDownload(): Boolean = supportsDownload(DownloadSourcePolicy.ProviderResolver)

fun VideoVariant.canMaybeProvideDownloadQuality(preferredQuality: PreferredQuality): Boolean =
    canMaybeProvideDownloadQuality(preferredQuality, DownloadSourcePolicy.ProviderResolver)

/** A missing episode label is displayed by its positive index in the download picker. */
val VideoVariant.downloadEpisodeKey: String
    get() = if (episode.isBlank() && index > 0) index.toString() else matchingEpisodeKey

fun List<VideoVariant>.downloadCandidatesFor(requested: VideoVariant): List<VideoVariant> =
    downloadCandidatesFor(requested, DownloadSourcePolicy.ProviderResolver)

fun List<VideoVariant>.downloadQualityCandidatesFor(
    requested: VideoVariant,
    allEpisodes: Boolean,
): List<VideoVariant> = downloadQualityCandidatesFor(requested, allEpisodes, DownloadSourcePolicy.ProviderResolver)

fun VideoVariant.canMaybeProvideDownloadQuality(
    preferredQuality: PreferredQuality,
    policy: DownloadSourcePolicy,
): Boolean {
    if (!supportsDownload(policy)) return false
    val height = preferredQuality.height ?: return true
    val qualities = cachedDownloadQualities
    return qualities.isEmpty() || qualities.any { it.height == height }
}

fun List<VideoVariant>.downloadCandidatesFor(
    requested: VideoVariant,
    policy: DownloadSourcePolicy,
    requestedSourceKey: String = requested.downloadSourceKey,
): List<VideoVariant> {
    if (requested.isPlaybackOnlySource) return emptyList()
    val matches = asSequence().filter { it.matchesDownloadSource(requested, requestedSourceKey) }
    val selected = matches.firstOrNull { it.url == requested.url } ?: matches.distinctBy { it.url }.singleOrNull()
    return listOfNotNull(selected?.takeIf { it.supportsDownload(policy) })
}

/** A renewed URL is valid only for the same site video. An unnumbered row has no such guarantee. */
fun VideoVariant.matchesDownloadSource(
    requested: VideoVariant,
    requestedSourceKey: String = requested.downloadSourceKey,
): Boolean =
    id == requested.id && (id > 0L || url == requested.url) &&
        downloadEpisodeKey == requested.downloadEpisodeKey && matchesDownloadProviderAndVoice(requested, requestedSourceKey)

private fun VideoVariant.matchesDownloadProviderAndVoice(requested: VideoVariant, requestedSourceKey: String): Boolean =
    animeId == requested.animeId && playerId == requested.playerId &&
        downloadSourceKey == requestedSourceKey && hasSameDownloadVoiceAs(requested) &&
        (!requested.url.isYummyEpisodeFrame() || (url.isYummyEpisodeFrame() &&
            url.normalizeUrl().toHttpUrlOrNull()?.queryParameterValues("default_audio") ==
            requested.url.normalizeUrl().toHttpUrlOrNull()?.queryParameterValues("default_audio")))

fun List<VideoVariant>.downloadQualityCandidatesFor(
    requested: VideoVariant,
    allEpisodes: Boolean,
    policy: DownloadSourcePolicy,
): List<VideoVariant> {
    if (requested.isPlaybackOnlySource) return emptyList()
    if (!allEpisodes) return downloadCandidatesFor(requested, policy)
    val selected = downloadCandidatesFor(requested, policy)
    val sourceKey = requested.downloadSourceKey
    return selected + asSequence().filter { candidate ->
        candidate.downloadEpisodeKey != requested.downloadEpisodeKey &&
            candidate.matchesDownloadProviderAndVoice(requested, sourceKey) && candidate.supportsDownload(policy)
    }.distinctBy { it.downloadEpisodeKey }
}

private fun VideoVariant.hasSameDownloadVoiceAs(other: VideoVariant): Boolean =
    matchingVoiceKey == other.matchingVoiceKey &&
        (matchingVoiceKey.isNotEmpty() || dubbing.trim().equals(other.dubbing.trim(), ignoreCase = true))

val VideoVariant.downloadSampleVoiceKey: String
    get() = downloadPlanVoiceKey

fun VideoVariant.sourceResolveIdentity(): String {
    if (id > 0L) return "id:$id"
    return listOf(
        animeId.toString(),
        matchingEpisodeKey,
        matchingVoiceKey,
        player.cleanVideoSourceLabel().lowercase(Locale.ROOT),
        url.sourceResolveFingerprint(),
        index.toString(),
    ).joinToString("|")
}

private fun String.sourceResolveFingerprint(): String {
    return trim()
        .substringBefore('#')
        .lowercase(Locale.ROOT)
}
