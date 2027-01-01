package me.yummydroid.app.ui

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.speech.RecognizerIntent
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.pressKey
import androidx.core.app.ActivityOptionsCompat
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import me.yummydroid.app.AuthUiState
import me.yummydroid.app.InputAction
import me.yummydroid.app.LoadState
import me.yummydroid.app.YummyDroidUiState
import me.yummydroid.app.data.AppSettings
import me.yummydroid.app.data.BrowseFilters
import me.yummydroid.app.data.FilterCatalog
import me.yummydroid.app.data.FilterOption
import me.yummydroid.app.data.InterfaceMode
import me.yummydroid.app.data.UserProfile
import me.yummydroid.app.data.YummyAnimeRepository
import org.junit.Test
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowToast

@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = ComposeTestApplication::class, qualifiers = "w960dp-h540dp-land-television-mdpi")
class AndroidSearchInteractionsTest : RobolectricComposeFixture() {
    private val speech = SpeechResults()
    private val changes = mutableListOf<String>()
    private val submissions = mutableListOf<String>()
    private val opened = mutableListOf<Long>()
    private val navigation = CatalogNavigation()
    private var exits = 0

    @Test fun remoteStartsLocalizedVoiceSearchAndCommitsOnlyTheFirstTrimmedResult() {
        search()
        field().performKeyInput { pressKey(Key.DirectionLeft) }
        microphone().assertIsFocused().performKeyInput { pressKey(Key.DirectionCenter) }
        compose.runOnIdle {
            val intent = speech.requests.single()
            assertEquals(RecognizerIntent.ACTION_RECOGNIZE_SPEECH, intent.action)
            assertEquals(RecognizerIntent.LANGUAGE_MODEL_FREE_FORM, intent.getStringExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL))
            assertEquals("en-US", intent.getStringExtra(RecognizerIntent.EXTRA_LANGUAGE))
            assertEquals("What should I find?", intent.getStringExtra(RecognizerIntent.EXTRA_PROMPT))
            assertTrue(submissions.isEmpty())
            speech.finish(Activity.RESULT_OK, "  Winter sky  ", "Second choice")
        }
        field().assertTextContains("Winter sky")
        compose.runOnIdle {
            assertEquals(listOf("Winter sky"), submissions)
            assertTrue(changes.isEmpty())
            assertEquals(1, exits)
        }
    }

    @Test fun cancelledMissingAndBlankSpeechKeepTheDraftAndAnInvalidResultCanBeCorrected() {
        search()
        fun result(code: Int, vararg choices: String) {
            microphone().performClick()
            compose.runOnIdle { speech.finish(code, *choices) }
        }
        result(Activity.RESULT_CANCELED, "Ignored")
        field().assertTextContains("Draft")
        result(Activity.RESULT_OK)
        field().assertTextContains("Draft")
        result(Activity.RESULT_OK, "  ", "Do not use the runner up")
        field().assertTextContains("Draft")
        result(Activity.RESULT_OK, "  A  ")
        field().assertTextContains("A")
        compose.onNodeWithText("Enter at least 2 characters").assertIsDisplayed()
        compose.runOnIdle {
            assertTrue(submissions.isEmpty())
            assertEquals(0, exits)
        }
        field().performTextReplacement("After rain")
        field().performKeyInput { pressKey(Key.Enter) }
        compose.runOnIdle {
            assertEquals(listOf("After rain"), submissions)
            assertEquals(1, exits)
        }
    }

    @Test fun unavailableRecognizerLeavesTheRemoteAbleToClearTheDraftAndChooseARecentQuery() {
        speech.unavailable = true
        search()
        field().performKeyInput { pressKey(Key.DirectionLeft) }
        microphone().assertIsFocused().performKeyInput { pressKey(Key.Enter) }
        compose.runOnIdle {
            assertEquals("Voice search is not available on this device", ShadowToast.getTextOfLatestToast())
            assertEquals(0, exits)
        }
        microphone().performKeyInput { pressKey(Key.DirectionRight) }
        field().assertIsFocused().assertTextContains("Draft").performKeyInput { pressKey(Key.DirectionRight) }
        compose.onNodeWithContentDescription("Clear").assertIsFocused().performKeyInput { pressKey(Key.Enter) }
        field().assertIsFocused().performKeyInput { pressKey(Key.DirectionDown) }
        compose.onNodeWithText("Recent").assertIsFocused().performKeyInput { pressKey(Key.DirectionCenter) }
        compose.runOnIdle {
            assertEquals(listOf(""), changes)
            assertEquals(listOf("Recent"), submissions)
            assertEquals(1, exits)
        }
    }

    @Test fun anEmptyFieldHasNoClearDestinationAndAStaleHistorySelectionCannotSubmit() {
        val focus = SearchDialogFocusState()
        focus.updateInputFocus(true)
        assertEquals(SearchRemoteInputCommand.None, resolveSearchRemoteInputCommand(InputAction.Right, focus, 0..1, 2))
        focus.updateInputFocus(false)
        focus.setHistoryFocused(1, true)
        assertEquals(SearchRemoteInputCommand.FocusInput, resolveSearchRemoteInputCommand(InputAction.Confirm, focus, 0..0, 1))
    }

    @Test fun tvGenreSearchFiltersTheDraftAndRightMovesToApplyWithoutCommittingEarly() {
        val applied = mutableListOf<BrowseFilters>()
        var dismissals = 0
        val genres = listOf(FilterOption("Space", "17"), FilterOption("Comedy", "24"))
        setEnglishContent(LocalInterfaceMode provides InterfaceMode.Television) {
            val mode = LocalInputModeManager.current
            LaunchedEffect(Unit) { mode.requestInputMode(InputMode.Keyboard) }
            if (mode.inputMode != InputMode.Keyboard) return@setEnglishContent
            CompositionLocalProvider(LocalClientInput provides rememberClientInput()) {
                FiltersDialogAccordion(
                    filters = BrowseFilters(excludedGenres = setOf("17")),
                    auth = AuthUiState(), catalogState = LoadState.Ready(FilterCatalog(genres = genres)),
                    offlineEntries = emptyList(), forcedOfflineMode = false, onApply = { applied += it },
                    onReset = { error("Unexpected reset") }, onRetryCatalog = { error("Already loaded") },
                    onDismiss = { dismissals++ },
                )
            }
        }
        compose.onNodeWithText("Genres").performScrollTo().performClick()
        compose.onNodeWithText("Find genre").performScrollTo().performClick()
        field().assertIsFocused().performTextReplacement("missing")
        field().performKeyInput { pressKey(Key.DirectionDown) }
        compose.onNodeWithText("Clear").assertIsFocused().performKeyInput { pressKey(Key.DirectionCenter) }
        field().assertIsFocused().assertTextContains("").performTextReplacement("  sPac  ")
        compose.onNodeWithText("Comedy").assertDoesNotExist()
        val option = compose.onNode(hasText("Space") and isToggleable())
        field().performKeyInput { pressKey(Key.DirectionDown) }
        option.assertIsFocused().assertIsOff().performKeyInput { pressKey(Key.DirectionCenter) }
        option.assertIsOn().performKeyInput { pressKey(Key.DirectionRight) }
        val apply = compose.onNodeWithText("Apply").assertIsFocused()
        compose.runOnIdle {
            assertTrue(applied.isEmpty())
            assertEquals(0, dismissals)
        }
        apply.performKeyInput { pressKey(Key.DirectionCenter) }
        compose.runOnIdle {
            assertEquals(setOf("17"), applied.single().genres)
            assertTrue(applied.single().excludedGenres.isEmpty())
            assertEquals(1, dismissals)
        }
    }

    @Test fun guestCanSearchAnAuthorsPublicCollectionsAndOpenOnlyAMatchingTitle() {
        val paths = CopyOnWriteArrayList<String>()
        val repo = YummyAnimeRepository(api = profileNavigationApi { request ->
            assertNull(request.header("Authorization"))
            paths += request.url.encodedPath
            when (request.url.encodedPath) {
                "/collection" -> {
                    assertEquals("7", request.url.queryParameter("owner_id"))
                    """[{"id":11,"title":"Sky","public":true,"owner":{"id":7,"nickname":"Ada"}},
                        {"id":12,"title":"Sea","public":true,"owner":{"id":7,"nickname":"Ada"}},
                        {"id":13,"title":"Secret","public":false,"owner":{"id":7,"nickname":"Ada"}}]"""
                }
                "/collection/12" -> """{"id":12,"title":"Sea","public":true,"animes":[{"anime_id":71,"title":"Festival"}]}"""
                else -> error("Unexpected collection request")
            }
        })
        navigation.open(CatalogTarget.UserCollections, 7)
        showPage(repo)
        awaitDisplayedText("Sky")
        compose.onNodeWithText("Secret").assertDoesNotExist()
        compose.onNodeWithContentDescription("Create collection").assertDoesNotExist()
        compose.onNodeWithContentDescription("Search loaded collections").performClick()
        field().performTextReplacement("sea")
        compose.onNodeWithText("Sky").assertDoesNotExist()
        compose.onNodeWithText("Sea").assertIsDisplayed().performClick()
        awaitDisplayedText("Festival")
        compose.onNodeWithText("Festival").performClick()
        compose.runOnIdle {
            assertEquals(listOf(71L), opened)
            assertEquals(listOf("/collection", "/collection/12"), paths.toList())
            checkNotNull(navigation.backHandler)()
        }
        field().assertTextContains("sea")
        compose.onNodeWithText("Sea").assertIsDisplayed()
        compose.onNodeWithText("Sky").assertDoesNotExist()
    }

    @Test fun restoredPublicFavoritesRefetchMarksAndOnlyLoadTheSelectedOwnersFavorites() {
        val paths = CopyOnWriteArrayList<String>()
        val repo = YummyAnimeRepository(api = profileNavigationApi { request ->
            assertNull(request.header("Authorization"))
            paths += request.url.encodedPath
            when (request.url.encodedPath) {
                "/users/7/lists" -> """[{"anime_id":13,"user":{"list":{"list":{"id":1},"is_fav":true}}},
                    {"anime_id":14,"user":{"list":{"list":{"id":1},"is_fav":false}}}]"""
                "/anime" -> {
                    assertEquals(listOf("13"), request.url.queryParameterValues("ids"))
                    """[{"anime_id":13,"title":"North Star"}]"""
                }
                else -> error("Unexpected public list request")
            }
        })
        navigation.open(CatalogTarget.UserTitles, 7)
        showPage(repo)
        awaitDisplayedText("North Star")
        compose.onNodeWithText("North Star").performClick()
        compose.runOnIdle {
            assertEquals(listOf(13L), opened)
            assertEquals(listOf("/users/7/lists", "/anime"), paths.toList())
            checkNotNull(navigation.backHandler)()
        }
        compose.onNodeWithText("North Star").assertDoesNotExist()
        compose.runOnIdle { assertTrue(navigation.stack.isEmpty()) }
    }

    @Test fun cachedPublicListReturnsToItsOwningTitleInsteadOfOpeningTheSameTitleAgain() {
        val repo = YummyAnimeRepository(api = profileNavigationApi { request ->
            assertEquals("/anime", request.url.encodedPath)
            assertEquals(listOf("13"), request.url.queryParameterValues("ids"))
            """[{"anime_id":13,"title":"North Star"}]"""
        })
        val owner = AppScreenKey.Details(13)
        navigation.owner = owner
        navigation.openUserList(7, PeopleRoute.Titles("Favorites", listOf(13L), owner = 7))
        showPage(repo)
        awaitDisplayedText("North Star")
        compose.onNodeWithText("North Star").performClick()
        compose.runOnIdle {
            assertTrue(opened.isEmpty())
            assertTrue(navigation.stack.single().showingOwner)
            assertNull(navigation.activePageFor(owner))
            assertTrue(navigation.restoreSource(owner))
        }
        awaitDisplayedText("North Star")
    }

    @Test
    @ConscryptMode(ConscryptMode.Mode.OFF)
    fun emptyFavoritesShortcutOpensCatalogAndClearsTheNestedPages() {
        val viewer = UserProfile(874, "Reader", "")
        val auth = GuiAuditSession.create(RuntimeEnvironment.getApplication()).apply { saveSession("fixture", viewer) }
        val paths = CopyOnWriteArrayList<String>()
        val repo = YummyAnimeRepository(authStorage = auth, api = profileNavigationApi { request ->
            paths += request.url.encodedPath
            assertEquals("/users/874/lists", request.url.encodedPath)
            "[]"
        })
        navigation.open(CatalogTarget.Collections)
        navigation.open(CatalogTarget.Library, viewer.id)
        showPage(repo, viewer)
        awaitDisplayedText("Open catalog")
        compose.onNodeWithText("Favorites").assertIsSelected()
        compose.onNodeWithText("Open catalog").performClick()
        compose.runOnIdle {
            assertEquals(listOf("/users/874/lists"), paths.toList())
            assertTrue(navigation.stack.isEmpty())
            assertTrue(opened.isEmpty())
        }
    }

    @Test fun aGuestCannotOpenAnotherViewersPrivateLibraryEvenWithACachedEntry() {
        navigation.open(CatalogTarget.Library, 874)
        showPage(YummyAnimeRepository(api = profileNavigationApi { error("Guest library requested") }))
        compose.runOnIdle {
            assertTrue(navigation.stack.isEmpty())
            assertFalse(navigation.backHandler != null)
        }
        compose.onNodeWithText("Favorites").assertDoesNotExist()
    }

    private fun search() {
        setEnglishContent(
            LocalInterfaceMode provides InterfaceMode.Television,
            LocalActivityResultRegistryOwner provides speech,
        ) {
            val mode = LocalInputModeManager.current
            LaunchedEffect(Unit) { mode.requestInputMode(InputMode.Keyboard) }
            SearchDialog(
                query = "Draft", searchHistory = listOf("Recent"),
                onQueryChange = { changes += it }, onSubmitQuery = { submissions += it },
                onHistorySelected = { submissions += it }, onDismiss = { error("TV exits into results") },
                onExitDown = { exits++ },
            )
        }
        compose.mainClock.advanceTimeBy(250)
        field().assertIsFocused()
    }

    private fun field() = compose.onNode(hasSetTextAction())
    private fun microphone() = compose.onNodeWithContentDescription("Voice search")

    private fun showPage(repo: YummyAnimeRepository, viewer: UserProfile? = null) {
        val state = YummyDroidUiState(
            auth = AuthUiState(profile = viewer), settings = AppSettings(interfaceMode = InterfaceMode.Television),
        )
        val actions = noOpActions(repository = repo, openAnime = { opened += it })
        setEnglishContent(
            LocalCommunity provides CommunityContext(repo, viewer) { _, _ -> },
            LocalCatalogNavigation provides navigation,
            LocalInterfaceMode provides InterfaceMode.Television,
            LocalImageNetworkAllowed provides false,
        ) {
            val runtime = YummyDroidAppLayerRuntime(
                actions = actions,
                browseCoordinator = rememberBrowseRootUiCoordinator(
                    rememberLazyGridState(), rememberLazyGridState(), rememberLazyGridState(),
                ),
                detailsScreenUiStates = emptyMap(), activeLayerFocusRequestNonce = 0L, activeLayerFocusNonce = 0L,
                isInPictureInPicture = false, canUsePictureInPicture = false, loginDialogOpen = false,
                profileDialogOpen = false, settingsDialogOpen = false, onOpenAnimeFromCatalog = { opened += it },
                onOpenLogin = {}, onOpenProfile = {}, onOpenSettings = {}, onOpenDownloads = {},
                onHomeBackToTopHandlerChange = { _, _ -> }, onHomeBrowseBackStateChange = {},
                onRegisterDpadFocusRecoveryHandler = { _, _ -> },
            )
            navigation.activePageFor(navigation.owner)?.let { entry ->
                CatalogDestination(entry, state, runtime, navigation, active = true)
            }
        }
    }

    private class SpeechResults : ActivityResultRegistry(), ActivityResultRegistryOwner {
        override val activityResultRegistry: ActivityResultRegistry get() = this
        val requests = mutableListOf<Intent>()
        var unavailable = false
        private var code = 0

        override fun <I, O> onLaunch(
            requestCode: Int, contract: ActivityResultContract<I, O>, input: I, options: ActivityOptionsCompat?,
        ) {
            if (unavailable) throw ActivityNotFoundException()
            requests += contract.createIntent(RuntimeEnvironment.getApplication(), input)
            code = requestCode
        }

        fun finish(result: Int, vararg choices: String) {
            val data = if (choices.isEmpty()) null else Intent()
                .putStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS, ArrayList(choices.toList()))
            assertTrue(dispatchResult(code, result, data))
        }
    }
}
