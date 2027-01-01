package me.yummydroid.app

import android.view.KeyEvent
import me.yummydroid.app.data.AppSettings
import me.yummydroid.app.data.NotificationLink
import me.yummydroid.app.data.SiteNotification
import me.yummydroid.app.data.notificationLink

// AppNavigationReducer
internal sealed interface NavigationEffect {
    data class EnsureBrowseSection(val section: BrowseSection) : NavigationEffect


    data class LoadAnimeDetails(val animeId: Long) : NavigationEffect

    data class OpenAnime(val animeId: Long) : NavigationEffect

    data class PlayVideo(val route: AppRoute.Player) : NavigationEffect
}

internal data class NavigationTransition(
    val state: YummyDroidUiState,
    val cancelSearchRequests: Boolean = false,
    val effects: List<NavigationEffect> = emptyList(),
)

internal fun backNavigationTransition(
    state: YummyDroidUiState,
    catalogCacheForEntry: (BrowseCriteria) -> CatalogRouteCache?,
    detailsCacheForAnime: (Long) -> DetailsRouteCache?,
): NavigationTransition = state.navigator(catalogCacheForEntry, detailsCacheForAnime)
    .back(state.screenPath(), state.historySearchQuery)

internal fun restoreNavigationEntryTransition(
    state: YummyDroidUiState,
    entry: NavigationEntry,
    remainingBackStack: List<NavigationEntry>,
    cachedCatalogForEntry: CatalogRouteCache?,
    cachedDetailsForEntry: DetailsRouteCache?,
    preserveHomeSection: Boolean = false,
): NavigationTransition = state.navigator({ cachedCatalogForEntry }, { cachedDetailsForEntry })
    .restore(entry, remainingBackStack, preserveHomeSection)

internal val YummyDroidUiState.homeBackAction: HomeBackAction
    get() = homeBackAction(homeSection, searchQuery, historySearchQuery, forcedOfflineMode)

private fun YummyDroidUiState.navigator(
    catalog: (BrowseCriteria) -> CatalogRouteCache?,
    details: (Long) -> DetailsRouteCache?,
) = ClientScreenNavigator(
    host = AndroidScreenHost(this, details),
    browse = catalogView(),
    cachedCatalog = catalog,
    snapshotContext = { entry ->
        (entry.route as? AppRoute.Details)?.takeUnless { it.animeId == entry.savedTitleId }?.let { details(it.animeId)?.context }
    },
    offlineTitleRemoved = { id -> offlineEntries.readyDataOrNull()?.none { it.anime.id == id } == true },
)

private class AndroidScreenHost(
    private val state: YummyDroidUiState,
    private val cachedDetails: (Long) -> DetailsRouteCache?,
) : ClientScreenHost<NavigationTransition> {
    override fun stay(route: AppRoute) = NavigationTransition(if (state.route == route) state else state.copy(route = route))

    override fun openTitle(animeId: Long) =
        NavigationTransition(state, effects = listOf(NavigationEffect.OpenAnime(animeId)))

    override fun clearSearch(section: BrowseSection) = if (section == BrowseSection.History) {
        NavigationTransition(state.copy(historySearchQuery = ""))
    } else {
        NavigationTransition(
            state.withClearedSearch(), cancelSearchRequests = true,
            effects = listOf(NavigationEffect.EnsureBrowseSection(BrowseSection.Catalog)),
        )
    }

    override fun selectCatalog() = NavigationTransition(
        state.copy(homeSection = BrowseSection.Catalog),
        effects = listOf(NavigationEffect.EnsureBrowseSection(BrowseSection.Catalog)),
    )

    override fun returnHome(section: BrowseSection) =
        NavigationTransition(state.copy(route = AppRoute.Home, homeSection = section, savedTitleId = null))

    override fun restoreHome(target: ScreenRestore, plan: HomeRouteRestorePlan): NavigationTransition {
        val entry = target.entry
        return NavigationTransition(
            state.withRestoredHomeRoute(entry, target.parents, plan),
            cancelSearchRequests = true,
            effects = listOfNotNull(plan.sectionToLoad?.let(NavigationEffect::EnsureBrowseSection)),
        )
    }

    override fun restoreTitle(
        target: ScreenRestore, route: AppRoute.Details, reuseSnapshot: Boolean,
    ): NavigationTransition {
        // Even a reusable detail needs a fresh local playback snapshot before display.
        val effect = if (reuseSnapshot) NavigationEffect.OpenAnime(route.animeId)
            else NavigationEffect.LoadAnimeDetails(route.animeId)
        return NavigationTransition(
            state.withLoadingDetailsRoute(route, target.entry, target.parents),
            effects = listOf(effect),
        )
    }

    override fun restorePlayer(target: ScreenRestore, route: AppRoute.Player): NavigationTransition {
        val title = state.playerTitle(route, target.entry, cachedDetails)
        return NavigationTransition(
            title.copy(
                route = route, navigationBackStack = target.parents, homeSection = target.entry.homeSection,
                filters = target.entry.filters, searchQuery = target.entry.searchQuery,
                selectedVideoGroup = target.entry.selectedVideoGroup,
                playbackHistoryLoading = false, commentSubmission = null,
            ),
            effects = listOf(NavigationEffect.PlayVideo(route)),
        )
    }
}

// Back restores the episode list along with the video. A covered title may belong to another series.
private fun YummyDroidUiState.playerTitle(
    player: AppRoute.Player,
    visit: NavigationEntry,
    lookup: (Long) -> DetailsRouteCache?,
): YummyDroidUiState {
    val id = player.video.animeId
    val local = forcedOfflineMode || visit.savedTitleId == id
    if (!local) {
        if (savedTitleId == null && detailsContentContext == contentContext() && details.readyDataOrNull()?.id == id) return this
        val cached = lookup(id)
        if (cached?.details?.data?.id == id && cached.context == contentContext()) {
            return withDetailsRouteCache(AppRoute.Details(id), navigationBackStack, cached)
        }
    }
    return playerWithoutCachedTitle(player, local)
}

private fun YummyDroidUiState.playerWithoutCachedTitle(
    player: AppRoute.Player,
    localVisit: Boolean,
): YummyDroidUiState {
    val id = player.video.animeId
    val local = localVisit || player.video.isOfflineAvailable
    val clean = copy(
        route = AppRoute.Details(id), savedTitleId = id.takeIf { localVisit && !forcedOfflineMode },
        details = LoadState.Loading, detailsContentContext = null,
        videos = LoadState.Ready(listOf(player.video)), detailsExtras = LoadState.Loading,
        animeMark = LoadState.Ready(null), playbackProgress = null, playbackHistory = emptyList(),
    )
    if (!local) return clean
    val entry = offlineEntries.readyDataOrNull()?.firstOrNull { it.anime.id == id } ?: return clean
    return clean.withLoadedAnimeDetails(id, entry.savedTitle.prepareSavedTitle(entry.details))
}

private fun YummyDroidUiState.withClearedSearch(
    homeSection: BrowseSection = this.homeSection,
): YummyDroidUiState {
    return copy(
        homeSection = homeSection,
        searchQuery = "",
        searchResults = LoadState.Ready(emptyList()),
        searchPaging = PagingUiState(canLoadMore = false),
    )
}

private fun YummyDroidUiState.withLoadingDetailsRoute(
    route: AppRoute.Details,
    entry: NavigationEntry,
    remainingBackStack: List<NavigationEntry>,
): YummyDroidUiState {
    val retainedProgress = playbackProgress?.takeIf { progress -> progress.animeId == route.animeId }
    val retainedHistory = playbackHistory.takeIf { history ->
        history.any { progress -> progress.animeId == route.animeId }
    }.orEmpty()
    return copy(
        route = route,
        titleVisit = entry.titleVisit,
        savedTitleId = entry.savedTitleId?.takeIf { it == route.animeId },
        navigationBackStack = remainingBackStack,
        homeSection = entry.homeSection,
        filters = entry.filters,
        searchQuery = entry.searchQuery,
        selectedVideoGroup = entry.selectedVideoGroup,
        details = LoadState.Loading,
        videos = LoadState.Loading,
        detailsExtras = LoadState.Loading,
        animeMark = LoadState.Loading,
        playbackProgress = retainedProgress,
        playbackHistory = retainedHistory,
        playbackHistoryLoading = shouldAwaitPlaybackHistoryForDetails(
            animeId = route.animeId,
            playbackProgress = retainedProgress,
            playbackHistory = retainedHistory,
        ),
    )
}

// AppNavigationState
internal fun YummyDroidUiState.navigationEntry(): NavigationEntry {
    return NavigationEntry(
        route = route,
        homeSection = homeSection,
        filters = filters,
        searchQuery = searchQuery,
        selectedVideoGroup = selectedVideoGroup,
        titleVisit = if (route is AppRoute.Details) titleVisit else 0,
        savedTitleId = savedTitleId?.takeIf(route::showsTitle),
    )
}

internal fun YummyDroidUiState.screenPath() = ClientScreenPath(navigationEntry(), navigationBackStack)

private fun YummyDroidUiState.withHomePath(path: ClientScreenPath) = copy(
    route = path.current.route, navigationBackStack = path.parents, homeSection = path.current.homeSection,
)

internal fun YummyDroidUiState.withBrowseSection(section: BrowseSection): YummyDroidUiState =
    withHomePath(screenPath().select(section, reset = false))

internal fun YummyDroidUiState.selectBrowseDestination(section: BrowseSection): YummyDroidUiState =
    withHomePath(screenPath().select(section, reset = true))

internal fun YummyDroidUiState.withCatalogFilters(
    transition: TitleCatalogTransition,
    settings: AppSettings,
): YummyDroidUiState {
    val path = screenPath().enterCatalog(transition)
    val destination = path.current
    return copy(
        route = destination.route,
        navigationBackStack = path.parents,
        homeSection = destination.homeSection,
        filters = destination.filters,
        settings = settings,
        homeFocusResetNonce = homeFocusResetNonce + 1L,
        searchQuery = destination.searchQuery,
        searchResults = LoadState.Ready(emptyList()),
        searchPaging = PagingUiState(canLoadMore = false),
    )
}

// InputAction
enum class InputAction {
    Up,
    Down,
    Left,
    Right,
    Confirm,
    Play,
    Pause,
    PlayPause,
    PreviousEpisode,
    NextEpisode,
    Back,
}

internal val InputAction.directionalKeyCode: Int?
    get() = when (this) {
        InputAction.Up -> KeyEvent.KEYCODE_DPAD_UP
        InputAction.Down -> KeyEvent.KEYCODE_DPAD_DOWN
        InputAction.Left -> KeyEvent.KEYCODE_DPAD_LEFT
        InputAction.Right -> KeyEvent.KEYCODE_DPAD_RIGHT
        else -> null
    }

internal val InputAction.allowsInputRepeat: Boolean
    get() = directionalKeyCode != null

data class InputActionEvent(
    val action: InputAction,
    val repeatCount: Int = 0,
    val followsPointerInput: Boolean = false,
) {
    val isRepeated: Boolean
        get() = repeatCount > 0
}

// InputActionMapping
internal fun inputActionForKeyCode(keyCode: Int): InputAction? {
    return when (keyCode) {
        KeyEvent.KEYCODE_DPAD_UP,
        KeyEvent.KEYCODE_SYSTEM_NAVIGATION_UP -> InputAction.Up
        KeyEvent.KEYCODE_DPAD_DOWN,
        KeyEvent.KEYCODE_SYSTEM_NAVIGATION_DOWN -> InputAction.Down
        KeyEvent.KEYCODE_DPAD_LEFT,
        KeyEvent.KEYCODE_SYSTEM_NAVIGATION_LEFT,
        KeyEvent.KEYCODE_NAVIGATE_PREVIOUS -> InputAction.Left
        KeyEvent.KEYCODE_DPAD_RIGHT,
        KeyEvent.KEYCODE_SYSTEM_NAVIGATION_RIGHT,
        KeyEvent.KEYCODE_NAVIGATE_NEXT -> InputAction.Right
        KeyEvent.KEYCODE_MEDIA_PREVIOUS,
        KeyEvent.KEYCODE_MEDIA_SKIP_BACKWARD,
        KeyEvent.KEYCODE_CHANNEL_DOWN,
        KeyEvent.KEYCODE_BUTTON_L1 -> InputAction.PreviousEpisode
        KeyEvent.KEYCODE_MEDIA_NEXT,
        KeyEvent.KEYCODE_MEDIA_SKIP_FORWARD,
        KeyEvent.KEYCODE_CHANNEL_UP,
        KeyEvent.KEYCODE_BUTTON_R1 -> InputAction.NextEpisode
        KeyEvent.KEYCODE_MEDIA_PLAY -> InputAction.Play
        KeyEvent.KEYCODE_MEDIA_PAUSE -> InputAction.Pause
        KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE,
        KeyEvent.KEYCODE_HEADSETHOOK -> InputAction.PlayPause
        KeyEvent.KEYCODE_DPAD_CENTER,
        KeyEvent.KEYCODE_ENTER,
        KeyEvent.KEYCODE_NUMPAD_ENTER,
        KeyEvent.KEYCODE_SPACE,
        KeyEvent.KEYCODE_BUTTON_A,
        KeyEvent.KEYCODE_BUTTON_SELECT,
        KeyEvent.KEYCODE_NAVIGATE_IN -> InputAction.Confirm
        KeyEvent.KEYCODE_BACK,
        KeyEvent.KEYCODE_ESCAPE,
        KeyEvent.KEYCODE_NAVIGATE_OUT,
        KeyEvent.KEYCODE_BUTTON_B -> InputAction.Back
        else -> null
    }
}

// SiteNotificationNavigation
internal fun SiteNotification.animeTargetForOpen(): AnimeOpenTarget? {
    val link = notificationLink(viewerId = null) as? NotificationLink.Anime ?: return null
    return AnimeOpenTarget(animeId = link.id, animeAlias = link.alias)
}

// NavigationStateRuntime
internal class NavigationStateRuntime(
    private val currentState: () -> YummyDroidUiState,
    private val publishState: (YummyDroidUiState) -> Unit,
    private val updateState: ((YummyDroidUiState) -> YummyDroidUiState) -> Unit,
    private val browseActionRuntime: BrowseActionRuntime,
    private val browseContentCoordinator: BrowseContentCoordinator,
    private val cachedDetailsRoute: (Long) -> DetailsRouteCache?,
    private val cacheCurrentDetailsRouteState: () -> Unit,
    private val loadAnimeDetails: (Long) -> Unit,
    private val openAnime: (animeId: Long, pushCurrent: Boolean) -> Unit,
    private val playRouteVideo: (AppRoute.Player) -> Unit,
) {
    fun selectBrowseSection(section: BrowseSection) = browseActionRuntime.selectBrowseSection(section)

    fun navigateBack() {
        cacheCurrentDetailsRouteState()
        applyNavigationTransition { state ->
            backNavigationTransition(
                state = state,
                catalogCacheForEntry = browseContentCoordinator::catalogCache,
                detailsCacheForAnime = cachedDetailsRoute,
            )
        }
    }

    fun restoreNavigationEntry(
        entry: NavigationEntry,
        remainingBackStack: List<NavigationEntry>,
        preserveHomeSection: Boolean = false,
    ) {
        applyNavigationTransition { state ->
            restoreNavigationEntryTransition(
                state = state,
                entry = entry,
                remainingBackStack = remainingBackStack,
                cachedCatalogForEntry = browseContentCoordinator.catalogCache(entry.catalogCriteria),
                cachedDetailsForEntry = when (val route = entry.route) {
                    is AppRoute.Details -> cachedDetailsRoute(route.animeId)
                    is AppRoute.Player -> cachedDetailsRoute(route.video.animeId)
                    AppRoute.Home -> null
                },
                preserveHomeSection = preserveHomeSection,
            )
        }
    }

    private fun applyNavigationTransition(
        transitionFor: (YummyDroidUiState) -> NavigationTransition,
    ) {
        val transition = transitionFor(currentState())
        if (transition.cancelSearchRequests) {
            browseActionRuntime.cancelSearchRequests()
        }
        publishState(transition.state)
        transition.effects.forEach(::applyNavigationEffect)
    }

    private fun applyNavigationEffect(effect: NavigationEffect) {
        when (effect) {
            is NavigationEffect.EnsureBrowseSection -> browseContentCoordinator.ensureLoaded(effect.section)
            is NavigationEffect.LoadAnimeDetails -> loadAnimeDetails(effect.animeId)
            is NavigationEffect.OpenAnime -> openAnime(effect.animeId, false)
            is NavigationEffect.PlayVideo -> playRouteVideo(effect.route)
        }
    }
}
