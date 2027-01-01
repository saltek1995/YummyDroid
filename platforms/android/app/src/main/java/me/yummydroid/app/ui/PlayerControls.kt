package me.yummydroid.app.ui

import android.content.res.ColorStateList
import androidx.annotation.OptIn
import androidx.compose.runtime.Composable
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.PlayerView
import java.util.Locale
import me.yummydroid.app.R
import me.yummydroid.app.data.AppSettings
import me.yummydroid.app.data.PreferredQuality
import me.yummydroid.app.data.ResolvedVideoStream
import me.yummydroid.app.data.VideoVariant

// The same snapshot drives the Compose remember key and the values read by the controls.
internal data class PlayerControllerState(
    val player: Player,
    val playbackPlayer: Player,
    val castSession: PlayerCastSession,
    val isRemotePlayback: Boolean,
    val stream: ResolvedVideoStream,
    val animeTitle: String,
    val currentVideo: VideoVariant,
    val isLocalPlayback: Boolean,
    val groups: Map<String, List<VideoVariant>>,
    val voiceOptions: List<PlayerVoiceSelectionOption>,
    val selectedKey: String?,
    val sourceOptions: List<SourceOption>,
    val selectedSourceKey: String?,
    val previousVideo: VideoVariant?,
    val nextVideo: VideoVariant?,
    val allowSubscription: Boolean,
    val subscriptionActive: Boolean,
    val qualityOptions: List<QualityOption>,
    val selectedQualityKey: String?,
    val subtitleOptions: List<SubtitleOption>,
    val subtitlesLoading: Boolean,
    val selectedSubtitleKey: String,
    val canUsePictureInPicture: Boolean,
    val settings: AppSettings,
    val texts: PlayerControlTexts,
    val selectedVideo: VideoVariant = currentVideo,
    val selectionPending: Boolean = false,
    val requestedQuality: PreferredQuality = PreferredQuality.Auto,
    val offlineMode: Boolean = false,
)

internal class PlayerControllerBinding(
    private val state: PlayerControllerState,
    val onToggleSubscription: () -> Unit,
    val onSelectedQualityKeyChange: (String) -> Unit,
    val onSelectedSubtitleKeyChange: (String) -> Unit,
    val onCastSelection: (VideoVariant, PreferredQuality?) -> Unit,
    val onEnterPictureInPicture: () -> Unit,
    val onSettingsChange: (AppSettings) -> Unit,
    val onBack: () -> Unit,
    val onRequestPlay: () -> Unit,
    val onPausePlayback: () -> Unit,
    val onExternalOpened: () -> Unit = onPausePlayback,
    val onPlayerControlSeek: (Long) -> Unit = {},
    val retrySubtitles: (() -> Unit)? = null,
) {
    val player get() = state.player
    val playbackPlayer get() = state.playbackPlayer
    val castSession get() = state.castSession
    val isRemotePlayback get() = state.isRemotePlayback
    val stream get() = state.stream
    val animeTitle get() = state.animeTitle
    val currentVideo get() = state.currentVideo
    val selectedVideo get() = state.selectedVideo
    val selectionPending get() = state.selectionPending
    val requestedQuality get() = state.requestedQuality
    val offlineMode get() = state.offlineMode
    val isLocalPlayback get() = state.isLocalPlayback
    val groups get() = state.groups
    val voiceOptions get() = state.voiceOptions
    val selectedKey get() = state.selectedKey
    val sourceOptions get() = state.sourceOptions
    val selectedSourceKey get() = state.selectedSourceKey
    val previousVideo get() = state.previousVideo
    val nextVideo get() = state.nextVideo
    val allowSubscription get() = state.allowSubscription
    val subscriptionActive get() = state.subscriptionActive
    val qualityOptions get() = state.qualityOptions
    val selectedQualityKey get() = state.selectedQualityKey
    val subtitleOptions get() = state.subtitleOptions
    val subtitlesLoading get() = state.subtitlesLoading
    val selectedSubtitleKey get() = state.selectedSubtitleKey
    val canUsePictureInPicture get() = state.canUsePictureInPicture
    val settings get() = state.settings
    val texts get() = state.texts
}

internal fun playerControlContentColors(active: Boolean): ColorStateList {
    return ColorStateList(
        arrayOf(
            intArrayOf(android.R.attr.state_enabled, android.R.attr.state_focused),
            intArrayOf(android.R.attr.state_enabled, android.R.attr.state_pressed),
            intArrayOf(-android.R.attr.state_enabled),
            intArrayOf(),
        ),
        intArrayOf(
            PLAYER_ACCENT_CONTENT_COLOR,
            PLAYER_ACCENT_CONTENT_COLOR,
            0x66F7F7FA,
            if (active) PLAYER_ACCENT_COLOR else PLAYER_CONTROL_CONTENT_COLOR,
        ),
    )
}

internal fun List<QualityOption>.selectedQualityControlText(selectedQualityKey: String?): String {
    val selected = firstOrNull { it.matchesSelectedQualityKey(selectedQualityKey) }
    val height = selected?.height?.takeIf { it > 0 }
    if (height != null) return "${height}p"
    return selected?.label?.compactQualityControlText()
        ?: selectedQualityKey?.compactQualityControlText()
        ?: PLAYER_AUTO_QUALITY_LABEL
}

private fun String.compactQualityControlText(): String? {
    val explicitHeight = compactQualityHeightPattern
        .find(this)
        ?.groupValues
        ?.getOrNull(1)
    if (explicitHeight != null) return "${explicitHeight}p"
    if (contains("auto", ignoreCase = true)) return PLAYER_AUTO_QUALITY_LABEL
    if (contains("adaptive", ignoreCase = true)) return PLAYER_AUTO_QUALITY_LABEL
    return null
}

private val compactQualityHeightPattern =
    Regex("""(?i)(2160|1440|1080|720|576|540|480|360|240|144)\s*p""")

internal val PLAYER_ACCENT_COLOR: Int = 0xFFFFBD78.toInt()
internal val PLAYER_ACCENT_CONTENT_COLOR: Int = 0xFF101116.toInt()
internal val PLAYER_CONTROL_CONTENT_COLOR: Int = 0xFFF7F7FA.toInt()
internal const val PLAYER_AUTO_QUALITY_LABEL = "AUTO"

// PlayerControlsVisibility
@OptIn(UnstableApi::class)
internal fun PlayerView.applyPictureInPictureControllerMode(enabled: Boolean) {
    // Compose owns the controls, including when leaving PiP. Re-enabling
    // PlayerView here creates a second focus scope on top of the video.
    useController = false
    controllerAutoShow = false
    if (enabled) hideController()
    requestLayout()
    invalidate()
}

// PlayerControlTexts
internal data class PlayerControlTexts(
    val title: String,
    val watch: String,
    val voice: String,
    val source: String,
    val quality: String,
    val subtitles: String,
    val subtitlesOff: String,
    val subscription: String,
    val subscribed: String,
    val skip: String,
    val episode: String,
    val episodes: String,
    val episodeFallback: String,
    val of: String,
    val downloaded: String,
)

internal val defaultPlayerControlTexts = PlayerControlTexts(
    title = "Watch",
    watch = "Watch",
    voice = "Voice",
    source = "Source",
    quality = "Quality",
    subtitles = "Subtitles",
    subtitlesOff = "Off",
    subscription = "Subscription",
    subscribed = "Subscribed",
    skip = "Skip",
    episode = "Episode",
    episodes = "Episodes",
    episodeFallback = "Episode",
    of = "of",
    downloaded = "downloaded",
)

@Composable
internal fun rememberPlayerControlTexts(): PlayerControlTexts {
    return PlayerControlTexts(
        title = uiText(UiStringKey.Watch),
        watch = uiText(UiStringKey.Watch5af041),
        voice = uiText(UiStringKey.Voice),
        source = uiText(UiStringKey.Source),
        quality = uiText(UiStringKey.Quality),
        subtitles = uiText(UiStringKey.Subtitles),
        subtitlesOff = uiText(UiStringKey.Off),
        subscription = uiText(UiStringKey.Subscription),
        subscribed = uiText(UiStringKey.Subscribed),
        skip = uiText(UiStringKey.Skip),
        episode = uiText(UiStringKey.Episode),
        episodes = uiText(UiStringKey.Episodes),
        episodeFallback = uiText(UiStringKey.Episode4da919),
        of = uiText(UiStringKey.Of),
        downloaded = uiText(UiStringKey.DownloadedBc4f6a).lowercase(Locale.ROOT),
    )
}
