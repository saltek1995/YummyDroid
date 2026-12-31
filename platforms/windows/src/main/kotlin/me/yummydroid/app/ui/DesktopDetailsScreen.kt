package me.yummydroid.app.ui

import me.yummydroid.app.LoadedAnimeDetails
import me.yummydroid.app.rememberSource
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import me.yummydroid.app.R
import me.yummydroid.app.data.PlaybackProgress
import me.yummydroid.app.data.PlaybackSelection
import me.yummydroid.app.DownloadPlan
import me.yummydroid.app.data.VideoVariant
import me.yummydroid.app.data.YummyAnimeApi
import me.yummydroid.app.ui.theme.YummySpacing

@Composable
internal fun DesktopDetailsScreen(
    details: LoadedAnimeDetails,
    episodeHistory: List<PlaybackProgress>,
    onPlay: (VideoVariant, Long) -> Unit,
    onReset: () -> Unit,
    headingFocus: FocusRequester,
    onRelated: (Long) -> Unit,
    onSite: (String) -> Unit,
    onComments: () -> Unit,
    onMaterialPage: (ClientAccountPage) -> Unit,
    downloads: DesktopDownloads,
    onDownload: (DownloadPlan, List<VideoVariant>) -> Unit,
    api: YummyAnimeApi,
    token: String?,
    onLibraryChanged: () -> Unit,
    onRatingChanged: (Int?, Double?) -> Unit,
    heroFilters: DetailsHeroFilters?,
    viewerId: Long?,
    preferences: DesktopPreferences,
    commentsOpen: Boolean,
    scroll: ScrollState,
    frame: DesktopFrame,
    accountEdits: DesktopAccountEdits?,
) = key(details.info.id, api, token, viewerId) {
    val info = details.info
    // Entry focus on Play would immediately scroll a restored parent back to the top.
    val relatedLinks = rememberTitleLinks(onRelated)
    val enterAtTop = remember(scroll) { scroll.value == 0 && relatedLinks.returning == null }
    val site = rememberDesktopTitleMarks(
        api, token, info, onLibraryChanged, onRatingChanged, accountEdits, details.offlineMode,
    )
    val sources = remember(details.videos) { DesktopEpisodeSources(info.id, details.videos) }
    val catalog = sources.catalog
    val history = remember(episodeHistory) { episodeHistory.maxByOrNull { it.updatedAtMs } }
    // A changed timestamp alone must never undo a manual source change.
    val savedChoice = remember(info.id, viewerId, LocalUiControlEffectsEnabled.current) {
        preferences.playbackSelections.read(viewerId, info.id)
    }
    var selected by remember(catalog, history?.videoId, history?.groupKey, savedChoice, details.offlineMode) {
        mutableStateOf(sources.initialGroup(history, savedChoice, details.offlineMode))
    }
    val playback = rememberClientTitlePlayback(info, catalog, selected, history, episodeHistory, offline = details.offlineMode)
    val policy = resolveDetailsHeroActionPolicy(
        playback.watchVideo, playback.resume, !details.offlineMode && sources.downloads.isNotEmpty(), playback.hasProgress,
        downloadVideo = sources.downloads.firstOrNull(),
    )
    val toolbar = LocalShelfOverlayInsets.current.calculateTopPadding()
    val toolbarPx = with(LocalDensity.current) { toolbar.roundToPx() }
    val reading = remember(scroll, toolbarPx) { DesktopReading(scroll, toolbarPx) }
    val scope = rememberCoroutineScope()
    val active by rememberUpdatedState(LocalUiControlEffectsEnabled.current)
    val targets = remember {
        listOf(
            DetailsHeroFocusIndex.PrimaryAction, DetailsHeroFocusIndex.EpisodesAction,
            DetailsHeroFocusIndex.MaterialsAction, DetailsHeroFocusIndex.ShareAction,
            DetailsHeroFocusIndex.SubscriptionsAction, DetailsHeroFocusIndex.ResetAction,
        ).associateWith { FocusRequester() }
    }
    var sharing by remember(info.id) { mutableStateOf(false) }
    fun restoreFocus(index: Int) {
        scope.launch {
            withFrameNanos { }
            if (active) targets[index]?.requestFocusSafely()
        }
    }
    var relatedExpanded by rememberSaveable { mutableStateOf(false) }
    val backdrop = rememberDetailsBackdrop(info, preferences.current.showBackdrop)
    val windowSize = currentWindowSizeDp()
    ShelfScrollViewport(topShadeAlpha = {
        (scroll.value.toFloat() / toolbarPx.coerceAtLeast(1)).coerceIn(0f, 1f)
    }) { insets ->
        Column(
            Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)
                .verticalScroll(scroll)
                .padding(bottom = insets.calculateBottomPadding()),
        ) {
            ClientTitle(
                details = info,
                interactive = active,
                offline = details.offlineMode,
                viewerId = viewerId,
                signedIn = site != null,
                videos = details.videos,
                order = preferences.current.detailsSectionOrder(viewerId, usePhoneLayout()),
                windowWidth = windowSize.width,
                relatedExpanded = relatedExpanded,
                onRelatedExpandedChange = { relatedExpanded = it },
                onOpenAnime = { id, _ -> relatedLinks.open(id) },
                relatedFocus = RelatedTitlesFocus { index, _ ->
                    Modifier.navigationEntryFocus(relatedLinks.returning == info.relatedAnime[index].id)
                },
                restoreFocus = { index -> if (active) targets[index]?.requestFocusSafely() },
                episodes = ClientTitleEpisodes(
                    catalog, selected, playback.resume, episodeHistory,
                    onPlay = onPlay,
                    onSelect = { group ->
                        selected = group
                        catalog.videos.firstOrNull { it.groupKey == group }?.let {
                            preferences.playbackSelections.rememberSource(viewerId, it)
                        }
                    },
                ),
                subscriptions = { dismiss ->
                    if (token != null) BindVoiceSubscriptions(api, token, info.id, dismiss)
                },
                materials = {
                    desktopTitleMaterials(
                        info, api, viewerId, token, site,
                        visible = !commentsOpen,
                        onSite = onSite,
                        onPage = onMaterialPage,
                        onComments = onComments,
                    )
                },
                header = { links ->
                    DesktopTitleWindow(reading, windowSize, backdrop, toolbar, frame) { geometry, caption ->
                        ClientTitleHeader(
                            details = info,
                            online = !details.offlineMode,
                            interactive = active,
                            geometry = geometry,
                            caption = caption,
                            filters = heroFilters,
                            episodeSummary = playback.episodeSummary,
                            episodeAvailabilitySummary = playback.availability,
                            headingModifier = { frame.titleDrag.focusRequester(headingFocus).pointerHoverIcon(PointerIcon.Hand) },
                            onCollapse = { scope.launch { if (active) scroll.scrollTo(0) } },
                            readingModifier = reading.modifier(),
                            rating = {
                                ClientTitleRating(
                                    animeId = info.id,
                                    interactive = active,
                                    viewerId = viewerId,
                                    score = if (site == null) info.rating else site.average,
                                    canRate = site != null,
                                    badge = { score, enabled, show ->
                                        DetailsRatingBadge(score, enabled, show, userRating = site?.rating)
                                    },
                                ) { dismiss -> if (site != null) DesktopRatingDialog(site, dismiss) }
                            },
                            posterModifier = { playbackBeside ->
                                Modifier.focusProperties {
                                    if (playbackBeside && policy.primaryVideo != null) {
                                        left = targets.getValue(DetailsHeroFocusIndex.PrimaryAction)
                                    }
                                }
                            },
                            posterViewer = { url, dismiss ->
                                DesktopTitleArtwork(listOf(url), 0, dismiss, posterTitle = info.title)
                            },
                            actions = { fullWidth ->
                                ClientTitleActions(
                                    animeId = info.id,
                                    interactive = active,
                                    viewerId = viewerId,
                                    fullWidth = fullWidth,
                                    policy = policy,
                                    signedIn = site != null,
                                    mark = site?.mark,
                                    status = { dismiss -> if (site != null) DesktopStatusDialog(site, dismiss) },
                                    onFavorite = {
                                        if (active && site != null) scope.launch { site.toggleFavorite() }
                                    },
                                    favoriteEnabled = site?.mark != null,
                                    onSubscriptions = links.subscriptions,
                                    onPlay = { video, position -> onPlay(video, position ?: 0L) },
                                    onEpisodes = links.episodes,
                                    download = { selectedVideo, dismiss ->
                                        val catalog = remember(sources, downloads.savedTitles) {
                                            downloads.downloadCatalog(info.id, sources.downloads)
                                        }
                                        DownloadPlanDialog(
                                            animeId = info.id,
                                            animeTitle = info.title,
                                            videos = catalog,
                                            selectedVideo = selectedVideo,
                                            selected = preferences.downloadQuality,
                                            downloaded = downloads.downloaded(info.id, withoutTicket = true),
                                            queued = downloads.queued(info.id, catalog),
                                            onResolveSampledQualities = downloads::resolveQualities,
                                            onConfirm = { plan ->
                                                dismiss()
                                                onDownload(plan, sources.downloads)
                                            },
                                            onDismiss = dismiss,
                                        )
                                    },
                                    onMaterials = links.materials,
                                    onShare = { sharing = true },
                                    onReset = {
                                        onReset()
                                        restoreFocus(policy.primaryFocusIndex)
                                    },
                                    onCancelReset = { restoreFocus(DetailsHeroFocusIndex.ResetAction) },
                                    target = { index, initial ->
                                        val target = targets[index]
                                        val focus = if (target == null) Modifier else Modifier.focusRequester(target)
                                        if (initial) focus.navigationEntryFocus(enterAtTop, info.id, headingFocus) else focus
                                    },
                                    busy = site?.busy == true,
                                ) {
                                    val notice = site?.notice
                                    if (site != null && notice != null && !site.busy) {
                                        if (site.mark == null) {
                                            DialogMenuRow(Icons.Default.Refresh, uiText(R.string.title_reload_lists), subtitle = notice) {
                                                scope.launch { site.load() }
                                            }
                                        } else Text(notice, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    }
                                }
                            },
                        )
                    }
                },
                notices = {
                    if (catalog.videos.isEmpty()) {
                        Text(uiText(R.string.ui_no_videos_for_this_anime_yet), Modifier.padding(YummySpacing.lg))
                    }
                },
                screenshots = { frames ->
                    ClientTitleScreenshots(
                        frames, interactive = active,
                        thumbnailWidthPx = with(LocalDensity.current) { TitleScreenshotWidth.roundToPx() },
                    ) { index, dismiss -> DesktopTitleArtwork(frames, index, dismiss) }
                },
                similar = { DesktopSimilarTitles(api, info, token, onRelated) },
                comments = {
                    DesktopInlineComments(api, info.id, info.commentsCount, token, viewerId, commentsOpen)
                },
            )
            Spacer(Modifier.height(YummySpacing.lg))
        }
    }
    if (active && sharing) DesktopTitleShare(info.id, info.title, onDismiss = {
        sharing = false
        restoreFocus(DetailsHeroFocusIndex.ShareAction)
    })
}

@Composable
private fun DesktopTitleWindow(
    reading: DesktopReading,
    windowSize: DpSize,
    backdrop: String?,
    toolbar: Dp,
    frame: DesktopFrame,
    content: @Composable (DetailsHeroLayoutGeometry, ClientTitleCaption) -> Unit,
) {
    BoxWithConstraints(Modifier.fillMaxWidth().onGloballyPositioned { reading.content = it }) {
        val geometry = resolveDetailsHeroLayoutGeometry(
            maxWidth, windowSize.height, fontScale = LocalDensity.current.fontScale, television = isTelevisionWindow(),
        )
        DetailsBackdrop(
            backdrop, geometry.copy(topPadding = toolbar),
            desktopBackdropScrim(DpSize(maxWidth, windowSize.height)),
        )
        // The artwork extends beneath the caption. The foreground fade takes
        // over as the heading scrolls off, without dimming the resting title.
        Box(Modifier.fillMaxWidth().height(toolbar + 24.dp).background(Brush.verticalGradient(
            listOf(MaterialTheme.colorScheme.background.copy(alpha = 0.62f), Color.Transparent),
        )))
        val density = LocalDensity.current
        val width = windowSize.width
        val margin = ((width - maxWidth) / 2).coerceAtLeast(0.dp)
        val pitch = with(density) { windowControlPitch(width).roundToPx().toDp() }
        val pad = shelfHorizontalPadding(width)
        val titleEnd = maxOf(geometry.horizontalPadding, pad + ToolbarTarget + 12.dp - margin + pitch * 2)
        val inline = maxWidth - geometry.horizontalPadding - titleEnd >= 144.dp * density.fontScale
        if (LocalUiControlEffectsEnabled.current) frame.dragArea(Modifier.fillMaxWidth().height(toolbar))
        val caption = ClientTitleCaption(
            top = if (inline) 8.dp else toolbar,
            end = if (inline) titleEnd - geometry.horizontalPadding else 0.dp,
            rowHeight = if (inline) ToolbarTarget else 0.dp,
        )
        // The narrow layout puts playback below the 2:3 poster. Budget for
        // the caption, gaps and the first row of actions before sizing it.
        val poster = if (maxWidth < 460.dp) {
            val available = windowSize.height - toolbar - 72.dp
            minOf(geometry.posterWidth, (available * (2f / 3f)).coerceAtLeast(64.dp))
        } else geometry.posterWidth
        content(geometry.copy(topPadding = 4.dp, posterWidth = poster), caption)
    }
}

internal class DesktopEpisodeSources(private val animeId: Long, videos: List<VideoVariant>) {
    val catalog = EpisodeCatalog(videos.filter { it.animeId == animeId })
    val downloads = catalog.videos.filter(::canDownloadDesktopVideo)

    fun initialGroup(
        history: PlaybackProgress?, selection: PlaybackSelection? = null, offline: Boolean = false,
    ): String? = catalog.initialGroup(history, selection, offline)

    fun resume(history: PlaybackProgress?, selected: String?): HeroResumeTarget? {
        if (history == null || history.animeId != animeId) return null
        return listOf(history).resolveLatestResumeTarget(catalog.videos, selected)
    }
}

internal fun TextStyle.withoutFontPadding(): TextStyle = this
