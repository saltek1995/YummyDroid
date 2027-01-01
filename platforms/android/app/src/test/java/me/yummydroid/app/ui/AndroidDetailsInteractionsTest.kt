package me.yummydroid.app.ui

import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertHasNoClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.pressKey
import java.net.UnknownHostException
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.job
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import me.yummydroid.app.*
import me.yummydroid.app.data.Anime
import me.yummydroid.app.data.AnimeComment
import me.yummydroid.app.data.AnimeDetails
import me.yummydroid.app.data.AnimeRatingSummary
import me.yummydroid.app.data.BrowseFilters
import me.yummydroid.app.data.CaptchaRequiredException
import me.yummydroid.app.data.CatalogPageRequest
import me.yummydroid.app.data.HistoryAnimeCacheStorage
import me.yummydroid.app.data.PlaybackProgressStorage
import me.yummydroid.app.data.RatingDetails
import me.yummydroid.app.data.RelatedAnime
import me.yummydroid.app.data.RepositoryContent
import me.yummydroid.app.data.SearchHistoryStorage
import me.yummydroid.app.data.SimilarTitlesResult
import me.yummydroid.app.data.TitleRatingActions
import me.yummydroid.app.data.UserProfile
import me.yummydroid.app.data.YummyAnimeRepository
import org.junit.Test
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode

@ConscryptMode(ConscryptMode.Mode.OFF)
@Config(sdk = [35], application = ComposeTestApplication::class, qualifiers = "w1024dp-h1100dp-mdpi")
class AndroidDetailsInteractionsTest : RobolectricComposeFixture() {
    private val viewer = UserProfile(42, "Viewer", "")
    private val screen = DetailsScreenUiState()
    private val auth = mutableStateOf(AuthUiState())
    private val opened = mutableListOf<Long>()
    private val ratings = mutableListOf<Int?>()
    private var modal: ((InputAction) -> Boolean)? = null

    @Test
    fun ratingDialogCancelsWithoutWritingAndSelectingTheCurrentStarClearsIt() {
        auth.value = AuthUiState(profile = viewer)
        show(hostAnimeDetails().copy(rating = 8.4, userRating = 6))
        compose.onNodeWithContentDescription("Overall rating: 8.4. Your rating: 6").assertExists()
        val badge = compose.onNodeWithText("8.4")
        badge.performSemanticsAction(SemanticsActions.RequestFocus)
        badge.assertIsFocused().performKeyInput { pressKey(Key.Enter) }
        val star = compose.onNodeWithContentDescription("Rating 6")
        star.assertIsSelected()
        compose.runOnIdle {
            val handle = assertNotNull(modal)
            assertFalse(handle(InputAction.Right))
            assertTrue(handle(InputAction.Back))
        }
        compose.onNode(isDialog()).assertDoesNotExist()
        compose.runOnIdle {
            assertNull(modal)
            assertTrue(ratings.isEmpty())
        }
        badge.performClick()
        star.assertIsSelected().performClick()
        compose.onNode(isDialog()).assertDoesNotExist()
        compose.runOnIdle { assertEquals(listOf<Int?>(null), ratings) }
        badge.performClick()
        compose.onNodeWithContentDescription("Rating 9").performClick()
        compose.runOnIdle { assertEquals(listOf(null, 9), ratings) }
        badge.performClick()
        compose.runOnIdle { auth.value = AuthUiState() }
        compose.onNode(isDialog()).assertDoesNotExist()
        badge.assertHasNoClickAction()
        compose.runOnIdle { assertNull(modal) }
    }

    @Test
    fun posterBackReturnsToTheCardAndReleaseOrderOnlyOpensADifferentTitle() {
        val current = RelatedAnime(10, "Current film", "", 2026, null, "Film", "", "", true)
        val next = current.copy(id = 11, title = "After winter", year = 2027, rating = 7.3, relation = "Sequel", isCurrent = false)
        val details = hostAnimeDetails().copy(
            posterUrl = "file:///fixture/poster.png", relatedAnime = listOf(current, next),
            ratingDetails = RatingDetails(worldArt = 8.1, aniDub = 6.9),
        )
        show(details)
        compose.onNodeWithContentDescription("World Art").assertIsDisplayed()
        compose.onNodeWithContentDescription("Anilibria").assertIsDisplayed()
        val poster = compose.onNodeWithContentDescription(details.title)
        poster.performSemanticsAction(SemanticsActions.RequestFocus)
        poster.assertIsFocused().performKeyInput { pressKey(Key.Enter) }
        compose.onNode(hasDialogTitle(details.title)).assertIsDisplayed()
        compose.runOnIdle { assertTrue(assertNotNull(modal)(InputAction.Back)) }
        compose.onNode(isDialog()).assertDoesNotExist()
        poster.assertIsFocused()
        compose.onNodeWithText("Anime release order").performScrollTo().performClick()
        compose.onNodeWithText(current.title).performClick()
        compose.runOnIdle { assertTrue(opened.isEmpty()) }
        val sequel = compose.onNode(hasText(next.title) and hasText("Film, Sequel, 2027") and hasText("7.3"))
        sequel.performScrollTo().performClick()
        compose.runOnIdle {
            assertEquals(listOf(11L), opened)
            assertTrue(screen.relatedExpanded)
            assertEquals(detailsRelatedAnimeFocusKey(DetailsFocusBlockKey.RelatedAnime, 11), screen.retainedFocusKey)
            assertNull(modal)
        }
    }

    @Test
    fun screenshotEdgesStayInTheRowAndDownEntersSimilarTitlesAtTheFirstCard() {
        val frames = listOf("file:///fixture/first.png", "file:///fixture/second.png")
        show(hostAnimeDetails().copy(screenshots = frames), listOf(hostAnime(11), hostAnime(12)))
        val first = compose.onNodeWithContentDescription("Screenshot 1 of 2")
        val second = compose.onNodeWithContentDescription("Screenshot 2 of 2")
        first.performScrollTo().performSemanticsAction(SemanticsActions.RequestFocus)
        first.assertIsFocused().performKeyInput { pressKey(Key.DirectionLeft) }
        first.assertIsFocused().performKeyInput { pressKey(Key.DirectionRight) }
        second.assertIsFocused().performKeyInput { pressKey(Key.DirectionRight) }
        second.assertIsFocused().performKeyInput { pressKey(Key.Enter) }
        compose.onNode(hasDialogTitle("Screenshot 2 of 2")).assertIsDisplayed()
        compose.runOnIdle { assertTrue(assertNotNull(modal)(InputAction.Left)) }
        compose.onNode(hasDialogTitle("Screenshot 1 of 2")).assertIsDisplayed()
        compose.runOnIdle { assertTrue(assertNotNull(modal)(InputAction.Back)) }
        second.assertIsFocused().performKeyInput { pressKey(Key.DirectionDown) }
        val similar = compose.onNodeWithText("Anime 11")
        similar.assertIsFocused().performKeyInput { pressKey(Key.DirectionLeft) }
        similar.assertIsFocused().performKeyInput { pressKey(Key.Enter) }
        compose.runOnIdle {
            assertEquals(listOf(11L), opened)
            assertEquals(detailsAnimeRowFocusKey(DetailsFocusBlockKey.Recommendations, 11), screen.retainedFocusKey)
        }
    }

    private fun show(
        title: AnimeDetails,
        similar: List<Anime> = emptyList(),
        catalog: (Long, BrowseFilters) -> Unit = { _, _ -> error("Unexpected catalog navigation") },
    ) {
        val extras = AnimeDetailsExtras(
            similar = SimilarTitlesResult(similar), rating = AnimeRatingSummary(userRating = title.userRating),
        )
        setEnglishContent(LocalImageNetworkAllowed provides false) {
            val mode = LocalInputModeManager.current
            LaunchedEffect(mode) { mode.requestInputMode(InputMode.Keyboard) }
            DetailsScreenModern(
                YummyDroidUiState(
                    route = AppRoute.Details(title.id), auth = auth.value, details = LoadState.Ready(title),
                    detailsExtras = LoadState.Ready(extras), videos = LoadState.Ready(emptyList()),
                ),
                screen, interactive = true, activeFocusRequestNonce = 0L,
                onRefresh = {}, onOpenAnime = { opened += it }, onOpenLogin = {}, onTitleCatalog = catalog,
                onSelectVideoGroup = {}, onPlayVideo = {}, onPlayVideoAt = { _, _ -> }, onSelectAnimeListMark = {},
                onToggleFavorite = {}, onSetAnimeRating = { ratings += it }, onAddAnimeComment = {},
                onToggleVideoSubscription = {}, onResolveSampledDownloadQualities = { _, _ -> emptyMap() },
                onDownloadAllVideos = {}, onResetAnimeWatchProgress = {}, onRegisterModalInputActionHandler = { modal = it },
            )
        }
    }

    @Test
    fun yearOpensOnlyThatFilterAndBackRestoresTheCachedVisitAndOriginalSearch() {
        val links = mutableListOf<Pair<Long, BrowseFilters>>()
        show(hostAnimeDetails()) { id, filter -> links += id to filter }
        compose.onNodeWithText("2026").performClick()
        val year = BrowseFilters(fromYear = 2026, toYear = 2026)
        assertEquals(listOf(10L to year), links)
        withTitle {
            val source = state.navigationEntry()
            val (id, filter) = links.single()
            assertNotNull(details.openTitleCatalog(id, filter))
            settle()
            assertEquals(AppRoute.Home, state.route)
            assertEquals(BrowseSection.Catalog, state.homeSection)
            assertEquals(source, state.navigationBackStack.last())
            assertEquals(year, state.filters)
            assertEquals(year, state.settings.savedBrowseFilters)
            assertEquals(year, pages.single().filters)
            assertNull(pages.single().query)
            navigation.navigateBack()
            settle()
            assertEquals(source, state.navigationEntry())
            assertEquals(hostAnimeDetails(), state.details.readyDataOrNull())
            assertTrue(lookups.isEmpty())
            state = state.copy(forcedOfflineMode = true)
            assertNull(details.openTitleCatalog(id, filter))
            assertEquals(source, state.navigationEntry())
            assertEquals(listOf("Offline"), notices)
            assertEquals(1, pages.size)
        }
    }

    @Test
    fun transportFailureReturnsToTheCachedParentButARejectedTitleCanBeRetriedInPlace() = withTitle {
        val source = state.navigationEntry()
        fetch = { throw UnknownHostException() }
        details.openAnime(11)
        settle()
        assertEquals(source, state.navigationEntry())
        assertEquals(hostAnimeDetails(), state.details.readyDataOrNull())
        assertEquals(listOf("Offline"), notices)
        fetch = { error("Unavailable title") }
        details.openAnime(AnimeOpenTarget(12))
        settle()
        assertEquals(AppRoute.Details(12), state.route)
        assertEquals("Unavailable title", assertIs<LoadState.Error>(state.details).message)
        assertEquals(source, state.navigationBackStack.last())
        fetch = { hostAnimeDetails(it) }
        details.loadAnimeDetails(12)
        settle()
        assertEquals(hostAnimeDetails(12), state.details.readyDataOrNull())
        assertEquals(listOf(11L, 12L, 12L), lookups)
        assertEquals(listOf("Offline"), notices)
    }

    @Test
    fun retryingSimilarTitlesOnceKeepsTheRatingAndACommentPostedDuringTheRetry() = withTitle {
        val response = CompletableDeferred<List<Anime>>()
        val rating = AnimeRatingSummary(userRating = 8)
        state = state.copy(
            auth = AuthUiState(profile = viewer),
            detailsExtras = LoadState.Ready(AnimeDetailsExtras(similar = SimilarTitlesResult(failed = true), rating = rating)),
        )
        state = state.copy(detailsContentContext = state.contentContext())
        similar = { response.await() }
        details.retrySimilarTitles()
        details.retrySimilarTitles()
        assertNull(state.detailsExtras.readyDataOrNull()?.similar)
        val posted = AnimeComment(120, viewer.id, viewer.nickname, "", "Hello", 1, 0, 0, 0)
        send = { profile, title, text ->
            assertEquals(Triple(viewer.id, 10L, "Hello"), Triple(profile, title, text))
            posted
        }
        details.addAnimeComment("  Hello  ")
        confirmed.await()
        response.complete(listOf(hostAnime(10), hostAnime(11), hostAnime(11), hostAnime(12).copy(title = "")))
        settle()
        val extras = assertNotNull(state.detailsExtras.readyDataOrNull())
        assertEquals(listOf(10L), recommendations)
        assertEquals(listOf(hostAnime(11)), extras.recommendations)
        assertEquals(rating, extras.rating)
        assertEquals(listOf(posted), extras.comments)
        assertEquals(1L, state.details.readyDataOrNull()?.commentsCount)
        assertEquals(extras, cache[10]?.detailsExtras?.readyDataOrNull())
        assertTrue(lookups.isEmpty())
    }

    @Test
    fun commentFailureKeepsTheDraftAndVerificationCannotPostForANewViewer() = withTitle {
        state = state.copy(auth = AuthUiState(profile = viewer))
        val attempts = mutableListOf<String>()
        send = { _, _, text ->
            attempts += text
            if (attempts.size == 1) error("Comment rejected")
            throw CaptchaRequiredException("Verify")
        }
        details.addAnimeComment("Draft")
        settle()
        assertEquals(CommentSubmissionStatus.Failed, state.commentSubmission?.status)
        assertEquals("Draft", state.commentSubmission?.text)
        assertEquals(listOf("Comment rejected"), notices)
        details.addAnimeComment("Edited")
        settle()
        val retry = assertNotNull(verification)
        state = state.copy(auth = AuthUiState(profile = UserProfile(99, "Other", "")))
        retry()
        settle()
        assertEquals(listOf("Draft", "Edited"), attempts)
        assertEquals(listOf("Comment rejected"), notices)
        assertEquals(0L, state.details.readyDataOrNull()?.commentsCount)
    }

    @Test
    fun ratingVerificationRetriesTheOriginalVoteOnlyOnceAndRejectionRestoresTheLastScore() = runBlocking {
        val writes = mutableListOf<Pair<Long, Int?>>()
        val coordinator = AnimeRatingCoordinator(
            readRatings = { mapOf(10L to 6) }, ioDispatcher = Dispatchers.Unconfined,
            ratings = TitleRatingActions { id, score ->
                writes += id to score
                if (writes.size == 1) throw CaptchaRequiredException("Verify")
                error("Rating rejected")
            },
            fetchUserRating = { error("No vote was accepted") },
        )
        coordinator.restore(viewer.id)
        var state = YummyDroidUiState(
            auth = AuthUiState(profile = viewer), route = AppRoute.Details(10),
            details = LoadState.Ready(hostAnimeDetails().copy(userRating = 6)),
        )
        val errors = mutableListOf<String>()
        var verification: (suspend () -> Unit)? = null
        val runtime = AnimeRatingStateRuntime(
            scope = this, coordinator = coordinator, currentState = { state }, updateState = { state = it(state) },
            authenticatedDetailsAnimeId = { 10L }, cacheDetailsRouteState = {},
            requestCaptchaRetry = { _, action -> verification = action; true }, showErrorNotice = errors::add,
        )
        runtime.setRating(9)
        runtime.awaitPendingMutations()
        assertEquals(6, state.details.readyDataOrNull()?.userRating)
        assertTrue(errors.isEmpty())
        val retry = assertNotNull(verification)
        retry()
        runtime.awaitPendingMutations()
        retry()
        runtime.awaitPendingMutations()
        assertEquals(listOf<Pair<Long, Int?>>(10L to 9, 10L to 9), writes)
        assertEquals(listOf("Rating rejected"), errors)
        assertEquals(6, state.details.readyDataOrNull()?.userRating)
        assertEquals(LoadState.Loading, state.detailsExtras)
    }

    private fun withTitle(test: suspend TitleSession.() -> Unit) = runBlocking {
        withTimeout(10_000) { TitleSession(this).test() }
    }

    private class TitleSession(private val scope: CoroutineScope) {
        private val app = RuntimeEnvironment.getApplication()
        var state = YummyDroidUiState(
            route = AppRoute.Details(10), homeSection = BrowseSection.History, titleVisit = 2,
            filters = BrowseFilters(fromYear = 2018), searchQuery = "Original",
            details = LoadState.Ready(hostAnimeDetails()), videos = LoadState.Ready(emptyList()),
            detailsExtras = LoadState.Ready(AnimeDetailsExtras()),
        )
        var fetch: (Long) -> AnimeDetails = { error("Unexpected title lookup") }
        var similar: suspend () -> List<Anime> = { emptyList() }
        var send: suspend (Long, Long, String) -> AnimeComment? = { _, _, _ -> error("Unexpected comment") }
        var verification: (suspend () -> Unit)? = null
        val confirmed = CompletableDeferred<AnimeCommentSubmission>()
        val notices = mutableListOf<String>()
        val pages = mutableListOf<CatalogPageRequest>()
        val lookups = mutableListOf<Long>()
        val recommendations = mutableListOf<Long>()
        val cache = ClientTitleCache<DetailsRouteCache> { state.contentContext() }
        private val current = { state }
        private val update: ((YummyDroidUiState) -> YummyDroidUiState) -> Unit = { state = it(state) }
        private val filters = { value: BrowseFilters -> state.settings.copy(savedBrowseFilters = value) }
        private val retry: CaptchaRetry = { failure, action ->
            if (failure is CaptchaRequiredException) verification = action
            failure is CaptchaRequiredException
        }
        private val repository = YummyAnimeRepository(
            api = profileNavigationApi { error("Unexpected request to ${it.url.encodedPath}") },
            authStorage = GuiAuditSession.create(app),
        )
        private val progress = PlaybackProgressStorage(app)
        private val browse = BrowseContentCoordinator(
            scope, current, update, { pages += it; RepositoryContent(listOf(hostAnime(11))) }, { emptyList() }, { emptyList() },
            createWatchHistoryCoordinator(progress, HistoryAnimeCacheStorage(app), repository, ClientProgressDelivery()),
            requestCaptchaRetry = retry, historyUnavailableMessage = { "Offline" }, monotonicClockMs = { 0L },
        )
        private val authenticated = { state.auth.profile?.let { (state.route as? AppRoute.Details)?.animeId } }
        private val marks = AnimeMarkCoordinator(
            scope, current, update, repository.titleMarkActions, authenticated, retry, ::save, {}, {},
        )
        val details = AnimeDetailsStateRuntime(
            scope, progress,
            AnimeDetailsLoadCoordinator(
                fetchAnimeWithVideos = { lookups += it; RepositoryContent(fetch(it) to emptyList()) },
                fetchAnimeWithVideosByAlias = { error("Unexpected alias") },
                resolveEffectiveRating = { _, value, _ -> value }, saveAnimeSummary = {}, ioDispatcher = Dispatchers.Unconfined,
            ),
            AnimeDetailsExtrasCoordinator(
                fetchRecommendations = { recommendations += it; similar() },
                fetchRatingSummary = { AnimeRatingSummary() }, resolveEffectiveRating = { _, value, _ -> value },
            ),
            marks, VideoSubscriptionStateCoordinator(
                scope, createVideoSubscriptionCoordinator(repository), current, update, retry, {}, {}, {}, {},
            ),
            browse, LatestStateOperationCoordinator(), LatestStateOperationCoordinator(), SerialStateOperationCoordinator(),
            { profile, id, text -> send(profile, id, text) }, SerialStateOperationCoordinator(), current, update,
            filters, cache, ::saveCurrent, ::save, { _, _, _ -> }, ::restore, authenticated, retry,
            { "Offline" }, { notices += it }, onCommentConfirmed = { confirmed.complete(it) },
        )
        val navigation = NavigationStateRuntime(
            current, { state = it }, update,
            BrowseActionRuntime(scope, SearchHistoryStorage(app), current, update, browse, filters, { "Offline" }, notices::add),
            browse, cache::get, ::saveCurrent, details::loadAnimeDetails,
            { id, push -> details.openAnime(id, pushCurrent = push) }, { error("Unexpected player") },
        )

        private fun restore(entry: NavigationEntry, parents: List<NavigationEntry>, preserve: Boolean) {
            navigation.restoreNavigationEntry(entry, parents, preserve)
        }

        private fun saveCurrent() {
            (state.route as? AppRoute.Details)?.let { save(it.animeId) }
        }

        private fun save(id: Long) {
            state.toDetailsRouteCacheOrNull(id)?.let { cache.save(id, it.context, it) }
        }

        suspend fun settle() {
            while (true) {
                val work = scope.coroutineContext.job.children.toList()
                if (work.isEmpty()) return
                work.joinAll()
            }
        }
    }
}
