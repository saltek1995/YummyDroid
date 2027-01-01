package me.yummydroid.app.ui

import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import me.yummydroid.app.LinkedContent
import me.yummydroid.app.LoadState
import me.yummydroid.app.MainActivityRequest
import me.yummydroid.app.R
import me.yummydroid.app.YummyDroidUiState
import me.yummydroid.app.data.PlaybackProgress
import me.yummydroid.app.data.PlaybackProgressStorage
import me.yummydroid.app.data.VideoVariant
import me.yummydroid.app.data.YummyAnimeRepository
import me.yummydroid.app.formatPlaybackTime
import me.yummydroid.app.latestContinueAnimeId
import me.yummydroid.app.linkPositionMs
import me.yummydroid.app.openSectionLink
import me.yummydroid.app.readyDataOrNull
import me.yummydroid.app.resolveVariants
import me.yummydroid.app.ui.theme.YummySpacing

internal val LocalLinkedContent = compositionLocalOf<(@Composable (closeDialogs: () -> Unit) -> Unit)?> { null }

@Composable
internal fun LinkedContentProvider(
    request: MainActivityRequest?,
    state: StateFlow<YummyDroidUiState>,
    consume: (MainActivityRequest) -> Boolean,
    actions: YummyDroidAppActions,
    play: (VideoVariant, String, Long) -> Unit,
    content: @Composable () -> Unit,
) {
    val overlay: (@Composable (() -> Unit) -> Unit)? = if (request?.linkedContent == null) null else ({ closeDialogs ->
        key(request) {
            LinkedContentOverlay(request, request.linkedContent, state, actions, closeDialogs, { consume(request) }, play)
        }
    })
    CompositionLocalProvider(LocalLinkedContent provides overlay, content = content)
}

@Composable
private fun LinkedContentOverlay(
    request: MainActivityRequest,
    target: LinkedContent,
    state: StateFlow<YummyDroidUiState>,
    actions: YummyDroidAppActions,
    closeDialogs: () -> Unit,
    consume: () -> Boolean,
    play: (VideoVariant, String, Long) -> Unit,
) {
    val activity = LocalContext.current
    when (target) {
        is LinkedContent.Section -> {
            val context = activity.applicationContext
            LaunchedEffect(request) {
                openSectionLink(
                    target = target,
                    state = state,
                    readLatest = context::latestContinueAnimeId,
                    consume = consume,
                    closeDialogs = closeDialogs,
                    selectSection = actions.onBrowseSectionChange,
                    openAnime = actions.onOpenAnime,
                )
            }
        }
        is LinkedContent.Dialog -> LinkedContentDialog(
            target = target,
            state = state,
            repository = LocalCommunity.current?.repository ?: actions.communityRepository,
            openAnime = {
                if (consume()) {
                    closeDialogs()
                    actions.onOpenAnime(it)
                }
            },
            play = { video, title, positionMs ->
                if (consume()) {
                    closeDialogs()
                    if (video.isExternalVideo) activity.openExternalVideo(video)
                    else play(video, title, positionMs)
                }
            },
            dismiss = { consume() },
        )
    }
}

@Composable
private fun LinkedContentDialog(
    target: LinkedContent.Dialog,
    state: StateFlow<YummyDroidUiState>,
    repository: YummyAnimeRepository?,
    openAnime: (Long) -> Unit,
    play: (VideoVariant, String, Long) -> Unit,
    dismiss: () -> Unit,
) {
    val viewer = LocalViewerId.current
    var owner by remember { mutableStateOf(viewer) }
    // A cold start may restore a session after the public link opens. Never carry it across accounts.
    if (owner != null && viewer != owner) {
        LaunchedEffect(Unit) { dismiss() }
        return
    }
    LaunchedEffect(viewer) { owner = viewer }
    val offline = LocalCommunity.current == null
    if (repository == null || (offline && target !is LinkedContent.Episode)) {
        ShelfDialog(
            maxPanelWidth = 400.dp,
            onDismissRequest = dismiss,
            paneTitle = uiText(R.string.ui_offline_mode_unavailable),
            text = { Text(uiText(R.string.ui_offline_mode_unavailable)) },
            confirmButton = null,
        )
        return
    }
    when (target) {
        is LinkedContent.User -> CommunityPeople(repository, viewer, target.id, friends = false, onDismiss = dismiss)
        is LinkedContent.Collection -> LinkedCollection(target, repository, viewer, openAnime, dismiss)
        is LinkedContent.Episode -> LinkedEpisodeDialog(repository, target, state, offline, openAnime, play, dismiss)
    }
}

@Composable
private fun LinkedCollection(
    target: LinkedContent.Collection,
    repository: YummyAnimeRepository,
    viewer: Long?,
    openAnime: (Long) -> Unit,
    dismiss: () -> Unit,
) {
    val pages = LocalCatalogNavigation.current
    if (pages != null) {
        LaunchedEffect(target) {
            dismiss()
            pages.open(ClientCatalogRoute.collection(target.id))
        }
        return
    }
    CollectionDialog(
        id = target.id,
        initialTitle = uiText(R.string.community_collections),
        repository = repository,
        viewerId = viewer,
        onVoted = {},
        onChanged = {},
        onOpenAnime = openAnime,
        onDismiss = dismiss,
    )
}

private data class LinkedEpisode(
    val title: String,
    val variants: List<VideoVariant>,
    val history: List<PlaybackProgress>,
)

private suspend fun loadLinkedEpisode(
    context: Context,
    repository: YummyAnimeRepository,
    target: LinkedContent.Episode,
    viewer: Long?,
    offline: Boolean,
): LinkedEpisode {
    val page = if (offline) repository.getOfflineAnimeWithVideos(target.animeId)
    else repository.getAnimeWithVideos(target.animeId, deferOfflineCache = true)
    val (details, videos) = page.value
    check(details.id == target.animeId)
    val variants = target.resolveVariants(videos, offline || page.offlineFallback)
    val history = if (target.positionMs == null && variants.isNotEmpty()) withContext(Dispatchers.IO) {
        PlaybackProgressStorage(context).readForProfile(viewer, target.animeId)
    } else emptyList()
    return LinkedEpisode(details.title, variants, history)
}

@Composable
private fun rememberLinkedEpisode(
    repository: YummyAnimeRepository,
    target: LinkedContent.Episode,
    viewer: Long?,
    offline: Boolean,
    restoring: Boolean,
    failure: String,
): MutableState<LoadState<LinkedEpisode>> {
    val context = LocalContext.current.applicationContext
    val result = remember(repository, target, offline, viewer, restoring) {
        mutableStateOf<LoadState<LinkedEpisode>>(LoadState.Loading)
    }
    LaunchedEffect(repository, target, offline, viewer, restoring, result.value is LoadState.Loading) {
        if (restoring || result.value !is LoadState.Loading) return@LaunchedEffect
        result.value = try {
            LoadState.Ready(loadLinkedEpisode(context, repository, target, viewer, offline))
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            LoadState.Error(failure)
        }
    }
    return result
}

@Composable
private fun LinkedEpisodeDialog(
    repository: YummyAnimeRepository,
    target: LinkedContent.Episode,
    state: StateFlow<YummyDroidUiState>,
    offline: Boolean,
    openAnime: (Long) -> Unit,
    play: (VideoVariant, String, Long) -> Unit,
    dismiss: () -> Unit,
) {
    val viewer = LocalViewerId.current
    val current by state.collectAsState()
    val restoring = current.auth.loading || current.auth.profile?.id != viewer
    val failure = uiText(R.string.deep_link_episode_load_error)
    var result by rememberLinkedEpisode(repository, target, viewer, offline, restoring, failure)
    val episode = result.readyDataOrNull()
    val variants = episode?.variants.orEmpty()
    var choice by remember(episode) { mutableStateOf(variants.singleOrNull()) }
    val video = choice
    val positionMs = video?.linkPositionMs(
        target.positionMs ?: episode?.history?.progressFor(video)?.safeResumePositionMs(),
    )
    fun confirm(position: Long) {
        if (video == null || episode == null) return
        val latest = state.value
        if (latest.auth.loading || latest.auth.profile?.id != viewer || latest.forcedOfflineMode != offline) return
        play(video, episode.title, position)
    }
    ShelfDialog(
        maxPanelWidth = 480.dp,
        onDismissRequest = dismiss,
        paneTitle = episode?.title ?: uiText(UiStringKey.Episode),
        scrollBody = true,
        text = { LinkedEpisodeOptions(result, failure, video) { choice = it } },
        confirmButton = {
            LinkedEpisodeActions(
                video, positionMs, single = variants.size == 1, failed = result is LoadState.Error,
                openTitle = { openAnime(target.animeId) }, confirm = ::confirm, retry = { result = LoadState.Loading },
            )
        },
    )
}

@Composable
private fun LinkedEpisodeOptions(
    result: LoadState<LinkedEpisode>,
    failure: String,
    video: VideoVariant?,
    select: (VideoVariant) -> Unit,
) {
    val episode = result.readyDataOrNull()
    val variants = episode?.variants.orEmpty()
    when {
        result is LoadState.Loading -> LoadingPane(Modifier.fillMaxWidth())
        result is LoadState.Error -> InlineErrorMessage(failure)
        variants.isEmpty() -> Text(uiText(R.string.deep_link_episode_missing))
        else -> Column(verticalArrangement = Arrangement.spacedBy(YummySpacing.sm)) {
            val first = variants.first()
            Text(listOfNotNull(episode?.title, first.episodeTitle(uiText(UiStringKey.Episode))).joinToString(" · "))
            if (variants.size == 1) {
                if (first.groupTitle.isNotBlank()) Text(first.groupTitle)
            } else {
                Text(uiText(UiStringKey.ChooseVoice))
                variants.forEachIndexed { index, candidate ->
                    DialogActionButton(
                        text = candidate.groupTitle.ifBlank { uiText(UiStringKey.Voice) },
                        onClick = { select(candidate) },
                        modifier = Modifier.fillMaxWidth().navigationEntryFocus(index == 0)
                            .semantics { selected = candidate == video },
                        primary = candidate == video,
                    )
                }
            }
        }
    }
}

@Composable
private fun LinkedEpisodeActions(
    video: VideoVariant?, positionMs: Long?, single: Boolean, failed: Boolean,
    openTitle: () -> Unit, confirm: (Long) -> Unit, retry: () -> Unit,
) {
    DialogActionGroup {
        DialogActionButton(uiText(R.string.deep_link_open_title), openTitle)
        if (video != null) {
            if (positionMs != null) DialogActionButton(uiText(UiStringKey.FromStart), { confirm(0L) })
            DialogActionButton(
                text = when {
                    video.isExternalVideo -> uiText(R.string.blogger_watch, video.externalVideoService.orEmpty())
                    positionMs != null -> uiText(R.string.deep_link_watch_from, formatPlaybackTime(positionMs))
                    else -> uiText(UiStringKey.Watch5af041)
                },
                onClick = { confirm(positionMs ?: 0L) },
                modifier = Modifier.navigationEntryFocus(single),
                primary = true,
            )
        } else if (failed) {
            DialogActionButton(uiText(UiStringKey.Retry), retry, primary = true)
        }
    }
}
