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

class UnsupportedDownloadFormat : IOException("Source only supports interactive playback")

const val SOURCE_RESOLVE_TIMEOUT_MS = 12_000L
const val CVH_SOURCE_RESOLVE_TIMEOUT_MS = 25_000L
const val RUNTIME_SOURCE_RESOLVE_TIMEOUT_MS = 45_000L

fun VideoVariant.sourceResolveTimeoutMs(): Long {
    val source = listOf(url, player.cleanVideoSourceLabel()).joinToString(" ").lowercase(Locale.ROOT)
    return when {
        "alloha" in source || "alloh" in source -> RUNTIME_SOURCE_RESOLVE_TIMEOUT_MS
        playbackProvider() == PlaybackProvider.Vk || "iframevk.html" in source || url.isYummyEpisodeFrame() ->
            RUNTIME_SOURCE_RESOLVE_TIMEOUT_MS
        "cvh" in source || "cdnvideohub" in source -> CVH_SOURCE_RESOLVE_TIMEOUT_MS
        else -> SOURCE_RESOLVE_TIMEOUT_MS
    }
}

/** Sample one representative per selected voice and source. Only reusable download metadata may skip the probe. */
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
    // One video per episode, all from the selected provider.
    return results.map { it.second.toSet() }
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
    val (known, missing) = partition { it.cachedDownloadQualities.any { quality -> quality.height.validVideoQualityHeight() != null } }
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
        val errors = attempts.mapNotNull { it.exceptionOrNull() }
        errors.earliestCooldown(waitingFor(this))?.let { throw it }
        errors.filterIsInstance<UnsupportedDownloadFormat>().firstOrNull()?.let { throw it }
    }
    return results
}

/** Resolve only the requested video. The cache may supply heights, never a different address. */
suspend fun resolveDownloadPlaybacks(
    requested: VideoVariant,
    videos: List<VideoVariant>,
    preferredQuality: PreferredQuality,
    applyCachedQualities: (List<VideoVariant>) -> List<VideoVariant> = { it },
    waitingFor: (List<VideoVariant>) -> DownloadSourceCoolingDown? = { null },
    resolve: suspend (VideoVariant, PreferredQuality) -> ResolvedVideoStream,
): List<ResolvedPlayback> {
    val online = videos.downloadCandidatesFor(requested).singleOrNull()?.withoutLocalPlayback()
        ?: throw IOException("The selected video is unavailable for download")
    val cached = applyCachedQualities(listOf(online)).singleOrNull()
        ?.takeIf { it.matchesDownloadSource(online) }
    val selected = if (cached == null) online else online.copy(sourceQualities = cached.sourceQualities)
    val sources = listOf(selected)
    waitingFor(sources)?.let { throw it }
    val stream = try {
        selected.resolveDownloadStream(preferredQuality, resolve = resolve)
    } catch (failure: Exception) {
        currentCoroutineContext().ensureActive()
        failure.throwIfCancellation()
        throw failure.downloadFailure { waitingFor(sources) }
    }
    if (!stream.supportsDownloadQuality(preferredQuality)) {
        throw IOException("The selected video is unavailable in ${preferredQuality.title} quality")
    }
    return listOf(ResolvedPlayback(selected, stream))
}

private fun List<VideoVariant>.onlineDownloadSources(): List<VideoVariant> =
    asSequence().map { it.withoutLocalPlayback() }
        .filter { it.supportsDownload() }
        .distinctBy { it.sourceResolveIdentity() }
        .toList()

private fun ResolvedVideoStream.supportsDownloadQuality(preferredQuality: PreferredQuality): Boolean {
    val height = preferredQuality.height ?: return true
    val manifest = isDashStream() || isHlsStream()
    // A provider's list of heights cannot identify an otherwise unlabelled direct file.
    if (!manifest && selectedVideoHeight == null && url.detectDownloadQualityHeight() == null) {
        val heights = availableQualities.mapNotNull { it.height } + listOfNotNull(maxVideoHeight)
        return heights.distinct().singleOrNull() == height
    }
    if (downloadQualityInfo().contains(height)) return true
    // A manifest without metadata is validated by the exact representation/variant selector at transfer.
    return manifest && hasNoQualityMetadata()
}

private fun ResolvedVideoStream.hasNoQualityMetadata(): Boolean =
    selectedVideoHeight == null && maxVideoHeight == null &&
        availableQualities.isEmpty() && url.detectDownloadQualityHeight() == null

private suspend fun List<VideoVariant>.resolveCandidates(
    quality: PreferredQuality,
    waitingFor: (List<VideoVariant>) -> DownloadSourceCoolingDown?,
    resolve: suspend (VideoVariant, PreferredQuality) -> ResolvedVideoStream,
): List<Result<ResolvedPlayback>> = coroutineScope {
    filter { waitingFor(listOf(it)) == null }.map { candidate ->
        async {
            try {
                val stream = candidate.resolveDownloadStream(quality, resolve = resolve)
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
    val resolved = withTimeoutOrNull(timeoutMs) { resolve(this@resolveDownloadStream, quality) }
        ?: throw SocketTimeoutException("Download source resolution timed out")
    if (publicWebUri(resolved.url) == null ||
        resolved.mimeType?.substringBefore(';')?.trim().equals("text/html", ignoreCase = true) ||
        PlaybackUrlPolicy.isAdvertising(resolved.url, declaredMedia = true)
    ) throw IOException("Source did not return downloadable media")
    return applyDownloadQualities(resolved.withoutDownloadMirrors())
}

private fun VideoVariant.applyDownloadQualities(stream: ResolvedVideoStream): ResolvedVideoStream {
    if (stream.availableQualities.isNotEmpty() || stream.maxVideoHeight != null || cachedDownloadQualities.isEmpty()) return stream
    // A page listing several heights does not establish which fixed file its resolver returned.
    val known = cachedDownloadQualities.bestSourceQualityPerHeight()
    if (known.size != 1 && !stream.isDashStream() && !stream.isHlsStream()) return stream
    return stream.copy(availableQualities = known)
}

private fun ResolvedVideoStream.withoutDownloadMirrors(): ResolvedVideoStream =
    if (alternatives.isEmpty()) this else copy(alternatives = emptyList())

/** The queue owns retries. A single attempt hands one address to the writer exactly once. */
suspend fun <T> transferDownloadPlaybacks(
    playbacks: List<ResolvedPlayback>,
    isCancelled: () -> Boolean = { false },
    waitingFor: () -> DownloadSourceCoolingDown? = { null },
    transfer: suspend (ResolvedPlayback) -> T,
): T {
    currentCoroutineContext().ensureActive()
    check(!isCancelled()) { "Download cancelled" }
    val playback = playbacks.singleOrNull() ?: throw IOException("Expected one selected video for download")
    waitingFor()?.let { throw it }
    try {
        return transfer(playback.copy(stream = playback.stream.withoutDownloadMirrors()))
    } catch (failure: Exception) {
        currentCoroutineContext().ensureActive()
        failure.throwIfCancellation()
        if (isCancelled() || failure.message.equals("Download cancelled", ignoreCase = true)) {
            throw IllegalStateException("Download cancelled", failure)
        }
        throw failure.downloadFailure(waitingFor)
    }
}

private fun List<Throwable>.earliestCooldown(stored: DownloadSourceCoolingDown?): DownloadSourceCoolingDown? =
    (filterIsInstance<DownloadSourceCoolingDown>() + listOfNotNull(stored)).minByOrNull { it.retryAtMs }

private fun Exception.downloadFailure(waitingFor: () -> DownloadSourceCoolingDown?): IOException = when (this) {
    is DownloadTransferFailure -> this
    is PlaybackHttpException -> this
    else -> waitingFor() ?: this as? IOException ?: IOException("Could not download episode", this)
}
