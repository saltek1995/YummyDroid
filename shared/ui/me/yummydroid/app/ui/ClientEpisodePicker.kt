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
import androidx.compose.ui.unit.dp
import me.yummydroid.app.R
import me.yummydroid.app.data.EpisodeLabels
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
    val viewer = LocalViewerId.current
    val episodeActions = LocalTitleHistoryActions.current?.takeIf { it.anime.id == allVideos.firstOrNull()?.animeId }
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
    val presentation = remember(catalog, selectedGroup) { catalog.presentation(selectedGroup) }
    val stateResetKey = presentation.selectedVoiceKey
    val displayVideos = presentation.displayVideos
    val watchedPolicy = LocalWatchedPolicy.current
    val animeId = allVideos.first().animeId
    val voices = if (onSelectGroup == null) emptyMap() else catalog.voices
    val chooseVoice = onSelectGroup?.takeIf { voices.isNotEmpty() }
    var voiceSources by remember(catalog, selectedGroup, viewer) { mutableStateOf<List<VideoVariant>>(emptyList()) }
    if (chooseVoice != null && voiceSources.isNotEmpty()) {
        PlaybackSourceChoiceDialog(voiceSources, onDismiss = { voiceSources = emptyList() }) { chosen ->
            voiceSources = emptyList()
            chooseVoice(chosen.groupKey)
        }
    }
    val canFilter = chooseVoice != null
    val window = currentWindowLayout()
    val keyboard = window.hardwareKeyboard && !window.television
    val keepFocus = LocalClientInput.current.mouse || showsKeyboardFocus()
    var filter by rememberSaveable(viewer, animeId) {
        mutableStateOf(EpisodeWatchFilter.All)
    }
    val options = remember(stateResetKey, displayVideos, playbackHistory, watchedPolicy) {
        EpisodeWatchOptions(displayVideos, playbackHistory, watchedPolicy)
    }
    // Filtering affects this grid only. Bulk edits and playback retain the full episode order.
    val visibleVideos = options[filter]
    // Voice changes, filtering and reflow can all move an episode to a different page.
    // An explicit choice takes precedence over the resume suggestion, even after recreation.
    var selectedKey by rememberSaveable(viewer, animeId) { mutableStateOf<String?>(null) }
    var pageKey by rememberSaveable(viewer, animeId) { mutableStateOf<String?>(null) }
    val resumeKey = initialEpisode?.takeIf { it.animeId == animeId }?.matchingEpisodeKey
    val highlighted = selectedKey ?: resumeKey
    val anchorKey = pageKey ?: highlighted
    val anchor = remember(stateResetKey, visibleVideos, anchorKey) { visibleVideos.episodeIndexForKey(anchorKey) ?: 0 }
    fun selectEpisode(key: String) {
        selectedKey = key
        pageKey = key
    }
    var pointerDown by remember { mutableStateOf(false) }
    val onPointerDown = remember { { down: Boolean -> pointerDown = down } }
    val jumpFocus = remember { FocusRequester() }
    val voiceFocus = remember { FocusRequester() }
    val filterFocus = remember { FocusRequester() }
    var restoreVoiceFocus by remember(viewer, animeId) { mutableStateOf(false) }
    EpisodeControlEffect(voiceFocus, enabled = restoreVoiceFocus && keepFocus) {
        withFrameNanos { }
        voiceFocus.requestFocusSafely()
        restoreVoiceFocus = false
    }
    var jumpOpen by remember(stateResetKey, filter, visibleVideos.size) { mutableStateOf(false) }
    var menuVideo by remember(viewer, animeId, stateResetKey, allVideos, episodeActions != null) {
        mutableStateOf<VideoVariant?>(null)
    }
    if (episodeActions != null) menuVideo?.let { video ->
        ClientEpisodeActions(episodeActions, video, presentation) {
            menuVideo = null
        }
    }
    val previousPageFocusRequester = remember { FocusRequester() }
    val nextPageFocusRequester = remember { FocusRequester() }

    BoxWithConstraints(
        modifier = modifier.fillMaxWidth().then(
            if (inDialog) Modifier else Modifier.padding(horizontal = EpisodeGridHorizontalPadding)
                .padding(bottom = YummySpacing.md),
        ),
    ) {
        val boundedHeight = constraints.hasBoundedHeight
        val layout = episodeLayoutAtAnchor(maxWidth, visibleVideos.size, anchor, episodeTextScale())
        val paging = remember(stateResetKey, filter, visibleVideos, layout.pageSize, resumeKey) {
            EpisodePagingState(layout, visibleVideos.size) { pageKey = visibleVideos.episodeKeyAt(it) }
        }
        val visibleItemCount = layout.pageEnd - layout.pageStart
        val localFocusRequesters = remember(layout.normalizedPage, visibleItemCount) {
            List(visibleItemCount) { FocusRequester() }
        }
        // pageKey is the only persisted position. A saved pixel offset or old page
        // number is invalid after the dialog is resized or a swipe is interrupted.
        val pagerState = remember(paging) {
            PagerState(currentPage = layout.normalizedPage, pageCount = { layout.pageCount })
        }

        fun focusRequesterAt(slot: Int) = episodeSlotRequester(
            slot, localFocusRequesters,
            previousPageFocusRequester, jumpFocus, nextPageFocusRequester,
        )

        if (inDialog) {
            // A keyboard can start with the voice selector. A remote goes straight to the episode.
            var entryPending by remember(animeId) { mutableStateOf(true) }
            val slot = (anchor - layout.pageStart).coerceAtLeast(0)
            val entry = if (keyboard && voices.size > 1 && highlighted == null) voiceFocus
                else localFocusRequesters.getOrNull(slot) ?: filterFocus
            EpisodeControlEffect(
                entry, pagerState,
                enabled = entryPending && keepFocus && paging.request == null && !pointerDown,
            ) {
                repeat(8) {
                    withFrameNanos { }
                    if (pagerState.isScrollInProgress || pagerState.settledPage != layout.normalizedPage) return@repeat
                    if (entry.requestFocusSafely()) {
                        entryPending = false
                        return@EpisodeControlEffect
                    }
                }
                entryPending = false
            }
        }
        val navigator = EpisodeGridNavigator(
            layout = layout,
            totalItemCount = visibleVideos.size,
            visibleItemCount = visibleItemCount,
            centerPagerEntry = keyboard,
            requestFocusAt = { focusSlot -> focusRequesterAt(focusSlot)?.requestFocusSafely() == true },
            onChangePage = paging::changePage,
        )
        if (visibleVideos.isNotEmpty()) EpisodeGridEffects(
            requestedPage = layout.normalizedPage,
            pageRequest = paging.request,
            layout = layout,
            pagerState = pagerState,
            pendingFocusSlot = paging.pendingSlot,
            visibleItemCount = visibleItemCount,
            navigator = navigator,
            onRequestedPageChange = paging::settle,
            onPageRequestHandled = { if (paging.request === it) paging.request = null },
            onPagerSettled = paging::settle,
            onPendingFocusHandled = { paging.pendingSlot = null },
            pointerDown = pointerDown,
        )
        val maxFilterWidth = maxWidth * 0.48f
        val compactControls = maxWidth < 380.dp * episodeTextScale()
        if (jumpOpen) EpisodeJumpDialog(
            videos = visibleVideos, layout = layout, onClose = {
                jumpOpen = false
                if (keepFocus) paging.pendingSlot = EpisodeJumpFocusSlot
            },
            onSelect = { index ->
                jumpOpen = false
                selectEpisode(visibleVideos.episodeKeyAt(index))
                paging.jumpTo(index)
            },
        )
        Column(
            modifier = Modifier.fillMaxWidth().navigationKeyPolicy { event ->
                if (event.key != Key.PageUp && event.key != Key.PageDown) return@navigationKeyPolicy false
                if (event.type == KeyEventType.KeyDown) {
                    paging.changePage(layout.normalizedPage + if (event.key == Key.PageDown) 1 else -1, 0)
                }
                true
            },
            verticalArrangement = Arrangement.spacedBy(YummySpacing.sm),
        ) {
            if (chooseVoice != null) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(YummySpacing.sm),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    EpisodeVoiceSelector(
                        voices, stateResetKey,
                        Modifier.weight(1f).focusRequester(voiceFocus).focusProperties {
                            if (canFilter) right = filterFocus
                            val slot = if (canFilter) 0 else anchor - layout.pageStart
                            down = focusRequesterAt(slot) ?: FocusRequester.Default
                        },
                        onSelectVoice = { voice ->
                            val options = catalog.sourceChoicesForVoice(voice, selectedGroup)
                            if (options.isEmpty()) chooseVoice(catalog.groupForVoice(voice, selectedGroup))
                            else voiceSources = options
                        },
                        compact = compactControls,
                        restoreFocus = { restoreVoiceFocus = keepFocus },
                    )
                    if (canFilter) EpisodeFilterButton(
                        options, filter, { filter = it },
                        Modifier.widthIn(max = maxFilterWidth).focusRequester(filterFocus).focusProperties {
                            if (voices.size > 1) left = voiceFocus
                            down = focusRequesterAt(if (visibleItemCount == 0) 0 else layout.activeColumns - 1)
                                ?: FocusRequester.Default
                        },
                    )
                }
                if (episodeActions != null && visibleVideos.any { it.hasSiteEpisodeActions }) EpisodeMenuHint()
            }
            if (visibleVideos.isEmpty()) {
                Text(uiText(
                    if (filter == EpisodeWatchFilter.Watched) R.string.episode_filter_no_watched
                    else R.string.episode_filter_no_unwatched,
                ))
                CenteredListAction(
                    text = uiText(R.string.episode_filter_show_all),
                    onClick = {
                        if (keepFocus) filterFocus.requestFocusSafely()
                        filter = EpisodeWatchFilter.All
                    },
                    modifier = Modifier.navigationKeyPolicy { event ->
                        event.type == KeyEventType.KeyDown && event.key == Key.DirectionUp && filterFocus.requestFocusSafely()
                    },
                )
                return@Column
            }
            EpisodeGridPager(
                allVideos = allVideos,
                displayVideos = visibleVideos,
                progressIndex = options.progress,
                episodeViewsByKey = presentation.episodeViewsByKey,
                pagerState = pagerState,
                anchor = anchor,
                boundedHeight = boundedHeight,
                labels = rememberEpisodeLabels(visibleVideos, forcedOfflineMode),
                layout = layout,
                focusBinding = EpisodeGridFocusBinding(
                    requesterAt = ::focusRequesterAt,
                    onDirection = { slot, key ->
                        val control = when {
                            chooseVoice == null -> null
                            voices.size == 1 -> filterFocus.takeIf { canFilter }
                            canFilter && layout.activeColumns > 1 && slot == layout.activeColumns - 1 -> filterFocus
                            else -> voiceFocus
                        }
                        navigator.routeEpisodeDirection(slot, key, control, layout.activeColumns)
                    },
                    onPagerControlDirection = navigator::handlePagerControlDirection,
                    onJump = { jumpOpen = true },
                    highlight = (layout.pageStart until layout.pageEnd).firstOrNull {
                        visibleVideos.episodeKeyAt(it) == highlighted
                    }?.minus(layout.pageStart),
                ),
                playbackBinding = EpisodePlaybackBinding(
                    selectedVoice = stateResetKey,
                    forcedOfflineMode = forcedOfflineMode,
                    onPlayVideo = { video ->
                        selectEpisode(video.matchingEpisodeKey)
                        onPlayVideo(video)
                    },
                    onPlayVideoWithResumeChoice = { video, position ->
                        selectEpisode(video.matchingEpisodeKey)
                        onPlayVideoWithResumeChoice(video, position)
                    },
                    onEpisodeActions = if (episodeActions == null) null else ({ menuVideo = it }),
                    resume = resume,
                ),
                onPageSelected = { page, focusSlot -> paging.changePage(page, focusSlot) },
                onPointerDown = onPointerDown,
            )
        }
    }
}

private fun episodeSlotRequester(
    slot: Int,
    items: List<FocusRequester>,
    previous: FocusRequester,
    jump: FocusRequester,
    next: FocusRequester,
): FocusRequester? {
    if (slot !in 0 until EpisodeGridFocusCapacity) return null
    return when (slot) {
        EpisodePreviousPageFocusSlot -> previous
        EpisodeJumpFocusSlot -> jump
        EpisodeNextPageFocusSlot -> next
        else -> items.getOrNull(slot)
    }
}

private fun EpisodeGridNavigator.routeEpisodeDirection(slot: Int, key: Key, voice: FocusRequester?, columns: Int): Boolean =
    if (voice != null && slot < columns && key == Key.DirectionUp) voice.requestFocusSafely()
    else handleDirection(slot, key)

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
    displayVideos: List<VideoVariant>,
    progressIndex: EpisodeProgressIndex,
    episodeViewsByKey: Map<String, Long>,
    pagerState: PagerState,
    anchor: Int,
    boundedHeight: Boolean,
    labels: EpisodeLabels?,
    layout: EpisodeGridLayout,
    focusBinding: EpisodeGridFocusBinding,
    playbackBinding: EpisodePlaybackBinding,
    onPageSelected: (page: Int, focusSlot: Int?) -> Unit,
    onPointerDown: (Boolean) -> Unit = {},
) {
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
                state = pagerState,
                beyondViewportPageCount = 0,
                pageSpacing = EpisodeGridGap,
                verticalAlignment = Alignment.Top,
                modifier = Modifier
                    .fillMaxWidth()
                    .episodePagerPointerInput(onPointerDown),
            ) { page ->
                CompositionLocalProvider(LocalEpisodeLabels provides labels) {
                    EpisodeGridPage(
                        page = page,
                        downloadedVariantsByEpisode = downloadedVariantsByEpisode,
                        displayVideos = displayVideos,
                        progressIndex = progressIndex,
                        episodeViewsByKey = episodeViewsByKey,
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
                onPageSelected = onPageSelected,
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
