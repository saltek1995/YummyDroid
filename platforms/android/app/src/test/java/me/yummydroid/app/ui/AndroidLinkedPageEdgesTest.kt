package me.yummydroid.app.ui

import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import androidx.activity.OnBackPressedDispatcher
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import me.yummydroid.app.AuthUiState
import me.yummydroid.app.InputAction
import me.yummydroid.app.LoadState
import me.yummydroid.app.MainActivityRequest
import me.yummydroid.app.YummyDroidUiState
import me.yummydroid.app.data.AnimeListStatistics
import me.yummydroid.app.data.AppUpdateInfo
import me.yummydroid.app.data.PreferredQuality
import me.yummydroid.app.data.UserProfile
import me.yummydroid.app.data.YummyAnimeRepository
import me.yummydroid.app.requestForAppLink
import me.yummydroid.app.siteNotification
import org.junit.Test
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowToast

@Config(sdk = [35], application = ComposeTestApplication::class, qualifiers = "w412dp-h900dp-mdpi")
class AndroidLinkedPageEdgesTest : RobolectricComposeFixture() {
    private val request = mutableStateOf<MainActivityRequest?>(null)
    private val state = MutableStateFlow(YummyDroidUiState())
    private val paths = CopyOnWriteArrayList<String>()
    private var consumed = 0
    private var closed = 0

    @Test
    fun collectionLinksReuseTheCatalogPageAndBackReturnsToTheOriginalList() {
        val pages = CatalogNavigation()
        pages.open(CatalogTarget.Collections)
        val parent = pages.stack.single()
        openLink("yummydroid://collection/25", pages = pages)
        compose.runOnIdle {
            assertNull(request.value)
            assertEquals(CatalogTarget.Collection, pages.stack.last().target)
            assertEquals(25L, pages.stack.last().id)
            request.value = requestForAppLink("yummydroid://collection/25")
        }
        compose.runOnIdle {
            assertEquals(2, consumed)
            assertEquals(2, pages.stack.size)
            pages.close(pages.stack.last()) { error("The parent list owns this page") }
            assertSame(parent, pages.stack.single())
            assertTrue(paths.isEmpty())
        }
    }

    @Test
    fun standaloneGuestCollectionOpensOneTitleAndConsumesItsLink() {
        openLink("yummydroid://collection/25") {
            """{"id":25,"title":"Summer","public":true,"animes":[{"anime_id":71,"title":"Festival"}]}"""
        }
        awaitDisplayedText("Festival")
        compose.onNodeWithContentDescription("Create collection").assertDoesNotExist()
        compose.onNodeWithText("Festival").assertHasClickAction().performClick()
        compose.runOnIdle {
            assertEquals(listOf("/collection/25"), paths.toList())
            assertEquals(1, consumed)
            assertEquals(1, closed)
            assertNull(request.value)
        }
        compose.onNodeWithText("Festival").assertDoesNotExist()
    }

    @Test
    fun offlineCollectionHasOnlyAnExplanationAndBackLeavesUnderlyingDialogsAlone() {
        val pages = CatalogNavigation()
        openLink("yummydroid://collection/25", offline = true, pages = pages)
        awaitDisplayedText("Unavailable in offline mode")
        compose.onNodeWithText("Retry").assertDoesNotExist()
        compose.runOnIdle { pressDialogBack() }
        compose.onNode(isDialog()).assertDoesNotExist()
        compose.runOnIdle {
            assertTrue(paths.isEmpty())
            assertTrue(pages.stack.isEmpty())
            assertNull(request.value)
            assertEquals(1, consumed)
            assertEquals(0, closed)
        }
    }

    @Test
    fun retryRejectsTheWrongTitleAndAnOutdatedWatchButtonCannotPlayAfterGoingOffline() {
        openLink("yummydroid://play/42?videoId=27&positionMs=61000") {
            if (paths.size == 1) """{"anime_id":43,"title":"Wrong title","videos":[]}"""
            else """{"anime_id":42,"title":"Fixture","videos":[
                {"video_id":27,"number":"2","iframe_url":"https://offline.invalid/2"}
            ]}"""
        }
        awaitDisplayedText("Could not load this episode. Please try again.")
        compose.onNodeWithText("Retry").performClick()
        awaitDisplayedText("Watch from 01:01")
        compose.onNodeWithText("Retry").assertDoesNotExist()
        val watch = compose.onNodeWithText("Watch from 01:01")
        // Connectivity can change before the parent replaces its community provider.
        compose.runOnIdle { state.value = state.value.copy(forcedOfflineMode = true) }
        watch.performClick()
        compose.runOnIdle {
            assertEquals(0, consumed)
            assertEquals(0, closed)
        }
        compose.onNodeWithText("View anime").performClick()
        compose.runOnIdle {
            assertEquals(listOf("/anime/42", "/anime/42"), paths.toList())
            assertEquals(1, consumed)
            assertEquals(1, closed)
            assertNull(request.value)
        }
    }

    private fun openLink(
        url: String,
        offline: Boolean = false,
        pages: CatalogNavigation? = null,
        respond: () -> String = { error("This link must not load a page") },
    ) {
        request.value = requestForAppLink(url)
        state.value = YummyDroidUiState(forcedOfflineMode = offline)
        val repository = YummyAnimeRepository(api = profileNavigationApi {
            paths += it.url.encodedPath
            respond()
        })
        val actions = noOpActions(repository = repository)
        val community = CommunityContext(repository, null, onCommentChanged = { _, _ -> })
        setEnglishContent(
            LocalCommunity provides community.takeUnless { offline },
            LocalCatalogNavigation provides pages,
        ) {
            LinkedContentProvider(
                request = request.value, state = state, actions = actions,
                consume = { current ->
                    val active = current === request.value
                    if (active) {
                        consumed++
                        request.value = null
                    }
                    active
                },
                play = { _, _, _ -> error("Playback must not start") },
            ) {
                LocalLinkedContent.current?.invoke { closed++ }
            }
        }
    }

    @Test
    fun openingLoginForAnotherAccountPreservesTheFormUntilTheSessionChanges() {
        val profile = UserProfile(12, "Fixture", "")
        val session = mutableStateOf(YummyDroidUiState(auth = AuthUiState(profile), forcedOfflineMode = true))
        val open = mutableStateOf(true)
        val actions = noOpActions()
        setEnglishContent {
            YummyDroidAppDialogHost(
                session.value, runtime(LocalContext.current, actions, login = open.value, changeLogin = { open.value = it }),
            )
        }
        val fields = compose.onAllNodes(hasSetTextAction())
        fields.assertCountEquals(2)
        compose.onNodeWithText("Sign in with a passkey").assertDoesNotExist()
        compose.runOnIdle {
            assertTrue(open.value)
            session.value = session.value.copy(contentSessionRevision = session.value.contentSessionRevision + 1)
        }
        fields.assertCountEquals(0)
        compose.runOnIdle { assertFalse(open.value) }
    }

    @Test
    fun offlineSettingsBackClosesOnlyTheLanguagePickerBeforeLeavingSettings() {
        val open = mutableStateOf(true)
        val actions = noOpActions()
        val offline = YummyDroidUiState(forcedOfflineMode = true, offlineEntries = LoadState.Ready(emptyList()))
        lateinit var back: OnBackPressedDispatcher
        setEnglishContent {
            back = checkNotNull(LocalOnBackPressedDispatcherOwner.current).onBackPressedDispatcher
            YummyDroidAppDialogHost(
                offline, runtime(LocalContext.current, actions, settings = open.value, changeSettings = { open.value = it }),
            )
        }
        compose.onNodeWithText("App language").performClick()
        compose.onNode(isDialog()).assertIsDisplayed()
        compose.runOnIdle { pressDialogBack() }
        compose.onNode(isDialog()).assertDoesNotExist()
        compose.onNodeWithText("App language").assertIsDisplayed()
        compose.runOnIdle {
            assertTrue(open.value)
            back.onBackPressed()
        }
        compose.onNodeWithText("Settings").assertDoesNotExist()
        compose.runOnIdle { assertFalse(open.value) }
    }

    @Test
    fun notificationTitleLinkClosesBothTheInboxAndTheProfile() {
        openProfile()
        compose.onNodeWithText("Notifications").performScrollTo().performClick()
        awaitDisplayedText("New episode")
        compose.onNodeWithText("New episode").performClick()
        compose.onNode(isDialog()).assertDoesNotExist()
        compose.runOnIdle { assertFalse(profileOpen.value) }
    }

    @Test
    fun backFromSignOutKeepsTheProfileAndExplicitConfirmationClosesIt() {
        openProfile()
        val signOut = compose.onNodeWithText("Sign out")
        signOut.performScrollTo().performClick()
        compose.onNodeWithText("Cancel").assertIsDisplayed()
        compose.runOnIdle { pressDialogBack() }
        compose.onNodeWithText("Cancel").assertDoesNotExist()
        compose.runOnIdle { assertTrue(profileOpen.value) }
        signOut.performClick()
        val confirmation = isDialog() and hasAnyDescendant(hasText("Cancel"))
        compose.onNode(hasText("Sign out") and hasAnyAncestor(confirmation)).performClick()
        compose.onNode(isDialog()).assertDoesNotExist()
        compose.runOnIdle { assertFalse(profileOpen.value) }
    }

    private val profileOpen = mutableStateOf(false)

    private fun openProfile() {
        profileOpen.value = true
        val viewer = UserProfile(12, "Fixture", "")
        val notice = siteNotification(9, "New episode", clickUrl = "/catalog/item/river-7", objectId = 0)
        val session = YummyDroidUiState(
            auth = AuthUiState(viewer), profileNotifications = LoadState.Ready(listOf(notice)),
        )
        val actions = noOpActions()
        setEnglishContent(LocalViewerId provides viewer.id) {
            YummyDroidAppDialogHost(session, runtime(LocalContext.current, actions))
        }
    }

    @Test
    fun automaticUpdateCanBeDismissedAndAnEmptyPackageAddressNeverStartsAService() {
        val info = AppUpdateInfo("9.1", "Fixture update", "", "https://offline.invalid/update", "", "")
        val pending = mutableStateOf<AppUpdateInfo?>(info)
        val actions = noOpActions()
        var dismissals = 0
        setEnglishContent {
            AppUpdateDialog(runtime(LocalContext.current, actions, update = pending.value) {
                dismissals++
                pending.value = null
            })
        }
        awaitDisplayedText("Fixture update")
        compose.runOnIdle { pressDialogBack() }
        compose.onNodeWithText("Download and update").assertDoesNotExist()
        compose.runOnIdle {
            assertEquals(1, dismissals)
            pending.value = info
        }
        compose.onNodeWithText("Download and update").performClick()
        compose.onNode(isDialog()).assertDoesNotExist()
        compose.runOnIdle {
            assertEquals(2, dismissals)
            assertNull(shadowOf(RuntimeEnvironment.getApplication()).nextStartedService)
        }
    }

    @Test
    fun aRefusedUpdateStartKeepsTheOfferOpenForRetry() {
        val info = AppUpdateInfo("9.1", "Fixture update", "", "https://offline.invalid/update", "https://offline.invalid/app.apk", "")
        val pending = mutableStateOf<AppUpdateInfo?>(info)
        val actions = noOpActions()
        var attempts = 0
        val context = object : ContextWrapper(RuntimeEnvironment.getApplication()) {
            override fun startForegroundService(service: Intent): ComponentName? {
                attempts++
                if (attempts == 1) throw IllegalStateException("Start refused")
                return null
            }
        }
        setEnglishContent {
            AppUpdateDialog(runtime(context, actions, update = pending.value) { pending.value = null })
        }
        compose.onNodeWithText("Download and update").performClick()
        awaitDisplayedText("Could not download the update")
        compose.onNodeWithText("Retry").performClick()
        awaitDisplayedText("Could not download the update")
        compose.runOnIdle {
            assertEquals(2, attempts)
            assertEquals(info, pending.value)
            pressDialogBack()
        }
        compose.onNode(isDialog()).assertDoesNotExist()
        assertNull(pending.value)
    }

    private fun runtime(
        context: Context,
        actions: YummyDroidAppActions,
        login: Boolean = false,
        changeLogin: (Boolean) -> Unit = {},
        settings: Boolean = false,
        changeSettings: (Boolean) -> Unit = {},
        update: AppUpdateInfo? = null,
        dismissUpdate: () -> Unit = {},
    ) = YummyDroidAppDialogRuntime(
        context = context, actions = actions, openProfileNotificationsRequest = 0,
        loginDialogOpen = login, profileDialogOpen = profileOpen.value, hasSubscriptionReturn = false,
        onOpenSubscribedAnime = {}, settingsDialogOpen = settings, pendingUpdate = update,
        onLoginDialogOpenChange = changeLogin, onProfileDialogOpenChange = { profileOpen.value = it },
        onSettingsDialogOpenChange = changeSettings, onAutoUpdatePromptDismissed = dismissUpdate,
    )

    @Test
    fun switchingTitlesCancelsTheOldStatisticsRequestWithoutShowingAnErrorOrRetry() {
        val title = mutableLongStateOf(42L)
        val requested = mutableListOf<Long>()
        var cancelled = false
        val load: suspend (Long) -> AnimeListStatistics = { id ->
            requested += id
            if (id == 42L) {
                try {
                    awaitCancellation()
                } finally {
                    cancelled = true
                }
            }
            AnimeListStatistics(favorites = 19L)
        }
        setEnglishContent { TitleListStatisticsDialog(title.longValue, load) {} }
        compose.runOnIdle {
            assertEquals(listOf(42L), requested)
            title.longValue = 43L
        }
        awaitDisplayedText("Favorites")
        compose.onNodeWithText("19").assertIsDisplayed()
        compose.onNodeWithText("Retry").assertDoesNotExist()
        compose.runOnIdle {
            assertTrue(cancelled)
            assertEquals(listOf(42L, 43L), requested)
        }
    }

    @Test
    fun shareUsesOnePublicTitleLinkAndHandlesAMissingAndroidChooser() {
        val launches = mutableListOf<Intent>()
        showTitle { intent ->
            if (launches.isNotEmpty()) throw ActivityNotFoundException()
            launches += intent
        }
        compose.onAllNodesWithContentDescription("Share").assertCountEquals(1)
        val share = compose.onNodeWithContentDescription("Share")
        share.performSemanticsAction(SemanticsActions.RequestFocus).assertIsFocused()
        share.performClick()
        compose.runOnIdle {
            val chooser = launches.single()
            assertEquals(Intent.ACTION_CHOOSER, chooser.action)
            val send = checkNotNull(chooser.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java))
            assertEquals(Intent.ACTION_SEND, send.action)
            assertEquals("text/plain", send.type)
            val link = send.getStringExtra(Intent.EXTRA_TEXT)
            assertEquals("https://ru.yummyani.me/catalog/item/42", link)
            assertEquals(42L, requestForAppLink(link).animeTarget?.animeId)
        }
        share.performClick()
        compose.runOnIdle {
            assertEquals("Could not open the share menu", ShadowToast.getTextOfLatestToast())
            assertEquals(1, launches.size)
        }
        share.assertHasClickAction()
    }

    private var modalHandler: ((InputAction) -> Boolean)? = null
    private var retries = 0

    @Test
    fun remoteBackCancelsResetAndReleasesInputForTheMarkRetry() {
        showTitle { error("Back must not open the chooser") }
        compose.onNodeWithContentDescription("Reset watch progress").performClick()
        compose.onNode(isDialog()).assertIsDisplayed()
        compose.runOnIdle {
            val handle = checkNotNull(modalHandler)
            assertFalse(handle(InputAction.Down))
            assertTrue(handle(InputAction.Back))
        }
        compose.onNode(isDialog()).assertDoesNotExist()
        compose.runOnIdle { assertNull(modalHandler) }
        compose.onNodeWithText("Marks unavailable").assertIsDisplayed()
        compose.onNodeWithText("Retry").performClick()
        compose.runOnIdle { assertEquals(1, retries) }
    }

    private fun showTitle(launch: (Intent) -> Unit) {
        val api = profileNavigationApi { """{"anime_id":42,"title":"Fixture"}""" }
        val details = runBlocking { api.getAnime(42) }
        val model = DetailsHeroModel(
            details = details, interactive = true, activeFocusRequestNonce = 0L,
            watchVideo = null, resumeTarget = null, downloadVideos = emptyList(),
            downloadedSummary = null, episodeSummary = "", apiEpisodeCount = 0,
            auth = AuthUiState(profile = UserProfile(12, "Fixture", "")),
            animeMark = LoadState.Error("Marks unavailable"), detailsExtras = LoadState.Loading,
            showMarkPanel = true, showHeroRating = false, defaultDownloadQuality = PreferredQuality.Auto,
            canDownload = false, hasWatchProgress = true,
        )
        val policy = resolveDetailsHeroActionPolicy(
            model.watchVideo, model.resumeTarget, model.canDownload, model.hasWatchProgress,
        )
        val actions = DetailsHeroActions(
            onOpenLogin = {}, onTitleCatalog = { _, _ -> }, onSelectListMark = {}, onToggleFavorite = {},
            onRetry = { retries++ }, onSetAnimeRating = {}, onPlayVideo = {}, onPlayVideoAt = { _, _ -> },
            onResolveSampledDownloadQualities = { _, _ -> emptyMap() }, onDownloadAllVideos = {},
            onRegisterModalInputActionHandler = { modalHandler = it }, onResetWatchProgress = {},
        )
        setEnglishContent {
            val parent = LocalContext.current
            val mode = LocalInputModeManager.current
            LaunchedEffect(mode) { mode.requestInputMode(InputMode.Keyboard) }
            val context = remember(parent) {
                object : ContextWrapper(parent) {
                    override fun startActivity(intent: Intent) = launch(intent)
                }
            }
            CompositionLocalProvider(LocalContext provides context) {
                val focus = rememberDetailsHeroActionFocus(policy, model.activeFocusRequestNonce, null)
                AndroidTitleActions(model, policy, actions, focus, fullWidth = true) {
                    error("Back must not reset history")
                }
            }
        }
    }
}
