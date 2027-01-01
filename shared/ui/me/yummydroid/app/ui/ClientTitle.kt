package me.yummydroid.app.ui

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.unit.Dp
import me.yummydroid.app.data.AnimeDetails
import me.yummydroid.app.data.VideoVariant

internal class ClientTitleLinks(
    val episodes: (() -> Unit)?,
    val subscriptions: (() -> Unit)?,
    val materials: (() -> Unit)?,
)

/** The scroll host supplies focus targets and native dialogs. Keep the hero, notices and
 * the ordered sections in its column so the host can restore the original scroll position. */
@Composable
internal fun ClientTitle(
    details: AnimeDetails,
    viewerId: Long?,
    signedIn: Boolean,
    videos: List<VideoVariant>,
    order: List<DetailsFocusBlock>,
    windowWidth: Dp,
    relatedExpanded: Boolean,
    onRelatedExpandedChange: (Boolean) -> Unit,
    onOpenAnime: (Long, Any?) -> Unit,
    restoreFocus: (Int) -> Unit,
    header: @Composable (ClientTitleLinks) -> Unit,
    episodes: ClientTitleEpisodes,
    subscriptions: @Composable (dismiss: () -> Unit) -> Unit,
    materials: @Composable () -> TitleMaterialBindings?,
    screenshots: @Composable (List<String>) -> Unit,
    similar: @Composable () -> Unit,
    comments: @Composable () -> Unit,
    relatedFocus: RelatedTitlesFocus,
    notices: @Composable () -> Unit = {},
    interactive: Boolean = true,
    offline: Boolean = false,
    networkUnavailable: Boolean = false,
    extrasLoading: Boolean = false,
    combinedFailure: (@Composable () -> Unit)? = null,
) {
    val canSubscribe = remember(details.id, details.status, videos, signedIn, offline, networkUnavailable) {
        !offline && !networkUnavailable && details.canManageVoiceSubscriptions(videos, signedIn)
    }
    val restore = remember(details.id, viewerId, interactive) { mutableStateOf<Int?>(null) }
    val openEpisodes = clientEpisodeLink(details.id, viewerId, episodes, interactive, offline, restore, restoreFocus)
    val openSubscriptions = clientSubscriptionLink(details.id, viewerId, interactive, canSubscribe, subscriptions) {
        restore.value = DetailsHeroFocusIndex.SubscriptionsAction
    }
    val openMaterials = if (offline) null else materials()?.clientTitleMaterials(
        animeId = details.id,
        viewerId = viewerId.takeIf { signedIn },
        interactive = interactive,
        onOpenAnime = { id -> onOpenAnime(id, null) },
        onDismiss = { restore.value = DetailsHeroFocusIndex.MaterialsAction },
    )
    CompositionLocalProvider(LocalScreenshotFallbacks provides details.screenshotFallbacks) {
        header(
            ClientTitleLinks(
                episodes = openEpisodes,
                subscriptions = openSubscriptions,
                materials = openMaterials,
            ),
        )
    }
    notices()
    TitleSections(
        details = details,
        order = order,
        windowWidth = windowWidth,
        relatedExpanded = relatedExpanded,
        onRelatedExpandedChange = onRelatedExpandedChange,
        onOpenAnime = onOpenAnime,
        screenshots = screenshots,
        similar = similar,
        comments = comments,
        showOnline = !offline && !extrasLoading,
        combinedFailure = combinedFailure,
        relatedFocus = relatedFocus,
    )
}

@Composable
private fun clientEpisodeLink(
    animeId: Long,
    viewerId: Long?,
    episodes: ClientTitleEpisodes,
    interactive: Boolean,
    offline: Boolean,
    restore: MutableState<Int?>,
    restoreFocus: (Int) -> Unit,
): (() -> Unit)? {
    val episodesAvailable = when (episodes.catalog?.episodeCount) {
        1 -> false
        0 -> !offline
        else -> true
    }
    val episodeState = key(animeId, viewerId) { rememberSaveableStateHolder() }
    val open = remember(animeId, viewerId, interactive, offline) { mutableStateOf(false) }
    RestoreTitleFocus(episodes, episodesAvailable, open, restore, restoreFocus)
    var episodesOpen by open
    if (interactive && episodesAvailable && episodesOpen) {
        episodeState.SaveableStateProvider("episodes") {
            ClientTitleEpisodeDialog(
                episodes,
                offline = offline,
                onDismiss = {
                    episodesOpen = false
                    restore.value = DetailsHeroFocusIndex.EpisodesAction
                },
                beforePlay = { episodesOpen = false },
            )
        }
    }
    return if (episodesAvailable) ({ episodesOpen = true }) else null
}

@Composable
private fun RestoreTitleFocus(
    episodes: ClientTitleEpisodes,
    episodesAvailable: Boolean,
    open: MutableState<Boolean>,
    requested: MutableState<Int?>,
    restoreFocus: (Int) -> Unit,
) {
    var episodesOpen by open
    var restore by requested
    LaunchedEffect(restore, episodesAvailable) {
        val target = if (!episodesAvailable && (episodesOpen || restore == DetailsHeroFocusIndex.EpisodesAction)) {
            episodesOpen = false
            if (episodes.catalog?.episodeCount == 1) DetailsHeroFocusIndex.PrimaryAction else DetailsHeroFocusIndex.ShareAction
        } else restore ?: return@LaunchedEffect
        withFrameNanos { }
        restoreFocus(target)
        restore = null
    }
}

@Composable
private fun clientSubscriptionLink(
    animeId: Long,
    viewerId: Long?,
    interactive: Boolean,
    canSubscribe: Boolean,
    subscriptions: @Composable (dismiss: () -> Unit) -> Unit,
    onDismiss: () -> Unit,
): (() -> Unit)? {
    var subscriptionsOpen by remember(animeId, viewerId, interactive, canSubscribe) { mutableStateOf(false) }
    if (interactive && canSubscribe && subscriptionsOpen) {
        subscriptions {
            subscriptionsOpen = false
            onDismiss()
        }
    }
    return if (canSubscribe) ({ subscriptionsOpen = true }) else null
}

@Composable
internal fun ClientTitleScreenshots(
    frames: List<String>,
    interactive: Boolean = true,
    thumbnailWidthPx: Int? = null,
    register: @Composable (LazyListState) -> Unit = {},
    input: (Int) -> ScreenshotInput = { ScreenshotInput() },
    viewer: @Composable (index: Int, dismiss: () -> Unit) -> Unit,
) {
    if (frames.isEmpty()) return
    val row = rememberLazyListState()
    var selected by remember(frames, interactive) { mutableStateOf<Int?>(null) }
    register(row)
    TitleScreenshotRow(frames, row, { selected = it }, thumbnailWidthPx, input)
    if (interactive) selected?.let { index -> viewer(index) { selected = null } }
}
