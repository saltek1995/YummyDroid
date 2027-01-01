package me.yummydroid.app

import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import me.yummydroid.app.data.*

private data class PlaybackCacheKey(
    val animeId: Long,
    val voiceKey: String,
)

internal fun PlaybackRecovery.afterResolutionFailure(
    requested: VideoVariant,
    error: Throwable,
    offline: Boolean,
    unavailableMessage: () -> String,
    timeoutMessage: () -> String,
): RecoveryStep {
    val failure = error.playbackResolutionFailure()
    val step = afterFailure(requested, failure, offline)
    if (step !is RecoveryStep.Stop || step.message != null) return step
    return RecoveryStep.Stop(if (error is TimeoutCancellationException) timeoutMessage() else unavailableMessage())
}

internal interface ViewerSourceSelections {
    fun clearViewerSelections()
    fun rememberManualSource(video: VideoVariant)
    fun manualSourceKey(video: VideoVariant): String?
}

private class CachedViewerSourceSelections(
    private val readPlaybackSelection: (Long) -> PlaybackSelection?,
    private val savePlaybackSelection: (PlaybackSelection) -> Unit,
    private val clockMs: () -> Long,
) : ViewerSourceSelections {
    private val manualSourceOverrides = mutableMapOf<PlaybackCacheKey, String>()
    private val playbackSelectionCache = mutableMapOf<Long, PlaybackSelection?>()

    override fun clearViewerSelections() {
        manualSourceOverrides.clear()
        playbackSelectionCache.clear()
    }

    override fun rememberManualSource(video: VideoVariant) {
        val sourceKey = video.sourceSelectionKey.takeIf { it.isNotBlank() } ?: return
        manualSourceOverrides[video.playbackCacheKey()] = sourceKey
        val selection = video.toPlaybackSelection(updatedAtMs = clockMs())
        playbackSelectionCache[video.animeId] = selection
        savePlaybackSelection(selection)
    }

    override fun manualSourceKey(video: VideoVariant): String? {
        return manualSourceOverrides[video.playbackCacheKey()]
            ?.takeIf { it.isNotBlank() }
            ?: playbackSelection(video.animeId)?.sourceFor(video)
    }

    private fun playbackSelection(animeId: Long): PlaybackSelection? {
        if (playbackSelectionCache.containsKey(animeId)) return playbackSelectionCache[animeId]
        return readPlaybackSelection(animeId).also { playbackSelectionCache[animeId] = it }
    }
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
    readPlaybackSelection: (Long) -> PlaybackSelection? = { null },
    savePlaybackSelection: (PlaybackSelection) -> Unit = {},
    clockMs: () -> Long = System::currentTimeMillis,
) : ViewerSourceSelections by CachedViewerSourceSelections(readPlaybackSelection, savePlaybackSelection, clockMs) {
    private var cooldownMessage: (VideoVariant) -> String? = { null }

    fun bindRecovery(recovery: PlaybackRecovery) {
        cooldownMessage = recovery::cooldownMessage
    }

    fun confirm(currentVideo: VideoVariant, confirmedVideo: VideoVariant): Boolean =
        currentVideo.matchesPlaybackMetadataSource(confirmedVideo)

    suspend fun resolve(
        requested: VideoVariant,
        preferredQuality: PreferredQuality,
        metadataCandidates: List<VideoVariant> = listOf(requested),
        fastStart: Boolean = false,
        screenHeightPx: Int? = null,
    ): ResolvedPlayback {
        if (requested.isOfflineAvailable) {
            val local = requested.forOfflineQuality(preferredQuality, screenHeightPx)
            return ResolvedPlayback(local, resolveLocalStream(local))
        }
        check(!requested.isExternalVideo) { couldNotSelectSourceMessage() }
        cooldownMessage(requested)?.let { error(it) }
        val metadata = if (fastStart) emptyList() else requested.playbackMetadataCandidates(metadataCandidates)
        val playback = resolveBestPlayback(listOf(requested), preferredQuality, metadata, !fastStart)
        currentCoroutineContext().ensureActive()
        check(confirm(playback.video, requested)) { couldNotSelectSourceMessage() }
        return playback
    }
}

private fun VideoVariant.playbackCacheKey(): PlaybackCacheKey {
    return PlaybackCacheKey(animeId = animeId, voiceKey = matchingVoiceKey)
}
