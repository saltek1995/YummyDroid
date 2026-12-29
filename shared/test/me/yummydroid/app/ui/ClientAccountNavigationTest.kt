package me.yummydroid.app.ui

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.assertNull

class ClientAccountNavigationTest {
    @Test
    fun guestAndAdditionalLoginReturnToTheCallerAndRetainOnlyTheChoiceToSave() {
        val pages = ClientAccountNavigation()
        val guest = ClientAccountPage.SignIn()
        pages.show(guest)
        assertNull(guest.phoneAction(true, pages::show))
        pages.dismiss(guest)
        assertNull(pages.current)

        pages.show(ClientAccountPage.Accounts)
        val add = ClientAccountPage.SignIn(true)
        pages.show(add)
        assertNull(add.phoneAction(false, pages::show))
        checkNotNull(add.phoneAction(true, pages::show))(false)
        val qr = pages.current as ClientAccountPage.PhoneLogin
        assertTrue(qr.rememberOutgoing && !qr.remember)
        pages.dismiss(qr)
        val restored = ClientAccountNavigation()
        assertTrue(restored.restore(pages.savedPath(42), 42))
        assertEquals(add, restored.current)
        restored.dismiss(checkNotNull(restored.current))
        assertEquals(ClientAccountPage.Accounts, restored.current)
    }

    @Test
    fun repeatedProfileLinksPopToTheExistingPageAndLateDismissDoesNotCloseTheParent() {
        val navigation = ClientAccountNavigation()
        val chat = ClientAccountPage.Chat(7)
        navigation.person(0)
        navigation.person(7)
        val first = navigation.pages.single() as ClientAccountPage.Person
        assertEquals(7L, first.id)
        navigation.show(chat)
        navigation.show(chat)
        assertEquals(listOf(first, chat), navigation.pages)
        navigation.person(7)
        navigation.dismiss(chat)
        assertEquals(listOf(first), navigation.pages)
        first.currentUser = 8
        navigation.show(chat)
        navigation.person(7)
        assertEquals(3, navigation.pages.size)
        assertEquals(7L, (navigation.pages.last() as ClientAccountPage.Person).currentUser)
        navigation.person(8)
        assertEquals(listOf(first), navigation.pages)
        val inbox = ClientAccountPage.Chat()
        navigation.show(inbox)
        inbox.currentPeer = 23
        navigation.person(23)
        navigation.show(ClientAccountPage.Chat(23))
        assertEquals(listOf(first, inbox), navigation.pages)
    }

    @Test
    fun restoringAnInboxChainRetainsOneBackStepPerPageAndNoPersonalContent() {
        val nav = ClientAccountNavigation()
        nav.show(ClientAccountPage.Alerts)
        nav.chat(18, "private name", 7)
        nav.person(18)
        nav.userWork(18, UserWork.News)
        val path = nav.savedPath(7)
        assertTrue(path.none { "private" in it })
        val restored = ClientAccountNavigation(openPage = { error("Repeated catalog command") })
        assertTrue(restored.restore(path, 7))
        assertEquals(ProfileMenuEntry.Notifications, restored.preferredProfileEntry)
        assertEquals("posts/18", restored.current?.pathKey)
        restored.backFromPage()
        assertEquals("user/18", restored.current?.pathKey)
        restored.backFromPage()
        assertEquals("chat/18", restored.current?.pathKey)
        restored.backFromPage()
        assertEquals(ClientAccountPage.Alerts, restored.current)
        restored.backFromPage()
        assertNull(restored.current)
        assertTrue(!restored.restore(path, 9))
        assertNull(restored.current)
    }

    @Test
    fun detachedCatalogOwnsItsBackStepAndKeepsProfileFocus() {
        val visits = mutableListOf<CatalogTarget>()
        val navigation = ClientAccountNavigation(openPage = {
            visits.add(checkNotNull(it.catalogRoute).target)
            false
        })
        navigation.show(ClientAccountPage.Subscriptions())
        assertEquals(ProfileMenuEntry.Subscriptions, navigation.preferredProfileEntry)
        assertNull(navigation.current)
        navigation.show(ProfileArea.Me.accountPage(7))
        navigation.openLibrary(checkNotNull(ClientCatalogRoute.profileLibrary(7, 7, null)))
        assertEquals(listOf(CatalogTarget.Subscriptions, CatalogTarget.Library), visits)
        assertEquals(ProfileMenuEntry.Me, navigation.preferredProfileEntry)
        assertEquals(1, navigation.pages.size)
    }

    @Test
    fun publicProfileIsAvailableToGuestsButCannotStartChatOrOpenAnotherViewersList() {
        val navigation = ClientAccountNavigation()
        navigation.person(12)
        navigation.chat(12, "", null)
        navigation.chat(12, "", 12)
        navigation.openTitles(12, PeopleRoute.Titles("titles", listOf(1), owner = 34))
        assertEquals(1, navigation.pages.size)
        val restored = ClientAccountNavigation()
        assertTrue(restored.restore(navigation.savedPath(null), null))
        assertEquals("user/12", restored.current?.pathKey)
    }
}
