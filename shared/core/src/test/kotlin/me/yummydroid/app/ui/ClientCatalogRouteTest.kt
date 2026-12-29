package me.yummydroid.app.ui

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import me.yummydroid.app.LibrarySection
import me.yummydroid.app.data.UserAnimeListMark

class ClientCatalogRouteTest {
    @Test
    fun profileAndCommunityPagesOpenInTheMainCatalog() {
        assertEquals(
            listOf(ProfileArea.Library, ProfileArea.Collections, ProfileArea.News, ProfileArea.Bloggers, ProfileArea.Reviews),
            ProfileArea.entries.filter { ClientCatalogRoute.profile(it) != null },
        )
        assertNull(ClientCatalogRoute.profile(null))
        for (work in UserWork.entries) {
            assertNull(ClientCatalogRoute.userWork(null, work))
            assertNull(ClientCatalogRoute.userWork(0, work))
        }
        assertEquals(
            CatalogEntry(42, CatalogTarget.Library, origin = CatalogOrigin.Profile),
            ClientCatalogRoute.profile(ProfileArea.Library)?.entry(42, CatalogOrigin.Profile),
        )
        assertEquals(
            CatalogEntry(42, CatalogTarget.Subscriptions, origin = CatalogOrigin.Profile),
            ClientCatalogRoute.subscriptions.entry(42, CatalogOrigin.Profile),
        )
    }

    @Test
    fun publicAuthorAndTitleFeedsHaveIndependentDestinationsAndReturnPaths() {
        val public = listOf(SiteMenuAction.News, SiteMenuAction.Reviews, SiteMenuAction.Videos).map { action ->
            val page = assertNotNull(ClientCatalogRoute.profile(action.publicArea)).entry(42, CatalogOrigin.Menu)
            assertEquals(action, page.menu)
            assertEquals(CatalogOrigin.Menu, page.origin)
            assertNull(page.id)
            page
        }
        val author = listOf(UserWork.News, UserWork.Reviews).map { work ->
            val page = assertNotNull(ClientCatalogRoute.userWork(7, work)).entry(42, CatalogOrigin.Menu)
            assertEquals(CatalogOrigin.User, page.origin)
            assertEquals(7L, page.id)
            page
        }
        assertEquals(listOf(CatalogTarget.News, CatalogTarget.Reviews), author.map { it.target })
        val title = listOf(CatalogTarget.TitleNews, CatalogTarget.TitleReviews, CatalogTarget.TitleVideos).map { target ->
            val page = ClientCatalogRoute.titleMaterials(7, target).entry(42)
            assertEquals(CatalogEntry(42, target, 7), page)
            assertNull(page.menu)
            page
        }
        val pages = public + author + title
        val stack = pages.fold(emptyList<CatalogEntry>()) { current, page -> current.openClientPage(page, { it }) }
        assertEquals(pages, stack)
        assertEquals(public + author.first(), stack.openClientPage(author.first(), { it }))
    }

    @Test
    fun collectionScopeAndDirectLinksHaveSeparateIdentitiesOnTheSameLayer() {
        val directory = ClientCatalogRoute.collections().entry(42, CatalogOrigin.Menu)
        val title = ClientCatalogRoute.collections(7).entry(42)
        val author = assertNotNull(ClientCatalogRoute.userWork(7, UserWork.Collections)).entry(42, CatalogOrigin.Menu)
        val direct = ClientCatalogRoute.collection(7).entry(42, CatalogOrigin.Profile)
        assertEquals(CatalogEntry(42, CatalogTarget.Collections, origin = CatalogOrigin.Menu), directory)
        assertEquals(CatalogEntry(42, CatalogTarget.TitleCollections, 7), title)
        assertEquals(CatalogEntry(42, CatalogTarget.UserCollections, 7, CatalogOrigin.User), author)
        assertEquals(CatalogEntry(42, CatalogTarget.Collection, 7, CatalogOrigin.Profile), direct)
        val stack = listOf(directory, title, author, direct)
        val again = assertNotNull(ClientCatalogRoute.profile(ProfileArea.Collections)).entry(42, CatalogOrigin.Profile)
        assertEquals(listOf(directory), stack.openClientPage(again, route = { it }))
    }

    @Test
    fun profileLibraryRequiresTheOwnerAndMapsEveryStatusIncludingFavorites() {
        val ordinary = assertNotNull(ClientCatalogRoute.profile(ProfileArea.Library)).entry()
        assertNull(ordinary.initialLibrarySection)
        assertTrue(ordinary.canOpenLibrary(7))
        assertFalse(ordinary.canOpenLibrary(null))
        for (mark in UserAnimeListMark.displayOrder + listOf(null)) {
            assertNull(ClientCatalogRoute.profileLibrary(null, 7, mark))
            assertNull(ClientCatalogRoute.profileLibrary(8, 7, mark))
            assertNull(ClientCatalogRoute.profileLibrary(0, 0, mark))
            val own = assertNotNull(ClientCatalogRoute.profileLibrary(7, 7, mark)).entry(42, CatalogOrigin.Menu)
            assertEquals(CatalogTarget.Library, own.target)
            assertEquals(CatalogOrigin.User, own.origin)
            assertTrue(own.canOpenLibrary(7))
            assertFalse(own.canOpenLibrary(8))
            assertFalse(own.canOpenLibrary(null))
            assertEquals(7L, own.id)
            assertEquals(42L, own.owner)
            val tab = assertNotNull(own.initialLibrarySection)
            if (mark == null) assertEquals(LibrarySection.Favorites, tab) else assertEquals(mark, tab.mark)
            assertNull(ClientCatalogRoute.userTitles(7, mark).entry().initialLibrarySection)
        }
    }

    @Test
    fun authorListsRememberBothTheUserAndListAndReturnThroughTheUserPage() {
        val watching = ClientCatalogRoute.userTitles(7, UserAnimeListMark.Watching).entry(42, CatalogOrigin.Menu)
        assertEquals(
            CatalogEntry(42, CatalogTarget.UserTitles, 7, CatalogOrigin.User, userList = UserAnimeListMark.Watching),
            watching,
        )
        assertFalse(watching.matches(ClientCatalogRoute.userTitles(7, null).entry(42)))
        assertFalse(watching.matches(ClientCatalogRoute.userTitles(8, UserAnimeListMark.Watching).entry(42)))
        assertFalse(watching.matches(ClientCatalogRoute.userTitles(7, UserAnimeListMark.Watching).entry(43)))
    }
}
