package me.yummydroid.app.data

import java.io.IOException
import java.net.SocketTimeoutException
import java.util.Locale
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeoutOrNull

const val SOURCE_RESOLVE_TIMEOUT_MS = 12_000L
const val CVH_SOURCE_RESOLVE_TIMEOUT_MS = 25_000L
const val RUNTIME_SOURCE_RESOLVE_TIMEOUT_MS = 45_000L

fun VideoVariant.sourceResolveTimeoutMs(): Long {
    val source = listOf(url, player.cleanVideoSourceLabel()).joinToString(" ").lowercase(Locale.ROOT)
    return when {
        "alloha" in source || "alloh" in source -> RUNTIME_SOURCE_RESOLVE_TIMEOUT_MS
        playbackProvider() == PlaybackProvider.Vk || "iframevk.html" in source -> RUNTIME_SOURCE_RESOLVE_TIMEOUT_MS
        "cvh" in source || "cdnvideohub" in source -> CVH_SOURCE_RESOLVE_TIMEOUT_MS
        else -> SOURCE_RESOLVE_TIMEOUT_MS
    }
}

/** Sample one representative per selected voice and source. A cached height needs no network probe. */
suspend fun resolveSampledDownloadQualities(
    voiceKeys: Set<String>,
    videos: List<VideoVariant>,
    waitingFor: (List<VideoVariant>) -> DownloadSourceCoolingDown? = { null },
    resolve: suspend (VideoVariant, PreferredQuality) -> ResolvedVideoStream,
): Map<String, List<PreferredQuality>> {
    val samples = videos.filter { it.downloadSampleVoiceKey.isNotBlank() && it.downloadSampleVoiceKey in voiceKeys }
        .onlineDownloadSources()
        .downloadQualitySamples()
    return samples.resolveQualityHeights(waitingFor, resolve)
        .groupBy { it.first.downloadSampleVoiceKey }
        .mapValues { (_, results) -> results.flatMap { it.second }.preferredQualities() }
        .filterValues { it.isNotEmpty() }
}

suspend fun resolveAvailableDownloadQualities(
    requested: VideoVariant,
    videos: List<VideoVariant>,
    allEpisodes: Boolean,
    waitingFor: (List<VideoVariant>) -> DownloadSourceCoolingDown? = { null },
    resolve: suspend (VideoVariant, PreferredQuality) -> ResolvedVideoStream,
): List<PreferredQuality> {
    val results = videos.downloadQualityCandidatesFor(requested, allEpisodes)
        .onlineDownloadSources()
        .resolveQualityHeights(waitingFor, resolve)
    // Sources within an episode are alternatives. A batch needs a height common to its known episodes.
    return results.groupBy { it.first.downloadEpisodeKey }.values
        .map { sources -> sources.flatMap { it.second }.toSet() }
        .filter { it.isNotEmpty() }
        .reduceOrNull { common, episode -> common.intersect(episode) }
        .orEmpty().preferredQualities()
}

private fun Iterable<Int>.preferredQualities(): List<PreferredQuality> =
    distinct().sortedDescending().mapNotNull(PreferredQuality::fromHeight)

private suspend fun List<VideoVariant>.resolveQualityHeights(
    waitingFor: (List<VideoVariant>) -> DownloadSourceCoolingDown?,
    resolve: suspend (VideoVariant, PreferredQuality) -> ResolvedVideoStream,
): List<Pair<VideoVariant, List<Int>>> {
    val (known, missing) = partition { it.sourceQualities.any { quality -> quality.height.validVideoQualityHeight() != null } }
    val cached = known.map { it to listOf(it).knownSourceQualityHeights() }
    val attempts = missing.resolveCandidates(PreferredQuality.Auto, waitingFor, resolve)
    val discovered = attempts.mapNotNull { it.getOrNull() }
        .map { (video, stream) ->
            val heights = stream.availableQualities.mapNotNull { it.height.validVideoQualityHeight() } +
                listOfNotNull(stream.selectedVideoHeight, stream.maxVideoHeight, stream.url.detectDownloadQualityHeight())
            video to heights
        }
    val results = cached + discovered
    if (isNotEmpty() && results.all { it.second.isEmpty() }) {
        attempts.mapNotNull { it.exceptionOrNull() }.earliestCooldown(waitingFor(this))?.let { throw it }
    }
    return results
}

/** Resolve each source once. Stable sorting preserves the requested source and candidate order on ties. */
suspend fun resolveDownloadPlaybacks(
    requested: VideoVariant,
    videos: List<VideoVariant>,
    preferredQuality: PreferredQuality,
    applyCachedQualities: (List<VideoVariant>) -> List<VideoVariant> = { it },
    waitingFor: (List<VideoVariant>) -> DownloadSourceCoolingDown? = { null },
    resolve: suspend (VideoVariant, PreferredQuality) -> ResolvedVideoStream,
): List<ResolvedPlayback> {
    // A batch can have hundreds of episodes. Read the cache only for this episode's sources.
    val candidates = applyCachedQualities(videos.downloadCandidatesFor(requested).onlineDownloadSources())
    if (candidates.isEmpty()) throw IOException("No online sources are available for downloading this episode")
    val attempts = candidates.resolveCandidates(preferredQuality, waitingFor, resolve)
    val playbacks = attempts.mapNotNull { it.getOrNull() }
        .filter { it.stream.supportsDownloadQuality(preferredQuality) }
        .sortedByDescending { (_, stream) ->
            (stream.selectedVideoHeight ?: stream.url.detectDownloadQualityHeight() ?: stream.sourceResolutionHeight())
                .qualityPreferenceScore(preferredQuality)
        }
    if (playbacks.isNotEmpty()) return playbacks
    val message = if (preferredQuality.height != null && attempts.any { it.isSuccess }) {
        "No working source with ${preferredQuality.title} quality is available for download"
    } else "Could not find a working source for download"
    throw attempts.mapNotNull { it.exceptionOrNull() }.downloadFailure(message, waitingFor(candidates))
}

private fun List<VideoVariant>.onlineDownloadSources(): List<VideoVariant> =
    asSequence().map { it.withoutLocalPlayback() }
        .filter { it.supportsDownload() }
        .distinctBy { it.sourceResolveIdentity() }
        .toList()

private fun ResolvedVideoStream.supportsDownloadQuality(preferredQuality: PreferredQuality): Boolean {
    val height = preferredQuality.height ?: return true
    if (downloadQualityInfo().contains(height)) return true
    // A manifest without metadata is validated by the exact representation/variant selector at transfer.
    return (isDashStream() || isHlsStream()) && selectedVideoHeight == null && maxVideoHeight == null &&
        availableQualities.isEmpty() && url.detectDownloadQualityHeight() == null
}

private suspend fun List<VideoVariant>.resolveCandidates(
    quality: PreferredQuality,
    waitingFor: (List<VideoVariant>) -> DownloadSourceCoolingDown?,
    resolve: suspend (VideoVariant, PreferredQuality) -> ResolvedVideoStream,
): List<Result<ResolvedPlayback>> = coroutineScope {
    filter { waitingFor(listOf(it)) == null }.map { candidate ->
        async {
            try {
                val stream = candidate.resolveDownloadStream(quality, resolve = resolve)
                if (publicWebUri(stream.url) == null ||
                    stream.mimeType?.substringBefore(';')?.trim().equals("text/html", ignoreCase = true) ||
                    PlaybackUrlPolicy.isAdvertising(stream.url, declaredMedia = true)
                ) throw IOException("Source did not return downloadable media")
                Result.success(ResolvedPlayback(candidate, stream))
            } catch (failure: Exception) {
                currentCoroutineContext().ensureActive()
                failure.throwIfCancellation()
                Result.failure(failure)
            }
        }
    }.awaitAll()
}

internal suspend fun VideoVariant.resolveDownloadStream(
    quality: PreferredQuality,
    timeoutMs: Long = sourceResolveTimeoutMs(),
    resolve: suspend (VideoVariant, PreferredQuality) -> ResolvedVideoStream,
): ResolvedVideoStream {
    val stream = withTimeoutOrNull(timeoutMs) { resolve(this@resolveDownloadStream, quality) }
        ?: throw SocketTimeoutException("Download source resolution timed out")
    if (stream.availableQualities.isNotEmpty() || stream.maxVideoHeight != null || sourceQualities.isEmpty()) return stream
    // A page listing several heights does not establish which fixed file its resolver returned.
    val known = sourceQualities.bestSourceQualityPerHeight()
    if (known.size != 1 && !stream.isDashStream() && !stream.isHlsStream()) return stream
    return stream.copy(availableQualities = known)
}

/** Only transfer failures may advance to the next source. Commit the winning file outside this loop. */
suspend fun <T> transferDownloadPlaybacks(
    playbacks: List<ResolvedPlayback>,
    isCancelled: () -> Boolean = { false },
    waitingFor: () -> DownloadSourceCoolingDown? = { null },
    transfer: suspend (ResolvedPlayback) -> T,
): T {
    val failures = mutableListOf<Exception>()
    for (playback in playbacks) {
        currentCoroutineContext().ensureActive()
        check(!isCancelled()) { "Download cancelled" }
        try {
            return transfer(playback)
        } catch (failure: Exception) {
            currentCoroutineContext().ensureActive()
            failure.throwIfCancellation()
            if (isCancelled() || failure.message.equals("Download cancelled", ignoreCase = true)) {
                throw IllegalStateException("Download cancelled", failure)
            }
            failures += failure
        }
    }
    throw failures.downloadFailure("Could not download episode", waitingFor())
}

private fun List<Throwable>.earliestCooldown(stored: DownloadSourceCoolingDown?): DownloadSourceCoolingDown? =
    (filterIsInstance<DownloadSourceCoolingDown>() + listOfNotNull(stored)).minByOrNull { it.retryAtMs }

private fun List<Throwable>.downloadFailure(message: String, stored: DownloadSourceCoolingDown?): IOException =
    earliestCooldown(stored)
        ?: filterIsInstance<IOException>().firstOrNull { it is DownloadTransferFailure || it is PlaybackHttpException }
        ?: firstNotNullOfOrNull { it as? IOException }
        ?: IOException(message, firstOrNull())
