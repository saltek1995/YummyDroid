package me.yummydroid.app.ui

import kotlin.test.Test
import kotlin.test.assertIs
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ClientSiteMenuRouteTest {
    @Test
    fun nestedContactsKeepTheOriginalProfileSelection() {
        for (area in listOf(ProfileArea.Me, ProfileArea.Friends, ProfileArea.Messages,
            ProfileArea.Edit, ProfileArea.Accounts, ProfileArea.Password, ProfileArea.Pairing)) {
            val navigation = ClientAccountNavigation()
            val page = area.accountPage(42)
            navigation.show(page)
            navigation.person(83)
            assertEquals(area.menuEntry, navigation.preferredProfileEntry)
            navigation.dismiss(navigation.pages.last())
            assertEquals(page, navigation.pages.single())
        }
    }

    @Test
    fun communityRowsOpenIndependentPublicPagesForGuestsAndMembers() {
        val pages = SiteMenuAction.entries.mapNotNull { action ->
            val route = action.publicArea ?: return@mapNotNull null
            action to route.accountPage()
        }.toMap()
        assertIs<ClientAccountPage.Bloggers>(pages[SiteMenuAction.Videos])
        assertIs<ClientAccountPage.Posts>(pages[SiteMenuAction.News])
        assertIs<ClientAccountPage.Reviews>(pages[SiteMenuAction.Reviews])
        assertIs<ClientAccountPage.PublicCollections>(pages[SiteMenuAction.Collections])
        for ((action, page) in pages) {
            assertEquals(action.catalogTarget, page.catalogRoute?.target)
            assertNull(page.catalogEntry()?.id)
        }
        val guest = assertIs<ClientAccountPage.Person>(pages[SiteMenuAction.Users])
        assertIs<PeopleRoute.Search>(guest.routes(null).page)
        val people = checkNotNull(SiteMenuAction.Users.publicArea)
        val signedIn = assertIs<ClientAccountPage.Person>(people.accountPage())
        assertIs<PeopleRoute.Search>(signedIn.routes(42L).page)
    }

    @Test
    fun accountPagesKeepTitleAndAuthorIdsSeparateThroughPathRestoration() {
        val pages = listOf(
            ClientAccountPage.Posts(7) to CatalogTarget.News,
            ClientAccountPage.Reviews(7) to CatalogTarget.Reviews,
            ClientAccountPage.Posts(animeId = 7) to CatalogTarget.TitleNews,
            ClientAccountPage.Reviews(animeId = 7) to CatalogTarget.TitleReviews,
            ClientAccountPage.TitleVideos(7) to CatalogTarget.TitleVideos,
        )
        val visit = ClientAccountNavigation()
        for ((page, target) in pages) {
            assertEquals(target, page.catalogRoute?.target)
            assertEquals(7L, page.catalogEntry()?.id)
            visit.show(page)
        }
        val restored = ClientAccountNavigation()
        assertTrue(restored.restore(visit.savedPath(null), null))
        assertEquals(visit.pages.map { it.catalogEntry() }, restored.pages.map { it.catalogEntry() })
    }
}
