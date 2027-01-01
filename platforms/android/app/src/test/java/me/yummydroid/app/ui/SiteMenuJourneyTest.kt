package me.yummydroid.app.ui

import android.content.ComponentName
import android.content.Intent
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.pressKey
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import me.yummydroid.app.InputAction
import me.yummydroid.app.InputActionEvent
import me.yummydroid.app.LoadState
import me.yummydroid.app.MainActivity
import me.yummydroid.app.YummyDroidUiState
import me.yummydroid.app.data.AppSettings
import me.yummydroid.app.data.ContentLanguage
import me.yummydroid.app.data.InterfaceMode
import me.yummydroid.app.data.YummyAnimeRepository
import me.yummydroid.app.hostAnime
import okhttp3.Request
import org.junit.Test
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@Config(qualifiers = "w960dp-h540dp-land-television-mdpi")
class SiteMenuJourneyTest : RobolectricComposeFixture() {
    private val opened = mutableListOf<Long>()
    private val requests = CopyOnWriteArrayList<Request>()
    private var handler: ((InputActionEvent) -> Boolean)? = null

    @Test
    fun guestCanReachPublicSectionsAndTheAboutChooserWithoutSigningIn() {
        val modal = YummyDroidAppModalState()
        val source = repository()
        lateinit var show: (SiteMenuAction) -> Unit
        setEnglishContent {
            val site = rememberSiteAreaOpener(modal, "https://site.example.test/", ContentLanguage.English)
            CompositionLocalProvider(LocalOpenSiteArea provides site) {
                show = rememberSiteMenu(
                    active = true, repository = source, viewer = null, revision = 0, navigation = null,
                    openAnime = { error("Unexpected title") },
                )
            }
        }
        fun select(label: String) {
            compose.runOnIdle { show(SiteMenuAction.Home) }
            compose.onNodeWithText(label).performScrollTo().performClick()
            compose.onNode(isDialog()).assertDoesNotExist()
        }
        val app = RuntimeEnvironment.getApplication()
        for ((label, area) in listOf(
            "Users" to ProfileArea.People,
            "Videos" to ProfileArea.Bloggers,
            "News" to ProfileArea.News,
            "Reviews" to ProfileArea.Reviews,
            "Collections" to ProfileArea.Collections,
        )) {
            select(label)
            compose.runOnIdle {
                assertTrue(modal.profileDialogOpen)
                assertEquals(area, modal.profileEntry)
                assertFalse(modal.loginDialogOpen)
                modal.closeAllDialogs()
            }
        }
        assertNull(shadowOf(app).nextStartedActivity)
        select("About us")
        val chooser = assertNotNull(shadowOf(app).nextStartedActivity)
        assertEquals(Intent.ACTION_CHOOSER, chooser.action)
        val view = assertNotNull(chooser.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java))
        assertEquals(Intent.ACTION_VIEW, view.action)
        assertEquals("https://site.example.test/pages/about-yummy", view.dataString)
        val excluded = chooser.getParcelableArrayExtra(Intent.EXTRA_EXCLUDE_COMPONENTS, ComponentName::class.java)
        assertEquals(listOf(ComponentName(app, MainActivity::class.java)), excluded?.toList())
        assertNull(shadowOf(app).nextStartedActivity)
        assertFalse(modal.profileDialogOpen)
        assertTrue(requests.isEmpty())
    }

    @Test
    fun topSelectionCapsTheLastGuestRequestAndSkipsPagesPastOneHundred() = runBlocking {
        val source = repository { request ->
            val offset = checkNotNull(request.url.queryParameter("offset")).toInt()
            (1..25).joinToString(prefix = "[", postfix = "]") { """{"anime_id":${offset + it},"title":"Top $it"}""" }
        }
        assertEquals((1L..24L).toList(), source.siteMenuTitles(SiteMenuAction.Top, null).map { it.id })
        assertEquals((97L..100L).toList(), source.siteMenuTitles(SiteMenuAction.Top, null, 96).map { it.id })
        assertTrue(source.siteMenuTitles(SiteMenuAction.Top, null, 100).isEmpty())
        assertEquals(listOf("24", "4"), requests.map { it.url.queryParameter("limit") })
        assertTrue(requests.all { it.url.queryParameter("sort") == "top" && it.header("Authorization") == null })
    }

    @Test
    fun guestOngoingPagesKeepTheFilterAndOpenTheUniqueTitleAfterAnOverlap() {
        showGuestHome { request ->
            val ids = when (request.url.queryParameter("offset")) {
                "0" -> 1..24
                "24" -> 24..25
                else -> error("Unexpected page")
            }
            ids.joinToString(prefix = "[", postfix = "]") { """{"anime_id":$it,"title":"Ongoing $it"}""" }
        }
        choose("Ongoing")
        awaitDisplayedText("Ongoing 1")
        compose.assertCatalogPage("Ongoing")
        val grid = compose.onNode(hasScrollToIndexAction() and hasAnyAncestor(hasDialogTitle("Ongoing")))
        grid.performScrollToIndex(23)
        awaitDisplayedText("25")
        grid.performScrollToIndex(24)
        compose.onNodeWithText("Ongoing 25").assertIsDisplayed().performClick()
        compose.runOnIdle { assertEquals(listOf(25L), opened) }
        assertEquals(listOf("0", "24"), requests.map { it.url.queryParameter("offset") })
        for (request in requests) {
            assertEquals("/anime", request.url.encodedPath)
            assertEquals("24", request.url.queryParameter("limit"))
            assertEquals("ongoing", request.url.queryParameter("status"))
            assertNull(request.header("Authorization"))
        }
    }

    @Test
    fun retryingAnnouncementsAfterAnOutageAndGoingBackRestoresTheMenuRow() {
        val online = AtomicBoolean(false)
        showGuestHome {
            if (!online.get()) throw IOException("offline")
            "[]"
        }
        choose("Announcements")
        awaitDisplayedText("Could not load upcoming titles.")
        online.set(true)
        compose.onNodeWithText("Retry").assertIsDisplayed().performClick()
        awaitDisplayedText("No upcoming releases yet")
        // A tap hides the focus ring. Resume D-pad navigation before returning to the menu.
        compose.onNodeWithContentDescription("Refresh").assertIsDisplayed()
            .performSemanticsAction(SemanticsActions.RequestFocus).assertIsFocused()
            .performKeyInput { pressKey(Key.DirectionLeft) }
        compose.runOnIdle { assertTrue(checkNotNull(handler)(InputActionEvent(InputAction.Back))) }
        compose.onNodeWithText("Announcements").assertIsDisplayed().assertIsFocused()
        compose.runOnIdle { pressDialogBack() }
        compose.onNode(isDialog()).assertDoesNotExist()
        compose.onNodeWithText("Anime 91").assertIsDisplayed()
        assertTrue(opened.isEmpty())
        assertTrue(requests.size >= 2)
        assertTrue(requests.all {
            it.url.queryParameter("offset") == "0" && it.url.queryParameter("status") == "announcement"
        })
    }

    @Test
    fun forcedOfflineHomeHasNoSiteMenuOrGuestRequests() {
        showGuestHome(offline = true)
        compose.onNodeWithContentDescription("Settings").assertIsDisplayed()
        compose.onNodeWithContentDescription("Menu").assertDoesNotExist()
        compose.onNodeWithContentDescription("Catalog").assertDoesNotExist()
        assertTrue(requests.isEmpty())
    }

    private fun choose(label: String) {
        compose.onNodeWithContentDescription("Menu").performClick()
        compose.onNodeWithText(label).performScrollTo().performClick()
    }

    private fun repository(respond: (Request) -> String = { error("Unexpected request") }) =
        YummyAnimeRepository(api = profileNavigationApi { request ->
            requests += request
            respond(request)
        })

    private fun showGuestHome(offline: Boolean = false, respond: (Request) -> String = { error("Unexpected request") }) {
        val actions = noOpActions(repository = repository(respond), register = { handler = it }, openAnime = { opened += it })
        val state = YummyDroidUiState(
            featured = LoadState.Ready(listOf(hostAnime(91))),
            settings = AppSettings(interfaceMode = InterfaceMode.Television, contentLanguage = ContentLanguage.English),
            forcedOfflineMode = offline,
        )
        setEnglishContent(
            LocalClientInput provides ClientInput(remote = true).apply { navigationKeyUsed() },
            LocalImageNetworkAllowed provides false,
        ) {
            YummyDroidApp(state, false, false, 0, actions)
        }
    }
}
