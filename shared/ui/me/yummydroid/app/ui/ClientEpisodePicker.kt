package me.yummydroid.app.ui

import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import me.yummydroid.app.R
import me.yummydroid.app.data.PlaybackProgress
import me.yummydroid.app.data.VideoVariant
import me.yummydroid.app.data.matchingVoiceKey
import me.yummydroid.app.data.matchingEpisodeKey
import me.yummydroid.app.formatPlaybackTime
import me.yummydroid.app.ui.theme.YummySpacing

internal class ClientTitleEpisodes(
    val catalog: EpisodeCatalog?,
    val selectedGroup: String?,
    val resume: HeroResumeTarget?,
    val history: List<PlaybackProgress>,
    val onPlay: (VideoVariant, Long) -> Unit,
    val onSelect: (String) -> Unit,
    val failure: String? = null,
    val retry: () -> Unit = {},
)

private data class EpisodeSourceChoice(val sources: List<VideoVariant>, val resumeMs: Long?)

@Composable
internal fun ClientTitleEpisodeDialog(
    episodes: ClientTitleEpisodes,
    offline: Boolean,
    onDismiss: () -> Unit,
    beforePlay: () -> Unit,
) {
    val catalog = episodes.catalog
    // Keep the grid stable after loading, but never size an error message like a grid.
    val reserveGrid = remember { catalog == null } && episodes.failure == null
    val viewer = LocalViewerId.current
    var pending by remember(viewer, catalog, episodes.selectedGroup, offline) { mutableStateOf<HeroResumeTarget?>(null) }
    var sourceChoice by remember(viewer, catalog, episodes.selectedGroup, offline) { mutableStateOf<EpisodeSourceChoice?>(null) }
    fun play(video: VideoVariant, position: Long) {
        pending = null
        if (episodes.selectedGroup != null && episodes.selectedGroup != video.matchingVoiceKey &&
            video.groupKey != episodes.selectedGroup) episodes.onSelect(video.groupKey)
        beforePlay()
        episodes.onPlay(video, position)
    }
    fun request(video: VideoVariant, position: Long?) {
        val choices = catalog?.sourceChoicesFor(video, episodes.selectedGroup, offline).orEmpty()
        if (choices.isNotEmpty()) {
            sourceChoice = EpisodeSourceChoice(choices, position)
        } else if (position != null) pending = HeroResumeTarget(video, position)
        else play(video, 0L)
    }
    ClientEpisodeDialog(onDismiss, reserveGrid, episodes.failure != null) {
        when {
            episodes.failure != null -> Column(
                Modifier.fillMaxWidth().dialogVerticalScroll(rememberScrollState()),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(YummySpacing.sm, Alignment.CenterVertically),
            ) {
                Text(episodes.failure, textAlign = TextAlign.Center)
                DialogActionButton(uiText(R.string.ui_retry), onClick = episodes.retry)
            }
            catalog == null -> Box(
                Modifier.fillMaxWidth().heightIn(min = 300.dp), contentAlignment = Alignment.Center,
            ) { LoadingIndicator() }
            else -> ClientEpisodePicker(
                catalog = catalog,
                selectedGroup = episodes.selectedGroup,
                playbackHistory = episodes.history,
                forcedOfflineMode = offline,
                onPlayVideo = { request(it, null) },
                onPlayVideoWithResumeChoice = ::request,
                onSelectGroup = episodes.onSelect,
                initialEpisode = episodes.resume?.video,
                inDialog = true,
                resume = episodes.resume,
            )
        }
    }
    sourceChoice?.let { choice ->
        PlaybackSourceChoiceDialog(choice.sources, onDismiss = { sourceChoice = null }) { chosen ->
            val position = choice.resumeMs
            sourceChoice = null
            if (position == null) play(chosen, 0L) else pending = HeroResumeTarget(chosen, position)
        }
    }
    pending?.let { target ->
        PlayerResumeChoiceDialog(
            video = target.video, positionMs = target.positionMs,
            onStartOver = { play(target.video, 0L) },
            onResume = { play(target.video, target.positionMs) },
            onDismiss = { pending = null },
            title = target.video.episodeVoiceTitle(),
        )
    }
}

@Composable
internal fun PlaybackSourceChoiceDialog(
    sources: List<VideoVariant>,
    onDismiss: () -> Unit,
    onChoose: (VideoVariant) -> Unit,
) {
    SettingsPickerDialog(
        title = uiText(R.string.player_source), options = sources.indices.toList(), selected = 0,
        optionTitle = { index ->
            val video = sources[index]
            val source = if (video.isOfflineAvailable) uiText(R.string.ui_downloaded)
                else video.playbackSourceLabel(false)
            listOf(video.episodeVoiceTitle(), source).joinToString(" · ")
        },
        onSelected = { onChoose(sources[it]) },
        onDismiss = onDismiss, dismissOnSelection = false,
    )
}

@Composable
private fun ClientEpisodeDialog(
    onDismiss: () -> Unit,
    reserveGrid: Boolean,
    hasFailure: Boolean,
    content: @Composable () -> Unit,
) {
    val window = currentWindowLayout()
    ShelfDialog(
        maxPanelWidth = 920.dp,
        preferredPanelHeight = if (reserveGrid) 420.dp else null,
        paneTitle = uiText(R.string.ui_episodes),
        onDismissRequest = onDismiss,
        scrollBody = !hasFailure && (reserveGrid || window.phone || window.television),
        confirmButton = null,
        text = content,
    )
}

// A native player may need to open before seeking. The action and initial focus
// are the same whether the host asks before or after creating that player.
@Composable
internal fun PlayerResumeChoiceDialog(
    video: VideoVariant?,
    positionMs: Long,
    onStartOver: () -> Unit,
    onResume: () -> Unit,
    onDismiss: () -> Unit,
    title: String? = null,
) {
    val time = formatPlaybackTime(positionMs)
    val start = uiText(R.string.ui_from_start)
    val resume = uiText(R.string.client_episode_resume, time)
    val resumeFocus = remember { FocusRequester() }
    ShelfDialog(
        maxPanelWidth = confirmationWidth(280.dp, start, resume),
        scrollBody = true,
        messageReturnFocus = resumeFocus,
        onDismissRequest = onDismiss,
        paneTitle = uiText(R.string.ui_continue_watching),
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(YummySpacing.xs)) {
                Text(
                    listOfNotNull(title?.takeIf { it.isNotBlank() }, video?.localizedEpisodeTitle()).joinToString(" · "),
                    style = MaterialTheme.typography.titleSmall,
                )
                Text(
                    "${uiText(R.string.ui_saved_position)}: $time",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        confirmButton = {
            DialogActionButton(
                text = resume,
                primary = true,
                modifier = Modifier.focusRequester(resumeFocus)
                    .navigationEntryFocus(preferred = true, key = video?.id ?: title),
                onClick = onResume,
            )
        },
        dismissButton = {
            DialogActionButton(text = start, onClick = onStartOver)
        },
    )
}

@Composable
internal fun ClientEpisodePicker(
    catalog: EpisodeCatalog,
    selectedGroup: String?,
    forcedOfflineMode: Boolean,
    onPlayVideo: (VideoVariant) -> Unit,
    onPlayVideoWithResumeChoice: (VideoVariant, Long) -> Unit,
    modifier: Modifier = Modifier,
    playbackHistory: List<PlaybackProgress> = emptyList(),
    onSelectGroup: ((String) -> Unit)? = null,
    initialEpisode: VideoVariant? = null,
    inDialog: Boolean = false,
    resume: HeroResumeTarget? = null,
) {
    val allVideos = catalog.videos
    if (allVideos.isEmpty()) {
        Box(modifier.padding(24.dp), contentAlignment = Alignment.Center) {
            Text(
                uiText(R.string.ui_no_videos_for_this_anime_yet),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        return
    }

    val viewer = LocalViewerId.current
    val animeId = allVideos.first().animeId
    val presentation = remember(catalog, selectedGroup) { catalog.presentation(selectedGroup) }
    val onSelectVoice = episodeVoiceSelection(catalog, selectedGroup, onSelectGroup)
    val watchedPolicy = LocalWatchedPolicy.current
    val filter = rememberSaveable(viewer, animeId) { mutableStateOf(EpisodeWatchFilter.All) }
    val options = remember(presentation.selectedVoiceKey, presentation.displayVideos, playbackHistory, watchedPolicy) {
        EpisodeWatchOptions(presentation.displayVideos, playbackHistory, watchedPolicy)
    }
    val picker = EpisodePickerState(
        presentation = presentation,
        options = options,
        filter = filter,
        selectedKey = rememberSaveable(viewer, animeId) { mutableStateOf<String?>(null) },
        pageKey = rememberSaveable(viewer, animeId) { mutableStateOf<String?>(null) },
        resumeKey = initialEpisode?.takeIf { it.animeId == animeId }?.matchingEpisodeKey,
    )
    val playback = EpisodePlaybackBinding(
        selectedVoice = presentation.selectedVoiceKey,
        forcedOfflineMode = forcedOfflineMode,
        onPlayVideo = { video ->
            picker.selectEpisode(video.matchingEpisodeKey)
            onPlayVideo(video)
        },
        onPlayVideoWithResumeChoice = { video, position ->
            picker.selectEpisode(video.matchingEpisodeKey)
            onPlayVideoWithResumeChoice(video, position)
        },
        onEpisodeActions = episodeActionMenu(allVideos, presentation),
        resume = resume,
    )
    EpisodePickerGrid(catalog, picker, onSelectVoice, playback, inDialog, modifier)
}

@Composable
private fun episodeVoiceSelection(
    catalog: EpisodeCatalog,
    selectedGroup: String?,
    onSelectGroup: ((String) -> Unit)?,
): ((String) -> Unit)? {
    var sources by remember(catalog, selectedGroup, LocalViewerId.current) {
        mutableStateOf<List<VideoVariant>>(emptyList())
    }
    if (onSelectGroup == null || catalog.voices.isEmpty()) return null
    if (sources.isNotEmpty()) {
        PlaybackSourceChoiceDialog(sources, onDismiss = { sources = emptyList() }) { chosen ->
            sources = emptyList()
            onSelectGroup(chosen.groupKey)
        }
    }
    return { voice ->
        val choices = catalog.sourceChoicesForVoice(voice, selectedGroup)
        if (choices.isEmpty()) onSelectGroup(catalog.groupForVoice(voice, selectedGroup))
        else sources = choices
    }
}

@Composable
private fun episodeActionMenu(
    allVideos: List<VideoVariant>,
    presentation: VideoPickerPresentation,
): ((VideoVariant) -> Unit)? {
    val animeId = allVideos.first().animeId
    val actions = LocalTitleHistoryActions.current?.takeIf { it.anime.id == animeId }
    var menuVideo by remember(LocalViewerId.current, animeId, presentation.selectedVoiceKey, allVideos, actions != null) {
        mutableStateOf<VideoVariant?>(null)
    }
    if (actions == null) return null
    menuVideo?.let { video -> ClientEpisodeActions(actions, video, presentation) { menuVideo = null } }
    return { menuVideo = it }
}

private class EpisodePickerState(
    val presentation: VideoPickerPresentation,
    val options: EpisodeWatchOptions,
    filter: MutableState<EpisodeWatchFilter>,
    selectedKey: MutableState<String?>,
    pageKey: MutableState<String?>,
    val resumeKey: String?,
) {
    var filter by filter
    private var selectedKey by selectedKey
    var pageKey by pageKey

    // Filtering affects this grid only. Bulk edits and playback retain the full episode order.
    val visibleVideos get() = options[filter]
    val highlighted get() = selectedKey ?: resumeKey
    val anchorKey get() = pageKey ?: highlighted

    // Explicit choices override the resume suggestion, even after recreation.
    fun selectEpisode(key: String) {
        selectedKey = key
        pageKey = key
    }
}

@Composable
private fun EpisodePickerGrid(
    catalog: EpisodeCatalog,
    picker: EpisodePickerState,
    onSelectVoice: ((String) -> Unit)?,
    playback: EpisodePlaybackBinding,
    inDialog: Boolean,
    modifier: Modifier,
) {
    val videos = picker.visibleVideos
    val voice = picker.presentation.selectedVoiceKey
    val voices = if (onSelectVoice == null) emptyMap() else catalog.voices
    val animeId = catalog.videos.first().animeId
    val anchor = remember(voice, videos, picker.anchorKey) { videos.episodeIndexForKey(picker.anchorKey) ?: 0 }
    val keepFocus = LocalClientInput.current.mouse || showsKeyboardFocus()
    var pointerDown by remember { mutableStateOf(false) }
    val onPointerDown = remember { { down: Boolean -> pointerDown = down } }
    val voiceFocus = remember { FocusRequester() }
    var restoreVoiceFocus by remember(LocalViewerId.current, animeId) { mutableStateOf(false) }
    EpisodeControlEffect(voiceFocus, enabled = restoreVoiceFocus && keepFocus) {
        withFrameNanos { }
        voiceFocus.requestFocusSafely()
        restoreVoiceFocus = false
    }
    val jumpOpen = remember(voice, picker.filter, videos.size) { mutableStateOf(false) }
    val padding = if (inDialog) Modifier else Modifier.padding(horizontal = EpisodeGridHorizontalPadding)
        .padding(bottom = YummySpacing.md)
    BoxWithConstraints(modifier.fillMaxWidth().then(padding)) {
        val width = maxWidth
        val boundedHeight = constraints.hasBoundedHeight
        val layout = episodeLayoutAtAnchor(width, videos.size, anchor, episodeTextScale())
        val page = rememberEpisodePickerPage(picker, layout, anchor, voices.size, voiceFocus)
        page.BindPageInteractions(picker, animeId, inDialog, keepFocus, pointerDown, jumpOpen)
        Column(
            modifier = Modifier.fillMaxWidth().episodePageKeys(page),
            verticalArrangement = Arrangement.spacedBy(YummySpacing.sm),
        ) {
            if (onSelectVoice != null) {
                EpisodePickerControls(picker, page, voices, onSelectVoice, width) { restoreVoiceFocus = keepFocus }
                if (playback.hasMenuFor(videos)) EpisodeMenuHint()
            }
            if (videos.isEmpty()) {
                EpisodeFilterEmpty(picker, page.filterFocus, keepFocus)
                return@Column
            }
            EpisodeGridPager(
                allVideos = catalog.videos,
                picker = picker,
                page = page,
                anchor = anchor,
                boundedHeight = boundedHeight,
                focusBinding = page.focusBinding(voices.size, picker) { jumpOpen.value = true },
                playbackBinding = playback,
                onPointerDown = onPointerDown,
            )
        }
    }
}

@Composable
private fun EpisodePickerPage.BindPageInteractions(
    picker: EpisodePickerState,
    animeId: Long,
    inDialog: Boolean,
    keepFocus: Boolean,
    pointerDown: Boolean,
    jumpOpen: MutableState<Boolean>,
) {
    val videos = picker.visibleVideos
    if (inDialog) EpisodeDialogEntryFocus(this, animeId, keepFocus, pointerDown)
    if (videos.isNotEmpty()) EpisodePageEffects(this, pointerDown)
    if (jumpOpen.value) EpisodeJumpDialog(
        videos = videos,
        layout = layout,
        onClose = {
            jumpOpen.value = false
            if (keepFocus) paging.pendingSlot = EpisodeJumpFocusSlot
        },
        onSelect = { index ->
            jumpOpen.value = false
            picker.selectEpisode(videos.episodeKeyAt(index))
            paging.jumpTo(index)
        },
    )
}

@Composable
private fun rememberEpisodePickerPage(
    picker: EpisodePickerState,
    layout: EpisodeGridLayout,
    anchor: Int,
    voiceCount: Int,
    voiceFocus: FocusRequester,
): EpisodePickerPage {
    val videos = picker.visibleVideos
    val paging = remember(picker.presentation.selectedVoiceKey, picker.filter, videos, layout.pageSize, picker.resumeKey) {
        EpisodePagingState(layout, videos.size) { picker.pageKey = videos.episodeKeyAt(it) }
    }
    // A saved pixel offset or old page number is invalid after resizing or interrupting a swipe.
    val pagerState = remember(paging) {
        PagerState(currentPage = layout.normalizedPage, pageCount = { layout.pageCount })
    }
    val count = layout.pageEnd - layout.pageStart
    val items = remember(layout.normalizedPage, count) { List(count) { FocusRequester() } }
    val previous = remember { FocusRequester() }
    val jump = remember { FocusRequester() }
    val next = remember { FocusRequester() }
    fun requesterAt(slot: Int): FocusRequester? {
        if (slot !in 0 until EpisodeGridFocusCapacity) return null
        return when (slot) {
            EpisodePreviousPageFocusSlot -> previous
            EpisodeJumpFocusSlot -> jump
            EpisodeNextPageFocusSlot -> next
            else -> items.getOrNull(slot)
        }
    }

    // A keyboard can start with the voice selector. A remote goes straight to the episode.
    val window = currentWindowLayout()
    val keyboard = window.hardwareKeyboard && !window.television
    val filterFocus = remember { FocusRequester() }
    val entrySlot = (anchor - layout.pageStart).coerceAtLeast(0)
    val entry = if (keyboard && voiceCount > 1 && picker.highlighted == null) voiceFocus
        else items.getOrNull(entrySlot) ?: filterFocus
    return EpisodePickerPage(
        layout = layout,
        paging = paging,
        pagerState = pagerState,
        voiceFocus = voiceFocus,
        filterFocus = filterFocus,
        entryFocus = entry,
        requesterAt = ::requesterAt,
        navigator = EpisodeGridNavigator(
            layout = layout,
            totalItemCount = videos.size,
            visibleItemCount = count,
            centerPagerEntry = keyboard,
            requestFocusAt = { slot -> requesterAt(slot)?.requestFocusSafely() == true },
            onChangePage = paging::changePage,
        ),
    )
}

private class EpisodePickerPage(
    val layout: EpisodeGridLayout,
    val paging: EpisodePagingState,
    val pagerState: PagerState,
    val voiceFocus: FocusRequester,
    val filterFocus: FocusRequester,
    val entryFocus: FocusRequester,
    val requesterAt: (Int) -> FocusRequester?,
    val navigator: EpisodeGridNavigator,
) {
    fun focusBinding(voiceCount: Int, picker: EpisodePickerState, onJump: () -> Unit) = EpisodeGridFocusBinding(
        requesterAt = requesterAt,
        onDirection = { slot, key ->
            val columns = layout.activeColumns
            val control = when {
                voiceCount == 0 -> null
                voiceCount == 1 || (columns > 1 && slot == columns - 1) -> filterFocus
                else -> voiceFocus
            }
            if (control != null && slot < columns && key == Key.DirectionUp) control.requestFocusSafely()
            else navigator.handleDirection(slot, key)
        },
        onPagerControlDirection = navigator::handlePagerControlDirection,
        onJump = onJump,
        highlight = (layout.pageStart until layout.pageEnd).firstOrNull {
            picker.visibleVideos.episodeKeyAt(it) == picker.highlighted
        }?.minus(layout.pageStart),
    )
}

@Composable
private fun EpisodePageEffects(page: EpisodePickerPage, pointerDown: Boolean) {
    val paging = page.paging
    EpisodeGridEffects(
        requestedPage = page.layout.normalizedPage,
        pageRequest = paging.request,
        layout = page.layout,
        pagerState = page.pagerState,
        pendingFocusSlot = paging.pendingSlot,
        visibleItemCount = page.layout.pageEnd - page.layout.pageStart,
        navigator = page.navigator,
        onRequestedPageChange = paging::settle,
        onPageRequestHandled = { if (paging.request === it) paging.request = null },
        onPagerSettled = paging::settle,
        onPendingFocusHandled = { paging.pendingSlot = null },
        pointerDown = pointerDown,
    )
}

@Composable
private fun EpisodeDialogEntryFocus(
    page: EpisodePickerPage,
    animeId: Long,
    keepFocus: Boolean,
    pointerDown: Boolean,
) {
    var entryPending by remember(animeId) { mutableStateOf(true) }
    val entry = page.entryFocus
    val pagerState = page.pagerState
    EpisodeControlEffect(
        entry, pagerState,
        enabled = entryPending && keepFocus && page.paging.request == null && !pointerDown,
    ) {
        repeat(8) {
            withFrameNanos { }
            if (pagerState.isScrollInProgress || pagerState.settledPage != page.layout.normalizedPage) return@repeat
            if (entry.requestFocusSafely()) {
                entryPending = false
                return@EpisodeControlEffect
            }
        }
        entryPending = false
    }
}

private fun Modifier.episodePageKeys(page: EpisodePickerPage): Modifier = navigationKeyPolicy { event ->
    if (event.key != Key.PageUp && event.key != Key.PageDown) return@navigationKeyPolicy false
    if (event.type == KeyEventType.KeyDown) {
        page.paging.changePage(page.layout.normalizedPage + if (event.key == Key.PageDown) 1 else -1, 0)
    }
    true
}

@Composable
private fun EpisodePickerControls(
    picker: EpisodePickerState,
    page: EpisodePickerPage,
    voices: Map<String, List<VideoVariant>>,
    onSelectVoice: (String) -> Unit,
    width: Dp,
    restoreFocus: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(YummySpacing.sm),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        EpisodeVoiceSelector(
            voices, picker.presentation.selectedVoiceKey,
            Modifier.weight(1f).focusRequester(page.voiceFocus).focusProperties {
                right = page.filterFocus
                down = page.requesterAt(0) ?: FocusRequester.Default
            },
            onSelectVoice = onSelectVoice,
            compact = width < 380.dp * episodeTextScale(),
            restoreFocus = restoreFocus,
        )
        EpisodeFilterButton(
            picker.options, picker.filter, { picker.filter = it },
            Modifier.widthIn(max = width * 0.48f).focusRequester(page.filterFocus).focusProperties {
                if (voices.size > 1) left = page.voiceFocus
                val slot = if (page.layout.pageStart == page.layout.pageEnd) 0 else page.layout.activeColumns - 1
                down = page.requesterAt(slot) ?: FocusRequester.Default
            },
        )
    }
}

@Composable
private fun EpisodeFilterEmpty(picker: EpisodePickerState, filterFocus: FocusRequester, keepFocus: Boolean) {
    Text(uiText(
        if (picker.filter == EpisodeWatchFilter.Watched) R.string.episode_filter_no_watched
        else R.string.episode_filter_no_unwatched,
    ))
    CenteredListAction(
        text = uiText(R.string.episode_filter_show_all),
        onClick = {
            if (keepFocus) filterFocus.requestFocusSafely()
            picker.filter = EpisodeWatchFilter.All
        },
        modifier = Modifier.navigationKeyPolicy { event ->
            event.type == KeyEventType.KeyDown && event.key == Key.DirectionUp && filterFocus.requestFocusSafely()
        },
    )
}

// VideoPickerGridContent
internal data class EpisodeGridFocusBinding(
    val requesterAt: (Int) -> FocusRequester?,
    val onDirection: (localIndex: Int, key: Key) -> Boolean,
    val onPagerControlDirection: (focusSlot: Int, key: Key) -> Boolean,
    val onJump: () -> Unit = {},
    val highlight: Int? = null,
)

internal data class EpisodePlaybackBinding(
    val forcedOfflineMode: Boolean,
    val onPlayVideo: (VideoVariant) -> Unit,
    val onPlayVideoWithResumeChoice: (VideoVariant, Long) -> Unit,
    val selectedVoice: String,
    val onEpisodeActions: ((VideoVariant) -> Unit)? = null,
    val resume: HeroResumeTarget? = null,
) {
    fun hasMenuFor(videos: List<VideoVariant>) = onEpisodeActions != null && videos.any { it.hasSiteEpisodeActions }

    fun play(video: VideoVariant, watchProgress: PlaybackProgress?, enabled: Boolean) {
        if (!enabled) return
        val resumePositionMs = resume?.takeIf { it.video.matchingEpisodeKey == video.matchingEpisodeKey }
            ?.positionMs ?: watchProgress?.safeResumePositionMs()
        if (resumePositionMs != null) {
            onPlayVideoWithResumeChoice(video, resumePositionMs)
        } else {
            onPlayVideo(video)
        }
    }
}

@Composable
private fun EpisodeGridPager(
    allVideos: List<VideoVariant>,
    picker: EpisodePickerState,
    page: EpisodePickerPage,
    anchor: Int,
    boundedHeight: Boolean,
    focusBinding: EpisodeGridFocusBinding,
    playbackBinding: EpisodePlaybackBinding,
    onPointerDown: (Boolean) -> Unit,
) {
    val layout = page.layout
    val displayVideos = picker.visibleVideos
    val labels = rememberEpisodeLabels(displayVideos, playbackBinding.forcedOfflineMode)
    val downloadedVariantsByEpisode = remember(allVideos, playbackBinding.selectedVoice) {
        indexDownloadedEpisodeVariants(allVideos, playbackBinding.selectedVoice)
    }
    val columns = layout.activeColumns
    // Size and position the viewport before focus arrives, including in very short windows.
    val scroll = key(layout.normalizedPage, columns, layout.cardHeight) {
        val row = (anchor - layout.pageStart).coerceAtLeast(0) / columns
        val stride = with(LocalDensity.current) { layout.cardHeight.roundToPx() + EpisodeGridGap.roundToPx() }
        rememberScrollState(initial = row * stride)
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .focusGroup(),
        verticalArrangement = Arrangement.spacedBy(EpisodeGridGap),
    ) {
        // An enclosing scrolling dialog already owns vertical movement for an unbounded grid.
        val viewport = if (boundedHeight) Modifier.weight(1f, fill = false).navigationVerticalScroll(scroll)
            else Modifier
        Box(viewport) {
            HorizontalPager(
                state = page.pagerState,
                beyondViewportPageCount = 0,
                pageSpacing = EpisodeGridGap,
                verticalAlignment = Alignment.Top,
                modifier = Modifier
                    .fillMaxWidth()
                    .episodePagerPointerInput(onPointerDown),
            ) { pageIndex ->
                CompositionLocalProvider(LocalEpisodeLabels provides labels) {
                    EpisodeGridPage(
                        page = pageIndex,
                        downloadedVariantsByEpisode = downloadedVariantsByEpisode,
                        displayVideos = displayVideos,
                        progressIndex = picker.options.progress,
                        episodeViewsByKey = picker.presentation.episodeViewsByKey,
                        layout = layout,
                        focusBinding = focusBinding,
                        playbackBinding = playbackBinding,
                    )
                }
            }
        }
        if (layout.pageCount > 1) {
            EpisodePagerControls(
                layout = layout,
                videos = displayVideos,
                onJump = focusBinding.onJump,
                focusModifier = { Modifier.episodePagerControlFocus(focusBinding, it) },
                onPageSelected = { target, slot -> page.paging.changePage(target, slot) },
            )
        }
    }
}

@Composable
private fun EpisodeGridPage(
    page: Int,
    downloadedVariantsByEpisode: Map<String, List<VideoVariant>>,
    displayVideos: List<VideoVariant>,
    progressIndex: EpisodeProgressIndex,
    episodeViewsByKey: Map<String, Long>,
    layout: EpisodeGridLayout,
    focusBinding: EpisodeGridFocusBinding,
    playbackBinding: EpisodePlaybackBinding,
) {
    val activePage = page == layout.normalizedPage
    val activeItemCount = layout.pageEnd - layout.pageStart
    EpisodeGridRows(page, displayVideos, layout) { video, localIndex, modifier ->
        EpisodeGridCard(
            video = video,
            localIndex = localIndex,
            activePage = activePage,
            activeItemCount = activeItemCount,
            downloadedVariants = downloadedVariantsByEpisode[video.matchingEpisodeKey].orEmpty(),
            progressIndex = progressIndex,
            episodeViews = episodeViewsByKey[video.matchingEpisodeKey] ?: video.views,
            compact = layout.compactCards,
            focusBinding = focusBinding,
            playbackBinding = playbackBinding,
            modifier = modifier,
        )
    }
}

@Composable
private fun EpisodeGridCard(
    video: VideoVariant,
    localIndex: Int,
    activePage: Boolean,
    activeItemCount: Int,
    downloadedVariants: List<VideoVariant>,
    progressIndex: EpisodeProgressIndex,
    episodeViews: Long,
    compact: Boolean,
    focusBinding: EpisodeGridFocusBinding,
    playbackBinding: EpisodePlaybackBinding,
    modifier: Modifier = Modifier,
) {
    val canUseActivePageFocus = visualGridActivePageLocalIndex(
        activePage = activePage,
        localIndex = localIndex,
        activeTotal = activeItemCount,
    )
    val enabled = !playbackBinding.forcedOfflineMode || video.isOfflineAvailable
    val watchProgress = remember(progressIndex, video) { progressIndex.progressFor(video) }
    val focusModifier = Modifier.episodeCardFocusModifier(
        video = video,
        localIndex = localIndex,
        canUseActivePageFocus = canUseActivePageFocus,
        focusBinding = focusBinding,
    )
    EpisodeCard(
        video = video,
        episodeViews = episodeViews,
        watchProgress = watchProgress,
        downloadedVariants = downloadedVariants,
        enabled = enabled,
        onClick = { playbackBinding.play(video, watchProgress, enabled) },
        onMore = playbackBinding.onEpisodeActions?.takeIf { video.hasSiteEpisodeActions }?.let { show -> { show(video) } },
        compact = compact,
        fallbackVoice = playbackBinding.selectedVoice != video.matchingVoiceKey,
        selected = activePage && localIndex == focusBinding.highlight,
        modifier = modifier.then(focusModifier),
    )
}

internal fun indexDownloadedEpisodeVariants(
    videos: List<VideoVariant>,
    selectedVoice: String,
): Map<String, List<VideoVariant>> = videos
    .filter { it.isOfflineAvailable && it.matchingVoiceKey == selectedVoice }
    .groupBy(VideoVariant::matchingEpisodeKey)

@Composable
private fun Modifier.episodeCardFocusModifier(
    video: VideoVariant,
    localIndex: Int,
    canUseActivePageFocus: Boolean,
    focusBinding: EpisodeGridFocusBinding,
): Modifier {
    val requester = focusBinding.requesterAt(localIndex)
        ?.takeIf { canUseActivePageFocus }
        ?: return this
    var episodeCardFocused by remember(video.id, video.groupKey, video.episode) {
        mutableStateOf(false)
    }
    return focusRequester(requester)
        .navigationKeyPolicy { event ->
            episodeCardFocused &&
                event.type == KeyEventType.KeyDown &&
                focusBinding.onDirection(localIndex, event.key)
        }
        .onFocusChanged { focusState ->
            episodeCardFocused = focusState.isFocused
        }
}

private fun Modifier.episodePagerControlFocus(
    focusBinding: EpisodeGridFocusBinding,
    focusSlot: Int,
): Modifier {
    val requester = focusBinding.requesterAt(focusSlot) ?: return this
    return focusRequester(requester)
        .navigationKeyPolicy { event ->
            event.type == KeyEventType.KeyDown &&
                focusBinding.onPagerControlDirection(focusSlot, event.key)
        }
}
