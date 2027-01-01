package me.yummydroid.app.ui

import androidx.compose.ui.Modifier
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.test.platform.app.InstrumentationRegistry
import me.yummydroid.app.PipPlayerHandle
import me.yummydroid.app.PlaybackFailure
import me.yummydroid.app.data.AppSettings
import me.yummydroid.app.data.PlayerBufferPreset
import me.yummydroid.app.data.PreferredQuality
import me.yummydroid.app.data.ResolvedVideoStream
import me.yummydroid.app.data.VideoVariant

internal fun <T> onMain(block: () -> T): T {
    var result: Result<T>? = null
    InstrumentationRegistry.getInstrumentation().runOnMainSync { result = runCatching(block) }
    return requireNotNull(result).getOrThrow()
}

internal fun loadRequests(player: Player?): Long {
    val text = player?.playbackLoadDiagnosticsText().orEmpty()
    return Regex("loadRequests=(\\d+)").find(text)?.groupValues?.get(1)?.toLongOrNull() ?: -1L
}

internal fun localRuntimeBinding(
    video: VideoVariant,
    animeTitle: String,
    playWhenReady: Boolean,
    offlineMode: Boolean,
    onPlaybackFailed: (VideoVariant, Long, PlaybackFailure) -> Unit,
    onPlaybackProgress: (VideoVariant, Long, Long) -> Unit = { _, _, _ -> },
) = NativeVideoPlayerRuntimeBinding(
    stream = ResolvedVideoStream(video.url, "video/mp4", emptyMap()),
    animeTitle = animeTitle,
    currentVideo = video,
    interactive = false,
    settings = AppSettings(autoplayNextEpisode = false, skipOpeningsAndEndings = false),
    startPositionMs = 0L,
    playbackPreferredQuality = PreferredQuality.Auto,
    playbackMetadataLoading = false,
    playbackSelectionResolving = false,
    playWhenReady = playWhenReady,
    groups = mapOf(video.groupKey to listOf(video)),
    selectedKey = video.groupKey,
    sourceOptions = emptyList(),
    selectedSourceKey = null,
    previousVideo = null,
    nextVideo = null,
    allowSubscription = false,
    subscriptionActive = false,
    onToggleSubscription = {},
    onCastSelection = {},
    onPlayVideoAt = { _, _ -> },
    onPlaybackFailed = onPlaybackFailed,
    onPlaybackStarted = {},
    onPlaybackEnded = {},
    onPlaybackProgress = onPlaybackProgress,
    canUsePictureInPicture = false,
    isInPictureInPicture = false,
    onEnterPictureInPicture = {},
    onSettingsChange = {},
    onBack = {},
    offlineMode = offlineMode,
    modifier = Modifier,
)

internal fun playerEventState(
    quality: PreferredQuality = PreferredQuality.Auto,
    settings: () -> AppSettings,
) = NativePlayerEventState(
    settings = settings,
    qualityOptions = { emptyList() },
    selectedQualityKey = { null },
    playbackPreferredQuality = { quality },
    streamSelectedQualityKey = { null },
    fallbackSuppressedUntilMs = { 0L },
    onFallbackSuppressedUntilChanged = {},
    onPlaybackReady = {},
    onTracksChanged = {},
    onSelectedSubtitleKeyChanged = {},
    onSelectedQualityKeyChanged = {},
)

@androidx.annotation.OptIn(UnstableApi::class)
internal fun bufferingLifecycle(
    reusable: ReusableVideoPlayer,
    stream: ResolvedVideoStream,
    videoId: Long,
    durationSeconds: Int?,
    preset: PlayerBufferPreset,
    callbacks: NativePlayerEventCallbacks,
    quality: PreferredQuality = PreferredQuality.Auto,
): NativePlayerLifecycleBinding {
    val player = reusable.player
    return NativePlayerLifecycleBinding(
        player = player,
        localPlayer = player,
        stream = stream,
        videoId = videoId,
        pipPlayerHandle = object : PipPlayerHandle {
            override val isPlaying get() = player.isPlaying
            override fun play() = player.play()
            override fun pause() = player.pause()
        },
        metadataDurationSeconds = durationSeconds,
        state = playerEventState(quality) { AppSettings(playerBufferPreset = preset) },
        callbacks = callbacks,
        receivedNetworkBytes = { reusable.networkProgress.receivedBytes },
    )
}

/** Count continuous progress only. A seek must not count as time spent playing. */
internal class ObservedPlayback(startedAtMs: Long) {
    private var previousPosition = 0L
    private var previousObservationAt = startedAtMs
    var playedMs = 0L
        private set

    fun record(positionMs: Long, observedAt: Long) {
        val delta = positionMs - previousPosition
        if (delta in 1..(observedAt - previousObservationAt + 1_500L)) playedMs += delta
        previousPosition = positionMs
        previousObservationAt = observedAt
    }
}
