package me.yummydroid.app

import me.yummydroid.app.data.SimilarTitlesResult
import me.yummydroid.app.data.SiteHistoryMode
import android.content.Context
import android.content.res.Configuration
import android.os.LocaleList
import android.util.DisplayMetrics
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import me.yummydroid.app.data.Anime
import me.yummydroid.app.data.AnimeComment
import me.yummydroid.app.data.AnimeDetails
import me.yummydroid.app.data.AnimeRatingSummary
import me.yummydroid.app.data.AppSettings
import me.yummydroid.app.data.BrowseFilters
import me.yummydroid.app.data.ContentLanguage
import me.yummydroid.app.data.DEFAULT_SITE_BASE_URL
import me.yummydroid.app.data.FilterCatalog
import me.yummydroid.app.data.InterfaceMode
import me.yummydroid.app.data.InterfaceScale
import me.yummydroid.app.data.OfflineAnimeEntry
import me.yummydroid.app.data.PlaybackProgress
import me.yummydroid.app.data.PreferredQuality
import me.yummydroid.app.data.ResolvedVideoStream
import me.yummydroid.app.data.ScheduleAnime
import me.yummydroid.app.data.SiteNotification
import me.yummydroid.app.data.UserAnimeMark
import me.yummydroid.app.data.UserProfile
import me.yummydroid.app.data.VideoVariant
import me.yummydroid.app.data.uiLanguage

internal fun YummyDroidUiState.contentContext() = ContentContext(
    auth.profile?.id, contentSessionRevision, settings.contentLanguage, forcedOfflineMode,
)

internal fun YummyDroidUiState.withContentContextTransition(previous: YummyDroidUiState): YummyDroidUiState {
    if (contentContext() == previous.contentContext()) return this
    val accountChanged = auth.profile?.id != previous.auth.profile?.id ||
        contentSessionRevision != previous.contentSessionRevision
    val changedViewer = auth.profile?.id != previous.auth.profile?.id
    val clean = if (changedViewer) withoutViewerData() else this
    val accountState = if (accountChanged) clean.copy(
        savedTitleId = null,
        cardAnimeMarks = emptyMap(), cardAnimeMarksReady = false, cardAnimeMarksComplete = false,
        cardAnimeRatings = emptyMap(),
        shelfResume = null,
        historyAnime = clean.historyAnime.withoutCardUserRatings(), historyBrowseResult = null,
    ) else this
    val languageChanged = settings.contentLanguage != previous.settings.contentLanguage
    val local = if (!accountChanged && !languageChanged && detailsContentContext == previous.contentContext() &&
        route == previous.route && offlineTitleMode
    ) details.readyDataOrNull()?.takeIf { route.showsTitle(it.id) }?.let { info ->
        val saved = offlineEntries.readyDataOrNull()?.firstOrNull { it.anime.id == info.id }?.savedTitle
        LoadedAnimeDetails(info, videos.readyListOrEmpty()).localView(saved)
    } else null
    val invalidated = if (detailsContentContext == contentContext()) accountState else if (local != null) {
        accountState.copy(
            detailsContentContext = contentContext(),
            details = LoadState.Ready(local.details),
            videos = LoadState.Ready(local.videos),
            commentSubmission = null,
        )
    } else accountState.copy(
        detailsContentContext = null,
        details = LoadState.Loading,
        videos = LoadState.Loading,
        detailsExtras = LoadState.Loading,
        animeMark = LoadState.Ready(null),
        selectedVideoGroup = null,
        commentSubmission = null,
    )
    return if (languageChanged || accountChanged) invalidated.copy(
        featured = LoadState.Loading, featuredPaging = PagingUiState(),
        searchResults = LoadState.Loading, searchPaging = PagingUiState(),
        schedule = LoadState.Loading, scheduleRefreshing = false, scheduleRefreshError = null,
        filterCatalog = if (languageChanged) LoadState.Loading else filterCatalog,
    ) else invalidated.invalidateOfflineBrowse(previous)
}

private fun YummyDroidUiState.withoutViewerData() = copy(
    accountEdits = AccountEditState(),
    route = route.afterViewerChange(),
    navigationBackStack = emptyList(),
    historyAnime = LoadState.Ready(emptyList()), historyProgress = emptyMap(), historyStartedThrough = emptyMap(),
    historySearchQuery = "", historySearchHistory = emptyList(), historyFilters = BrowseFilters(),
    historyBrowseRevision = historyBrowseRevision + 1,
    searchQuery = "", searchHistory = emptyList(),
    playbackHistory = emptyList(), playbackProgress = null, playbackHistoryLoading = false,
    localWatchHistoryMergePrompt = null, selectedVideoGroup = null,
    playerStream = LoadState.Loading, playerNotice = null, nextTitleSuggestion = null,
    playbackMetadataLoading = false, playbackMetadataFailed = false,
    globalSubscriptions = SubscriptionInboxState(), profileNotifications = LoadState.Ready(emptyList()),
    profileNotificationPaging = PagingUiState(canLoadMore = false),
    offlineDownload = OfflineDownloadUiState(),
)

private fun YummyDroidUiState.invalidateOfflineBrowse(previous: YummyDroidUiState) =
    copy(
        featured = if (featured !== previous.featured) featured else LoadState.Loading,
        featuredPaging = if (featured !== previous.featured) featuredPaging else PagingUiState(),
        searchResults = if (searchResults !== previous.searchResults) searchResults else LoadState.Loading,
        searchPaging = if (searchResults !== previous.searchResults) searchPaging else PagingUiState(),
        schedule = LoadState.Loading, scheduleRefreshing = false, scheduleRefreshError = null,
    )

/** Remote caches have been invalidated. Only the visible list is eligible
 * to stay mounted while its replacement is requested. */
internal fun YummyDroidUiState.forManualBrowseRefresh(): YummyDroidUiState {
    val active = homeSection.takeIf { route == AppRoute.Home && !forcedOfflineMode }
    val catalog = active == BrowseSection.Catalog
    val keepFeatured = catalog && searchQuery.isEmpty() && featured is LoadState.Ready
    val keepSearch = catalog && searchQuery.isNotEmpty() && searchResults is LoadState.Ready
    fun PagingUiState.settled() = copy(isLoadingMore = false, error = null, retainedRefresh = false)
    return copy(
        featured = if (keepFeatured) featured else LoadState.Loading,
        featuredPaging = if (keepFeatured) featuredPaging.settled() else PagingUiState(),
        searchResults = if (keepSearch) searchResults else LoadState.Loading,
        searchPaging = if (keepSearch) searchPaging.settled() else PagingUiState(),
        schedule = if (active == BrowseSection.Schedule && schedule is LoadState.Ready) schedule else LoadState.Loading,
        scheduleRefreshing = false,
        scheduleRefreshError = null,
    )
}

internal data class DetailsRouteCache(
    val details: LoadState.Ready<AnimeDetails>,
    val videos: LoadState<List<VideoVariant>>,
    val detailsExtras: LoadState<AnimeDetailsExtras>,
    val animeMark: LoadState<UserAnimeMark?>,
    val selectedVideoGroup: String?,
    val playbackProgress: PlaybackProgress?,
    val playbackHistory: List<PlaybackProgress>,
    val context: ContentContext = ContentContext(),
)

data class PlayerNotice(
    val id: Long,
    val message: String,
)

data class OfflineDownloadUiState(
    val videoId: Long? = null,
    val isRunning: Boolean = false,
    val progress: Float = 0f,
    val message: String? = null,
    val startNonce: Long = 0L,
)

data class AnimeDetailsExtras(
    val comments: List<AnimeComment> = emptyList(),
    val similar: SimilarTitlesResult? = SimilarTitlesResult(),
    val rating: AnimeRatingSummary = AnimeRatingSummary(),
) {
    val recommendations get() = similar?.titles.orEmpty()
}

enum class CommentSubmissionStatus { Sending, Sent, Failed }

data class AnimeCommentSubmission(
    val animeId: Long,
    val profileId: Long,
    val text: String,
    val status: CommentSubmissionStatus = CommentSubmissionStatus.Sending,
    val created: AnimeComment? = null,
) {
    val draftText get() = text.removeSurrounding("[spoiler]", "[/spoiler]")

    fun confirmedDraft(draft: String): String =
        if (status == CommentSubmissionStatus.Sent && draft.trim() == draftText) "" else draft
}

// AppUiConfiguration
internal fun AppSettings.requiresActivityRecreation(
    attached: AppSettings,
    attachedUiLanguage: ContentLanguage = attached.uiLanguage,
): Boolean =
    interfaceScale != attached.interfaceScale || uiLanguage != attachedUiLanguage || interfaceMode != attached.interfaceMode

private const val ReferenceTelevisionWidthDp = 960
private const val ReferenceTelevisionHeightDp = 540
private const val DensityDefaultDpi = 160
internal const val AppFontScale = 1f

internal data class AppUiConfiguration(
    val densityDpi: Int,
    val screenWidthDp: Int,
    val screenHeightDp: Int,
    val fontScale: Float,
)

internal fun resolveBaseUiDensityDpi(
    isTelevision: Boolean,
    widthPixels: Int,
    heightPixels: Int,
    stableDensityDpi: Int,
): Int? {
    if (widthPixels <= 0 || heightPixels <= 0 || stableDensityDpi <= 0) return null
    if (!isTelevision) return stableDensityDpi

    val referenceScale = min(
        widthPixels.toFloat() / ReferenceTelevisionWidthDp,
        heightPixels.toFloat() / ReferenceTelevisionHeightDp,
    )
    return max(stableDensityDpi, (DensityDefaultDpi * referenceScale).roundToInt())
}

internal fun resolveAppUiConfiguration(
    isTelevision: Boolean,
    widthPixels: Int,
    heightPixels: Int,
    currentDensityDpi: Int,
    stableDensityDpi: Int,
    currentFontScale: Float,
    interfaceScale: InterfaceScale = InterfaceScale.Default,
): AppUiConfiguration? {
    if (!hasValidAppUiConfigurationInput(
            widthPixels = widthPixels,
            heightPixels = heightPixels,
            currentDensityDpi = currentDensityDpi,
            stableDensityDpi = stableDensityDpi,
        )
    ) return null

    val standardDensityDpi = resolveBaseUiDensityDpi(
        isTelevision = isTelevision,
        widthPixels = widthPixels,
        heightPixels = heightPixels,
        stableDensityDpi = stableDensityDpi,
    ) ?: return null
    val normalizedDensityDpi = (standardDensityDpi * interfaceScale.multiplier).roundToInt()
    if (normalizedDensityDpi == currentDensityDpi && currentFontScale == AppFontScale) return null

    return AppUiConfiguration(
        densityDpi = normalizedDensityDpi,
        screenWidthDp = (widthPixels * DensityDefaultDpi.toFloat() / normalizedDensityDpi).roundToInt(),
        screenHeightDp = (heightPixels * DensityDefaultDpi.toFloat() / normalizedDensityDpi).roundToInt(),
        fontScale = AppFontScale,
    )
}

private fun hasValidAppUiConfigurationInput(
    widthPixels: Int,
    heightPixels: Int,
    currentDensityDpi: Int,
    stableDensityDpi: Int,
): Boolean {
    if (widthPixels <= 0) return false
    if (heightPixels <= 0) return false
    if (currentDensityDpi <= 0) return false
    return stableDensityDpi > 0
}

// Only the Activity has an interface override. TV provider and hardware checks use the application.
internal fun Context.isTelevisionDevice(): Boolean = (applicationContext ?: this).isTelevisionLayout()

internal fun Context.isTelevisionLayout(): Boolean =
    resources.configuration.uiMode and Configuration.UI_MODE_TYPE_MASK == Configuration.UI_MODE_TYPE_TELEVISION

internal fun Context.baseUiDensityDpi(): Int {
    val metrics = resources.displayMetrics
    return resolveBaseUiDensityDpi(
        isTelevision = isTelevisionLayout(),
        widthPixels = metrics.widthPixels,
        heightPixels = metrics.heightPixels,
        stableDensityDpi = DisplayMetrics.DENSITY_DEVICE_STABLE,
    ) ?: resources.configuration.densityDpi.coerceAtLeast(DensityDefaultDpi)
}

internal fun Context.withAppUiConfiguration(
    interfaceScale: InterfaceScale,
    uiLanguage: ContentLanguage,
    interfaceMode: InterfaceMode = InterfaceMode.Automatic,
): Context {
    val configuration = resources.configuration
    val metrics = resources.displayMetrics
    val desiredLocale = uiLanguage.locale
    val normalized = resolveAppUiConfiguration(
        isTelevision = when (interfaceMode) {
            InterfaceMode.Automatic -> isTelevisionLayout()
            InterfaceMode.Phone -> false
            InterfaceMode.Television -> true
        },
        widthPixels = metrics.widthPixels,
        heightPixels = metrics.heightPixels,
        currentDensityDpi = configuration.densityDpi,
        stableDensityDpi = DisplayMetrics.DENSITY_DEVICE_STABLE,
        currentFontScale = configuration.fontScale,
        interfaceScale = interfaceScale,
    )
    // Override only app preferences. Rotation and window dimensions must keep following Android.
    val overrideConfiguration = Configuration().apply {
        // Override only the UI type. Night mode and display characteristics still come from Android.
        uiMode = when (interfaceMode) {
            InterfaceMode.Automatic -> Configuration.UI_MODE_TYPE_UNDEFINED
            InterfaceMode.Phone -> Configuration.UI_MODE_TYPE_NORMAL
            InterfaceMode.Television -> Configuration.UI_MODE_TYPE_TELEVISION
        }
        densityDpi = normalized?.densityDpi ?: configuration.densityDpi
        setLocales(LocaleList(desiredLocale))
    }
    return createConfigurationContext(overrideConfiguration)
}

// YummyDroidDetailsRouteState
internal fun YummyDroidUiState.toDetailsRouteCacheOrNull(animeId: Long): DetailsRouteCache? {
    if (savedTitleId != null || detailsContentContext != contentContext()) return null
    val readyDetails = details as? LoadState.Ready ?: return null
    if (readyDetails.data.id != animeId) return null
    if (videos is LoadState.Loading || detailsExtras is LoadState.Loading || animeMark is LoadState.Loading) return null
    return DetailsRouteCache(
        details = readyDetails, videos = videos, detailsExtras = detailsExtras, animeMark = animeMark,
        selectedVideoGroup = selectedVideoGroup, playbackProgress = playbackProgress, playbackHistory = playbackHistory,
        context = contentContext(),
    )
}

internal fun DetailsRouteCache.validProgressVideoGroup(): String? {
    val progressGroupKey = playbackProgress?.groupKey?.takeIf { it.isNotBlank() } ?: return null
    return progressGroupKey.takeIf { groupKey ->
        videos.readyListOrEmpty().any { it.groupKey == groupKey }
    }
}

internal fun DetailsRouteCache.validSelectedVideoGroup(): String? {
    return selectedVideoGroup?.takeIf { groupKey ->
        videos.readyListOrEmpty().any { it.groupKey == groupKey }
    }
}

internal fun shouldAwaitPlaybackHistoryForDetails(
    animeId: Long,
    isAuthenticated: Boolean,
    forcedOfflineMode: Boolean,
    playbackProgress: PlaybackProgress?,
    playbackHistory: List<PlaybackProgress>,
): Boolean {
    return isAuthenticated &&
        !forcedOfflineMode &&
        playbackProgress?.animeId != animeId &&
        playbackHistory.none { progress -> progress.animeId == animeId }
}

internal fun YummyDroidUiState.withDetailsRouteCache(
    route: AppRoute.Details,
    navigationBackStack: List<NavigationEntry>,
    cachedRoute: DetailsRouteCache,
    homeSection: BrowseSection = this.homeSection,
    filters: BrowseFilters = this.filters,
    searchQuery: String = this.searchQuery,
    titleVisit: Int = this.titleVisit,
): YummyDroidUiState {
    if (cachedRoute.context != contentContext()) return this
    val cachedProgress = cachedRoute.playbackProgress
    val cachedHistory = cachedRoute.playbackHistory
    return copy(
        route = route,
        titleVisit = titleVisit,
        savedTitleId = null,
        navigationBackStack = navigationBackStack,
        homeSection = homeSection,
        filters = filters,
        searchQuery = searchQuery,
        details = cachedRoute.details,
        detailsContentContext = cachedRoute.context,
        videos = cachedRoute.videos,
        detailsExtras = cachedRoute.detailsExtras,
        animeMark = cachedRoute.animeMark,
        selectedVideoGroup = cachedRoute.validSelectedVideoGroup() ?: cachedRoute.validProgressVideoGroup(),
        playbackProgress = cachedProgress,
        playbackHistory = cachedHistory,
        playbackHistoryLoading = shouldAwaitPlaybackHistoryForDetails(
            animeId = route.animeId,
            isAuthenticated = auth.profile != null,
            forcedOfflineMode = forcedOfflineMode,
            playbackProgress = cachedProgress,
            playbackHistory = cachedHistory,
        ),
    ).withOfflineDetailsState()
}

internal fun YummyDroidUiState.catalogView() = ClientCatalogView(
    context = contentContext(),
    criteria = BrowseCriteria(searchQuery, filters),
    catalog = AnimePageState(featured, featuredPaging),
    search = AnimePageState(searchResults, searchPaging),
    visible = route == AppRoute.Home && homeSection == BrowseSection.Catalog && !forcedOfflineMode,
    replaying = accountEdits.syncing,
)

internal fun YummyDroidUiState.withRestoredHomeRoute(
    entry: NavigationEntry,
    remainingBackStack: List<NavigationEntry>,
    plan: HomeRouteRestorePlan,
): YummyDroidUiState {
    val cached = plan.cachedCatalog
    val cachedSearch = plan.cachedSearch
    return copy(
        route = AppRoute.Home,
        savedTitleId = null,
        navigationBackStack = remainingBackStack,
        homeSection = plan.restoredHomeSection,
        filters = plan.criteria.filters,
        searchQuery = plan.restoredSearchQuery,
        searchResults = when {
            plan.restoredHomeSection != BrowseSection.Catalog -> searchResults
            plan.restoredSearchQuery.isBlank() -> {
                LoadState.Ready(emptyList())
            }
            plan.canReuseSearch -> searchResults
            cachedSearch != null -> LoadState.Ready(cachedSearch.animes)
            else -> LoadState.Loading
        },
        searchPaging = when {
            plan.restoredHomeSection != BrowseSection.Catalog -> searchPaging.copy(isLoadingMore = false)
            plan.restoredSearchQuery.isBlank() -> {
                PagingUiState(canLoadMore = false)
            }
            plan.canReuseSearch -> searchPaging.copy(isLoadingMore = false)
            cachedSearch != null -> cachedSearch.paging
            else -> PagingUiState(canLoadMore = true)
        },
        featured = when {
            plan.canReuseCatalog -> featured
            cached != null -> LoadState.Ready(cached.animes)
            else -> featured
        },
        featuredPaging = when {
            plan.canReuseCatalog -> featuredPaging
            cached != null -> cached.paging
            else -> featuredPaging
        },
        selectedVideoGroup = entry.selectedVideoGroup,
    )
}

// YummyDroidUiStateModel
data class YummyDroidUiState(
    val contentSessionRevision: Long = 0L,
    val detailsContentContext: ContentContext? = ContentContext(),
    val route: AppRoute = AppRoute.Home,
    val navigationBackStack: List<NavigationEntry> = emptyList(),
    val titleVisit: Int = 0,
    val siteBaseUrl: String = DEFAULT_SITE_BASE_URL,
    val homeSection: BrowseSection = BrowseSection.Catalog,
    val featured: LoadState<List<Anime>> = LoadState.Loading,
    val featuredPaging: PagingUiState = PagingUiState(),
    val schedule: LoadState<List<ScheduleAnime>> = LoadState.Loading,
    val scheduleRefreshing: Boolean = false,
    val scheduleRefreshError: String? = null,
    val historyAnime: LoadState<List<Anime>> = LoadState.Ready(emptyList()),
    val historyRefreshing: Boolean = false,
    val historySearchQuery: String = "",
    val historySearchHistory: List<String> = emptyList(),
    val historyFilters: BrowseFilters = BrowseFilters(),
    val historyBrowseRevision: Long = 0L,
    val historyBrowseResult: HistoryBrowseResult? = null,
    val offlineEntries: LoadState<List<OfflineAnimeEntry>> = LoadState.Loading,
    val appContentCacheSizeBytes: Long = 0L,
    val downloadQueue: DownloadQueueSnapshot = DownloadQueueSnapshot(),
    val offlineDownload: OfflineDownloadUiState = OfflineDownloadUiState(),
    val forcedOfflineMode: Boolean = false,
    val savedTitleId: Long? = null,
    val homeFocusResetNonce: Long = 0L,
    val searchQuery: String = "",
    val searchHistory: List<String> = emptyList(),
    val searchResults: LoadState<List<Anime>> = LoadState.Ready(emptyList()),
    val searchPaging: PagingUiState = PagingUiState(canLoadMore = false),
    val filters: BrowseFilters = BrowseFilters(),
    val filterCatalog: LoadState<FilterCatalog> = LoadState.Loading,
    val details: LoadState<AnimeDetails> = LoadState.Loading,
    val detailsExtras: LoadState<AnimeDetailsExtras> = LoadState.Loading,
    val commentSubmission: AnimeCommentSubmission? = null,
    val voiceEdit: VoiceSubscriptionEdit = VoiceSubscriptionEdit(),
    val globalSubscriptions: SubscriptionInboxState = SubscriptionInboxState(),
    val profileNotifications: LoadState<List<SiteNotification>> = LoadState.Ready(emptyList()),
    val profileNotificationPaging: PagingUiState = PagingUiState(canLoadMore = false),
    val videos: LoadState<List<VideoVariant>> = LoadState.Loading,
    val selectedVideoGroup: String? = null,
    val playerStream: LoadState<ResolvedVideoStream> = LoadState.Loading,
    val playbackMetadataLoading: Boolean = false,
    val playbackMetadataFailed: Boolean = false,
    val playerNotice: PlayerNotice? = null,
    val nextTitleSuggestion: NextTitleSuggestion? = null,
    val auth: AuthUiState = AuthUiState(),
    val animeMark: LoadState<UserAnimeMark?> = LoadState.Ready(null),
    val cardAnimeMarks: Map<Long, UserAnimeMark> = emptyMap(),
    val cardAnimeMarksReady: Boolean = false,
    // Cards can be shown after a failed request, but filtering requires a full library snapshot.
    val cardAnimeMarksComplete: Boolean = false,
    val cardAnimeRatings: Map<Long, Int?> = emptyMap(),
    val historyMode: SiteHistoryMode = SiteHistoryMode.Receive,
    val localWatchHistoryMergePrompt: LocalWatchHistoryMergePrompt? = null,
    val settings: AppSettings = AppSettings(),
    val playbackProgress: PlaybackProgress? = null,
    val playbackHistory: List<PlaybackProgress> = emptyList(),
    val playbackHistoryLoading: Boolean = false,
    val shelfResume: PlaybackProgress? = null,
    val historyProgress: Map<Long, PlaybackProgress> = emptyMap(),
    val historyStartedThrough: Map<Long, Int> = emptyMap(),
    val checkingConnection: Boolean = false,
    val networkUnavailable: Boolean = forcedOfflineMode,
    val updateState: UpdateCheck = UpdateCheck.Idle,
    val accountEdits: AccountEditState = AccountEditState(),
) {
    // A local title does not change the connectivity of the catalog underneath it.
    val offlineTitleMode: Boolean
        get() = forcedOfflineMode || route.showsTitle(savedTitleId)

    val canNavigateBack: Boolean
        get() = screenPath().hasParent || homeBackAction.clearsSearch
}
