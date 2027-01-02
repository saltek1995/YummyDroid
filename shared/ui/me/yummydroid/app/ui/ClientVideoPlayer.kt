package me.yummydroid.app.ui

import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.unit.DpRect
import me.yummydroid.app.data.*
import me.yummydroid.app.PlaybackQualityChoice
import me.yummydroid.app.playbackQualityChoices
import me.yummydroid.app.player.*

internal class PlayerQualityMenu(choices: List<PlaybackQualityChoice>, active: PreferredQuality?, local: Boolean) {
    // Stable keys keep focus on the same mode if a provider refreshes the list. Never use a media URL.
    val options = choices.associateBy { choice ->
        when {
            choice.quality == PreferredQuality.Auto -> "auto"
            choice.video.isOfflineAvailable -> "local:height:${choice.quality.height}"
            else -> "height:${choice.quality.height}"
        }
    }
    val selected = options.entries.firstOrNull { (_, choice) ->
        choice.quality == active && choice.video.isOfflineAvailable == local
    }?.key
    val title get() = selected?.let { options.getValue(it).quality.title }
}

internal fun VideoVariant.playerQualityMenu(
    videos: List<VideoVariant>, qualities: List<SourceQuality>, offlineOnly: Boolean,
    preference: PreferredQuality, resolvedHeight: Int?, resolving: Boolean,
): PlayerQualityMenu {
    // A saved preference may belong to another episode. Never infer a stream from a download or a screen limit.
    val height = if (isOfflineAvailable) primaryOfflineFile()?.qualityHeight() else resolvedHeight
    val active = when {
        preference == PreferredQuality.Auto -> PreferredQuality.Auto
        resolving || height == null -> null
        else -> PreferredQuality.fromHeight(height)
    }
    val choices = playbackQualityChoices(videos, qualities, offlineOnly, active)
    val options = listOf(PlaybackQualityChoice(PreferredQuality.Auto, this)) + choices
    return PlayerQualityMenu(options, active, isOfflineAvailable)
}

/** One presentation model for ready, resolving and failed playback. */
internal class PlayerItem(
    val title: String,
    val video: VideoVariant,
    val videos: List<VideoVariant>,
    val input: VideoInput?,
    val loading: Boolean = false,
    val preferredQuality: PreferredQuality = PreferredQuality.Auto,
    val qualities: List<SourceQuality> = emptyList(),
    val seekSeconds: Int = DEFAULT_SEEK_SECONDS,
    val showControls: Boolean = true,
    val playWhenReady: Boolean = true,
    val autoSkip: Boolean = false,
    val showSkipTimelineMarkers: Boolean = true,
    val skipCountdownSeconds: Int = 8,
    val error: String? = null,
    val offlineOnly: Boolean = false,
    val resumeMs: Long = input?.startMs ?: 0,
    val retained: Boolean = false,
    val skipSegments: List<VideoSkipSegment> = video.skipSegments,
    val adjacent: Pair<VideoVariant?, VideoVariant?>? = null,
    val resolvedHeight: Int? = null,
) {
    val seekMs get() = seekSeconds * 1_000L

    @Composable
    fun qualityMenu(state: VideoSnapshot) = remember(
        video, videos, qualities, offlineOnly, preferredQuality, resolvedHeight, retained, loading,
        state.videoHeight, state.videoQualities,
    ) {
        val master = state.videoQualities.takeUnless { retained }.orEmpty()
        val observed = state.videoHeight?.takeIf { height -> master.any { it.height == height } }
        val height = observed ?: resolvedHeight ?: state.videoHeight
        video.playerQualityMenu(
            videos, master.ifEmpty { qualities }, offlineOnly, preferredQuality, height,
            resolving = retained || loading,
        )
    }

    fun selection(
        next: VideoVariant, positionMs: Long, playing: Boolean, quality: PreferredQuality = preferredQuality,
    ): PlayerSelection {
        val pending = retained || input == null
        return video.playerSelection(
            next, if (pending) resumeMs else positionMs, quality, if (pending) playWhenReady else playing,
        )
    }
}

@Composable
internal fun <T : Any> rememberReadyPlayback(
    video: VideoVariant,
    positionMs: Long,
    quality: PreferredQuality,
    ready: T?,
    enabled: Boolean = true,
): ReadyPlayback<T>? {
    var previous by remember(video.animeId, enabled) { mutableStateOf<ReadyPlayback<T>?>(null) }
    if (ready != null && enabled) {
        SideEffect { previous = ReadyPlayback(ready, video, positionMs, quality) }
    }
    return previous
}

internal data class PlayerBrowserTarget(val url: String, val isTitle: Boolean)

internal fun VideoVariant.playerBrowserTarget(offline: Boolean): PlayerBrowserTarget? = when {
    offline -> null
    isExternalVideo -> externalVideoUrl()?.let { PlayerBrowserTarget(it, isTitle = false) }
    animeId > 0L -> PlayerBrowserTarget(me.yummydroid.app.animePageLink(animeId), isTitle = true)
    else -> null
}

internal val VideoPhase.pinsPlayerControls: Boolean
    get() = this == VideoPhase.Ended || this == VideoPhase.Failed

internal interface PlayerRemote {
    val engine: VideoEngine? get() = null
    val intentPlaying: Boolean
    val promptFocused: Boolean get() = false
    fun cancelAutoSkip() = Unit
    val visible: Boolean
    fun hide()
    fun show()
    fun toggle()
    fun setPlaying(play: Boolean)
    fun seekBy(deltaMs: Long)
    fun seekTo(positionMs: Long)
    fun saveBeforeExit()
}

internal class PlayerEvents(
    val back: () -> Unit,
    val bindControls: (PlayerRemote?) -> Unit = {},
    val platformActions: @Composable () -> List<PlayerTool> = { emptyList() },
    val windowActions: (@Composable () -> Unit)? = null,
    val windowDragArea: (@Composable (Modifier) -> Unit)? = null,
    val windowDragInput: Modifier = Modifier,
    val hiddenCursor: PointerIcon = PointerIcon.Default,
    val touchGestures: Boolean = false,
    val cutouts: List<DpRect> = emptyList(),
    val host: @Composable (VideoEngine?, @Composable () -> Unit) -> Unit = { _, content -> content() },
    val transparentSurface: Boolean = false,
    val fullscreen: Boolean = false,
    val retry: () -> Unit,
    val select: (PlayerSelection) -> Unit,
    val progress: (Long, Long) -> Unit,
    val ended: () -> Unit,
    val episodeAdvance: NextEpisodeCountdown? = null,
    val checkpoint: (Long, Long) -> Unit = progress,
    val started: () -> Unit = {},
    val failed: (Long) -> Unit = {},
    val seek: (Long) -> Unit = {},
    val intent: (Boolean) -> Unit = {},
    val speed: (PlayerSpeed) -> Unit = {},
    val fullScreen: (() -> Unit)? = null,
    val openBrowser: ((PlayerBrowserTarget) -> Unit)? = null,
    val subtitles: (() -> Unit)? = null,
    val subtitlePopup: ShelfPopupAnchor? = null,
    val pictureInPicture: (() -> Unit)? = null,
)

@Composable
internal fun ClientVideoPlayer(
    item: PlayerItem,
    events: PlayerEvents,
    create: (VideoInput) -> VideoEngine,
    surface: @Composable (VideoEngine, Modifier) -> Unit,
) {
    // Keep the user's level across episode, source and quality changes in this player.
    ClientPlaybackSurface(item, events, remember { PlayerVolume() }, create, surface)
}
