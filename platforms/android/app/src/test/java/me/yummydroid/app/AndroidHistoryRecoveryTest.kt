package me.yummydroid.app

import androidx.activity.ComponentActivity
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.job
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.runBlocking
import me.yummydroid.app.data.AppSettings
import me.yummydroid.app.data.CaptchaRequiredException
import me.yummydroid.app.data.ContentLanguage
import me.yummydroid.app.data.InterfaceMode
import me.yummydroid.app.data.PlaybackProgress
import me.yummydroid.app.data.PlaybackProgressStorage
import me.yummydroid.app.data.SiteHistoryMode
import me.yummydroid.app.data.UserProfile
import me.yummydroid.app.data.YummyAnimeRepository
import me.yummydroid.app.ui.AppNavigationController
import me.yummydroid.app.ui.BrowseScreen
import me.yummydroid.app.ui.CatalogTestSurface
import me.yummydroid.app.ui.CommunityContext
import me.yummydroid.app.ui.ComposeTestApplication
import me.yummydroid.app.ui.LocalAppNavigationController
import me.yummydroid.app.ui.LocalCommunity
import me.yummydroid.app.ui.LocalImageNetworkAllowed
import me.yummydroid.app.ui.LocalInterfaceMode
import me.yummydroid.app.ui.LocalOpenSiteArea
import me.yummydroid.app.ui.LocalPersonalFeedOpen
import me.yummydroid.app.ui.LocalSiteMenuReturn
import me.yummydroid.app.ui.LocalUiLanguage
import me.yummydroid.app.ui.ProfileArea
import me.yummydroid.app.ui.SiteAreaOpener
import me.yummydroid.app.ui.SiteMenuAction
import me.yummydroid.app.ui.YummyDroidApp
import me.yummydroid.app.ui.noOpActions
import me.yummydroid.app.ui.profileNavigationApi
import me.yummydroid.app.ui.rememberBrowseRootUiCoordinator
import me.yummydroid.app.ui.theme.YummyDroidTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = android.app.Application::class, sdk = [28], manifest = Config.NONE)
class AndroidHistoryRecoveryTest {
    private val storage = PlaybackProgressStorage(RuntimeEnvironment.getApplication())
    private val state = MutableStateFlow(YummyDroidUiState(auth = AuthUiState(profile = UserProfile(1, "Viewer", ""))))
    private val cache = ProfilePlaybackHistoryCache()
    private val sample = watchHistoryProgress(10, 101, updatedAtMs = 8_000)
    private val remote = watchHistoryProgress(20, 201, updatedAtMs = 4_000)
    private var retry: (suspend () -> Unit)? = null
    private var notifications = 0

    @Test
    fun verificationDuringGuestTransferDoesNotReuseConsentOrLoseEitherHistory() = runBlocking {
        storage.save(sample)
        val calls = mutableListOf<PlaybackProgress>()
        val runtime = history {
            calls += it
            throw CaptchaRequiredException("Verify transfer")
        }
        approveTransfer(runtime)
        assertEquals(listOf(sample), calls)
        checkNotNull(retry).invoke()
        coroutineContext.job.children.toList().joinAll()

        assertEquals(listOf(sample), calls)
        assertEquals(listOf(sample), storage.readForProfile(null))
        assertEquals(listOf(remote), storage.readForProfile(1))
        assertEquals(mapOf(remote.animeId to remote), state.value.historyProgress)
        assertNull(state.value.localWatchHistoryMergePrompt)
        assertFalse(state.value.playbackHistoryLoading)
    }

    @Test
    fun cancelledGuestTransferLeavesTheGuestCopyAndRequiresFreshConsent() = runBlocking {
        storage.save(sample)
        var uploads = 0
        val runtime = history {
            uploads++
            throw CancellationException("Transfer cancelled")
        }
        approveTransfer(runtime)
        assertNull(retry)
        assertFalse(state.value.playbackHistoryLoading, "A cancelled guest transfer must release the loading state")
        assertEquals(listOf(sample), storage.readForProfile(null))
        assertEquals(listOf(remote), storage.readAll())
        runtime.syncPlaybackHistoryFromSite(onManualRefresh = {})
        coroutineContext.job.children.toList().joinAll()
        assertEquals(1, uploads)
        assertNull(state.value.localWatchHistoryMergePrompt)
        assertFalse(state.value.playbackHistoryLoading)
    }

    @Test
    fun rejectedAndCancelledMirrorUploadsStayPendingUntilBothAreAccepted() = runBlocking {
        val calls = mutableListOf<Long>()
        val runtime = history { progress ->
            calls += progress.videoId
            when (calls.size) {
                2 -> false
                4 -> throw CancellationException("Interrupted")
                else -> true
            }
        }
        runtime.setHistoryMode(state.value.contentContext(), SiteHistoryMode.Synchronize)
        coroutineContext.job.children.toList().joinAll()
        storage.save(sample, videoIds = listOf(101, 102))
        val change = checkNotNull(storage.pendingPosition(1, sample))
        val viewer = storage.viewer
        suspend fun deliver() = runtime.uploadPlaybackProgressToSite(change, viewer, 0, StateOperationLease { true })

        deliver()
        assertEquals(change, storage.pendingPosition(1, sample))
        assertFailsWith<CancellationException> { deliver() }
        assertNull(retry)
        assertEquals(change, storage.pendingPosition(1, sample))
        assertTrue(cache.historyForAnime(1, sample.animeId).isEmpty())
        deliver()
        assertEquals(listOf(101L, 102L, 101L, 102L, 101L, 102L), calls)
        assertEquals(change.copy(sent = true), storage.pendingPosition(1, sample))
        assertEquals(listOf(sample), cache.historyForAnime(1, sample.animeId))
    }

    @Test
    fun failedCheckpointsNotifyOnceUntilTheSiteAcceptsAnUpdate() = runBlocking {
        var accept = false
        val runtime = history { accept }
        runtime.setHistoryMode(state.value.contentContext(), SiteHistoryMode.Synchronize)
        coroutineContext.job.children.toList().joinAll()
        suspend fun deliver(time: Long) {
            val position = sample.copy(updatedAtMs = time)
            storage.save(position, videoIds = listOf(position.videoId))
            val change = checkNotNull(storage.pendingPosition(1, position))
            runtime.uploadPlaybackProgressToSite(change, storage.viewer, 0, StateOperationLease { true })
            assertEquals(accept, storage.pendingPosition(1, position)?.sent)
        }
        deliver(10_000L)
        deliver(25_000L)
        assertEquals(1, notifications)
        accept = true
        deliver(40_000L)
        accept = false
        deliver(55_000L)
        assertEquals(2, notifications)
    }

    @Test
    fun staleClearCannotEraseANewSessionForTheSameViewer() = runBlocking {
        val runtime = history()
        val expected = state.value.contentContext()
        state.value = state.value.copy(playbackHistoryLoading = true)
        var failures = 0
        runtime.clearHistory(expected, cancelEdits = {
            storage.switchProfile(null)
            storage.switchProfile(1)
            storage.save(sample)
        }, onFailure = { failures++ })
        coroutineContext.job.children.toList().joinAll()
        assertEquals(1, failures)
        assertFalse(state.value.playbackHistoryLoading)
        assertEquals(listOf(sample), storage.readAll())
        runtime.clearHistory(expected)
        coroutineContext.job.children.toList().joinAll()
        assertTrue(storage.readAll().isEmpty())
        assertEquals(1, failures)
    }

    @Test
    fun playerWriteAtCommitTimeWinsAndManualRefreshReportsTheConflict() = runBlocking {
        val runtime = history(beforeCommit = { storage.save(sample) })
        val results = mutableListOf<Boolean>()
        runtime.syncPlaybackHistoryFromSite(onManualRefresh = { results += it })
        coroutineContext.job.children.toList().joinAll()
        assertEquals(listOf(false), results)
        assertEquals(listOf(sample), storage.readAll())
        assertEquals(mapOf(sample.animeId to sample), state.value.historyProgress)
        assertFalse(state.value.playbackHistoryLoading)
    }

    @Test
    fun perTitleRefreshKeepsNewerPlayerPositionsAndUnaffectedTitles() = runBlocking {
        storage.switchProfile(1)
        storage.replaceAll(listOf(sample, remote))
        val older = sample.copy(positionMs = 500, updatedAtMs = 2_000)
        val next = watchHistoryProgress(10, 103, episode = "2", updatedAtMs = 9_000)
        val sync = WatchHistoryProgressSync(
            readProgress = storage::readAll, saveProgressIfNewer = storage::saveIfNewer,
            readHistoryRevision = storage::readHistoryRevision,
            fetchHistoryPage = { _, _ -> error("The snapshot has already been fetched") },
            ioDispatcher = Dispatchers.Unconfined,
        )
        val revision = sync.storeRemoteAnimeHistory(10, listOf(older, next))
        assertEquals(storage.readHistoryRevision(), revision)
        assertEquals(setOf(sample, remote, next), storage.readAll().toSet())
        assertEquals(listOf(next, remote), sync.readLatestLocalProgress())
    }

    @Test
    fun endingTheSessionBeforeCommitProtectsTheNextViewersHistory() = runBlocking {
        storage.switchProfile(1)
        val coordinator = coordinator()
        val owner = storage.viewer
        val revision = checkNotNull(coordinator.storeRemoteHistory(listOf(remote)))
        val incoming = coordinator.reconcilePending(1, emptyList(), revision) { storage.viewer === owner }
        storage.switchProfile(2)
        coordinator.storeRemoteAnimeHistory(sample.animeId, listOf(sample))
        assertNull(coordinator.commitAccountHistory(1, incoming, revision) { storage.viewer === owner })
        assertEquals(listOf(sample), storage.readForProfile(2))
        assertEquals(listOf(remote), storage.readForProfile(1))
    }

    private suspend fun CoroutineScope.approveTransfer(runtime: PlaybackHistoryStateRuntime) {
        runtime.historySession.commit(null, 1, ViewerActivation.Interactive)
        runtime.syncPlaybackHistoryFromSite()
        coroutineContext.job.children.toList().joinAll()
        val offer = checkNotNull(state.value.localWatchHistoryMergePrompt)
        assertEquals(listOf(sample), offer.entries)
        runtime.answerGuestHistory(offer, accept = true)
        coroutineContext.job.children.toList().joinAll()
    }

    private fun coordinator(beforeCommit: () -> Unit = {}) =
        WatchHistoryCoordinator(
            readProgress = storage::readAll, saveProgressIfNewer = storage::saveIfNewer,
            readHistoryRevision = storage::readHistoryRevision,
            replaceHistoryIfRevision = { rows, revision ->
                beforeCommit()
                storage.replaceAllIfRevision(rows, revision)
            },
            readCachedAnime = { it.associateWith(::watchHistoryAnime) }, saveCachedAnime = {},
            fetchHistoryPage = { _, offset -> if (offset == 0) listOf(remote) else emptyList() },
            fetchAnimeSummary = ::watchHistoryAnime, ioDispatcher = Dispatchers.Unconfined,
        )

    private fun CoroutineScope.history(
        beforeCommit: () -> Unit = {},
        upload: suspend (PlaybackProgress) -> Boolean = { error("Unexpected upload") },
    ): PlaybackHistoryStateRuntime {
        storage.switchProfile(1)
        return PlaybackHistoryStateRuntime(
            this, state, storage, coordinator(beforeCommit), ClientProgressDelivery(), LatestStateOperationCoordinator(), cache,
            saveProgressToSite = { owner, progress -> assertEquals(1L, owner); upload(progress) },
            requestCaptchaRetry = { failure, action ->
                assertTrue(failure is CaptchaRequiredException)
                retry = action
                true
            },
            isActiveProfile = { it == state.value.auth.profile?.id },
            onUploadFailure = { notifications++ },
        )
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = ComposeTestApplication::class, qualifiers = "w960dp-h540dp-land-mdpi")
class AndroidShelfRecoveryTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val feed = mutableStateOf(false)
    private val opened = mutableListOf<Long>()
    private val areas = mutableListOf<ProfileArea>()
    private val browser = mutableListOf<String>()

    @Test
    fun guestMenuRoutesCommunityBrowserAndHomeWithoutAnAccount() {
        showGuestShelf()
        select("Users")
        select("News")
        select("About us")
        select("Home")
        compose.runOnIdle {
            assertEquals(listOf(ProfileArea.People, ProfileArea.News), areas)
            assertEquals(listOf("/pages/about-yummy"), browser)
            assertTrue(feed.value)
            assertTrue(opened.isEmpty())
        }
        compose.onNode(isDialog()).assertDoesNotExist()
    }

    @Test
    fun backFromGuestPicksRestoresTheStandaloneMenu() {
        showGuestShelf()
        select("Recommendations")
        awaitTitle("Site pick")
        compose.runOnIdle { compose.activity.onBackPressedDispatcher.onBackPressed() }
        choose("Top 100")
        awaitTitle("Top pick")
        compose.runOnIdle { compose.activity.onBackPressedDispatcher.onBackPressed() }
        compose.onNodeWithText("Top 100").assertIsDisplayed()
        compose.onNodeWithText("Top pick").assertDoesNotExist()
        compose.runOnIdle { assertTrue(opened.isEmpty()) }
    }

    @Test
    fun guestCanTapATopTitleAndReturnToTheListInTheApp() {
        val state = mutableStateOf(guestHome())
        var input: ((InputActionEvent) -> Boolean)? = null
        val actions = noOpActions(
            repository = guestRepository(),
            register = { input = it },
            openAnime = { id ->
                opened += id
                val home = state.value
                state.value = home.copy(route = AppRoute.Details(id), navigationBackStack = home.screenPath().push(true))
            },
            back = { state.value = backNavigationTransition(state.value, { null }, { null }).state },
        )
        compose.setContent { YummyDroidTheme { YummyDroidApp(state.value, false, false, 0, actions) } }
        select("Top 100")
        awaitTitle("Top pick")
        compose.onNodeWithText("Top pick").performClick()
        compose.runOnIdle { assertEquals(listOf(62L), opened) }
        compose.onNodeWithText("Top pick").assertDoesNotExist()
        compose.onNode(isDialog()).assertDoesNotExist()
        compose.runOnIdle {
            assertEquals(AppRoute.Details(62), state.value.route)
            assertTrue(checkNotNull(input)(InputActionEvent(InputAction.Back, followsPointerInput = true)))
        }
        awaitTitle("Top pick")
        compose.runOnIdle { assertEquals(listOf(62L), opened) }
    }

    private fun select(label: String) {
        compose.onNodeWithContentDescription("Menu").performClick()
        choose(label)
    }

    private fun choose(label: String) {
        compose.onNodeWithText(label).performScrollTo().performClick()
    }

    private fun awaitTitle(title: String) {
        compose.waitUntil(5_000) { compose.onAllNodesWithText(title).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText(title).assertIsDisplayed()
    }

    private fun guestRepository() = YummyAnimeRepository(api = profileNavigationApi { request ->
        when (request.url.encodedPath) {
            "/feed" -> """{"recommends":[{"anime_id":61,"title":"Site pick"}]}"""
            "/anime" -> """[{"anime_id":62,"title":"Top pick"}]"""
            else -> error("Unexpected request: ${request.url.encodedPath}")
        }
    })

    private fun guestHome() = YummyDroidUiState(
        settings = AppSettings(interfaceMode = InterfaceMode.Phone, contentLanguage = ContentLanguage.English),
        featured = LoadState.Ready(emptyList()),
    )

    private fun showGuestShelf() {
        val repository = guestRepository()
        val state = guestHome()
        compose.setContent {
            CompositionLocalProvider(
                LocalAppNavigationController provides remember { AppNavigationController() },
                LocalCommunity provides remember { CommunityContext(repository, null) { _, _ -> } },
                LocalOpenSiteArea provides remember { SiteAreaOpener(areas::add, browser::add) },
                LocalSiteMenuReturn provides remember { mutableStateOf<SiteMenuAction?>(null) },
                LocalPersonalFeedOpen provides feed,
                LocalInterfaceMode provides InterfaceMode.Phone,
                LocalUiLanguage provides ContentLanguage.English,
                LocalImageNetworkAllowed provides false,
            ) {
                CatalogTestSurface {
                    BrowseScreen(
                        state, rememberBrowseRootUiCoordinator(
                            rememberLazyGridState(), rememberLazyGridState(), rememberLazyGridState(),
                        ),
                        activeFocusRequestNonce = 1L, onRegisterHomeBackToTopHandler = { _, _ -> },
                        onRegisterModalInputActionHandler = {}, onQueryChange = {}, onSearchSubmitted = {},
                        onSearchHistorySelected = {}, onRefresh = {}, onRefreshFilterCatalog = {},
                        onLoadMoreAnime = {}, onBrowseSectionChange = {}, onFiltersChange = {}, onResetFilters = {},
                        onOpenSettings = {}, onOpenDownloads = {}, onClearDownloadHistory = {}, onCancelDownload = {},
                        onPauseDownload = {}, onResumeDownload = {}, onOpenLogin = {}, onOpenProfile = {},
                        onResumeFromShelf = {}, onOpenAnime = opened::add,
                    )
                }
            }
        }
    }
}
