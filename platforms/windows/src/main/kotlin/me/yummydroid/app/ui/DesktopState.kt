package me.yummydroid.app.ui

import me.yummydroid.app.data.OfflineAnimeEntry
import me.yummydroid.app.data.OfflineTitle
import me.yummydroid.app.data.offlineDetails
import me.yummydroid.app.data.distinctLatestByEpisode
import me.yummydroid.app.data.recordingEpisode
import me.yummydroid.app.data.SiteHistoryMode
import me.yummydroid.app.viewerWeeklyEpisodes
import me.yummydroid.app.LoadedAnimeDetails
import me.yummydroid.app.forTitleAccess
import me.yummydroid.app.localView
import me.yummydroid.app.prepareSavedTitle
import me.yummydroid.app.titleAccess
import me.yummydroid.app.ClientHistoryCommands
import me.yummydroid.app.ClientHistoryClear
import me.yummydroid.app.ClientNextTitle
import me.yummydroid.app.CompletedTitle
import me.yummydroid.app.NextTitleSuggestion
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.runtime.*
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import me.yummydroid.app.BrowseSection
import me.yummydroid.app.FeedSection
import me.yummydroid.app.ContentContext
import me.yummydroid.app.ClientConnectionMonitor
import me.yummydroid.app.siteRecovery
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.onEach
import me.yummydroid.app.automaticPlaybackMark
import me.yummydroid.app.ClientCardMarks
import me.yummydroid.app.CardMarksViewer
import me.yummydroid.app.CardMarksSnapshot
import me.yummydroid.app.ClientCatalogLoader
import me.yummydroid.app.ClientCatalogView
import me.yummydroid.app.ClientHomeContent
import me.yummydroid.app.HomeRouteRestorePlan
import me.yummydroid.app.CatalogLoad
import me.yummydroid.app.ClientScheduleLoader
import me.yummydroid.app.CatalogRouteCache
import me.yummydroid.app.MountedCatalog
import me.yummydroid.app.ClientScreenHost
import me.yummydroid.app.ClientScreenNavigator
import me.yummydroid.app.ScreenRestore
import me.yummydroid.app.BrowseCriteria
import me.yummydroid.app.BrowseLocation
import me.yummydroid.app.ClientBrowseSession
import me.yummydroid.app.ClientBrowseState
import me.yummydroid.app.RecentQueries
import me.yummydroid.app.SearchOwner
import me.yummydroid.app.persistCatalogFilters
import me.yummydroid.app.R
import me.yummydroid.app.exportCompletedDownload
import me.yummydroid.app.AppRoute
import me.yummydroid.app.NavigationEntry
import me.yummydroid.app.ClientScreenPath
import me.yummydroid.app.DownloadPlan
import me.yummydroid.app.AnimeOpenTarget
import me.yummydroid.app.ClientTitleCache
import me.yummydroid.app.TitleLoadFailure
import me.yummydroid.app.titleLoadFailure
import java.util.IdentityHashMap
import me.yummydroid.app.canOpenSavedTitle
import me.yummydroid.app.enterTitleCatalog
import me.yummydroid.app.TitleCatalogTransition
import me.yummydroid.app.catalogCriteria
import me.yummydroid.app.screenKey
import me.yummydroid.app.GuestHistorySession
import me.yummydroid.app.WatchHistoryRefreshState
import me.yummydroid.app.LatestStateOperationCoordinator
import me.yummydroid.app.HistoryRefreshMode
import me.yummydroid.app.AccountHistorySync
import me.yummydroid.app.ReconciledHistory
import me.yummydroid.app.refreshAccountHistory
import me.yummydroid.app.PlaybackQualityPreferences
import me.yummydroid.app.PlaybackProgressSession
import me.yummydroid.app.sourceFor
import me.yummydroid.app.AuthUiState
import me.yummydroid.app.ClientStartup
import me.yummydroid.app.ViewerActivation
import me.yummydroid.app.activateClientViewer
import me.yummydroid.app.afterViewerChange
import me.yummydroid.app.restoreVisibleContent
import me.yummydroid.app.LocalWatchHistoryMergePrompt
import me.yummydroid.app.ClientHomeBack
import me.yummydroid.app.dispatchClientBack
import me.yummydroid.app.LibraryGridPosition
import me.yummydroid.app.LibraryPage
import me.yummydroid.app.readyListOrEmpty
import me.yummydroid.app.LibraryPreferences
import me.yummydroid.app.LibrarySection
import me.yummydroid.app.LibrarySelection
import me.yummydroid.app.LibraryTitles
import me.yummydroid.app.data.*
import me.yummydroid.app.PositionDelivery
import me.yummydroid.app.sendHistoryReset
import me.yummydroid.app.ClientProgressDelivery
import me.yummydroid.app.sitePositions
import me.yummydroid.app.sendPendingPosition
import me.yummydroid.app.homeBackAction
import me.yummydroid.app.withLatestWatch
import me.yummydroid.app.AnimePageState
import me.yummydroid.app.LoadState
import me.yummydroid.app.PagingUiState
import java.time.LocalDate
import java.time.ZoneId

internal enum class DesktopPanel { Search, Filters, Shortcuts, Profile, Comments, Settings }

internal class DesktopState(
    private val scope: CoroutineScope,
    val catalog: DesktopCatalog,
    private val shelf: DesktopShelf,
    val player: DesktopVideoPlayer,
    val downloads: DesktopDownloads,
    val preferences: DesktopPreferences = DesktopPreferences(),
    monotonicClockMs: () -> Long = { System.nanoTime() / 1_000_000L },
    updates: DesktopUpdates? = null,
) {
    var accountNavigation by mutableStateOf<DesktopAccountNavigation?>(null)
        private set
    private var titleOrigin: DesktopAccountNavigation? = null
    val catalogPages = CatalogNavigation()
    private var browseLayer by mutableStateOf<AppScreenKey>(AppScreenKey.Home)
    val screen get() = titleRoute?.screenKey ?: browseLayer
    val currentPage get() = catalogPages.activePageFor(screen)
    private val currentVisit get() = catalogPages.session(currentPage) as? DesktopVisit
    val mainAccount get() = currentVisit?.takeIf { it.page != null }?.navigation
    val mainPage get() = currentVisit?.page
    val visibleTitle get() = (screen.route(currentPage) as? ClientRoute.Title)?.id
    val onListPage get() = currentPage != null
    var panel: DesktopPanel?
        get() = accountNavigation?.takeUnless { it.showingPage }?.panel
        set(value) {
            val source = mainAccount
            accountNavigation = value?.let { accountHost(it, source) }
        }
    private var forcedOfflineMode by mutableStateOf(!catalog.connected())
    private var connectionMonitor: ClientConnectionMonitor? = null
    private var sectionBeforeOutage = BrowseSection.Catalog
    private var interruptedTitle: AppRoute.Details? = null
    val online get() = context.canUseSite() && catalog.connected()
    val sections get() = homeSectionOrder(preferences.current.savedHomeSectionOrder(profile?.id), forcedOfflineMode)
    var browse by mutableStateOf(ClientBrowseState().select(BrowseSection.Catalog, forcedOfflineMode))
        private set
    val section get() = browse.section
    var list by mutableStateOf(CatalogTarget.All)
        private set
    var token by mutableStateOf<String?>(null)
        private set
    private var auth by mutableStateOf(AuthUiState())
    var profile: UserProfile?
        get() = auth.profile
        private set(value) { auth = auth.copy(profile = value) }
    var sessionRevision by mutableLongStateOf(0L)
        private set
    private val accounts = DesktopAccountSessions(this, shelf.accounts)
    val savedAccounts get() = accounts.summaries
    val hasLegacyLogin get() = accounts.hasLegacy
    val accountNotice get() = accounts.notice
    val rememberSession get() = accounts.remembered
    private var siteSessionCheck: Job? = null
    private var unreadRefresh: Job? = null
    private var libraryDirty = false
    var library by mutableStateOf(LibrarySelection())
        private set
    private var markSnapshot by mutableStateOf(CardMarksSnapshot())
    var accountEdits by mutableStateOf<DesktopAccountEdits?>(null)
        private set
    private val knownMarks by derivedStateOf {
        if (markSnapshot.complete || cachedLibraryMarks == null) markSnapshot.marks
        else cachedLibraryMarks.orEmpty() + markSnapshot.marks
    }
    val viewerMarks by derivedStateOf { accountEdits?.pending.orEmpty().overlayMarks(knownMarks) }

    private fun bindAccountEdits() {
        accountEdits?.close()
        val user = profile
        val credential = token
        val revision = sessionRevision
        accountEdits = if (user == null || credential.isNullOrBlank()) null else DesktopAccountEdits(
            scope, shelf.editDirectory, catalog.api, ClientAuthSession(credential, user), revision,
            active = { sessionRevision == revision && token == credential && viewer == user.id },
            online = { context.canUseSite() }, connected = catalog.connected,
            cached = { id -> knownMarks[id] },
            markChanged = { id, visible, confirmed -> markChanged(revision, id, visible, confirmed) },
            ratingChanged = { id, rating ->
                titleCache.clear()
                ratingChanged(revision, id, rating, details?.info?.rating)
            },
            invalidate = { libraryChanged(revision) },
            saveFailed = { message = text(R.string.account_edit_failed) },
        )
    }

    private fun marksViewer() = CardMarksViewer(profile?.id, sessionRevision, offline = forcedOfflineMode)
    private val cardMarks = ClientCardMarks(
        viewer = ::marksViewer,
        onSnapshot = ::reflectMarks,
        onIndexAccepted = { _, marks, newer -> accountEdits?.marks?.reconcileIndex(Unit, marks, newer) },
        fetchMarks = { id ->
            val session = checkNotNull(token)
            withContext(Dispatchers.IO) { catalog.api.accountMarks(id, session) }
        },
    )
    val libraryTitles get() = libraryPages.snapshot ?: LibraryTitles()
    private fun newLibraryPages() = LibraryTabPages(context = context, onIndex = cardMarks::beginIndex)
    var libraryPages = newLibraryPages()
        private set
    private var libraryPositions = mutableMapOf<String, LibraryGridPosition>()
    private val libraryGrids = mutableMapOf<LibrarySection, LibraryGridViewport>()
    val libraryViewport get() = libraryGrids[library.section]?.takeIf { list == CatalogTarget.Library && grid === it.grid }
    private val viewer get() = profile?.id ?: 0L
    private val historySession = GuestHistorySession()
    private var historyGeneration = 0L
    var guestOffer by mutableStateOf<LocalWatchHistoryMergePrompt?>(null)
        private set
    val updates = updates ?: DesktopUpdates(scope, online = { online })
    val showUpdateOffer get() = updates.prompt != null && !initializing && player.session == null && !hasBlockingDialog
    val dialogs: ClientDialogs get() {
        val playing = player.session != null
        val visible = panel.takeUnless { playing }
        return ClientDialogs(
            profile, guestOffer, playing,
            settings = visible == DesktopPanel.Settings,
            profile = visible == DesktopPanel.Profile,
            content = !playing && (visible != null || localChoice != null || nextTitleSuggestion != null),
        )
    }
    val hasBlockingDialog get() = dialogs.top != null

    var historyMode by mutableStateOf(SiteHistoryMode.Disabled)
        private set
    val siteHistory get() = historyMode.receive
    var historyLoading by mutableStateOf(false)
        private set
    var historyError by mutableStateOf<String?>(null)
        private set
    private val historyClock = WatchHistoryRefreshState(monotonicClockMs = monotonicClockMs)
    private var localHistory = emptyList<DesktopProgress>()
    private val siteVideoIds = mutableMapOf<Long, MutableSet<Long>>()
    val sync get() = historyMode.send
    var history by mutableStateOf(emptyList<DesktopProgress>())
        private set
    private var episodesByTitle by mutableStateOf(emptyMap<Long, List<PlaybackProgress>>())
    fun episodeHistory(animeId: Long): List<PlaybackProgress> {
        val history = episodesByTitle[animeId].orEmpty()
        val local = details?.takeIf { it.offlineMode && it.info.id == animeId } ?: return history
        val known = local.info.toAnimeSummary()
        val saved = downloads.recordings.orEmpty().mapNotNull { recording ->
            if (recording.ticket?.video?.animeId != animeId) return@mapNotNull null
            val position = positions[recording.resumeKey] ?: return@mapNotNull null
            recording.progressEntry(position, known)?.asProgress()
        }
        return (history + saved).distinctLatestByEpisode()
    }

    private fun showHistory(snapshot: DesktopHistorySnapshot) {
        history = snapshot.titles
        episodesByTitle = snapshot.episodes
    }

    var positions by mutableStateOf(emptyMap<String, DesktopLocalPosition>())
        private set
    var localChoice by mutableStateOf<DesktopLocalChoice?>(null)
        private set
    var schedulePage by mutableStateOf<SchedulePage?>(null)
        private set
    private val scheduleRows get() = schedulePage?.listing?.source?.items
    private val requestedScheduleDate get() = schedulePage?.selection?.retainedEpochDay?.let(LocalDate::ofEpochDay)
    val scheduleDay get() = schedulePage?.selectedGroup
    val scheduleMarks get() = viewerMarks.takeIf { markSnapshot.complete }
    val scheduleScope get() = schedulePage?.listing?.access?.selected ?: ScheduleScope.All
    var query
        get() = browse.catalog.query
        set(value) { browse = browse.copy(catalog = browse.catalog.copy(query = value)) }
    val filters get() = browse.catalog.filters
    val historyQuery get() = browse.history.query
    val historyFilters get() = browse.history.filters
    private var recentQueries by mutableStateOf(RecentQueries())
    val browseControls get() = browse.controls(atHome, recentQueries)
    val searchHistory get() = browseControls.suggestions
    private var historyGrid = LazyGridState()
    private val historyBrowse = DesktopHistoryBrowse(
        scope, catalog.api, { items = it }, { message = it }, { preferences.current.watchedPolicy },
        { markSnapshot }, cardMarks, ::savedCatalogEntries,
    )
    val historyFiltering get() = historyBrowse.loading
    val historyFilterError get() = historyBrowse.error
    private val atHome get() = selected == null && (!onListPage || currentPage?.primarySection != null)
    val browsingHistory get() = browseControls.history
    var initialFilters by mutableStateOf(filters)
        private set
    var selection by mutableStateOf<SiteSelectionSession?>(null)
        private set
    private var visibleItems by mutableStateOf(emptyList<Anime>())
    private var mountedCatalog: Pair<ContentContext, BrowseCriteria>? = null
    var items: List<Anime>
        get() = selection?.page?.titles ?: schedulePage?.titles ?: visibleItems
        private set(value) { visibleItems = value }
    var paging by mutableStateOf(PagingUiState(canLoadMore = false))
        private set
    val hasMore get() = selection?.let { it.page?.nextOffset != null } ?: paging.canLoadMore
    private var fetching by mutableStateOf(false)
    var loading: Boolean
        get() = fetching || (selected == null && selection?.loading == true)
        private set(value) { fetching = value }
    private data class LoadFailure(val text: String, val append: Boolean, val schedule: Boolean = false)
    private var failure by mutableStateOf<LoadFailure?>(null)
    private val catalogVisible get() = atHome && section == BrowseSection.Catalog && list == CatalogTarget.All
    private val catalogPagingError get() = paging.error.takeIf { catalogVisible && !loading }
    val error get() = failure?.text ?: selection?.error?.takeIf { selected == null } ?: catalogPagingError
        ?: offlineLibraryNotice
    var message by mutableStateOf<String?>(null)
    var signInNotice by mutableStateOf<String?>(null)
        private set
    var grid by mutableStateOf(LazyGridState())
        private set
    var feed by mutableStateOf(PersonalFeedSession())
        private set
    var recommendations by mutableStateOf<RecommendationSession?>(null)
        private set
    private var titlePath by mutableStateOf<ClientScreenPath?>(null)
    private val titleRoute get() = titlePath?.current?.route as? AppRoute.Details
    val selected get() = titleRoute?.animeId
    var details by mutableStateOf<LoadedAnimeDetails?>(null)
        private set
    private val uiLanguage get() = preferences.uiLanguage
    private fun text(id: Int, vararg args: Any) = desktopText(uiLanguage, id, *args)
    internal val context get() = ContentContext(profile?.id, sessionRevision, preferences.current.contentLanguage, forcedOfflineMode)
    private val titleCache = ClientTitleCache<LoadedAnimeDetails> { context }
    private data class TitleViewport(
        val context: ContentContext, val details: LoadedAnimeDetails?,
        val scroll: ScrollState, val origin: DesktopAccountNavigation?,
    )
    private fun navigationEntry() = NavigationEntry(titleRoute ?: AppRoute.Home, section, filters, query, null)
    private fun currentPath() = ClientScreenPath(navigationEntry(), titlePath?.parents.orEmpty())
    private fun captureTitle() = TitleViewport(context, details, detailsScroll, titleOrigin)

    // Equal title visits can have different scroll positions and source dialogs.
    // These are attachments to the shared path. They never decide which visit is next.
    private var viewports = IdentityHashMap<NavigationEntry, TitleViewport>()
    private fun bindTitlePath(path: ClientScreenPath?) {
        titlePath = path
        if (interruptedTitle !== titleRoute) interruptedTitle = null
        val parents = path?.parents.orEmpty()
        viewports.keys.removeIf { visit -> parents.none { it === visit } }
    }

    private val reusingOwner get() = browseLayer is AppScreenKey.Details &&
        (titlePath?.parents?.firstNotNullOfOrNull { it.route.screenKey.ownerId() } ?: selected) == browseLayer.ownerId()

    val screenPath: ClientScreenPath
        get() {
            val owner = browseLayer as? AppScreenKey.Details
            val branch = if (titlePath == null && owner != null) {
                ClientScreenPath(navigationEntry().copy(route = AppRoute.Details(owner.animeId)))
            } else currentPath()
            val path = branch.above(retainedViews().mapNotNull { it.title?.path })
            val playback = player.session ?: return path
            return path.play(AppRoute.Player(playback.initial, playback.title))
        }

    var detailsScroll by mutableStateOf(ScrollState(0))
        private set
    private fun catalogSnapshot() = CatalogRouteCache(items, paging, context)

    private data class ScheduleSnapshot(
        val rows: List<ScheduleAnime>, val requested: LocalDate?,
        val scope: ScheduleScope, val grid: LazyGridState, val date: LocalDate,
    )
    private val scheduleLoader = ClientScheduleLoader(scope, { context }, monotonicClockMs, catalog::schedule, marks = cardMarks)
    private var lastSchedule: ScheduleSnapshot? = null
    val feedScheduleRows get() = todaySchedule()?.rows
    private fun todaySchedule() = lastSchedule?.takeIf { it.date == LocalDate.now() }
    private class TitleSource(
        val path: ClientScreenPath, val current: TitleViewport, val libraryDirty: Boolean,
        val viewports: IdentityHashMap<NavigationEntry, TitleViewport>,
    )
    private class LibrarySnapshot(
        val selection: LibrarySelection, val pages: LibraryTabPages, val grids: Map<LibrarySection, LibraryGridViewport>,
    )
    private class BrowseSnapshot(
        val layer: AppScreenKey, val library: LibrarySnapshot?,
        val navigation: DesktopAccountNavigation?, val section: BrowseSection, val list: CatalogTarget,
        val grid: LazyGridState, val titles: MountedCatalog<LazyGridState>?, val schedule: List<ScheduleAnime>?,
        val day: LocalDate?, val scope: ScheduleScope,
        val title: TitleSource?, val recommendations: RecommendationSession?, var feed: PersonalFeedSession?,
    )
    private fun retainedViews() = catalogPages.stack.mapNotNull {
        (catalogPages.session(it) as? DesktopVisit)?.covered
    }

    // Only the shared navigator owns page order and identity. A visit retains the
    // concrete scroll/load handles needed to resume the page that was covered.
    private inner class DesktopVisit(
        val navigation: DesktopAccountNavigation?,
        val page: ClientAccountPage? = null,
        val covered: BrowseSnapshot? = null,
    ) : CatalogPageSession {
        override fun onRevisit(removed: List<CatalogPageSession>) {
            val view = removed.firstNotNullOfOrNull { (it as? DesktopVisit)?.covered }
            if (view != null) bindView(view.section, view.list, view)
            if (page != null) navigation?.reveal(page)
            accountNavigation = navigation.takeIf { page != null }
        }

        override fun onLeave() {
            if (covered != null) bindView(covered.section, covered.list, covered)
        }
    }

    private var request: Job? = null
    private var playback: Job? = null
    private val historyOperations = LatestStateOperationCoordinator(
        serializeExecution = false, onActiveChanged = { historyLoading = it },
    )
    val playbackQualities = PlaybackQualityPreferences()
    var playbackScreenHeightPx: () -> Int? = { null }
    private var playerRevision = 0L
    private var startedRevision = -1L

    private fun playbackMark(video: VideoVariant, completed: Boolean) {
        val account = accountEdits ?: return
        val current = details?.takeIf { it.info.id == video.animeId }
        val intent = automaticPlaybackMark(
            preferences.current, video, current?.info, current?.videos.orEmpty(), completed,
            authenticated = account.active(), online = online && current?.offlineMode != true,
            edits = account.state,
        ) ?: return
        scope.launch(start = CoroutineStart.UNDISPATCHED) { account.marks.automatic(video.animeId, intent) }
    }

    var nextTitleSuggestion by mutableStateOf<NextTitleSuggestion?>(null)
        private set
    private val nextTitle = ClientNextTitle(
        scope,
        loadAnime = { id, offline ->
            if (offline) {
                downloads.savedTitles.firstOrNull { it.anime.id == id }?.prepareSavedTitle()
                    ?: throw java.io.IOException(text(R.string.viewer_title_not_saved))
            } else catalog.details(id, token)
        },
        startPlayback = { loaded, video ->
            openTitle(loaded.info.id, remember = true, resume = null, origin = null, prepared = loaded)
            play(video, 0)
        },
        onUnavailable = {}, // The finished title is already open under the native player.
        current = { video ->
            val route = titleRoute
            val loaded = details
            if (route == null || loaded == null || visibleTitle != video.animeId ||
                loaded.info.id != video.animeId || panel != null || guestOffer != null || localChoice != null
            ) null else CompletedTitle(
                route, sessionRevision to playerRevision, loaded.info, loaded.videos, loaded.offlineMode,
            )
        },
        publish = { nextTitleSuggestion = it },
        hasLocal = { downloads.downloadedEpisode(it, preferences.current.defaultQuality) != null },
        acceptsUrl = { desktopWebUri(it) != null },
    )

    fun confirmNextTitle(id: Long) = nextTitle.confirm(id)
    fun dismissNextTitle(id: Long) = nextTitle.dismiss(id)

    private val shelfUpdates = Mutex()
    private val progressUploads = Mutex()
    private val progressDelivery = ClientProgressDelivery()
    private val deviceHistory = ClientHistoryClear(
        scope, progressDelivery, historyClock, historyOperations, historySession, shelfUpdates,
    )
    var initializing by mutableStateOf(true)
        private set

    init {
        catalog.uiLanguage = uiLanguage
        catalog.api.updateContentLanguage(preferences.current.contentLanguage)
        downloads.onCompleted = export@{ owner, recording ->
            if (owner != viewer) return@export
            val session = sessionRevision
            val folder = preferences.exportFolder(profile?.id)
            val video = recording.offlineVideo() ?: return@export
            val episode = video.episodeTitle(text(R.string.ui_episode))
            val current = { sessionRevision == session && viewer == owner }
            val issue = exportCompletedDownload(
                folder, recording.displayTitle, video, { episode }, current, folder::documents,
            ) { _, temporary, active -> folder.copy(recording.file, temporary, active) }
            if (issue != null && current()) message = text(issue)
        }
        downloads.resolveVideos = { owner, episode ->
            val revision = sessionRevision
            if (owner != viewer) emptyList() else {
                val detail = catalog.details(episode.animeId, token)
                if (revision != sessionRevision || viewer != owner) emptyList()
                else detail.videos.filter(::canDownloadDesktopVideo)
            }
        }
    }

    suspend fun start() {
        accounts.start()
        initializing = false
    }

    fun monitorConnectivity(
        lifetime: CoroutineScope,
        foreground: StateFlow<Boolean>,
        changes: Flow<Unit>,
        checkSite: suspend () -> String?,
        confirmLoss: suspend () -> Unit = ClientConnectionMonitor.defaultOfflineConfirmation,
    ): Job {
        val monitor = ClientConnectionMonitor(
            appForeground = foreground,
            networkChanges = changes.onEach { accountEdits?.onNetworkChanged() },
            isNetworkAvailable = catalog.connected,
            isOffline = { forcedOfflineMode },
            checkReachableSiteBaseUrl = checkSite,
            onOffline = { changeConnection(offline = true) },
            onReconnect = { changeConnection(offline = false) },
            onChecking = { checking, available -> if (!checking && !available) accountEdits?.onNetworkChanged() },
            awaitOfflineConfirmation = confirmLoss,
        )
        connectionMonitor = monitor
        return monitor.start(lifetime)
    }

    private fun changeConnection(offline: Boolean) {
        if (offline == forcedOfflineMode) return
        if (offline) sectionBeforeOutage = currentPage?.returnSection ?: section
        val current = details
        val title = selected
        forcedOfflineMode = offline
        request?.cancel()
        loading = false
        cancelHistoryRefresh()
        pages.clear()
        titleCache.clear()
        scheduleLoader.clear()
        lastSchedule = null
        mountedLibrary = null
        libraryPages = newLibraryPages()
        accountEdits?.onNetworkChanged()
        if (offline) {
            cancelSiteSessionCheck()
            unreadRefresh?.cancel()
            nextTitle.cancel()
            progressDelivery.cancelAll()
            updates.offline()
        } else {
            updates.onReconnect()
            recheckSiteSession(sessionRevision)
            val localId = title?.takeIf { current?.offlineMode == true && interruptedTitle == null }
            val recovery = screenPath.current.route.siteRecovery(sectionBeforeOutage.takeUnless { onListPage }, localId)
            if (recovery.syncHistory) refreshHistory()
            if (recovery.reload == null) return
        }
        restoreContentAfterConnectionChange(offline, title, current)
    }

    private fun restoreContentAfterConnectionChange(offline: Boolean, title: Long?, current: LoadedAnimeDetails?) {
        when {
            title != null && current != null -> {
                if (offline) {
                    if (!current.offlineMode) interruptedTitle = titleRoute
                    val saved = downloads.savedTitles.firstOrNull { it.anime.id == title }
                    details = current.localView(saved)
                } else refreshInterruptedTitle()
            }
            title != null -> open(title, remember = false)
            list == CatalogTarget.Library -> loadLibrary(replace = true)
            mainPage == null || currentPage?.accessible(context) == false -> {
                val panelBefore = accountNavigation?.takeUnless { it.showingPage }
                select(sectionBeforeOutage)
                accountNavigation = panelBefore
            }
        }
    }

    private fun refreshInterruptedTitle() {
        val route = interruptedTitle ?: return
        if (context.offline || route !== titleRoute) return
        interruptedTitle = null
        val panelBefore = accountNavigation
        openTitle(route.animeId, remember = false, resume = null, origin = null, reload = true)
        accountNavigation = panelBefore
    }

    suspend fun login(
        user: UserProfile, session: String, remember: Boolean, expectedRevision: Long = sessionRevision,
        rememberOutgoing: Boolean = false,
    ) = accounts.login(ClientAuthSession(session, user), remember, expectedRevision, rememberOutgoing)

    fun phonePairing(rememberOutgoing: Boolean): DesktopPhonePairing {
        val revision = sessionRevision
        // The account swap removes all dialogs. The receiver still owes the phone its acknowledgement.
        return DesktopPhonePairing(scope, catalog::profile, { account, token, remember ->
            login(account, token, remember, revision, rememberOutgoing)
        })
    }

    suspend fun logout(expectedRevision: Long = sessionRevision) =
        accounts.leave(expectedRevision, rememberOutgoing = false, logout = true)

    suspend fun enterGuest(expectedRevision: Long, rememberOutgoing: Boolean = false) =
        accounts.leave(expectedRevision, rememberOutgoing, logout = false)

    suspend fun switchAccount(id: Long, expectedRevision: Long, rememberOutgoing: Boolean = false) =
        accounts.switch(id, expectedRevision, rememberOutgoing)

    suspend fun rememberCurrent(expectedRevision: Long) = accounts.remember(expectedRevision)
    suspend fun forgetAccount(id: Long, expectedRevision: Long) = accounts.forget(id, expectedRevision)
    suspend fun restoreLegacy(expectedRevision: Long) = accounts.restoreLegacy(expectedRevision)
    suspend fun forgetLegacy(expectedRevision: Long) = accounts.forget(null, expectedRevision)
    suspend fun refreshAccounts() = accounts.refresh()
    suspend fun passwordChanged(revision: Long, replacement: String?) = accounts.passwordChanged(revision, replacement)

    fun recheckSiteSession(expectedRevision: Long): Job? {
        if (expectedRevision != sessionRevision || profile == null || token == null || !online) return null
        siteSessionCheck?.takeIf { it.isActive }?.let { return it }
        return scope.launch { accounts.recheck(expectedRevision) }.also { siteSessionCheck = it }
    }

    private fun cancelSiteSessionCheck(except: Job? = null) {
        // A rejected check performs the guest transition itself.
        siteSessionCheck?.takeUnless { it === except }?.cancel()
        siteSessionCheck = null
    }

    internal fun promptSignIn(notice: String) {
        panel = DesktopPanel.Profile
        signInNotice = notice
    }

    internal suspend fun passwordApplied(next: String?, failed: Boolean) {
        if (next == null) {
            adopt(null, null)
            promptSignIn(text(R.string.viewer_password_changed_sign_in_again))
        } else {
            cancelSiteSessionCheck()
            unreadRefresh?.cancel()
            cancelHistoryRefresh()
            nextTitle.cancel()
            token = next
            sessionRevision++
            bindAccountEdits()
            titleCache.clear()
            historySession.clear()
            guestOffer = null
            if (list == CatalogTarget.Feed) feed = PersonalFeedSession(grid)
            retainedViews().forEach { source ->
                if (source.feed != null) source.feed = PersonalFeedSession(source.grid)
            }
            historyBrowse.invalidate()
            historyChanged()
            if (loading) {
                request?.cancel()
                loading = false
                reload()
            }
            refreshHistory()
            panel = null
            message = text(R.string.change_password_success)
        }
        if (failed) message = text(R.string.viewer_password_changed_saved_login_failed)
    }

    private fun <T> forActiveViewer(create: (Long, () -> String?) -> T): T? {
        val owner = profile?.id?.takeIf { it > 0 } ?: return null
        if (token.isNullOrBlank()) return null
        val revision = sessionRevision
        return create(owner) { token?.takeIf { sessionRevision == revision && viewer == owner } }
    }

    fun voteSession() = forActiveViewer { owner, credential ->
        DesktopVoteSession(owner, catalog.api, shelf.voteDirectory, token = credential)
    }

    fun reviewSession() = forActiveViewer { owner, credential -> ReviewSession(catalog.api, owner, credential) }

    fun postSession() = forActiveViewer { owner, credential -> PostSession(catalog.api, owner, credential) }

    val socialDrafts by lazy { desktopSocialDrafts(shelf.socialDirectory) }

    fun socialCopies() = DesktopSocialCopies(shelf.socialDirectory, profile?.id) {
        details?.info?.let { it.id to it.title }
    }

    fun profileEdited(revision: Long, saved: UserProfile) {
        val current = profile ?: return
        if (revision != sessionRevision || current.id != saved.id) return
        profile = current.copy(nickname = saved.nickname, avatarUrl = saved.avatarUrl, about = saved.about)
        if (rememberSession && current.nickname != saved.nickname) scope.launch {
            try {
                accounts.renamed(revision, saved)
            } catch (_: DesktopAccountProblem) {
                if (sessionRevision == revision) message = text(R.string.viewer_profile_updated_name_save_failed)
            }
        }
    }

    fun notificationsChanged(revision: Long, remaining: Int) {
        if (revision == sessionRevision) profile = profile?.copy(unreadNotifications = remaining.coerceAtLeast(0))
    }

    fun messagesRead(revision: Long) {
        val session = token ?: return
        if (revision != sessionRevision) return
        unreadRefresh?.cancel()
        unreadRefresh = scope.launch {
            val fresh = try { catalog.profile(session) }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { return@launch }
            ensureActive()
            if (sessionRevision == revision && viewer == fresh.id) {
                profile = profile?.copy(unreadMessages = fresh.unreadMessages.coerceAtLeast(0))
            }
        }
    }

    internal suspend fun adopt(
        user: UserProfile?, session: String?, restoring: Boolean = false,
        startupFailed: Boolean = false, commit: suspend () -> Unit = {},
    ) = shelfUpdates.withLock {
        val owner = user?.id ?: 0L
        val (local, mode) = withContext(Dispatchers.IO) {
            shelf.episodeRows(owner) to shelf.historyMode(owner)
        }
        val (selection, savedGrids) = withContext(Dispatchers.IO) {
            shelf.librarySelection(owner) to shelf.libraryPositions(owner).toMutableMap()
        }
        val filePositions = withContext(Dispatchers.IO) { shelf.localResume.positions(owner) }
        val restored = withContext(Dispatchers.IO) {
            ClientBrowseState().restore(preferences.search, user?.id, preferences.current.savedBrowseFilters)
        }
        val startup = ClientStartup(
            section = section, viewer = user?.id, offline = context.offline,
            interrupted = !initializing || !restoring, authFailed = startupFailed,
        )
        val feedOnLaunch = startup.prepareFeed(preferences.feed::openFeedOnLaunch) {
            section == startup.section && selected == null && mainPage == null && !hasBlockingDialog
        }
        // Stage local data before changing the remembered login. The commit checks cancellation
        // inside the vault lock. No suspension between a successful commit and the session swap.
        val caller = currentCoroutineContext()
        caller.ensureActive()
        commit()
        val destination = (visibleTitle?.takeUnless { details?.offlineMode == true }?.let(AppRoute::Details) ?: AppRoute.Home).afterViewerChange()
        activateClientViewer(
            previous = profile?.id,
            profile = user,
            activation = if (restoring) ViewerActivation.Restored else ViewerActivation.Interactive,
            history = historySession,
            readSiteHistory = mode.receive,
            retireSession = {
                cancelSiteSessionCheck(except = caller[Job])
                request?.cancel()
                unreadRefresh?.cancel()
                nextTitle.cancel()
                playback?.cancel()
                progressDelivery.cancelAll()
                cancelHistoryRefresh()
                playerRevision++
                playbackQualities.clear()
                sessionRevision++
                titleCache.clear()
                signInNotice = null
                message = null
                guestOffer = null
            },
            bindHistory = { _, _ ->
                siteVideoIds.clear()
                localHistory = local
                showHistory(desktopHistorySnapshot(local, emptyList()))
                historyClock.markLocalReady()
                historyMode = mode
                positions = filePositions
                localChoice = null
                historyBrowse.invalidate()
                recentQueries = RecentQueries()
                historyGrid = LazyGridState()
            },
            bindDownloads = { id ->
                val refreshGuest = id == null && downloads.guest
                downloads.switchViewer(id ?: 0L)
                if (refreshGuest) downloads.refresh()
            },
        ) { next, _ ->
            preferences.bindViewer(user?.id)
            auth = next
            token = session
            bindAccountEdits()
            pages.clear()
            lastSchedule = null
            scheduleLoader.clear()
            cardMarks.bindViewer()
            library = selection
            libraryPositions = savedGrids
            libraryPages = newLibraryPages()
            libraryGrids.clear()
            browse = restored.copy(section = section)
            initialFilters = filters
        }
        browseSession.restoreRecents(searchOwner())
        destination.restoreVisibleContent(
            section, contextChanged = true,
            loadSection = { home ->
                if (feedOnLaunch.finish() == ClientStartup.Feed.Open) select(home, CatalogTarget.Feed)
                else select(home)
            },
            loadTitle = { id ->
                catalogPages.reset()
                browseLayer = AppScreenKey.Home
                bindView(section, CatalogTarget.All, reopenTitle = id)
            },
        )
        refreshHistory()
    }

    private fun cancelHistoryRefresh() {
        historyClock.cancel(historyOperations, localReady = true)
        historyError = null
    }

    suspend fun changeSiteHistory(enable: Boolean, expectedRevision: Long = sessionRevision) =
        setHistoryMode(historyMode.withReceive(enable), expectedRevision)

    suspend fun changeSync(enable: Boolean, expectedRevision: Long = sessionRevision) =
        setHistoryMode(historyMode.withSend(enable), expectedRevision)

    internal suspend fun setHistoryMode(mode: SiteHistoryMode, revision: Long) = shelfUpdates.withLock {
        val owner = viewer
        if (owner == 0L || revision != sessionRevision) return@withLock
        withContext(Dispatchers.IO) { shelf.setHistoryMode(owner, mode) }
        historyBrowse.invalidate()
        if (mode != historyMode) {
            historyGeneration++
            progressDelivery.cancelAll()
        }
        historyMode = mode
        if (mode.receive) refreshHistory() else {
            historySession.clear()
            guestOffer = null
            cancelHistoryRefresh()
            siteVideoIds.clear()
            showHistory(desktopHistorySnapshot(localHistory, emptyList()))
            historyChanged()
        }
    }

    fun answerGuestHistory(offer: LocalWatchHistoryMergePrompt, accept: Boolean) {
        if (guestOffer !== offer) return
        val refresh = historySession.answer(offer, accept, siteHistory && viewer == offer.profileId && token != null)
        guestOffer = null
        if (refresh != null) {
            cancelHistoryRefresh()
            refreshHistory(manual = true, refresh = refresh)
        }
    }

    fun loadFeedHistory(force: Boolean) {
        if (force) refreshHistoryNow() else refreshHistory()
    }

    fun refreshHistoryNow() = refreshHistory(manual = true)

    private fun refreshHistory(manual: Boolean = false, refresh: GuestHistorySession.Refresh = historySession.refresh()) {
        val owner = viewer
        val session = token?.takeIf { siteHistory && online }
        val revision = sessionRevision
        historyClock.request(
            scope, historyOperations,
            mode = if (manual) HistoryRefreshMode.Manual else HistoryRefreshMode.Automatic,
            ready = true,
            current = { sessionRevision == revision && viewer == owner && refresh.isCurrent },
            canReceive = { session != null && token == session && siteHistory && online },
            onStart = {
                if (manual) historyBrowse.invalidate()
                historyError = null
            },
            onError = {
                // A failed later page must not leave the preview in place of the last complete snapshot.
                if (session != null) {
                    showHistory(desktopHistorySnapshot(localHistory, emptyList()))
                    historyChanged()
                }
                historyError = if (session == null) text(R.string.viewer_local_history_read_failed)
                    else text(R.string.viewer_history_load_failed)
                if (manual && (history.isNotEmpty() || section != BrowseSection.History)) message = historyError
            },
        ) { visit ->
            if (session == null) {
                shelfUpdates.withLock {
                    val rows = withContext(Dispatchers.IO) { shelf.readHistory(owner).effectiveRows(owner) }
                    if (!visit.lease.isCurrent) return@request
                    localHistory = rows
                    showHistory(desktopHistorySnapshot(rows, emptyList()))
                    historyChanged()
                }
                message = if (owner == 0L) text(R.string.viewer_local_history_updated_sign_in)
                else text(R.string.viewer_local_history_updated_site_disabled)
                return@request
            }
            if (!visit.startRemote()) return@request
            val generation = historyGeneration
            val base = shelfUpdates.withLock { withContext(Dispatchers.IO) { shelf.readHistory(owner) } }
            val previewAllowed = base.pending.none { it.progress == null }
            var committed: List<DesktopProgress>? = null
            var stale = false
            val refreshed = refreshAccountHistory(
                profileId = owner,
                refresh = refresh,
                active = { !stale && visit.canReceive && generation == historyGeneration },
                fetch = { current ->
                    catalog.siteHistory(session) { firstPage ->
                        // Show the latest titles while older pages are loading.
                        if (!previewAllowed || !current()) return@siteHistory
                        val preview = desktopHistorySnapshot(
                            history, episodesByTitle.values.flatten() + firstPage.filter { it.animeId > 0L },
                        )
                        if (history != preview.titles || episodesByTitle != preview.episodes) {
                            showHistory(preview)
                            historyChanged()
                        }
                    }
                },
                resolvePending = { fetched, current ->
                    // Wait outside both locks. In-flight disk writes register their delivery before unlocking.
                    shelfUpdates.withLock { }
                    progressDelivery.awaitRecorded()
                    progressUploads.withLock {
                        if (!current() || withContext(Dispatchers.IO) { shelf.readHistory(owner) } != base) {
                            stale = true
                            return@withLock ReconciledHistory(fetched)
                        }
                        val sync = AccountHistorySync(
                            mode = { historyMode },
                            save = { id, row -> id == owner && current() && catalog.api.saveWatchProgress(row, session) },
                            delete = { id, ids -> id == owner && current() && catalog.api.deleteWatchProgress(ids, session) },
                        )
                        val local = withContext(Dispatchers.IO) { base.effectiveRows(owner) }
                        sync.prepare(owner, fetched, { local.map { it.asProgress() } }, base.changes(owner, local), current)
                    }
                },
                readGuest = { withContext(Dispatchers.IO) { shelf.episodeRows(0L).map { it.asProgress() } } },
                saveGuest = { progress, current ->
                    progressUploads.withLock {
                        current() && withContext(Dispatchers.IO) {
                            catalog.api.saveWatchProgress(progress, session)
                        }
                    }
                },
                commit = { snapshot, current ->
                    shelfUpdates.withLock {
                        committed = withContext(Dispatchers.IO) {
                            shelf.commitAccountHistory(owner, base, snapshot, current)
                        }
                        committed != null
                    }
                },
                publish = { rows, prompt, _ ->
                    localHistory = checkNotNull(committed)
                    rememberSiteVideoIds(rows)
                    guestOffer = prompt
                    showHistory(desktopHistorySnapshot(localHistory, emptyList()))
                    historyClock.markRemoteSynchronized()
                    historyChanged()
                    if (manual) message = text(R.string.viewer_history_updated)
                    true
                },
            )
            if (!refreshed && visit.canReceive && generation == historyGeneration) {
                shelfUpdates.withLock {
                    val latest = withContext(Dispatchers.IO) { shelf.readHistory(owner).effectiveRows(owner) }
                    if (visit.canReceive && generation == historyGeneration) {
                        localHistory = latest
                        showHistory(desktopHistorySnapshot(latest, emptyList()))
                        historyChanged()
                    }
                }
            }
        }
    }

    private fun rememberSiteVideoIds(rows: List<PlaybackProgress>) {
        siteVideoIds.clear()
        for (row in rows) {
            if (row.videoId > 0) siteVideoIds.getOrPut(row.animeId) { mutableSetOf() }.add(row.videoId)
        }
    }

    private fun recordLocal(entry: DesktopProgress) {
        val id = entry.anime.id
        val latest = entry.withEarlierHistory(history.firstOrNull { it.anime.id == id })
        localHistory = localHistory.recordEpisode(entry)
        episodesByTitle = episodesByTitle + (id to episodeHistory(id).recordingEpisode(entry.asProgress()))
        history = history.withLatestWatch(latest) { it.anime.id }
        historyChanged()
    }

    fun saveSettings(next: AppSettings) {
        val previous = preferences.current
        val oldLanguage = uiLanguage
        preferences.save(next)
        if (!preferences.current.autoCheckUpdates) updates.dismissPrompt()
        catalog.uiLanguage = uiLanguage
        if (previous.contentLanguage != preferences.current.contentLanguage) {
            catalog.api.updateContentLanguage(preferences.current.contentLanguage)
            pages.clear()
            lastSchedule = null
            scheduleLoader.clear()
            historyBrowse.invalidate()
            libraryPages = newLibraryPages()
            if (section == BrowseSection.History) historyChanged() else reload()
        } else if (oldLanguage != uiLanguage && section == BrowseSection.Schedule && list == CatalogTarget.All) {
            scheduleRows?.let { updateSchedule(it, restoredGrid = grid) }
        }
        if (section == BrowseSection.History && historyFilters.unfinishedOnly &&
            previous.watchedPolicy != preferences.current.watchedPolicy
        ) historyBrowse.reproject()
    }

    private fun historyChanged() {
        if (section == BrowseSection.History) {
            historyBrowse.update(
                history, historyQuery, historyFilters,
                context, token,
            )
        }
        if (scheduleScope == ScheduleScope.MyWeek) scheduleRows?.let { updateSchedule(it) }
    }

    // Join the queue on the UI thread, before dispatching file work. A late playback
    // write must never run after a later clear, or publish a stale viewer snapshot.
    private fun updateShelf(owner: Long, failure: String, action: suspend () -> Unit) {
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            try { shelfUpdates.withLock { action() } }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { if (viewer == owner) message = failure }
        }
    }

    fun clearHistory(expected: ContentContext = context) {
        deviceHistory.clear(
            expected, current = { context },
            cancelEdits = { historyGeneration++ },
            eraseLocal = { profileId ->
                withContext(Dispatchers.IO) { shelf.clearHistory(profileId ?: 0L) }
                true
            },
            onFailure = { message = text(R.string.viewer_history_clear_failed) },
        ) { cleared ->
            historyBrowse.invalidate()
            historyError = null
            guestOffer = cleared.guestOffer
            siteVideoIds.clear()
            localHistory = emptyList()
            showHistory(desktopHistorySnapshot(localHistory, cleared.history.latest))
            positions = cleared.filePositions
            localChoice = null
            historyChanged()
        }
    }

    fun setEpisodesWatched(requested: List<VideoVariant>, watched: Boolean) {
        val title = details ?: return
        val commands = ClientHistoryCommands(context, historyMode)
        val edit = commands.episodes(selected, title.info, title.videos, requested, watched) ?: return
        val generation = historyGeneration
        val id = edit.title.id
        progressDelivery.cancel(id)
        fun current() = generation == historyGeneration && commands.isCurrent(context, historyMode)
        updateShelf(edit.viewer, text(R.string.viewer_watched_mark_failed)) {
            if (!current()) return@updateShelf
            cancelHistoryRefresh()
            val existing = episodeHistory(id)
            edit.apply(
                existing, ::current,
                persist = { targets, value ->
                    shelf.setEpisodesWatched(edit.viewer, edit.title.toAnimeSummary(), existing, targets, value)?.let {
                        it to shelf.episodeRows(edit.viewer)
                    }
                },
                publish = { (change, local) ->
                    cancelHistoryRefresh()
                    localHistory = local
                    val remaining = episodesByTitle - id
                    val next = if (change.history.isEmpty()) remaining else remaining + (id to change.history)
                    showHistory(desktopHistorySnapshot(localHistory, next.values.flatten(), complete = true))
                    historyBrowse.invalidate()
                    historyChanged()
                },
                synchronize = { refreshHistory() },
            )
        }
    }

    fun resetTitleProgress(animeId: Long) {
        if (animeId <= 0) return
        val owner = viewer
        val commands = ClientHistoryCommands(context, historyMode)
        val revision = sessionRevision
        val generation = historyGeneration
        val session = token
        val videos = details?.takeIf { it.info.id == animeId }?.videos.orEmpty()
        fun current() = generation == historyGeneration && commands.isCurrent(context, historyMode)
        updateShelf(owner, text(R.string.viewer_watched_reset_local_failed)) {
            if (!current()) return@updateShelf
            cancelHistoryRefresh()
            progressDelivery.cancel(animeId)
            val keys = downloads.recordings.orEmpty().filter { it.ticket?.video?.animeId == animeId }
                .mapTo(mutableSetOf()) { it.resumeKey }
            var reset: PendingPlaybackChange? = null
            commands.reset(
                animeId, videos, episodeHistory(animeId), ::current,
                storedIds = { siteVideoIds[animeId].orEmpty().toList() },
                persist = { ids, send ->
                    reset = shelf.resetTitleProgress(owner, DesktopTitleReset(animeId, keys, ids), send)
                    true
                },
                publish = {
                    cancelHistoryRefresh()
                    siteVideoIds.remove(animeId)
                    episodesByTitle = episodesByTitle - animeId
                    localHistory = localHistory.filterNot { it.anime.id == animeId }
                    history = history.filterNot { it.anime.id == animeId }
                    positions = positions - keys
                    localChoice = localChoice?.takeUnless { it.file.resumeKey in keys }
                    historyBrowse.invalidate()
                    historyChanged()
                },
                synchronize = {
                    if (session != null) reset?.let { deleteTitleProgress(it, session, revision, generation) }
                },
            )
        }
    }

    private fun deleteTitleProgress(reset: PendingPlaybackChange, session: String, revision: Long, generation: Long) {
        fun current() = historyGeneration == generation && sessionRevision == revision && token == session && siteHistory && online
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            progressUploads.withLock {
                if (!current()) return@withLock
                val deleted = try {
                    if (withContext(Dispatchers.IO) { reset !in shelf.pending(reset.profileId) }) return@withLock
                    sendHistoryReset(
                        reset, ::current,
                        delete = { _, ids -> catalog.api.deleteWatchProgress(ids, session) },
                        markSent = { withContext(Dispatchers.IO) { shelf.markSent(it) } },
                    )
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) { false }
                if (!deleted && current()) {
                    message = text(R.string.viewer_reset_unconfirmed)
                }
            }
        }
    }

    private fun searchOwner() = SearchOwner(profile?.id, sessionRevision)

    private fun showCatalogCriteria(criteria: BrowseCriteria, filtersChanged: Boolean) {
        if (filtersChanged) preferences.search.persistCatalogFilters(
            profile?.id, criteria.filters, preferences.current, preferences::save,
        )
        browse = browse.copy(catalog = criteria)
    }

    private val browseSession: ClientBrowseSession = ClientBrowseSession(
        scope = scope,
        storage = preferences.search,
        location = { BrowseLocation(browse, atHome, searchOwner(), context.offline) },
        showHistory = { criteria, _ -> updateHistoryCriteria(criteria) },
        showCatalog = ::showCatalogCriteria,
        requestCatalog = {
            if (currentPage?.primarySection == BrowseSection.Catalog && list == CatalogTarget.All) {
                bindView(BrowseSection.Catalog, CatalogTarget.All)
            } else select(BrowseSection.Catalog)
        },
        cancelCatalogSearch = { pages.cancelSearch() },
        showOffline = { message = text(R.string.viewer_site_offline) },
        updateRecents = { owner, transform ->
            if (searchOwner() == owner) recentQueries = transform(recentQueries)
        },
    )

    fun editSearchHistory(query: String, catalog: Boolean, restoreAt: Int?) =
        browseSession.editRecent(query, catalog, restoreAt)

    fun applySearch(value: String) = browseSession.search(value.trim(), submit = true)

    private fun updateHistoryCriteria(criteria: BrowseCriteria) {
        panel = null
        if (browse.history == criteria && historyFilterError == null) return
        browse = browse.copy(history = criteria)
        historyGrid = LazyGridState()
        grid = historyGrid
        items = emptyList()
        historyChanged()
    }

    fun openFilters(initial: BrowseFilters = browseControls.criteria.filters) {
        initialFilters = initial
        panel = DesktopPanel.Filters
    }

    fun applyFilters(value: BrowseFilters) = browseSession.filters(value)

    fun select(next: BrowseSection, mode: CatalogTarget = CatalogTarget.All) = browseSession.select(next) enter@{ target ->
        if (mode != CatalogTarget.All && !CatalogEntry(null, mode).accessible(context)) return@enter
        catalogPages.reset()
        browseLayer = AppScreenKey.Home
        if (mode != CatalogTarget.All) {
            catalogPages.owner = browseLayer
            catalogPages.open(mode)
        }
        bindView(target, mode)
    }

    private fun accountHost(
        panel: DesktopPanel = DesktopPanel.Profile,
        source: DesktopAccountNavigation? = null,
        onEmpty: (() -> Unit)? = null,
    ) = DesktopAccountNavigation(panel, source, ::enterAccountPage, ::leaveAccountPage, onEmpty)

    private fun enterAccountPage(navigation: DesktopAccountNavigation, page: ClientAccountPage): Boolean {
        if (navigation !== accountNavigation) return false
        val route = page.catalogRoute ?: return false
        catalogPages.owner = screen
        if (page is ClientAccountPage.Library) {
            openBrowsePage(navigation, route.entry(screen.ownerId(), navigation.origin))
            return false
        }
        return catalogPages.open(route, navigation.origin, session = DesktopVisit(navigation, page), titles = page.titleList)
    }

    private fun leaveAccountPage(navigation: DesktopAccountNavigation, page: ClientAccountPage) {
        if (mainAccount !== navigation || mainPage !== page) return
        currentPage?.let { catalogPages.close(it) {} }
    }

    fun openFeedCollection(id: Long) {
        if (id <= 0L || list != CatalogTarget.Feed || selected != null || accountNavigation != null) return
        val navigation = accountHost(onEmpty = { accountNavigation = null })
        accountNavigation = navigation
        navigation.show(ClientAccountPage.LinkedCollection(id, feed))
    }

    fun openFeedSection(section: FeedSection) {
        if (list != CatalogTarget.Feed || selected != null || accountNavigation != null) return
        val entry = section.destination(screen.ownerId(), profile?.id, this.section)
        when (entry?.target) {
            null -> panel = DesktopPanel.Profile
            CatalogTarget.Collections -> {
                val navigation = accountHost(onEmpty = { accountNavigation = null })
                accountNavigation = navigation
                navigation.show(ClientAccountPage.PublicCollections())
            }
            else -> openBrowsePage(null, entry)
        }
    }

    fun openSiteList(navigation: DesktopAccountNavigation, mode: CatalogTarget) {
        if (accountNavigation !== navigation) return
        when (navigation.panel) {
            DesktopPanel.Profile -> {
                val area = ProfileArea.Library
                if (!area.availableFor(profile?.id) || mode != ClientCatalogRoute.profile(area)?.target) return
                navigation.preferredProfileEntry = checkNotNull(area.menuEntry)
            }
            DesktopPanel.Shortcuts -> {
                if (mode.menu == null) return
                mode.menu?.publicArea?.let { area ->
                    navigation.show(area.accountPage(profile?.id))
                    return
                }
            }
            else -> return
        }
        val origin = if (navigation.panel == DesktopPanel.Profile) CatalogOrigin.Profile else CatalogOrigin.Menu
        openBrowsePage(navigation, CatalogEntry(screen.ownerId(), mode, origin = origin))
    }

    fun startDownload(plan: DownloadPlan, videos: List<VideoVariant>) {
        if (visibleTitle != plan.animeId || details?.offlineMode != false || context.offline) return
        val status = downloads.enqueuePlan(plan, videos).value
        // A plan includes unavailable episodes, existing results and refused queue entries.
        val count = status.total - status.failed - status.paused - status.completed - status.cancelled
        message = when (count) {
            0 -> text(R.string.download_none_queued)
            1 -> text(R.string.download_one_queued)
            else -> text(R.string.download_batch_queued, count)
        }
        if (count == 0) return
        browseSession.cancelSearch()
        openBrowsePage(null, CatalogEntry(
            owner = screen.ownerId(), target = CatalogTarget.All, id = plan.animeId,
            primarySection = BrowseSection.Downloads, returnSection = section,
        ))
    }

    fun openTitleCatalog(animeId: Long, filters: BrowseFilters) {
        if (visibleTitle != animeId || details?.offlineMode == true) return
        val transition = navigationEntry().enterTitleCatalog(animeId, filters, context) ?: return
        browseSession.cancelSearch()
        openBrowsePage(null, transition.pageFor(screen), transition)
    }

    fun openBrowsePage(
        navigation: DesktopAccountNavigation?, entry: CatalogEntry, titleFilter: TitleCatalogTransition? = null,
    ) {
        if (accountNavigation !== navigation || entry.owner != screen.ownerId()) return
        if (!entry.accessible(context)) return
        val titles = if (list == CatalogTarget.Library &&
            (!loading || items.isNotEmpty()) && error == null)
            MountedCatalog(catalogSnapshot(), grid) else null
        val title = titlePath?.let { TitleSource(currentPath(), captureTitle(), libraryDirty, viewports) }
        val libraryView = if (list == CatalogTarget.Library) LibrarySnapshot(library, libraryPages, libraryGrids.toMap()) else null
        val covered = BrowseSnapshot(browseLayer, libraryView, navigation, section, list, grid, titles, scheduleRows,
            requestedScheduleDate, scheduleScope, title, recommendations,
            feed.takeIf { list == CatalogTarget.Feed })
        val layer = screen
        catalogPages.owner = layer
        val opened = catalogPages.open(entry, session = DesktopVisit(navigation, covered = covered))
        if (opened || titleFilter != null) {
            // Capture the covered page before committing the new criteria. A link from
            // the same owner can also replace its already mounted filtered catalog.
            if (titleFilter != null) showCatalogCriteria(titleFilter.destination.catalogCriteria, true)
            browseLayer = layer
            bindView(entry.primarySection ?: BrowseSection.Catalog, entry.target)
        }
    }

    private fun bindView(
        next: BrowseSection, mode: CatalogTarget, source: BrowseSnapshot? = null, reopenTitle: Long? = null,
    ) {
        if (source != null) browseLayer = source.layer
        request?.cancel()
        historyBrowse.cancel()
        val title = source?.title
        if (title != null && title.current.context.profileId == context.profileId) {
            browse = browse.copy(catalog = title.path.current.catalogCriteria)
        }
        libraryDirty = title?.libraryDirty == true
        panel = null
        titleOrigin = title?.current?.origin
        browse = browse.select(next, context.offline && mode == CatalogTarget.All && currentPage == null)
        if (mode == CatalogTarget.Feed || list == CatalogTarget.Feed) {
            feed = source?.feed ?: PersonalFeedSession()
        }
        list = mode
        recommendations = if (mode == CatalogTarget.Recommendations) {
            source?.recommendations ?: RecommendationSession(
                history.asSequence().map { it.asProgress() }.recentRecommendationSource(),
                startInHeader = false,
            )
        } else null
        viewports = title?.viewports ?: IdentityHashMap()
        bindTitlePath(title?.path)
        detailsScroll = title?.current?.scroll ?: ScrollState(0)
        details = title?.current?.takeIf { it.context == context }?.details
        selection = if (mode.selection != null) {
            catalogPages.stack.lastOrNull { it.target == mode && it.owner == browseLayer.ownerId() }
                ?.let(catalogPages::selection)
        } else null
        failure = null
        loading = false
        paging = PagingUiState(canLoadMore = false)
        mountedCatalog = null
        items = emptyList()
        resetSchedule()
        val calendar = if (next == BrowseSection.Schedule) todaySchedule() else null
        val retained = source?.titles?.takeIf { it.page.context == context }
        grid = when {
            mode == CatalogTarget.Feed -> feed.grid
            mode == CatalogTarget.Recommendations -> checkNotNull(recommendations).siteGrid
            next == BrowseSection.History -> historyGrid
            mode == CatalogTarget.Library -> {
                val saved = source?.library
                libraryGrids.clear()
                if (saved != null) libraryGrids.putAll(saved.grids)
                libraryPages = saved?.pages ?: newLibraryPages()
                library = saved?.selection ?: library.restored().let { restored ->
                    currentPage?.initialLibrarySection?.let { restored.copy(section = it) } ?: restored
                }
                libraryGrid()
            }
            else -> retained?.viewport ?: LazyGridState()
        }
        // Hydrate the covered list before returning to a title in the same visit.
        val retryTitle = reopenTitle ?: selected?.takeIf { details == null }
        if (next == BrowseSection.Schedule) {
            if (source?.schedule != null) {
                updateSchedule(source.schedule, source.scope, source.grid, source.day)
            } else if (calendar != null) {
                updateSchedule(calendar.rows, calendar.scope, calendar.grid, calendar.requested)
            }
        }
        when {
            retained != null -> showCatalog(retained.page)
            mode != CatalogTarget.All -> if (retryTitle == null) loadShelf(CatalogLoad.Enter)
            next == BrowseSection.History || selected == null && retryTitle == null -> home.enter(next, context.offline)
        }
        if (retryTitle != null) open(retryTitle, remember = false)
        if (source != null) {
            grid = source.grid
            accountNavigation = source.navigation
        }
    }

    fun reload() {
        if (context.offline) connectionMonitor?.retryConnection()
        accountEdits?.retry()
        if (mainPage != null) return
        val current = selected
        when {
            current != null && details?.offlineMode == true -> {
                if (list == CatalogTarget.Library && items.any { it.id == current }) {
                    if (!loading) openTitle(current, remember = false, resume = null, origin = null, reload = true)
                    return
                }
                val previous = details
                downloads.refresh {
                    if (details !== previous) return@refresh
                    val saved = downloads.savedTitles.firstOrNull { it.anime.id == current }
                    if (saved != null) showSavedTitle(saved, remember = false)
                    else {
                        back()
                        message = text(R.string.viewer_downloaded_episodes_unavailable)
                    }
                }
            }
            current != null -> if (!loading) openTitle(current, remember = false, resume = null, origin = null, reload = true)
            list == CatalogTarget.Feed -> feed.refresh()
            list == CatalogTarget.Recommendations -> recommendations?.refresh = true
            list != CatalogTarget.All -> loadShelf(CatalogLoad.Refresh)
            else -> home.refresh(section, context.offline)
        }
    }

    fun retry() {
        if (selected == null && list == CatalogTarget.Library && cachedLibraryMarks != null) return reload()
        if (selected == null && section == BrowseSection.History) {
            if (historyFilterError != null) historyChanged()
            else if (historyError != null) refreshHistoryNow()
            return
        }
        if (selected == null && selection?.error != null) return loadShelf(CatalogLoad.Refresh)
        if (catalogPagingError != null) {
            pages.retry()?.let { request = it }
            return
        }
        val failed = failure ?: return
        if (failed.append) load() else reload()
    }

    private fun fetch(append: Boolean = false, block: suspend () -> Unit) {
        request?.cancel()
        failure = null
        loading = true
        request = scope.launch {
            try { block() }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (cause: Exception) {
                if (isActive) {
                    val text = cause.message ?: text(R.string.viewer_data_load_failed)
                    if (details != null) message = text else failure = LoadFailure(text, append)
                }
            }
            finally { if (isActive) loading = false }
        }
    }

    private fun showCatalog(page: CatalogRouteCache) {
        if (list == CatalogTarget.All) mountedCatalog = page.context to browse.catalog
        items = page.animes
        paging = page.paging
    }

    fun load() {
        if (mainPage != null || selected != null || loading) return
        if (list != CatalogTarget.All) loadShelf(if (libraryDirty) CatalogLoad.Refresh else CatalogLoad.More)
        else home.more(section, atHome, context.offline)
    }

    private fun libraryGrid() = libraryGrids.getOrPut(library.section) {
        val key = library.settings.gridKey(library.section)
        LibraryGridViewport(libraryPositions[key] ?: LibraryGridPosition())
    }.grid

    fun saveLibraryPosition(viewport: LibraryGridViewport, position: LibraryGridPosition) {
        val owner = profile?.id ?: return
        if (libraryViewport !== viewport || !position.valid) return
        val key = library.settings.gridKey(library.section)
        if (libraryPositions[key] == position) return
        libraryPositions[key] = position
        updateShelf(owner, text(R.string.viewer_library_position_save_failed)) {
            withContext(Dispatchers.IO) { shelf.saveLibraryPosition(owner, key, position) }
        }
    }

    private var mountedLibrary by mutableStateOf<LibraryVisit?>(null)
    private val currentLibrary get() = mountedLibrary?.takeIf {
        it.context == context && it.pages === libraryPages && it.viewport === libraryViewport
    }
    val cachedLibraryMarks get() = currentLibrary?.saved?.marks
    val offlineLibraryPartial get() = currentLibrary?.saved?.partial == true
    val savingLibrary get() = selected == null && currentLibrary?.saving == true
    private val offlineLibraryNotice: String? get() {
        if (selected != null || loading) return null
        val saved = currentLibrary?.saved ?: return null
        return text(if (saved.partial) R.string.library_offline_partial else R.string.library_offline_copy)
    }

    // The edit queue can finish restoring after the first page, or change under a title.
    suspend fun refreshPendingLibrary() {
        val visit = currentLibrary ?: return
        val pending = accountEdits?.pending.orEmpty()
        if (selected != null || loading || visit.busy) return
        when (visit.editsChanged(pending)) {
            LibraryVisit.EditChange.None -> return
            LibraryVisit.EditChange.Refresh -> return loadLibrary(replace = true)
            LibraryVisit.EditChange.Project -> {
                fun current() = currentLibrary === visit && selected == null && !loading &&
                    pending == accountEdits?.pending.orEmpty()
                val applied = visit.project(::current) {
                    shelf.offlineLibrary.read(
                        visit.context, visit.selection, history, markSnapshot, pending, downloads.savedTitles, extra = items,
                    )
                }
                if (applied) displayLibrary(visit)
            }
        }
    }

    private fun displayLibrary(visit: LibraryVisit) {
        items = visit.page.items.readyListOrEmpty()
        paging = visit.page.paging
        val error = visit.error ?: if (visit.page.incomplete) text(R.string.library_incomplete) else null
        failure = error?.let { LoadFailure(it, append = visit.retryAppend) }
        if (visit.error == null) libraryDirty = false
    }

    private fun showLibraryPage(page: LibraryPage) = loadLibrary(replace = false, cached = page)

    private fun loadLibrary(replace: Boolean, cached: LibraryPage? = null) {
        val user = profile ?: return
        val session = ClientAuthSession(token ?: return, user)
        val viewport = libraryViewport ?: return
        val visit = currentLibrary?.takeIf { cached == null } ?: LibraryVisit(
            context, library, viewport, libraryPages, accountEdits?.pending.orEmpty(),
            initial = cached ?: if (items.isEmpty()) LibraryPage() else LibraryPage(LoadState.Ready(items), paging),
        ).also { mountedLibrary = it }
        val action = when {
            replace || visit.saved != null -> CatalogLoad.Refresh
            cached != null || visit.page.items !is LoadState.Ready -> CatalogLoad.Enter
            else -> CatalogLoad.More
        }
        if (action == CatalogLoad.More && !visit.paging().canLoadMore) return
        fun current() = visit === currentLibrary && selected == null
        suspend fun load() {
            visit.load(
                action,
                fetch = { query, offset, limit -> catalog.libraryPage(session, query, offset, limit) },
                offlineMessage = text(R.string.ui_offline_mode_unavailable),
                incompleteMessage = text(R.string.library_incomplete),
                readOffline = {
                    val titles = downloads.savedTitlesFor(user.id)
                    currentCoroutineContext().ensureActive()
                    shelf.offlineLibrary.read(
                        visit.context, visit.selection, history, markSnapshot, accountEdits?.pending.orEmpty(), titles,
                        extra = items + visit.pages.snapshot?.titles.orEmpty(),
                    )
                },
                save = { page, marks ->
                    shelf.offlineLibrary.save(visit.context, visit.selection, page, marks ?: markSnapshot.marks)
                },
                isCurrent = ::current,
                onResult = { displayLibrary(visit) },
            )
        }
        // A tab projected from the full index is immediately visible and also needs its own local copy.
        if (cached != null) scope.launch(start = CoroutineStart.UNDISPATCHED) { load() }
        else fetch(append = action == CatalogLoad.More) { load() }
    }

    fun loadShelf(action: CatalogLoad) {
        if (loading || selected != null) return
        if (currentPage?.accessible(context) == false) return
        if (list == CatalogTarget.Library) return loadLibrary(action == CatalogLoad.Refresh)
        if (!context.canUseSite()) return
        selection?.load(scope, action) { query -> catalog.siteTitles(query, token) }?.let { request = it }
    }

    internal suspend fun savedCatalogEntries(): List<OfflineAnimeEntry> {
        val session = context
        val titles = downloads.savedTitlesFor(viewer)
        if (session != context) return emptyList()
        val known = history
        return withContext(Dispatchers.Default) { titles.asCatalogEntries(known) }
    }

    private fun catalogView(): ClientCatalogView {
        // An empty result is a loaded page. Other tabs and nested grids share the same viewport.
        val ready = mountedCatalog == (context to browse.catalog)
        val rows = if (ready) LoadState.Ready(items) else LoadState.Loading
        return ClientCatalogView(context, browse.catalog, AnimePageState(rows, paging), visible = catalogVisible)
    }

    private val pages = ClientCatalogLoader(
        scope = scope,
        current = ::catalogView,
        fetch = { catalog.loadPage(it, token, context.profileId, ::savedCatalogEntries) },
        pending = { _, pending ->
            failure = null
            // This host detaches the request when a title covers the list.
            // Keep the committed cursor while loading so Back can resume it.
            loading = true
            items = pending.items.readyListOrEmpty()
        },
        publish = { _, update, page ->
            mountedCatalog = if (update.page.items is LoadState.Ready) page.context to page.criteria else null
            paging = update.page.paging
            items = update.page.items.readyListOrEmpty()
            failure = (update.page.items as? LoadState.Error)?.let { LoadFailure(it.message, append = false) }
            true
        },
        viewport = { grid },
        restore = { _, mounted ->
            grid = mounted.viewport
            showCatalog(mounted.page)
        },
        resetPages = { catalog, search ->
            mountedCatalog = null
            if (section == BrowseSection.Catalog && list == CatalogTarget.All) {
                val reset = if (query.isEmpty()) catalog else search
                items = reset.items.readyListOrEmpty()
                paging = reset.paging
            }
        },
        afterPublish = { update -> update.notice?.let { message = text(it.messageResource()) } },
        finished = { loading = false },
    )

    private val home = ClientHomeContent(
        catalog = { action -> pages.load(action)?.let { request = it } },
        schedule = ::loadSchedule,
        history = { force ->
            if (!force) historyChanged()
            refreshHistory(manual = force)
        },
        downloads = { force, _ -> if (force) downloads.refresh() },
    )

    private fun resetSchedule() {
        schedulePage = null
    }

    private fun loadSchedule(force: Boolean) {
        val job = scheduleLoader.load(
            force, scheduleRows != null,
            errorMessage = { it.message ?: text(R.string.viewer_schedule_load_failed) },
        ) { update ->
            if (section != BrowseSection.Schedule || list != CatalogTarget.All || selected != null) return@load
            when (val replacement = update.replacement) {
                LoadState.Loading -> {
                    resetSchedule()
                    items = emptyList()
                }
                is LoadState.Ready -> updateSchedule(replacement.data)
                is LoadState.Error, null -> Unit
            }
            loading = update.loading
            if (update.error != null || failure?.schedule == true) {
                failure = update.error?.let { LoadFailure(it, append = false, schedule = true) }
            }
        }
        if (job != null) request = job
    }

    fun selectScheduleScope(scope: ScheduleScope) {
        val rows = scheduleRows ?: return
        if (loading || selected != null || scope == scheduleScope || scope !in scheduleAccess.options) return
        updateSchedule(rows, scope)
    }

    val scheduleAccess get() = schedulePage?.listing?.access ?: scheduleAccessFor(ScheduleScope.All)

    private fun scheduleAccessFor(scope: ScheduleScope) =
        ScheduleAccess(scope, profile != null, markSnapshot.ready, markSnapshot.complete)

    private fun updateSchedule(
        rows: List<ScheduleAnime>, scope: ScheduleScope = scheduleScope, restoredGrid: LazyGridState? = null,
        requested: LocalDate? = requestedScheduleDate,
    ) {
        val marks = viewerMarks
        val days = ScheduleDays(rows, ZoneId.systemDefault(), uiLanguage.locale)
        val listing = ScheduleListing(days, scheduleAccessFor(scope), marks) { broadcasts, today, zone ->
            viewerWeeklyEpisodes(
                broadcasts, today, zone, history.associate { it.anime.id to it.asProgress() },
                history.mapNotNull { row -> row.startedThrough?.let { row.anime.id to it } }.toMap(),
                marks,
            )
        }
        libraryDirty = false
        showSchedulePage(listing.page(requested?.toEpochDay()), restoredGrid)
    }

    fun selectScheduleDay(date: LocalDate) {
        if (selected != null) return
        showSchedulePage(schedulePage?.select(date) ?: return)
    }

    private fun showSchedulePage(page: SchedulePage, restoredGrid: LazyGridState? = null) {
        if (restoredGrid != null) grid = restoredGrid
        else if (page.scheduleDayKey != schedulePage?.scheduleDayKey || page.titles.size != items.size) grid.requestScrollToItem(0)
        schedulePage = page
        lastSchedule = ScheduleSnapshot(page.listing.source.items, requestedScheduleDate, scheduleScope, grid, LocalDate.now())
    }

    fun selectLibrarySection(section: LibrarySection) = applyLibrarySelection(section, library.settings)
    fun configureLibrary(settings: LibraryPreferences) = applyLibrarySelection(library.section, settings)

    private fun applyLibrarySelection(section: LibrarySection, settings: LibraryPreferences) {
        if (list != CatalogTarget.Library || selected != null || profile == null || mainPage != null) return
        val change = library.change(section, settings) ?: return
        val owner = viewer
        val next = change.selection
        if (change.resetGrid || section != library.section) {
            request?.cancel()
            loading = false
            if (change.resetGrid) {
                libraryGrids.clear()
                libraryPages.clear(keepIndex = true)
            }
            library = next
            grid = libraryGrid()
            val cached = libraryPages.cached(next)
            if (cached != null) showLibraryPage(cached) else {
                items = emptyList()
                paging = PagingUiState(canLoadMore = false)
                loadLibrary(replace = false)
            }
        } else library = next
        if (change.saveSettings || change.saveSection) {
            updateShelf(owner, text(R.string.viewer_library_settings_save_failed)) {
                withContext(Dispatchers.IO) { shelf.saveLibrarySelection(owner, next) }
            }
        }
    }

    suspend fun observeCardMarks() = cardMarks.observe(snapshotFlow { marksViewer() })

    private fun reflectMarks(snapshot: CardMarksSnapshot) {
        val previous = markSnapshot
        markSnapshot = snapshot
        if (previous == snapshot) return
        if (section == BrowseSection.Schedule && (scheduleScope != ScheduleScope.All ||
                previous.ready != snapshot.ready || previous.complete != snapshot.complete)) {
            scheduleRows?.let { updateSchedule(it) }
        }
        if (!snapshot.ready) return
        if (section == BrowseSection.History && historyFilters.unfinishedOnly && !historyFiltering) {
            historyBrowse.reproject()
        }
    }

    fun markChanged(revision: Long, id: Long, mark: UserAnimeMark, confirmed: UserAnimeMark = mark) {
        if (revision != sessionRevision) return
        cardMarks.recordMark(profile?.id ?: return, id, LoadState.Ready(mark), LoadState.Ready(confirmed))
    }

    fun libraryChanged(revision: Long) {
        if (revision != sessionRevision) return
        pages.invalidateMarks()?.let { request = it }
        historyBrowse.invalidate()
        if (section == BrowseSection.History && historyFilters.activeCount > 0) historyChanged()
        lastSchedule = null
        if (list == CatalogTarget.Library || scheduleScope != ScheduleScope.All) libraryDirty = true
    }

    fun ratingChanged(revision: Long, id: Long, rating: Int?, average: Double?) {
        val current = details ?: return
        if (revision != sessionRevision || current.info.id != id) return
        val updated = current.copy(details = current.info.copy(userRating = rating, rating = average))
        details = updated
        if (!updated.offlineMode) titleCache.save(id, context, updated)
        recommendations?.pages?.let { pages ->
            for ((source, rows) in pages.toMap()) {
                pages[source] = rows.map { if (it.id == id) it.copy(userRating = rating, rating = average) else it }
            }
        }
        pages.cache.updateRating(id, rating, average)
        if (section == BrowseSection.Schedule) {
            val rows = scheduleRows ?: return
            updateSchedule(rows.map { row ->
                if (row.anime.id == id) row.copy(anime = row.anime.copy(userRating = rating, rating = average)) else row
            })
            return
        }
        if (list == CatalogTarget.Library) {
            libraryPages.clear()
            libraryDirty = true
        }
        if (selection != null) selection?.rate(id, rating, average)
        else items = items.map { if (it.id == id) it.copy(userRating = rating, rating = average) else it }
    }

    fun openTitleMaterial(page: ClientAccountPage) {
        val id = details?.info?.id ?: return
        if (id > 0 && page.catalogEntry()?.id == id && accountNavigation == null) {
            val navigation = accountHost(onEmpty = ::closePanel)
            accountNavigation = navigation
            navigation.show(page)
        }
    }

    fun closePanel() {
        accountNavigation = accountNavigation?.source
    }

    fun openFromAccount(id: Long, navigation: DesktopAccountNavigation) {
        if (id <= 0 || accountNavigation !== navigation) return
        openTitle(id, remember = true, resume = null, origin = navigation)
    }

    private fun revealPageOwner(id: Long): Boolean {
        if (!catalogPages.showOwner(currentPage, id)) return false
        if (selected != id) {
            val owner = retainedViews().lastOrNull { it.title?.path?.current?.route == AppRoute.Details(id) }
                ?.title?.current?.takeIf { it.context == context }
            bindTitlePath(currentPath().openTitle(id, remember = false))
            details = owner?.details
            detailsScroll = owner?.scroll ?: ScrollState(0)
            if (details == null) open(id, remember = false)
        }
        accountNavigation = null
        return true
    }

    fun open(id: Long, remember: Boolean = true, resume: DesktopProgress? = null) =
        openTitle(id, remember, resume, origin = null)

    private fun openTitle(
        id: Long, remember: Boolean, resume: DesktopProgress?, origin: DesktopAccountNavigation?,
        prepared: LoadedAnimeDetails? = null, reload: Boolean = false,
    ) {
        if (prepared == null && remember && resume == null && revealPageOwner(id)) return
        val owner = viewer
        val opening = context
        val revision = playerRevision
        val libraryCard = if (list == CatalogTarget.Library && origin == null && resume == null &&
            (selected == null || selected == id && reload)
        ) items.firstOrNull { it.id == id } else null
        suspend fun persistedProgress(): PlaybackProgress? = shelfUpdates.withLock {
            withContext(Dispatchers.IO) {
                shelf.readHistory(owner).effectiveRows(owner, id).maxByOrNull { it.updatedAt }?.asProgress()
            }
        }
        fun canResume() = context == opening && revision == playerRevision && viewer == owner
        if (resume != null && id == resume.anime.id && downloads.downloadedEpisode(resume.asProgress()) != null) {
            val originScreen = screen
            fetch {
                val latest = persistedProgress()
                currentCoroutineContext().ensureActive()
                if (!canResume() || screen != originScreen || dialogs.top != null) return@fetch
                val recordings = downloads.recordings.orEmpty()
                val target = latest.resolveShelfResume(
                    resume.asProgress(), resume.anime, preferences.current.watchedPolicy, viewerMarks[id],
                    recordings.mapNotNull { it.ticket?.video },
                )
                val quality = playbackQualities.forAnime(id, preferences.current.defaultQuality)
                val saved = target?.let { choice ->
                    downloads.downloadedEpisode(
                        choice.video, quality, screenHeightPx = playbackScreenHeightPx(),
                    )
                }
                if (saved != null) startPlayer { playDownload(saved, target.positionMs, quality) }
                else message = text(R.string.viewer_playback_position_changed)
            }
            return
        }
        val before = currentPath()
        val path = before.openTitle(id, remember)
        if (selected != null && path.parents.lastOrNull() === before.current) {
            viewports[before.current] = captureTitle()
        }
        if (origin != null || selected != id) titleOrigin = origin
        if (selected != id) detailsScroll = ScrollState(0)
        accountNavigation = null
        fun visibleTitle(title: LoadedAnimeDetails) =
            title.forTitleAccess(opening.titleAccess(title.info.id, title.offlineMode))
        val ready = prepared?.let(::visibleTitle) ?: titleCache.open(AnimeOpenTarget(id), reload)
        bindTitlePath(path)
        if (ready != null) {
            require(ready.info.id == id)
            if (prepared != null && !ready.offlineMode) titleCache.save(id, opening, ready)
            details = ready
            if (resume == null) {
                request?.cancel()
                failure = null
                loading = false
                return
            }
        } else if (details?.info?.id != id) details = null
        fetch {
            val response = ready ?: try {
                if (opening.offline) throw java.net.SocketException()
                catalog.details(id, token)
            } catch (cause: Exception) {
                if (cause is CancellationException) throw cause
                currentCoroutineContext().ensureActive()
                if (context != opening) return@fetch
                val plan = currentPath().titleLoadFailure(id, cause)
                if (plan == TitleLoadFailure.Ignore) return@fetch
                // Refresh failures leave an already visible online title in place.
                if (details?.offlineMode == false || plan is TitleLoadFailure.Retry && !plan.offlineUnavailable) throw cause
                val saved = downloads.savedTitlesFor(owner)
                currentCoroutineContext().ensureActive()
                if (context != opening || selected != id) return@fetch
                val local = if (libraryCard != null) {
                    localLibraryTitle(libraryCard, saved)
                } else {
                    saved.firstOrNull { it.anime.id == id && it.downloadedVariants.isNotEmpty() }
                        ?.prepareSavedTitle(history.firstOrNull { it.anime.id == id }?.anime?.offlineDetails())
                }
                local ?: run {
                    val notice = text(R.string.ui_offline_mode_unavailable)
                    if (!restoreTitleSource()) {
                        if (plan !is TitleLoadFailure.RestorePrevious) {
                            failure = LoadFailure(notice, append = false)
                            return@fetch
                        }
                        screenNavigator().restore(plan.entry, plan.remainingBackStack, preserveSection = true)
                    }
                    message = notice
                    return@fetch
                }
            }
            currentCoroutineContext().ensureActive()
            if (context != opening || selected != id) return@fetch
            val loaded = ready ?: visibleTitle(response)
            if (!loaded.offlineMode && loaded.info.id == id) titleCache.save(id, opening, loaded)
            details = loaded
            if (resume != null) {
                val latest = persistedProgress()
                currentCoroutineContext().ensureActive()
                if (!canResume() || details !== loaded || selected != id || dialogs.top != null) return@fetch
                val target = latest.resolveShelfResume(
                    resume.asProgress(), loaded.info.toAnimeSummary(), preferences.current.watchedPolicy, viewerMarks[id],
                    loaded.videos,
                )
                if (target == null) message = text(R.string.viewer_previous_source_unavailable)
                else play(target.video, target.positionMs)
            }
        }
    }

    fun back(
        scrollTitle: (() -> Boolean)? = null,
        scrollHome: (() -> Boolean)? = null,
        viewport: HomeBrowseBackState = HomeBrowseBackState(section, true),
    ) {
        val home = ClientHomeBack(
            section, homeBackAction(section, query, historyQuery, context.offline),
            settled = viewport.settledAtStateSection, visual = viewport.visualSection,
        )
        val overlay = dialogs
        val path = currentPath()
        dispatchClientBack(
            hasModal = overlay.top != null,
            hasPage = onListPage,
            hasParent = path.hasParent,
            home = home,
            closeModal = {
                overlay.dismiss(::answerGuestHistory) {
                    when {
                        panel != null -> closePanel()
                        localChoice != null -> dismissLocalResume()
                        else -> nextTitleSuggestion?.let { dismissNextTitle(it.requestId) }
                    }
                    true
                }
            },
            leavePage = {
                when {
                    mainPage != null -> accountNavigation?.backFromPage()
                    currentVisit != null -> currentPage?.let { catalogPages.close(it) {} }
                    else -> select(BrowseSection.Catalog)
                }
            },
            restoreTitleSource = ::restoreTitleSource,
            scrollTitle = scrollTitle,
            scrollHome = scrollHome,
            navigateBack = { screenNavigator().back(path, historyQuery) },
        )
    }

    private fun restoreTitleSource(): Boolean {
        val title = screen as? AppScreenKey.Details ?: return false
        if (!catalogPages.restoreSource(title)) return false
        if (reusingOwner) {
            bindTitlePath(null)
            titleOrigin = null
            details = null
            detailsScroll = ScrollState(0)
        }
        accountNavigation = mainAccount
        return true
    }

    private fun screenNavigator() = ClientScreenNavigator(
        host = screenHost,
        browse = catalogView(),
        cachedCatalog = { pages.cache.find(it, context)?.page },
        snapshotContext = { visit -> viewports[visit]?.takeIf { it.details != null }?.context },
    )

    private val screenHost = object : ClientScreenHost<Unit> {
        override fun stay(route: AppRoute) = Unit
        override fun clearSearch(section: BrowseSection) = applySearch("")
        override fun selectCatalog() = select(BrowseSection.Catalog)
        override fun openTitle(animeId: Long) = open(animeId, remember = false)

        override fun restorePlayer(target: ScreenRestore, route: AppRoute.Player) =
            play(route.video, route.startPositionMs)

        override fun restoreHome(target: ScreenRestore, plan: HomeRouteRestorePlan) {
            restoreViewport(null, null)
            browse = browse.copy(catalog = plan.criteria).select(plan.restoredHomeSection, context.offline)
            if (list == CatalogTarget.All && !libraryDirty) {
                plan.pageToRestore?.let { page ->
                    pages.cache.find(plan.criteria, context)?.let { grid = it.viewport }
                    showCatalog(page)
                }
                plan.sectionToLoad?.let { home.enter(it, context.offline) }
            } else refreshUnderlyingList()
        }

        override fun returnHome(section: BrowseSection) {
            restoreViewport(null, null)
            browse = browse.select(section, context.offline)
            refreshUnderlyingList()
        }

        override fun restoreTitle(
            target: ScreenRestore, route: AppRoute.Details, reuseSnapshot: Boolean,
        ) {
            val frame = viewports[target.source]
            if (frame != null && frame.context.profileId == context.profileId) {
                browse = browse.copy(section = target.entry.homeSection, catalog = target.entry.catalogCriteria)
            }
            restoreViewport(frame, ClientScreenPath(target.entry, target.parents), reuseSnapshot)
        }
    }

    private fun restoreViewport(
        frame: TitleViewport?, path: ClientScreenPath?, reuseSnapshot: Boolean = false,
    ) {
        request?.cancel()
        failure = null
        loading = false
        val origin = titleOrigin
        titleOrigin = frame?.origin
        bindTitlePath(path)
        detailsScroll = frame?.scroll ?: ScrollState(0)
        details = frame?.details?.takeIf { reuseSnapshot }?.let {
            if (it.offlineMode) it else titleCache[it.info.id] ?: it
        }
        if (!reuseSnapshot) selected?.let { open(it, remember = false) }
        accountNavigation = origin
    }

    private fun refreshUnderlyingList() {
        if (context.offline && list == CatalogTarget.All) {
            browse = browse.select(section, offline = true)
            home.enter(section, offline = true)
            return
        }
        val rows = scheduleRows
        if (libraryDirty && rows != null) updateSchedule(rows)
        else if (libraryDirty) reload()
        else if (section == BrowseSection.Schedule || catalogVisible) home.enter(section, context.offline)
        else if (selection != null) {
            loadShelf(CatalogLoad.Enter)
        } else if (items.isEmpty() && section == BrowseSection.Catalog && recommendations == null && list != CatalogTarget.Feed) {
            reload()
        }
    }

    private fun localLibraryTitle(card: Anime, saved: List<OfflineTitle>): LoadedAnimeDetails {
        val title = saved.firstOrNull { it.anime.id == card.id }
        val metadata = card.offlineDetails()
        return title?.prepareSavedTitle(metadata) ?: LoadedAnimeDetails(metadata, emptyList(), offlineMode = true)
    }

    fun openGridTitle(id: Long) {
        if (currentLibrary?.saved != null) {
            val card = items.firstOrNull { it.id == id } ?: return
            openTitle(id, remember = true, resume = null, origin = null,
                prepared = localLibraryTitle(card, downloads.savedTitles))
            return
        }
        if (section != BrowseSection.Catalog || list != CatalogTarget.All || !paging.savedTitles) {
            open(id)
            return
        }
        if (!catalogView().showsSavedTitle(id)) return
        val saved = downloads.savedTitles.firstOrNull { it.anime.id == id }
        if (saved != null) showSavedTitle(saved, remember = true) else reload()
    }

    fun openSavedTitle(saved: OfflineTitle) {
        val current = downloads.savedTitles.firstOrNull { it.anime.id == saved.anime.id }
        if (!navigationEntry().canOpenSavedTitle(saved, current)) return
        showSavedTitle(saved, remember = true)
    }

    private fun showSavedTitle(saved: OfflineTitle, remember: Boolean) {
        val id = saved.anime.id
        val known = history.firstOrNull { it.anime.id == id }?.anime
        val local = saved.prepareSavedTitle(known?.offlineDetails())
        openTitle(id, remember, resume = null, origin = null, prepared = local)
    }

    fun chooseRecording(saved: DesktopDownloads.Recording) {
        if (!downloads.owns(saved)) return
        val at = positions[saved.resumeKey]
        if (at != null) localChoice = DesktopLocalChoice(saved, at)
        else startPlayer { playDownload(saved, 0) }
    }

    fun dismissLocalResume() { localChoice = null }

    fun confirmLocalResume(resume: Boolean) {
        val choice = localChoice ?: return
        localChoice = null
        val from = if (resume) choice.position.positionMs else 0
        startPlayer { playDownload(choice.file, from) }
    }

    private suspend fun playDownload(
        saved: DesktopDownloads.Recording, from: Long, quality: PreferredQuality? = null,
    ): Long? {
        val owner = viewer
        val revision = playerRevision
        val available = downloads.recordings.orEmpty()
        if (saved !in available) return null
        fun currentPlayer() = viewer == owner && revision == playerRevision
        val screenHeight = playbackScreenHeightPx()
        val queue = withContext(Dispatchers.IO) {
            desktopRecordingQueue(
                saved, available, quality ?: saved.ticket?.quality ?: PreferredQuality.Auto, screenHeight,
                explicitFile = quality == null,
            )
        }
        currentCoroutineContext().ensureActive()
        if (!currentPlayer()) return null
        val initialKey = queue.recordings[queue.startIndex].resumeKey
        var accepting = true
        val progress = PlaybackProgressSession(initialKey, from, hasSavedPosition = initialKey in positions)
        fun record(current: DesktopDownloads.Recording, time: Long, duration: Long) {
            if (!accepting || !currentPlayer()) return
            val key = current.resumeKey
            val position = progress.record(key, time, duration) ?: return
            val id = current.ticket?.video?.animeId
            val known = id?.let { animeId ->
                details?.takeUnless { it.offlineMode }?.info?.takeIf { it.id == animeId }?.toAnimeSummary()
                    ?: history.firstOrNull { it.anime.id == animeId }?.anime
                    ?: items.firstOrNull { it.id == animeId }
            }
            recordPlayback(
                owner, revision, current.progressEntry(position, known), current.ticket?.video,
                details?.videos.orEmpty() + available.mapNotNull { it.ticket?.video }, key, position,
            )
        }
        try {
            player.playRecordings(queue, from, ::record)
            return player.completedVideoId
        } finally {
            accepting = false
        }
    }

    fun play(video: VideoVariant, from: Long) {
        val detailsAtStart = details ?: return
        val title = detailsAtStart.info.toAnimeSummary()
        if (video.animeId != title.id) return
        val quality = playbackQualities.forAnime(title.id, preferences.current.defaultQuality)
        val manualSource = preferences.playbackSelections.read(profile?.id, title.id)?.sourceFor(video)
        if (detailsAtStart.offlineMode) {
            val local = downloads.downloadedEpisode(
                video, quality, screenHeightPx = playbackScreenHeightPx(),
            )
            if (local == null) message = text(R.string.viewer_downloaded_episode_unavailable)
            else startPlayer { playDownload(local, from, quality) }
            return
        }
        val owner = viewer
        startPlayer {
            val revision = playerRevision
            val playback = downloads.recordings.orEmpty().episodePlayback(
                video, detailsAtStart.videos, quality, manualSource, playbackScreenHeightPx(),
            )
            val queue = playback.queue
            val progress = PlaybackProgressSession(queue.episodes[queue.startIndex].id, from)
            var accepting = true
            try {
                player.playEpisodes(title.title, playback, from) { current, time, duration ->
                    if (!accepting || owner != viewer || revision != playerRevision || current.animeId != title.id) {
                        return@playEpisodes
                    }
                    val position = progress.record(current.id, time, duration) ?: return@playEpisodes
                    val entry = position.shelfEntry(current, title) ?: return@playEpisodes
                    val recording = playback.files[current]
                    recordPlayback(owner, revision, entry, current, queue.episodes, recording?.resumeKey, position)
                }
            } finally {
                accepting = false
            }
            player.completedVideoId
        }
    }

    private fun recordPlayback(
        owner: Long, revision: Long, entry: DesktopProgress?, video: VideoVariant?, variants: List<VideoVariant>,
        fileKey: String? = null, position: DesktopLocalPosition? = null,
    ) {
        val generation = historyGeneration
        val mode = historyMode
        val login = sessionRevision
        if (video != null && revision == playerRevision && revision != startedRevision &&
            (entry?.positionMs ?: position?.positionMs ?: 0L) > 0L && accountEdits?.state?.loading == false
        ) {
            startedRevision = revision
            playbackMark(video, completed = false)
        }
        val targets = if (entry != null && video != null) entry.asProgress().sitePositions(video, variants) else emptyList()
        val mirrors = targets.map { it.videoId }
        updateShelf(owner, text(R.string.viewer_position_save_failed)) {
            val recorded = if (fileKey == null) {
                withContext(Dispatchers.IO) { shelf.saveOnline(owner, checkNotNull(entry), mode, mirrors) }
            } else {
                val result = withContext(Dispatchers.IO) {
                    shelf.saveLocal(owner, fileKey, checkNotNull(position), entry, mode, mirrors)
                }
                if (owner == viewer && login == sessionRevision) {
                    if (result.positions != null) positions = result.positions
                    if (result.positions == null || !result.historySaved) message = text(R.string.viewer_position_save_incomplete)
                }
                result.recorded
            }
            if (owner != viewer || login != sessionRevision || recorded == null) return@updateShelf
            recordLocal(recorded.entry)
            val change = recorded.change ?: return@updateShelf
            if (change.videoIds.isNotEmpty() && generation == historyGeneration && revision == playerRevision) {
                syncEpisode(change, token ?: return@updateShelf, login)
            }
        }
    }

    private fun syncEpisode(change: PendingPlaybackChange, session: String, login: Long) {
        val owner = change.profileId
        val generation = historyGeneration
        val sample = change.progress ?: return
        progressDelivery.record(sample, scope) { lease ->
            fun permitted(profileId: Long) = lease.isCurrent && profileId == viewer && generation == historyGeneration &&
                online && sync && token == session && sessionRevision == login
            progressUploads.withLock {
                val result = try {
                    sendPendingPosition(
                        change, ::permitted,
                        pending = {
                            withContext(Dispatchers.IO) {
                                if (shelf.syncEnabled(owner)) shelf.pending(owner) else emptyList()
                            }
                        },
                        send = { catalog.api.saveWatchProgress(it, session) },
                        markSent = { withContext(Dispatchers.IO) { shelf.markSent(it) } },
                    )
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) { PositionDelivery.Failed }
                if (result == PositionDelivery.Failed && permitted(owner)) {
                    message = text(R.string.viewer_position_save_unconfirmed)
                }
            }
        }
    }

    private fun startPlayer(block: suspend () -> Long?) {
        if (playback?.isActive == true) { message = text(R.string.viewer_player_already_open); return }
        nextTitle.cancel()
        val revision = ++playerRevision
        val origin = titleRoute
        playback = scope.launch {
            try {
                val completed = block()
                ensureActive()
                if (completed != null && revision == playerRevision && origin != null && origin === titleRoute) {
                    details?.videos?.firstOrNull { it.id == completed && it.animeId == origin.animeId }
                        ?.let { final ->
                            playbackMark(final, completed = true)
                            nextTitle.onPlaybackCompleted(final)
                        }
                }
            }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { if (revision == playerRevision) message = text(R.string.viewer_video_open_failed) }
            finally {
                if (revision == playerRevision && currentCoroutineContext().isActive) refreshInterruptedTitle()
            }
        }
    }
}
