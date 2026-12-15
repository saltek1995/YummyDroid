package me.yummydroid.app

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
import me.yummydroid.app.data.AppUpdateInfo
import me.yummydroid.app.data.BrowseFilters
import me.yummydroid.app.data.ContentLanguage
import me.yummydroid.app.data.DEFAULT_SITE_BASE_URL
import me.yummydroid.app.data.FilterCatalog
import me.yummydroid.app.data.InterfaceScale
import me.yummydroid.app.data.OfflineAnimeEntry
import me.yummydroid.app.data.PlaybackProgress
import me.yummydroid.app.data.PreferredQuality
import me.yummydroid.app.data.ResolvedVideoStream
import me.yummydroid.app.data.ScheduleAnime
import me.yummydroid.app.data.SiteNotification
import me.yummydroid.app.data.UserAnimeMark
import me.yummydroid.app.data.UserProfile
import me.yummydroid.app.data.VideoSubscription
import me.yummydroid.app.data.VideoVariant

// AppStateModels
data class ContentContext(
    val profileId: Long? = null,
    val sessionRevision: Long = 0L,
    val language: ContentLanguage = AppSettings().contentLanguage,
    val offline: Boolean = false,
)

internal fun YummyDroidUiState.contentContext() = ContentContext(
    auth.profile?.id, contentSessionRevision, settings.contentLanguage, forcedOfflineMode,
)

internal fun YummyDroidUiState.withContentContextTransition(previous: YummyDroidUiState): YummyDroidUiState {
    if (contentContext() == previous.contentContext()) return this
    val accountChanged = auth.profile?.id != previous.auth.profile?.id ||
        contentSessionRevision != previous.contentSessionRevision
    val accountState = if (accountChanged) copy(
        cardAnimeMarks = emptyMap(), cardAnimeMarksReady = false, cardAnimeRatings = emptyMap(),
        shelfResume = null,
        historyAnime = historyAnime.withoutCardUserRatings(), historyBrowseResult = null,
    ) else this
    val invalidated = if (detailsContentContext == contentContext()) accountState else accountState.copy(
        detailsContentContext = null,
        details = LoadState.Loading,
        videos = LoadState.Loading,
        detailsExtras = LoadState.Loading,
        animeMark = LoadState.Ready(null),
        selectedVideoGroup = null,
        commentSubmission = null,
    )
    val languageChanged = settings.contentLanguage != previous.settings.contentLanguage
    return if (languageChanged || accountChanged) invalidated.copy(
        featured = LoadState.Loading, featuredPaging = PagingUiState(),
        searchResults = LoadState.Loading, searchPaging = PagingUiState(),
        schedule = LoadState.Loading,
        filterCatalog = if (languageChanged) LoadState.Loading else filterCatalog,
    ) else invalidated.invalidateOfflineBrowse(previous)
}

private fun YummyDroidUiState.invalidateOfflineBrowse(previous: YummyDroidUiState) =
    copy(
        featured = if (featured !== previous.featured) featured else LoadState.Loading,
        featuredPaging = if (featured !== previous.featured) featuredPaging else PagingUiState(),
        searchResults = if (searchResults !== previous.searchResults) searchResults else LoadState.Loading,
        searchPaging = if (searchResults !== previous.searchResults) searchPaging else PagingUiState(),
        schedule = LoadState.Loading,
    )

data class NavigationEntry(
    val route: AppRoute,
    val homeSection: BrowseSection,
    val filters: BrowseFilters,
    val searchQuery: String,
    val selectedVideoGroup: String?,
)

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

internal data class CatalogRouteCache(
    val animes: List<Anime>,
    val paging: PagingUiState,
    val context: ContentContext = ContentContext(),
)

data class PlayerNotice(
    val id: Long,
    val message: String,
)

enum class PlaybackFailureKind {
    PlayerError,
    BufferingTimeout,
    SourceUnavailable,
}

data class PlaybackFailure(
    val kind: PlaybackFailureKind,
    val message: String? = null,
    val httpStatusCode: Int? = null,
    val retryAtEpochMs: Long? = null,
    val playWhenReady: Boolean? = null,
)

data class AuthUiState(
    val profile: UserProfile? = null,
    val loading: Boolean = false,
    val error: String? = null,
    val captchaRequestNonce: Long = 0L,
)

data class LocalWatchHistoryMergePrompt(
    val profileId: Long,
    val entryCount: Int,
    val entries: List<PlaybackProgress>,
)

data class OfflineDownloadUiState(
    val videoId: Long? = null,
    val isRunning: Boolean = false,
    val progress: Float = 0f,
    val message: String? = null,
)

enum class BrowseSection {
    Catalog,
    Schedule,
    History,
    Downloads,
}

data class AnimeDetailsExtras(
    val comments: List<AnimeComment> = emptyList(),
    val commentsPaging: PagingUiState = PagingUiState(),
    val recommendations: List<Anime> = emptyList(),
    val rating: AnimeRatingSummary = AnimeRatingSummary(),
)

enum class CommentSubmissionStatus { Sending, Sent, Failed }

data class AnimeCommentSubmission(
    val animeId: Long,
    val profileId: Long,
    val text: String,
    val status: CommentSubmissionStatus = CommentSubmissionStatus.Sending,
) {
    fun confirmedDraft(draft: String): String =
        if (status == CommentSubmissionStatus.Sent && draft.trim() == text) "" else draft
}

sealed interface AppRoute {
    data object Home : AppRoute
    data class Details(val animeId: Long) : AppRoute
    data class Player(
        val video: VideoVariant,
        val animeTitle: String,
        val startPositionMs: Long = 0L,
        val preferredQuality: PreferredQuality = PreferredQuality.Auto,
        val resumeChoicePositionMs: Long? = null,
        val playWhenReady: Boolean = true,
        val episodeResumeChoice: PlayerEpisodeResumeChoice? = null,
    ) : AppRoute
}

data class PlayerEpisodeResumeChoice(
    val video: VideoVariant,
    val positionMs: Long,
    val preferredQuality: PreferredQuality,
)

sealed interface LoadState<out T> {
    data object Loading : LoadState<Nothing>
    data class Ready<T>(val data: T) : LoadState<T>
    data class Error(val message: String) : LoadState<Nothing>
}

// AppUiConfiguration
internal fun AppSettings.requiresActivityRecreation(attached: AppSettings): Boolean =
    interfaceScale != attached.interfaceScale || contentLanguage != attached.contentLanguage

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

internal fun Context.isTelevisionDevice(): Boolean {
    val configuration = resources.configuration
    return (configuration.uiMode and Configuration.UI_MODE_TYPE_MASK) ==
        Configuration.UI_MODE_TYPE_TELEVISION
}

internal fun Context.baseUiDensityDpi(): Int {
    val metrics = resources.displayMetrics
    return resolveBaseUiDensityDpi(
        isTelevision = isTelevisionDevice(),
        widthPixels = metrics.widthPixels,
        heightPixels = metrics.heightPixels,
        stableDensityDpi = DisplayMetrics.DENSITY_DEVICE_STABLE,
    ) ?: resources.configuration.densityDpi.coerceAtLeast(DensityDefaultDpi)
}

internal fun Context.withAppUiConfiguration(
    interfaceScale: InterfaceScale,
    contentLanguage: ContentLanguage,
): Context {
    val configuration = resources.configuration
    val metrics = resources.displayMetrics
    val desiredLocale = contentLanguage.locale
    val normalized = resolveAppUiConfiguration(
        isTelevision = isTelevisionDevice(),
        widthPixels = metrics.widthPixels,
        heightPixels = metrics.heightPixels,
        currentDensityDpi = configuration.densityDpi,
        stableDensityDpi = DisplayMetrics.DENSITY_DEVICE_STABLE,
        currentFontScale = configuration.fontScale,
        interfaceScale = interfaceScale,
    )
    // Override only app preferences. Rotation and window dimensions must keep following Android.
    val overrideConfiguration = Configuration().apply {
        densityDpi = normalized?.densityDpi ?: configuration.densityDpi
        setLocales(LocaleList(desiredLocale))
    }
    return createConfigurationContext(overrideConfiguration)
}

// LoadStates
internal fun <T> LoadState<T>.readyDataOrNull(): T? = (this as? LoadState.Ready)?.data

internal fun <T> LoadState<List<T>>.readyListOrEmpty(): List<T> = readyDataOrNull().orEmpty()

// YummyDroidDetailsRouteState
internal fun YummyDroidUiState.toDetailsRouteCacheOrNull(animeId: Long): DetailsRouteCache? {
    if (detailsContentContext != contentContext()) return null
    val readyDetails = details as? LoadState.Ready ?: return null
    if (readyDetails.data.id != animeId) return null
    if (videos is LoadState.Loading || detailsExtras is LoadState.Loading || animeMark is LoadState.Loading) return null
    if (detailsExtras.readyDataOrNull()?.commentsPaging?.isLoadingMore == true) return null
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
): YummyDroidUiState {
    if (cachedRoute.context != contentContext()) return this
    val cachedProgress = cachedRoute.playbackProgress
    val cachedHistory = cachedRoute.playbackHistory
    return copy(
        route = route,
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

// YummyDroidHomeRestoreState
internal data class HomeRouteRestorePlan(
    val restoredHomeSection: BrowseSection,
    val restoredSearchQuery: String,
    val cachedCatalog: CatalogRouteCache?,
    val canReuseCatalog: Boolean,
    val canReuseSearch: Boolean,
) {
    val shouldLoadCatalog: Boolean
        get() = restoredHomeSection == BrowseSection.Catalog &&
            restoredSearchQuery.isBlank() &&
            !canReuseCatalog &&
            cachedCatalog == null

    val shouldSearchNow: Boolean
        get() = restoredHomeSection == BrowseSection.Catalog &&
            restoredSearchQuery.isNotBlank() &&
            !canReuseSearch
}

internal fun homeRouteRestorePlan(
    entry: NavigationEntry,
    currentState: YummyDroidUiState,
    cachedCatalogForEntry: CatalogRouteCache?,
    preserveHomeSection: Boolean,
): HomeRouteRestorePlan {
    val restoredHomeSection = restoredHomeSection(entry, currentState, preserveHomeSection)
    val restoredSearchQuery = if (restoredHomeSection == BrowseSection.Catalog) entry.searchQuery else currentState.searchQuery
    val restoreCatalog = restoredHomeSection == BrowseSection.Catalog && restoredSearchQuery.isBlank()
    val restoreSearch = restoredHomeSection == BrowseSection.Catalog && restoredSearchQuery.isNotBlank()
    val cachedCatalog = cachedCatalogForEntry?.takeIf { restoreCatalog && it.context == currentState.contentContext() }
    return HomeRouteRestorePlan(
        restoredHomeSection = restoredHomeSection,
        restoredSearchQuery = restoredSearchQuery,
        cachedCatalog = cachedCatalog,
        canReuseCatalog = currentState.canReuseRestoredCatalog(entry, restoreCatalog),
        canReuseSearch = currentState.canReuseRestoredSearch(entry, restoredSearchQuery, restoreSearch),
    )
}

private fun restoredHomeSection(
    entry: NavigationEntry,
    currentState: YummyDroidUiState,
    preserveHomeSection: Boolean,
): BrowseSection {
    if (preserveHomeSection) return entry.homeSection
    if (currentState.forcedOfflineMode) return BrowseSection.Downloads
    return entry.homeSection
}

private fun YummyDroidUiState.canReuseRestoredCatalog(
    entry: NavigationEntry,
    restoreCatalog: Boolean,
): Boolean {
    if (!restoreCatalog) return false
    if (filters != entry.filters) return false
    return featured is LoadState.Ready
}

private fun YummyDroidUiState.canReuseRestoredSearch(
    entry: NavigationEntry,
    restoredSearchQuery: String,
    restoreSearch: Boolean,
): Boolean {
    if (!restoreSearch) return false
    if (filters != entry.filters) return false
    if (searchQuery != restoredSearchQuery) return false
    return searchResults is LoadState.Ready
}

internal fun YummyDroidUiState.withRestoredHomeRoute(
    entry: NavigationEntry,
    remainingBackStack: List<NavigationEntry>,
    plan: HomeRouteRestorePlan,
): YummyDroidUiState {
    return copy(
        route = AppRoute.Home,
        navigationBackStack = remainingBackStack,
        homeSection = plan.restoredHomeSection,
        filters = if (plan.restoredHomeSection == BrowseSection.Catalog) entry.filters else filters,
        searchQuery = plan.restoredSearchQuery,
        searchResults = when {
            plan.restoredHomeSection != BrowseSection.Catalog -> searchResults
            plan.restoredSearchQuery.isBlank() -> {
                LoadState.Ready(emptyList())
            }
            plan.canReuseSearch -> searchResults
            else -> LoadState.Loading
        },
        searchPaging = when {
            plan.restoredHomeSection != BrowseSection.Catalog -> searchPaging.copy(isLoadingMore = false)
            plan.restoredSearchQuery.isBlank() -> {
                PagingUiState(canLoadMore = false)
            }
            plan.canReuseSearch -> searchPaging.copy(isLoadingMore = false)
            else -> PagingUiState(canLoadMore = true)
        },
        featured = when {
            plan.canReuseCatalog -> featured
            plan.cachedCatalog != null -> LoadState.Ready(plan.cachedCatalog.animes)
            else -> featured
        },
        featuredPaging = when {
            plan.canReuseCatalog -> featuredPaging
            plan.cachedCatalog != null -> plan.cachedCatalog.paging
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
    val siteBaseUrl: String = DEFAULT_SITE_BASE_URL,
    val homeSection: BrowseSection = BrowseSection.Catalog,
    val featured: LoadState<List<Anime>> = LoadState.Loading,
    val featuredPaging: PagingUiState = PagingUiState(),
    val schedule: LoadState<List<ScheduleAnime>> = LoadState.Loading,
    val historyAnime: LoadState<List<Anime>> = LoadState.Ready(emptyList()),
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
    val globalSubscriptions: LoadState<List<VideoSubscription>> = LoadState.Ready(emptyList()),
    val profileNotifications: LoadState<List<SiteNotification>> = LoadState.Ready(emptyList()),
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
    val cardAnimeRatings: Map<Long, Int?> = emptyMap(),
    val localWatchHistoryMergePrompt: LocalWatchHistoryMergePrompt? = null,
    val settings: AppSettings = AppSettings(),
    val playbackProgress: PlaybackProgress? = null,
    val playbackHistory: List<PlaybackProgress> = emptyList(),
    val playbackHistoryLoading: Boolean = false,
    val shelfResume: PlaybackProgress? = null,
    val historyProgress: Map<Long, PlaybackProgress> = emptyMap(),
    val checkingConnection: Boolean = false,
    val networkUnavailable: Boolean = forcedOfflineMode,
    val updateState: LoadState<AppUpdateInfo?> = LoadState.Ready(null),
) {
    val canNavigateBack: Boolean
        get() = route != AppRoute.Home || navigationBackStack.isNotEmpty()
            || (!forcedOfflineMode && homeSection == BrowseSection.Downloads)
            || (homeSection == BrowseSection.Catalog && searchQuery.isNotEmpty())
            || (homeSection == BrowseSection.History && historySearchQuery.isNotBlank())
}
