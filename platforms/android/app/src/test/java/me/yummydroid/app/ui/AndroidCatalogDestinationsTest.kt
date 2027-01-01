package me.yummydroid.app.ui

import androidx.activity.OnBackPressedDispatcher
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.pressKey
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import me.yummydroid.app.AuthUiState
import me.yummydroid.app.LibraryPage
import me.yummydroid.app.LibrarySection
import me.yummydroid.app.LoadState
import me.yummydroid.app.PagingUiState
import me.yummydroid.app.YummyDroidUiState
import me.yummydroid.app.contentContext
import me.yummydroid.app.data.AnimeRatingSummary
import me.yummydroid.app.data.UserProfile
import me.yummydroid.app.data.YummyAnimeRepository
import me.yummydroid.app.hostAnime
import me.yummydroid.app.hostAnimeDetails
import me.yummydroid.app.librarySectionCache
import okhttp3.Request
import org.junit.Test
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@Config(qualifiers = "w800dp-h960dp-mdpi")
class AndroidCatalogDestinationsTest : RobolectricComposeFixture() {
    private val modal = YummyDroidAppModalState()
    private val navigation = CatalogNavigation(modal)
    private val menuReturn = mutableStateOf<SiteMenuAction?>(null)
    private val opened = mutableListOf<Long>()
    private val requests = CopyOnWriteArrayList<Request>()
    private val viewer = UserProfile(872, "Reader", "")

    @Test
    fun offlineProfileShortcutShowsOnlyTheSelectedListAndBackRestoresTheSameVisit() {
        val state = YummyDroidUiState(auth = AuthUiState(profile = viewer), forcedOfflineMode = true)
        val cache = RuntimeEnvironment.getApplication().librarySectionCache()
        fun save(section: LibrarySection, id: Long) {
            val page = LibraryPage(LoadState.Ready(listOf(hostAnime(id))), PagingUiState(canLoadMore = false))
            cache.save(state.contentContext().copy(offline = false), section, checkNotNull(section.filters), page, emptyMap())
        }
        save(LibrarySection.All, 11)
        save(LibrarySection.Watching, 42)
        modal.showProfile(ProfileArea.Me, "viewer-list")
        val route = ClientCatalogRoute.profileLibrary(viewer.id, viewer.id, LibrarySection.Watching.mark)
        navigation.open(checkNotNull(route))
        showDestination(state, repository())
        awaitDisplayedText("Anime 42")
        compose.onNodeWithText("Watching").assertIsSelected()
        compose.onNodeWithText("Anime 11").assertDoesNotExist()
        compose.onNodeWithText("Open catalog").assertDoesNotExist()
        compose.onNodeWithText("Anime 42").performClick()
        compose.runOnIdle {
            assertFalse(modal.profileDialogOpen)
            assertEquals(listOf(42L), opened)
            checkNotNull(navigation.backHandler)()
        }
        compose.runOnIdle {
            assertTrue(navigation.stack.isEmpty())
            assertNull(navigation.backHandler)
            assertTrue(modal.profileDialogOpen)
            assertEquals(ProfileArea.Me, modal.profileEntry)
            assertEquals("viewer-list", modal.profileVisit)
            assertTrue(requests.isEmpty())
        }
    }

    @Test
    fun guestCanRetryTitleVideosAndReturnThroughTheLoadedDirectoryToItsMenuItem() {
        val available = AtomicBoolean(false)
        val source = repository { request ->
            when (request.url.encodedPath) {
                "/bloggers" -> """{"bloggers":[{"id":7,"nickname":"Illustrator"}]}"""
                "/anime/42/bloggervideos" -> {
                    if (!available.get()) throw IOException("offline")
                    """[{"id":9,"title":"Sketchbook"},{"id":10,"title":"Ink"}]"""
                }
                else -> error("Unexpected video request")
            }
        }
        assertTrue(navigation.openMenuItem(SiteMenuAction.Videos))
        showDestination(YummyDroidUiState(), source)
        awaitDisplayedText("Illustrator")
        compose.runOnIdle {
            navigation.open(ClientCatalogRoute.titleMaterials(42, CatalogTarget.TitleVideos))
        }
        awaitDisplayedText("Could not load the list. Try again.")
        available.set(true)
        compose.onNodeWithText("Retry").performClick()
        awaitDisplayedText("Ink")
        compose.onNodeWithText("Sketchbook").assertIsFocused().performKeyInput { pressKey(Key.DirectionDown) }
        compose.onNodeWithText("Ink").assertIsFocused().performKeyInput { pressKey(Key.DirectionCenter) }
        awaitDisplayedText("No supported watch link is available for this video.")
        compose.runOnIdle { checkNotNull(navigation.backHandler)() }
        compose.onNodeWithText("Ink").assertHasClickAction().assertIsFocused()
        compose.runOnIdle { checkNotNull(navigation.backHandler)() }
        awaitDisplayedText("Illustrator")
        compose.runOnIdle {
            assertNull(menuReturn.value)
            checkNotNull(navigation.backHandler)()
        }
        compose.runOnIdle {
            assertEquals(SiteMenuAction.Videos, menuReturn.value)
            assertTrue(navigation.stack.isEmpty())
            assertNull(navigation.backHandler)
            assertTrue(opened.isEmpty())
        }
        assertEquals(1, requests.count { it.url.encodedPath == "/bloggers" })
        assertTrue(requests.count { it.url.encodedPath == "/anime/42/bloggervideos" } >= 2)
        assertTrue(requests.all { it.header("Authorization") == null && it.url.queryParameter("offset") == "0" })
    }

    @Test
    fun guestChatIsDismissedWithoutARequestAndPublicTitleVideosStillOpen() {
        val source = repository { request ->
            check(request.url.encodedPath == "/anime/17/bloggervideos")
            "[]"
        }
        val page = mutableStateOf<ClientAccountPage>(ClientAccountPage.Chat(9, "Private chat"))
        var exits = 0
        lateinit var back: OnBackPressedDispatcher
        setEnglishContent(LocalImageNetworkAllowed provides false) {
            back = checkNotNull(LocalOnBackPressedDispatcherOwner.current).onBackPressedDispatcher
            AndroidCommunityVisit(source, null, page.value) { exits++ }
        }
        compose.onNodeWithContentDescription("Send").assertDoesNotExist()
        compose.runOnIdle {
            assertEquals(1, exits)
            assertTrue(requests.isEmpty())
            page.value = ClientAccountPage.TitleVideos(17)
        }
        awaitDisplayedText("No videos for this anime yet")
        compose.runOnIdle { back.onBackPressed() }
        compose.onNodeWithText("Videos about this anime").assertDoesNotExist()
        compose.runOnIdle { assertEquals(2, exits) }
        assertEquals("/anime/17/bloggervideos", requests.single().url.encodedPath)
    }

    @Test
    fun unratedTitleOffersRatingInMaterialsOnlyForTheCurrentViewer() {
        val source = repository()
        val profile = mutableStateOf<UserProfile?>(viewer)
        val ratings = mutableListOf<Int?>()
        val details = hostAnimeDetails(42)
        lateinit var show: () -> Unit
        setEnglishContent(LocalCommunity provides CommunityContext(source, viewer) { _, _ -> }) {
            val bindings = checkNotNull(androidTitleMaterials(details, AnimeRatingSummary(), { ratings += it }, {}))
            show = bindings.clientTitleMaterials(details.id, profile.value?.id, true, {}, {})
        }
        compose.runOnIdle { show() }
        compose.onNodeWithText("Rate anime").performScrollTo().performClick()
        compose.onNodeWithContentDescription("Rating 8").performClick()
        compose.onNodeWithText("Rate anime").assertHasClickAction()
        compose.runOnIdle {
            assertEquals(listOf<Int?>(8), ratings)
            profile.value = null
        }
        compose.onNode(isDialog()).assertDoesNotExist()
        compose.runOnIdle { show() }
        compose.onNodeWithText("Rate anime").assertDoesNotExist()
        compose.onNodeWithText("Add to collection").assertDoesNotExist()
        compose.onNodeWithText("Open on website").assertHasClickAction()
        compose.runOnIdle { pressDialogBack() }
        compose.onNode(isDialog()).assertDoesNotExist()
        assertTrue(requests.isEmpty())
    }

    private fun repository(respond: (Request) -> String = { error("Unexpected online request") }) =
        YummyAnimeRepository(api = profileNavigationApi { request ->
            requests += request
            respond(request)
        })

    private fun showDestination(state: YummyDroidUiState, source: YummyAnimeRepository) {
        val actions = noOpActions(repository = source, openAnime = { opened += it })
        setEnglishContent(
            LocalCommunity provides CommunityContext(source, state.auth.profile) { _, _ -> },
            LocalViewerId provides state.auth.profile?.id,
            LocalCatalogNavigation provides navigation,
            LocalSiteMenuReturn provides menuReturn,
            LocalImageNetworkAllowed provides false,
        ) {
            val mode = LocalInputModeManager.current
            LaunchedEffect(mode) { mode.requestInputMode(InputMode.Keyboard) }
            if (mode.inputMode != InputMode.Keyboard) return@setEnglishContent
            val runtime = YummyDroidAppLayerRuntime(
                actions = actions,
                browseCoordinator = rememberBrowseRootUiCoordinator(
                    rememberLazyGridState(), rememberLazyGridState(), rememberLazyGridState(),
                ),
                detailsScreenUiStates = emptyMap(), activeLayerFocusRequestNonce = 0L, activeLayerFocusNonce = 0L,
                isInPictureInPicture = false, canUsePictureInPicture = false, loginDialogOpen = false,
                profileDialogOpen = false, settingsDialogOpen = false, onOpenAnimeFromCatalog = actions.onOpenAnime,
                onOpenLogin = {}, onOpenProfile = {}, onOpenSettings = {}, onOpenDownloads = {},
                onHomeBackToTopHandlerChange = { _, _ -> }, onHomeBrowseBackStateChange = {},
                onRegisterDpadFocusRecoveryHandler = { _, _ -> },
            )
            navigation.activePageFor(navigation.owner)?.let { entry ->
                CompositionLocalProvider(LocalClientInput provides rememberClientInput()) {
                    Box(Modifier.trackAppContentFocus(LocalAppNavigationController.current)) {
                        CatalogDestination(entry, state, runtime, navigation, active = true)
                    }
                }
            }
        }
    }
}
