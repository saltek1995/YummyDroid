package me.yummydroid.app

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import me.yummydroid.app.data.*

private data class PlaybackCacheKey(
    val animeId: Long,
    val voiceKey: String,
)

private class OtherSourceFailure(val video: VideoVariant, cause: Throwable) : Exception(cause)

/** Automatic selection may have tried a different candidate. Never charge or retry the wrong source. */
internal fun PlaybackRecovery.afterResolutionFailure(
    requested: VideoVariant,
    error: Throwable,
    offline: Boolean,
    unavailableMessage: () -> String,
    timeoutMessage: () -> String,
): RecoveryStep {
    val failure = error.playbackResolutionFailure()
    val step = if (error is OtherSourceFailure) {
        if (!offline) recordRestriction(error.video, failure)
        RecoveryStep.Stop(cooldownMessage(error.video) ?: failure.safeMessage())
    } else afterFailure(requested, failure, offline)
    if (step !is RecoveryStep.Stop || step.message != null) return step
    return RecoveryStep.Stop(if (error is TimeoutCancellationException) timeoutMessage() else unavailableMessage())
}

internal class PlaybackSourceCoordinator(
    private val resolveLocalStream: suspend (VideoVariant) -> ResolvedVideoStream,
    private val resolveBestPlayback: suspend (
        List<VideoVariant>,
        PreferredQuality,
        List<VideoVariant>,
        Boolean,
    ) -> ResolvedPlayback,
    val couldNotSelectSourceMessage: () -> String,
    private val readPlaybackSelection: (Long) -> PlaybackSelection? = { null },
    private val savePlaybackSelection: (PlaybackSelection) -> Unit = {},
    private val clockMs: () -> Long = System::currentTimeMillis,
) {
    private val sourceCache = mutableMapOf<PlaybackCacheKey, String>()
    private val manualSourceOverrides = mutableMapOf<PlaybackCacheKey, String>()
    private val playbackSelectionCache = mutableMapOf<Long, PlaybackSelection?>()
    private var cooldownMessage: (VideoVariant) -> String? = { null }

    fun resetRuntime(clearSourceCache: Boolean) {
        if (clearSourceCache) sourceCache.clear()
    }

    fun clearViewerSelections() {
        manualSourceOverrides.clear()
        playbackSelectionCache.clear()
    }

    fun rememberManualSource(video: VideoVariant) {
        val sourceKey = video.sourceSelectionKey.takeIf { it.isNotBlank() } ?: return
        manualSourceOverrides[video.playbackCacheKey()] = sourceKey
        val selection = video.toPlaybackSelection(updatedAtMs = clockMs())
        playbackSelectionCache[video.animeId] = selection
        savePlaybackSelection(selection)
    }

    fun candidates(
        requested: VideoVariant,
        allVideos: List<VideoVariant>,
        excludedSourceKeys: Set<String>,
    ): List<VideoVariant> =
        playbackCandidates(requested, allVideos, excludedSourceKeys, manualSourceKey(requested))

    fun sessionCandidates(
        requested: VideoVariant, available: List<VideoVariant>, locked: Boolean,
        excluded: Set<String> = emptySet(),
    ): List<VideoVariant> {
        val eligible = available.filterNot { it.playbackSourceKey in excluded }
        if (!locked) return eligible
        return eligible.filter { it.hasSamePlaybackSourceAs(requested) }.ifEmpty { listOf(requested) }
    }

    fun bindRecovery(recovery: PlaybackRecovery) {
        cooldownMessage = recovery::cooldownMessage
    }

    fun confirm(currentVideo: VideoVariant, confirmedVideo: VideoVariant): Boolean {
        if (!currentVideo.hasSamePlaybackSourceAs(confirmedVideo)) return false
        if (manualSourceKey(confirmedVideo) == null) {
            sourceCache[confirmedVideo.playbackCacheKey()] = confirmedVideo.sourceSelectionKey
        }
        return true
    }

    suspend fun resolve(
        requested: VideoVariant,
        candidates: List<VideoVariant>,
        preferredQuality: PreferredQuality,
        metadataCandidates: List<VideoVariant> = candidates,
        useCachedSource: Boolean = true,
        fastStart: Boolean = false,
        screenHeightPx: Int? = null,
    ): ResolvedPlayback {
        if (requested.isOfflineAvailable) {
            val local = requested.forOfflineQuality(preferredQuality, screenHeightPx)
            return ResolvedPlayback(local, resolveLocalStream(local))
        }

        val key = requested.playbackCacheKey()
        val manual = manualSourceKey(requested)
        val matching = candidates.filter { it.hasSamePlaybackContextAs(requested) && !it.isOfflineAvailable && !it.isExternalVideo }
        val preferred = matching.filter { it.matchesSourceSelectionKey(manual) }
        val pool = preferred.ifEmpty { matching }
        val cached = sourceCache[key]?.takeIf { useCachedSource && preferred.isEmpty() }
        val ordered = pool.filter { cooldownMessage(it) == null }
            .sortedForPlaybackSource(requested, manual, cached).distinctBy { it.playbackSourceKey }
        if (ordered.isEmpty()) throw IllegalStateException(
            pool.firstNotNullOfOrNull(cooldownMessage) ?: couldNotSelectSourceMessage()
        )
        val metadata = if (fastStart) emptyList() else metadataCandidates.filter { candidate ->
            cooldownMessage(candidate) == null && ordered.any { candidate.matchesPlaybackMetadataSource(it) }
        }
        // Only the initial automatic choice has more than one candidate. A manual selection,
        // quality change, retry or recovery is always resolved within the chosen source.
        val attempts = if (fastStart) ordered.map { listOf(it) } else listOf(ordered)
        var firstFailure: Throwable? = null
        for (group in attempts) {
            val result = resolveCatching { resolveBestPlayback(group, preferredQuality, metadata, !fastStart) }
            result.getOrNull()?.let { playback ->
                check(group.any { playback.video.matchesPlaybackMetadataSource(it) }) { couldNotSelectSourceMessage() }
                if (cached != null && !playback.video.matchesSourceSelectionKey(cached)) sourceCache.remove(key)
                return playback
            }
            val error = result.exceptionOrNull() ?: continue
            val failure = error.playbackResolutionFailure()
            val candidateError = if (failure.kind != PlaybackFailureKind.PlayerError || failure.retryAtEpochMs != null) {
                if (group.first().hasSamePlaybackSourceAs(requested)) error else OtherSourceFailure(group.first(), error)
            } else error
            if (failure.kind == PlaybackFailureKind.VideoUnavailable ||
                failure.httpStatusCode == 429 || failure.retryAtEpochMs != null) {
                throw candidateError
            }
            if (firstFailure == null) firstFailure = candidateError
        }
        sourceCache.remove(key)
        throw firstFailure ?: IllegalStateException(couldNotSelectSourceMessage())
    }

    fun manualSourceKey(video: VideoVariant): String? {
        return manualSourceOverrides[video.playbackCacheKey()]
            ?.takeIf { it.isNotBlank() }
            ?: playbackSelection(video.animeId)?.sourceFor(video)
    }

    private fun playbackSelection(animeId: Long): PlaybackSelection? {
        if (playbackSelectionCache.containsKey(animeId)) return playbackSelectionCache[animeId]
        return readPlaybackSelection(animeId).also { playbackSelectionCache[animeId] = it }
    }

    private suspend fun <T> resolveCatching(block: suspend () -> T): Result<T> {
        return try {
            val result = block()
            currentCoroutineContext().ensureActive()
            Result.success(result)
        } catch (throwable: Throwable) {
            currentCoroutineContext().ensureActive()
            if (throwable is CancellationException) throw throwable
            Result.failure(throwable)
        }
    }
}

private fun VideoVariant.playbackCacheKey(): PlaybackCacheKey {
    return PlaybackCacheKey(animeId = animeId, voiceKey = matchingVoiceKey)
}
