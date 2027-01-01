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
import kotlinx.coroutines.CoroutineScope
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
    val hero = rememberDesktopTitleHero(details, episodeHistory, site, viewerId, preferences, onPlay)
    val scope = rememberCoroutineScope()
    val active = rememberUpdatedState(LocalUiControlEffectsEnabled.current)
    val controls = remember { DesktopTitleControls(scope, active) }
    var sharing by remember(info.id) { mutableStateOf(false) }
    val relatedExpanded = rememberSaveable { mutableStateOf(false) }
    val backdrop = rememberDetailsBackdrop(info, preferences.current.showBackdrop)
    DesktopTitleViewport(scroll) { reading, windowSize, toolbar ->
        DesktopTitleSections(
            hero, controls, preferences, windowSize.width, api, token, relatedLinks, relatedExpanded,
            commentsOpen, onRelated, onSite, onComments, onMaterialPage,
        ) { links ->
            DesktopTitleWindow(reading, windowSize, backdrop, toolbar, frame) { geometry, caption ->
                DesktopTitleHeader(
                    hero, controls, frame, headingFocus, geometry, caption, heroFilters, reading, scroll,
                ) { fullWidth ->
                    DesktopTitleActions(
                        hero, controls, links, fullWidth, headingFocus, enterAtTop,
                        onShare = { sharing = true }, onReset = onReset,
                    ) { video, dismiss ->
                        DesktopTitleDownload(hero, downloads, preferences, video, dismiss, onDownload)
                    }
                }
            }
        }
    }
    if (controls.active && sharing) DesktopTitleShare(info.id, info.title, onDismiss = {
        sharing = false
        controls.restoreFocus(DetailsHeroFocusIndex.ShareAction)
    })
}

@Composable
private fun DesktopTitleSections(
    hero: DesktopTitleHero, controls: DesktopTitleControls, preferences: DesktopPreferences, windowWidth: Dp,
    api: YummyAnimeApi, token: String?, relatedLinks: TitleLinks, relatedExpanded: MutableState<Boolean>,
    commentsOpen: Boolean, onRelated: (Long) -> Unit, onSite: (String) -> Unit, onComments: () -> Unit,
    onMaterialPage: (ClientAccountPage) -> Unit, header: @Composable (ClientTitleLinks) -> Unit,
) {
    val info = hero.details.info
    ClientTitle(
        details = info,
        interactive = controls.active,
        offline = hero.details.offlineMode,
        viewerId = hero.viewerId,
        signedIn = hero.site != null,
        videos = hero.details.videos,
        order = preferences.current.detailsSectionOrder(hero.viewerId, usePhoneLayout()),
        windowWidth = windowWidth,
        relatedExpanded = relatedExpanded.value,
        onRelatedExpandedChange = { relatedExpanded.value = it },
        onOpenAnime = { id, _ -> relatedLinks.open(id) },
        relatedFocus = RelatedTitlesFocus { index, _ ->
            Modifier.navigationEntryFocus(relatedLinks.returning == info.relatedAnime[index].id)
        },
        restoreFocus = controls::requestFocus,
        episodes = hero.episodes,
        subscriptions = { dismiss ->
            if (token != null) BindVoiceSubscriptions(api, token, info.id, dismiss)
        },
        materials = {
            desktopTitleMaterials(
                info, api, hero.viewerId, token, hero.site,
                visible = !commentsOpen,
                onSite = onSite,
                onPage = onMaterialPage,
                onComments = onComments,
            )
        },
        header = header,
        notices = {
            if (hero.sources.catalog.videos.isEmpty()) {
                Text(uiText(R.string.ui_no_videos_for_this_anime_yet), Modifier.padding(YummySpacing.lg))
            }
        },
        screenshots = { frames ->
            ClientTitleScreenshots(
                frames, interactive = controls.active,
                thumbnailWidthPx = with(LocalDensity.current) { TitleScreenshotWidth.roundToPx() },
            ) { index, dismiss -> DesktopTitleArtwork(frames, index, dismiss) }
        },
        similar = { DesktopSimilarTitles(api, info, token, onRelated) },
        comments = {
            DesktopInlineComments(api, info.id, info.commentsCount, token, hero.viewerId, commentsOpen)
        },
    )
}

@Composable
private fun DesktopTitleViewport(
    scroll: ScrollState,
    content: @Composable (DesktopReading, DpSize, Dp) -> Unit,
) {
    val toolbar = LocalShelfOverlayInsets.current.calculateTopPadding()
    val toolbarPx = with(LocalDensity.current) { toolbar.roundToPx() }
    val reading = remember(scroll, toolbarPx) { DesktopReading(scroll, toolbarPx) }
    val windowSize = currentWindowSizeDp()
    ShelfScrollViewport(topShadeAlpha = {
        (scroll.value.toFloat() / toolbarPx.coerceAtLeast(1)).coerceIn(0f, 1f)
    }) { insets ->
        Column(
            Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)
                .verticalScroll(scroll)
                .padding(bottom = insets.calculateBottomPadding()),
        ) {
            content(reading, windowSize, toolbar)
            Spacer(Modifier.height(YummySpacing.lg))
        }
    }
}

private class DesktopTitleHero(
    val details: LoadedAnimeDetails,
    val viewerId: Long?,
    val site: DesktopTitleMarks?,
    val sources: DesktopEpisodeSources,
    val playback: ClientTitlePlayback,
    val episodes: ClientTitleEpisodes,
) {
    val policy = resolveDetailsHeroActionPolicy(
        playback.watchVideo, playback.resume, !details.offlineMode && sources.downloads.isNotEmpty(), playback.hasProgress,
        downloadVideo = sources.downloads.firstOrNull(),
    )
}

@Composable
private fun rememberDesktopTitleHero(
    details: LoadedAnimeDetails,
    episodeHistory: List<PlaybackProgress>,
    site: DesktopTitleMarks?,
    viewerId: Long?,
    preferences: DesktopPreferences,
    onPlay: (VideoVariant, Long) -> Unit,
): DesktopTitleHero {
    val info = details.info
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
    val episodes = ClientTitleEpisodes(
        catalog, selected, playback.resume, episodeHistory,
        onPlay = onPlay,
        onSelect = { group ->
            selected = group
            catalog.videos.firstOrNull { it.groupKey == group }?.let {
                preferences.playbackSelections.rememberSource(viewerId, it)
            }
        },
    )
    return DesktopTitleHero(details, viewerId, site, sources, playback, episodes)
}

private class DesktopTitleControls(val scope: CoroutineScope, enabled: State<Boolean>) {
    val active by enabled
    val targets = listOf(
        DetailsHeroFocusIndex.PrimaryAction, DetailsHeroFocusIndex.EpisodesAction,
        DetailsHeroFocusIndex.MaterialsAction, DetailsHeroFocusIndex.ShareAction,
        DetailsHeroFocusIndex.SubscriptionsAction, DetailsHeroFocusIndex.ResetAction,
    ).associateWith { FocusRequester() }

    fun requestFocus(index: Int) {
        if (active) targets[index]?.requestFocusSafely()
    }

    fun restoreFocus(index: Int) {
        scope.launch {
            withFrameNanos { }
            requestFocus(index)
        }
    }
}

@Composable
private fun DesktopTitleHeader(
    hero: DesktopTitleHero,
    controls: DesktopTitleControls,
    frame: DesktopFrame,
    headingFocus: FocusRequester,
    geometry: DetailsHeroLayoutGeometry,
    caption: ClientTitleCaption,
    filters: DetailsHeroFilters?,
    reading: DesktopReading,
    scroll: ScrollState,
    actions: @Composable (Boolean) -> Unit,
) {
    val info = hero.details.info
    val site = hero.site
    ClientTitleHeader(
        details = info,
        online = !hero.details.offlineMode,
        interactive = controls.active,
        geometry = geometry,
        caption = caption,
        filters = filters,
        episodeSummary = hero.playback.episodeSummary,
        episodeAvailabilitySummary = hero.playback.availability,
        headingModifier = { frame.titleDrag.focusRequester(headingFocus).pointerHoverIcon(PointerIcon.Hand) },
        onCollapse = { controls.scope.launch { if (controls.active) scroll.scrollTo(0) } },
        readingModifier = reading.modifier(),
        rating = {
            ClientTitleRating(
                animeId = info.id,
                interactive = controls.active,
                viewerId = hero.viewerId,
                score = if (site == null) info.rating else site.average,
                canRate = site != null,
                badge = { score, enabled, show ->
                    DetailsRatingBadge(score, enabled, show, userRating = site?.rating)
                },
            ) { dismiss -> if (site != null) DesktopRatingDialog(site, dismiss) }
        },
        posterModifier = { playbackBeside ->
            Modifier.focusProperties {
                if (playbackBeside && hero.policy.primaryVideo != null) {
                    left = controls.targets.getValue(DetailsHeroFocusIndex.PrimaryAction)
                }
            }
        },
        posterViewer = { url, dismiss ->
            DesktopTitleArtwork(listOf(url), 0, dismiss, posterTitle = info.title)
        },
        actions = actions,
    )
}

@Composable
private fun DesktopTitleActions(
    hero: DesktopTitleHero,
    controls: DesktopTitleControls,
    links: ClientTitleLinks,
    fullWidth: Boolean,
    headingFocus: FocusRequester,
    enterAtTop: Boolean,
    onShare: () -> Unit,
    onReset: () -> Unit,
    download: @Composable (VideoVariant, () -> Unit) -> Unit,
) {
    val info = hero.details.info
    val site = hero.site
    ClientTitleActions(
        animeId = info.id,
        interactive = controls.active,
        viewerId = hero.viewerId,
        fullWidth = fullWidth,
        policy = hero.policy,
        signedIn = site != null,
        mark = site?.mark,
        status = { dismiss -> if (site != null) DesktopStatusDialog(site, dismiss) },
        onFavorite = {
            if (controls.active && site != null) controls.scope.launch { site.toggleFavorite() }
        },
        favoriteEnabled = site?.mark != null,
        onSubscriptions = links.subscriptions,
        onPlay = { video, position -> hero.episodes.onPlay(video, position ?: 0L) },
        onEpisodes = links.episodes,
        download = download,
        onMaterials = links.materials,
        onShare = onShare,
        onReset = {
            onReset()
            controls.restoreFocus(hero.policy.primaryFocusIndex)
        },
        onCancelReset = { controls.restoreFocus(DetailsHeroFocusIndex.ResetAction) },
        target = { index, initial ->
            val target = controls.targets[index]
            val focus = if (target == null) Modifier else Modifier.focusRequester(target)
            if (initial) focus.navigationEntryFocus(enterAtTop, info.id, headingFocus) else focus
        },
        busy = site?.busy == true,
    ) {
        if (site != null) DesktopTitleNotice(site, controls.scope)
    }
}

@Composable
private fun DesktopTitleNotice(site: DesktopTitleMarks, scope: CoroutineScope) {
    val notice = site.notice ?: return
    if (site.busy) return
    if (site.mark == null) {
        DialogMenuRow(Icons.Default.Refresh, uiText(R.string.title_reload_lists), subtitle = notice) {
            scope.launch { site.load() }
        }
    } else {
        Text(notice, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun DesktopTitleDownload(
    hero: DesktopTitleHero,
    downloads: DesktopDownloads,
    preferences: DesktopPreferences,
    selectedVideo: VideoVariant,
    dismiss: () -> Unit,
    onDownload: (DownloadPlan, List<VideoVariant>) -> Unit,
) {
    val info = hero.details.info
    val sources = hero.sources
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
