package me.yummydroid.app.data

import java.io.IOException
import java.net.SocketTimeoutException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeoutOrNull

data class SourceResolveAttempt(
    val index: Int,
    val candidate: VideoVariant,
    val playback: ResolvedPlayback? = null,
    val failure: Throwable? = null,
)

fun List<SourceResolveAttempt>.bestPlayback(selectableKeys: Set<String>? = null): ResolvedPlayback? =
    asSequence().mapNotNull { attempt -> attempt.playback?.let { attempt.index to it } }
        .filter { (_, playback) -> selectableKeys == null || playback.video.sourceResolveIdentity() in selectableKeys }
        .minWithOrNull(
            compareByDescending<Pair<Int, ResolvedPlayback>> { (_, playback) -> playback.video.isOfflineAvailable }
                .thenBy { (_, playback) -> playback.video.providerRank }
                .thenByDescending { (_, playback) -> playback.stream.sourceResolutionHeight() }
                .thenByDescending { (_, playback) -> playback.stream.hasSubtitles }
                .thenBy { (index, _) -> index },
        )?.second

private fun VideoVariant.matchesEpisodeAndVoice(target: VideoVariant): Boolean =
    animeId == target.animeId && isSameEpisodeAs(target) && hasSameVoiceAs(target)

/** Positive video IDs alone do not identify a title, episode, voice or provider. */
fun VideoVariant.matchesPlaybackMetadataSource(target: VideoVariant): Boolean =
    matchesEpisodeAndVoice(target) &&
        matchingPlayerKey == target.matchingPlayerKey && isOfflineAvailable == target.isOfflineAvailable &&
        (playerId <= 0 || target.playerId <= 0 || playerId == target.playerId) &&
        sourceResolveIdentity() == target.sourceResolveIdentity() &&
        url.substringBefore('#').substringBefore('?') == target.url.substringBefore('#').substringBefore('?')

/** A matching local file may still offer the network resolutions discovered before it opened. */
data class PlaybackSourceQualities(val source: VideoVariant, val available: List<SourceQuality>) {
    fun forVideo(video: VideoVariant): List<SourceQuality> =
        if (source.matchesPlaybackMetadataSource(video.withoutLocalPlayback())) available else emptyList()
}

/** Enrichment never replaces the playing media, its request context, generation or skip markers. */
fun ResolvedPlayback.withMergedPlaybackMetadata(metadataPlaybacks: List<ResolvedPlayback>): ResolvedPlayback {
    val matching = metadataPlaybacks.filter { it.video.matchesPlaybackMetadataSource(video) }
    if (matching.isEmpty()) return this
    val streams = matching.map { it.stream } + stream
    val tracks = streams.maxWith(
        compareBy<ResolvedVideoStream> { it.hasResolvedSubtitles }
            .thenBy { it.hasSubtitles }
            .thenBy { it.availableQualities.size },
    )
    val qualities = streams.flatMap { source ->
        source.availableQualities + listOfNotNull(source.maxVideoHeight?.let { SourceQuality(height = it) })
    }.normalizedSourceQualities()
    val keys = if (tracks.hasResolvedSubtitles && video.matchingSourceKey.isNotBlank()) {
        stream.sourceSubtitleSourceKeys + video.matchingSourceKey
    } else stream.sourceSubtitleSourceKeys
    val merged = stream.copy(
        subtitles = tracks.subtitles,
        embeddedSubtitles = tracks.embeddedSubtitles,
        hasEmbeddedSubtitles = tracks.hasEmbeddedSubtitles,
        availableQualities = qualities,
        sourceSubtitleSourceKeys = keys,
    )
    return if (merged == stream) this else copy(stream = merged)
}

/** Hosts supply the browser/transport and any session-bound cache for one provider request. */
class PlaybackSourceResolver(
    private val resolveStream: suspend (VideoVariant, PreferredQuality, Boolean) -> ResolvedVideoStream,
) {
    suspend fun resolveBestPlayback(
        candidates: List<VideoVariant>,
        preferredQuality: PreferredQuality,
        metadataCandidates: List<VideoVariant>,
        waitForRuntimeSubtitles: Boolean,
    ): ResolvedPlayback {
        val target = candidates.firstOrNull() ?: throw IOException("No sources are available for the episode")
        val selectable = candidates.filter { it.matchesEpisodeAndVoice(target) }.distinctBy { it.sourceResolveIdentity() }
        // A refreshed URL can contribute metadata but can never win selection or recover a failed source.
        val metadata = if (!waitForRuntimeSubtitles) emptyList() else metadataCandidates.filter { extra ->
            selectable.any { extra.matchesPlaybackMetadataSource(it) }
        }
        val requests = (selectable + metadata).distinctBy { it.sourceResolveIdentity() to it.url.substringBefore('#') }
        val attempts = coroutineScope {
            requests.mapIndexed { index, candidate ->
                async { attempt(index, candidate, preferredQuality, waitForRuntimeSubtitles) }
            }.awaitAll()
        }
        val choices = attempts.take(selectable.size)
        val best = choices.bestPlayback() ?: throw choices.firstNotNullOf { it.failure }
        return best.withMergedPlaybackMetadata(attempts.mapNotNull { it.playback })
    }

    suspend fun resolvePlaybackMetadata(
        playback: ResolvedPlayback,
        metadataCandidates: List<VideoVariant>,
        preferredQuality: PreferredQuality,
    ): ResolvedPlayback {
        if (playback.video.isOfflineAvailable || playback.stream.runtimeMetadataResolved) return playback
        val source = metadataCandidates.firstOrNull { it.matchesPlaybackMetadataSource(playback.video) }
            ?: playback.video
        val refreshed = resolve(source, preferredQuality, waitForRuntimeSubtitles = true)
        val merged = playback.withMergedPlaybackMetadata(listOf(refreshed))
        val updated = merged.stream.copy(
            runtimeMetadataResolved = refreshed.stream.runtimeMetadataResolved,
            subtitleValidationFailed = refreshed.stream.subtitleValidationFailed,
        )
        return if (updated == merged.stream) merged else merged.copy(stream = updated)
    }

    private suspend fun attempt(
        index: Int,
        video: VideoVariant,
        quality: PreferredQuality,
        waitForRuntimeSubtitles: Boolean,
    ): SourceResolveAttempt = try {
        SourceResolveAttempt(index, video, resolve(video, quality, waitForRuntimeSubtitles))
    } catch (error: Exception) {
        currentCoroutineContext().ensureActive()
        error.throwIfCancellation()
        SourceResolveAttempt(index, video, failure = error)
    }

    private suspend fun resolve(
        video: VideoVariant,
        quality: PreferredQuality,
        waitForRuntimeSubtitles: Boolean,
    ): ResolvedPlayback {
        val stream = withTimeoutOrNull(video.sourceResolveTimeoutMs()) {
            resolveStream(video, quality, waitForRuntimeSubtitles)
        } ?: throw SocketTimeoutException("Playback source timed out")
        return ResolvedPlayback(video, stream)
    }
}
