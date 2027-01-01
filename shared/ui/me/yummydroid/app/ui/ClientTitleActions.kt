package me.yummydroid.app.ui

import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import me.yummydroid.app.R
import me.yummydroid.app.data.AnimeDetails
import me.yummydroid.app.data.PlaybackProgress
import me.yummydroid.app.data.UserAnimeMark
import me.yummydroid.app.data.VideoVariant

internal data class ClientTitlePlayback(
    val watchVideo: VideoVariant?,
    val resume: HeroResumeTarget?,
    val hasProgress: Boolean,
    val episodeSummary: String,
    val availability: String?,
)

@Composable
internal fun rememberClientTitlePlayback(
    details: AnimeDetails,
    catalog: EpisodeCatalog?,
    selectedGroup: String?,
    progress: PlaybackProgress?,
    history: List<PlaybackProgress> = emptyList(),
    offline: Boolean = false,
): ClientTitlePlayback {
    val videos = catalog?.videos.orEmpty()
    val first = remember(videos, selectedGroup) { videos.heroStartVideo(selectedGroup) }
    val resume = remember(videos, progress, history, selectedGroup) {
        (listOfNotNull(progress) + history).resolveLatestResumeTarget(videos, selectedGroup)
    }
    val available = remember(catalog, details.episodeAired) { catalog?.availability(details.episodeAired) }
    return ClientTitlePlayback(
        watchVideo = first,
        resume = resume,
        hasProgress = progress != null || history.isNotEmpty(),
        episodeSummary = details.effectiveEpisodeSummary(),
        availability = available?.takeIf { it.count != details.episodeAired || it.ranges != null }?.let {
            val label = if (offline) R.string.ui_offline_episode_availability else R.string.ui_episode_availability
            it.annotate(uiText(label, it.count))
        },
    )
}

internal data class DetailsHeroActionPolicy(
    val primaryVideo: VideoVariant?,
    val resumeTarget: HeroResumeTarget?,
    val showDownload: Boolean,
    val showReset: Boolean,
    val selectedDownloadVideo: VideoVariant?,
) {
    val primaryFocusIndex: Int
        get() = if (primaryVideo != null) DetailsHeroFocusIndex.PrimaryAction else DetailsHeroFocusIndex.ShareAction
}

internal fun resolveDetailsHeroActionPolicy(
    watchVideo: VideoVariant?,
    resumeTarget: HeroResumeTarget?,
    downloadAvailable: Boolean,
    hasWatchProgress: Boolean,
    downloadVideo: VideoVariant? = null,
): DetailsHeroActionPolicy = DetailsHeroActionPolicy(
    primaryVideo = watchVideo,
    resumeTarget = resumeTarget,
    showDownload = (watchVideo != null || downloadVideo != null) && downloadAvailable,
    selectedDownloadVideo = resumeTarget?.video ?: watchVideo ?: downloadVideo,
    showReset = hasWatchProgress,
)

private enum class TitlePrompt { Download, Reset }

@Composable
private fun rememberTitlePrompt(
    animeId: Long,
    viewerId: Long?,
    interactive: Boolean,
    policy: DetailsHeroActionPolicy,
): MutableState<TitlePrompt?> {
    val prompt = remember(animeId, viewerId, interactive) { mutableStateOf<TitlePrompt?>(null) }
    LaunchedEffect(policy.showDownload) {
        if (!policy.showDownload && prompt.value == TitlePrompt.Download) prompt.value = null
    }
    return prompt
}

private fun initialPlaybackFocus(play: VideoVariant?, onEpisodes: (() -> Unit)?): Int = when {
    play != null -> DetailsHeroFocusIndex.PrimaryAction
    onEpisodes != null -> DetailsHeroFocusIndex.EpisodesAction
    else -> DetailsHeroFocusIndex.ShareAction
}

@Composable
internal fun ClientTitleActions(
    animeId: Long,
    viewerId: Long?,
    fullWidth: Boolean,
    policy: DetailsHeroActionPolicy,
    signedIn: Boolean,
    mark: UserAnimeMark?,
    status: @Composable (dismiss: () -> Unit) -> Unit,
    onFavorite: () -> Unit,
    onSubscriptions: (() -> Unit)?,
    onPlay: (video: VideoVariant, resumeMs: Long?) -> Unit,
    onEpisodes: (() -> Unit)?,
    download: @Composable (video: VideoVariant, dismiss: () -> Unit) -> Unit,
    onMaterials: (() -> Unit)?,
    onShare: () -> Unit,
    onReset: () -> Unit,
    target: @Composable (index: Int, initial: Boolean) -> Modifier,
    interactive: Boolean = true,
    favoriteEnabled: Boolean = true,
    busy: Boolean = false,
    onCancelReset: () -> Unit = {},
    modalInput: @Composable (dismiss: (() -> Unit)?) -> Unit = {},
    notice: @Composable ColumnScope.() -> Unit = {},
) {
    var statusOpen by rememberSaveable(animeId, viewerId, interactive, signedIn) { mutableStateOf(false) }
    val prompt = rememberTitlePrompt(animeId, viewerId, interactive, policy)
    val resume = policy.resumeTarget
    val play = resume?.video ?: policy.primaryVideo
    val initial = initialPlaybackFocus(play, onEpisodes)
    TitleControls(
        fullWidth = fullWidth,
        playText = uiText(if (resume != null) R.string.ui_continue else R.string.ui_watch_5af041),
        resume = resume,
        onPlay = play?.let { video -> { onPlay(video, resume?.positionMs) } },
        onEpisodes = onEpisodes,
        account = if (!signedIn) null else TitleAccountActions(
            mark = mark,
            onStatus = { statusOpen = true },
            onFavorite = onFavorite,
            onSubscriptions = onSubscriptions,
            favoriteEnabled = favoriteEnabled,
        ),
        onDownload = if (policy.showDownload) ({ prompt.value = TitlePrompt.Download }) else null,
        onMaterials = onMaterials,
        onShare = onShare,
        onReset = if (policy.showReset) ({ prompt.value = TitlePrompt.Reset }) else null,
        target = { index -> target(index, index == initial) },
        busy = busy,
        notice = notice,
    )
    TitleActionDialogs(animeId, policy, prompt, interactive, modalInput, download, onReset, onCancelReset) {
        if (signedIn && statusOpen) status { statusOpen = false }
    }
}

@Composable
private fun TitleActionDialogs(
    animeId: Long,
    policy: DetailsHeroActionPolicy,
    current: MutableState<TitlePrompt?>,
    interactive: Boolean,
    modalInput: @Composable (dismiss: (() -> Unit)?) -> Unit,
    download: @Composable (video: VideoVariant, dismiss: () -> Unit) -> Unit,
    onReset: () -> Unit,
    onCancelReset: () -> Unit,
    statusDialog: @Composable () -> Unit,
) {
    var prompt by current
    val dismiss = { current.dismissPrompt(onCancelReset) }
    modalInput(if (interactive && prompt != null) dismiss else null)
    if (!interactive) return
    statusDialog()
    when (prompt) {
        TitlePrompt.Download -> if (policy.showDownload) {
            policy.selectedDownloadVideo?.let { download(it, dismiss) }
        }
        TitlePrompt.Reset -> ResetWatchProgressDialog(
            alsoOnSite = LocalTitleHistoryActions.current?.anime?.id == animeId,
            onConfirm = {
                prompt = null
                onReset()
            },
            onDismiss = dismiss,
        )
        null -> Unit
    }
}

private fun MutableState<TitlePrompt?>.dismissPrompt(onCancelReset: () -> Unit) {
    val cancelledReset = value == TitlePrompt.Reset
    value = null
    if (cancelledReset) onCancelReset()
}
