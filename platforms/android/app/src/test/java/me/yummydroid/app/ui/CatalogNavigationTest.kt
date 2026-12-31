package me.yummydroid.app.ui

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import me.yummydroid.app.AppRoute
import me.yummydroid.app.BrowseSection
import me.yummydroid.app.LibrarySection
import me.yummydroid.app.YummyDroidUiState
import me.yummydroid.app.backNavigationTransition
import me.yummydroid.app.contentContext
import me.yummydroid.app.data.BrowseFilters
import me.yummydroid.app.dispatchClientBack
import me.yummydroid.app.enterTitleCatalog
import me.yummydroid.app.navigationEntry
import me.yummydroid.app.screenPath
import me.yummydroid.app.withCatalogFilters
import me.yummydroid.app.data.UserAnimeListMark

class CatalogNavigationTest {
    private val modal = YummyDroidAppModalState()
    private val nav = CatalogNavigation(modal).apply { owner = AppScreenKey.Home }

    @Test
    fun similarTitleRevisitDoesNotExposeOrReplaceAnEarlierVisitsCollection() {
        val first = YummyDroidUiState().screenPath().openTitle(7)
        val second = first.openTitle(8)
        var path = first
        val pages = CatalogNavigation(modal) { path.titleVisits }
        fun activate() {
            pages.owner = path.keys.last()
            pages.keepLayers(path.keys)
        }
        activate()
        pages.open(CatalogTarget.TitleCollections, id = 7)
        pages.open(CatalogTarget.Collection, id = 31)
        val collection = pages.stack.last()
        val session = pages.communitySession(collection)
        path = second
        activate()
        assertNull(pages.activePageFor(pages.owner))
        path = second.openTitle(7)
        activate()
        assertNull(pages.pageFor(pages.owner))
        assertEquals(ClientRoute.Title(7), path.keys.last().contentRoute(pages, active = true))
        assertFalse(pages.showOwner(collection, 7))
        assertTrue(pages.open(CatalogTarget.Collection, id = 31))
        val revisit = pages.stack.last()
        assertNotSame(session, pages.communitySession(revisit))
        pages.close(revisit) { error("Unexpected menu") }
        assertNull(pages.activePageFor(pages.owner))
        var state = YummyDroidUiState(
            route = path.current.route, navigationBackStack = path.parents, titleVisit = path.current.titleVisit,
        )
        fun back() {
            val title = path.keys.last() as AppScreenKey.Details
            val page = pages.activePageFor(title)
            assertTrue(dispatchClientBack(
                hasModal = false, hasPage = page != null, hasParent = path.hasParent,
                home = state.homeBackSnapshot(), closeModal = { error("Unexpected modal") },
                leavePage = { pages.close(checkNotNull(page)) { error("Unexpected menu") } },
                restoreTitleSource = { pages.restoreSource(title) },
                navigateBack = { state = backNavigationTransition(state, { null }, { null }).state },
            ))
            path = state.screenPath()
            activate()
        }
        back()
        assertEquals(ClientRoute.Title(8), path.keys.last().contentRoute(pages, active = true))
        back()
        assertSame(collection, pages.activePageFor(pages.owner))
        assertSame(session, pages.communitySession(collection))
        back()
        assertEquals(CatalogTarget.TitleCollections, pages.activePageFor(pages.owner)?.target)
        back()
        assertEquals(ClientRoute.Title(7), path.keys.last().contentRoute(pages, active = true))
    }

    @Test
    fun suspendedCollectionCannotBeRestoredFromAnotherVisitToItsOwner() {
        val first = YummyDroidUiState().screenPath().openTitle(7)
        var path = first
        val title = AppScreenKey.Details(7)
        val pages = CatalogNavigation(modal) { path.titleVisits }.apply { owner = title }
        pages.open(CatalogTarget.Collection, id = 31)
        val page = pages.stack.single()
        assertTrue(pages.showOwner(page, 7))
        path = first.openTitle(8).openTitle(7)
        assertFalse(pages.restoreSource(title))
        path = first
        assertTrue(pages.restoreSource(title))
        assertSame(page, pages.activePageFor(title))
    }

    @Test
    fun filteredCatalogCoversLibraryAndBackReturnsToTitleBeforeLibrary() {
        val home = YummyDroidUiState(homeSection = BrowseSection.History)
        nav.open(CatalogTarget.Library)
        val library = nav.stack.single()
        val title = home.copy(route = AppRoute.Details(13), navigationBackStack = listOf(home.navigationEntry()))
        val link = checkNotNull(title.navigationEntry().enterTitleCatalog(13, BrowseFilters(), title.contentContext()))
        nav.owner = AppScreenKey.Details(13)
        var state = title.withCatalogFilters(link, title.settings)
        nav.open(link.pageFor(AppScreenKey.Home))
        val page = nav.stack.last()
        nav.keepLayers(listOf(AppScreenKey.Home))
        assertEquals(BrowseSection.Catalog, nav.activePageFor(AppScreenKey.Home)?.primarySection)
        assertEquals(listOf(library, page), nav.stack)
        val back = { state = backNavigationTransition(state, { null }, { null }).state }
        nav.leavePrimary(page, back) { error("The library must not cover the title") }
        assertEquals(title.route, state.route)
        assertNull(nav.activePageFor(AppScreenKey.Details(13)))
        nav.leavePrimary(page, { error("Stale back") }) { error("Stale select") }
        back()
        assertEquals(home.route, state.route)
        assertEquals(library, nav.activePageFor(AppScreenKey.Home))
    }

    @Test
    fun pageOnTitleDoesNotReplaceLibraryAndReturningDoesNotReviveTheChild() {
        modal.openProfile()
        nav.open(CatalogTarget.Library, origin = CatalogOrigin.Profile)
        val library = nav.stack.single()
        assertEquals(1, nav.stack.count { it.sourceVisit != null })
        assertFalse(modal.profileDialogOpen)
        val title = AppScreenKey.Details(7)
        assertNull(nav.pageFor(title))
        nav.owner = title
        nav.open(CatalogTarget.TitleCollections, id = 7)
        assertEquals(library, nav.pageFor(AppScreenKey.Home))
        assertEquals(CatalogTarget.TitleCollections, nav.pageFor(title)?.target)
        assertNull(nav.pageFor(AppScreenKey.Player))
        nav.keepLayers(listOf(AppScreenKey.Home))
        assertEquals(listOf(library), nav.stack)
        nav.close(library) { error("Unexpected site menu") }
        assertTrue(modal.profileDialogOpen)
        assertTrue(nav.stack.none { it.sourceVisit != null })
        assertTrue(nav.stack.isEmpty())
    }

    @Test
    fun ownListsOpenTheSelectedLibraryTabAndReturnThroughThePickerInTheSameVisit() {
        modal.openProfile()
        val visit = modal.profileVisit
        val people = PeopleNavigation(7, 7)
        val profile = people.page as PeopleRoute.Profile
        val picker = PeopleRoute.Lists(7)
        people.open(picker)
        val page = PeopleRoute.Titles("Watching", listOf(1), 7, UserAnimeListMark.Watching)
        people.openList(7, page, { nav.open(it) }, { _, _ -> error("Unexpected public page") })
        val entry = nav.stack.single()
        assertEquals(CatalogTarget.Library, entry.target)
        assertEquals(LibrarySection.Watching, entry.initialLibrarySection)
        assertNull(nav.userList(entry))
        assertFalse(modal.profileDialogOpen)
        nav.close(entry) { error("Unexpected menu") }
        assertTrue(modal.profileDialogOpen)
        assertEquals(visit, modal.profileVisit)
        assertSame(picker, people.page)
        assertEquals(UserAnimeListMark.Watching, picker.entries[picker.selectedIndex])
        people.back { error("The picker must return to the profile") }
        assertSame(profile, people.page)
        assertTrue(profile.preferLists)
    }

    @Test
    fun guestAndOtherViewersRetainTheAuthorAndPublicListPayload() {
        for (viewer in listOf(null, 8L)) {
            modal.showProfile(ProfileArea.People)
            val visit = modal.profileVisit
            val people = PeopleNavigation(viewer, 7)
            val profile = people.page
            val picker = PeopleRoute.Lists(7)
            people.open(picker)
            val page = PeopleRoute.Titles("Favorites", listOf(1), 7)
            people.openList(viewer, page, { error("Unexpected private library") }, nav::openUserList)
            val entry = nav.stack.single()
            assertEquals(CatalogTarget.UserTitles, entry.target)
            assertEquals(7L, entry.id)
            assertEquals(page, nav.userList(entry))
            nav.close(entry) { error("Unexpected menu") }
            assertEquals(visit, modal.profileVisit)
            assertEquals(ProfileArea.People, modal.profileEntry)
            assertSame(picker, people.page)
            assertEquals(UserAnimeListMark.displayOrder.size, picker.selectedIndex)
            people.back { error("The picker must return to the author") }
            assertSame(profile, people.page)
        }
    }

    @Test
    fun openingTheOwningTitlePreservesBothTheCollectionAndItsParentList() {
        nav.openMenuItem(SiteMenuAction.Collections)
        val parent = nav.stack.single()
        val title = AppScreenKey.Details(7)
        nav.owner = title
        nav.open(CatalogTarget.TitleCollections, id = 7)
        val list = nav.stack.last()
        nav.showOwner(list, checkNotNull(list.owner))
        assertNull(nav.pageFor(title))
        assertEquals(parent, nav.pageFor(AppScreenKey.Home))
        assertFalse(nav.restoreSource(AppScreenKey.Details(8)))
        assertTrue(nav.restoreSource(title))
        assertFalse(nav.restoreSource(title))
        assertEquals(list, nav.pageFor(title))
        nav.close(list) { error("Unexpected menu") }
        assertEquals(listOf(parent), nav.stack)
    }

    @Test
    fun repeatedMenuChoicesAndDirectNavigationCannotStackDuplicates() {
        assertTrue(nav.openMenuItem(SiteMenuAction.Recommendations))
        val first = nav.stack.single()
        assertTrue(nav.openMenuItem(SiteMenuAction.Collections))
        val child = nav.stack.last()
        nav.close(first) { error("A stale callback cannot pop its child") }
        assertEquals(child, nav.pageFor(AppScreenKey.Home))
        assertTrue(nav.openMenuItem(SiteMenuAction.Recommendations))
        assertEquals(listOf(first), nav.stack)
        nav.reset()
        assertTrue(nav.stack.isEmpty())
        assertNull(nav.pageFor(AppScreenKey.Home))
        assertFalse(nav.openMenuItem(SiteMenuAction.Random))
        assertFalse(nav.openMenuItem(SiteMenuAction.Users))
    }

    @Test
    fun authorFeedReturnsToTheSameProfileAndKeepsThePublicFeedUntilClosed() {
        for ((item, work) in listOf(SiteMenuAction.News to UserWork.News, SiteMenuAction.Reviews to UserWork.Reviews)) {
            assertTrue(nav.openMenuItem(item))
            val feed = nav.stack.single()
            val browser = nav.communitySession(feed).reading()
            modal.showProfile(ProfileArea.People)
            val visit = modal.profileVisit
            nav.open(checkNotNull(ClientCatalogRoute.userWork(7, work)))
            val author = nav.stack.last()
            assertEquals(7L, author.id)
            assertEquals(CatalogOrigin.User, author.origin)
            assertFalse(modal.profileDialogOpen)
            assertNotSame(browser, nav.communitySession(author).reading())
            nav.close(author) { error("Author pages return to their source profile") }
            assertTrue(modal.profileDialogOpen)
            assertEquals(visit, modal.profileVisit)
            assertEquals(ProfileArea.People, modal.profileEntry)
            assertSame(browser, nav.communitySession(nav.stack.single()).reading())
            modal.closeAllDialogs()
            val returned = mutableListOf<SiteMenuAction>()
            nav.close(feed) { returned += it }
            assertEquals(listOf(item), returned)
            nav.openMenuItem(item)
            assertNotSame(browser, nav.communitySession(nav.stack.single()).reading())
            nav.reset()
        }
    }

    @Test
    fun titleMaterialsResumeAfterRevealingTheirOwnerWithoutOpeningTheSiteMenu() {
        val title = AppScreenKey.Details(7)
        nav.owner = title
        for (target in listOf(CatalogTarget.TitleNews, CatalogTarget.TitleReviews, CatalogTarget.TitleVideos)) {
            nav.open(ClientCatalogRoute.titleMaterials(7, target))
            val page = nav.stack.single()
            val session = nav.communitySession(page)
            assertTrue(nav.showOwner(page, 7))
            assertNull(nav.pageFor(title))
            assertTrue(nav.restoreSource(title))
            assertSame(page, nav.pageFor(title))
            assertSame(session, nav.communitySession(page))
            nav.close(page) { error("Title materials return to the title") }
            assertNull(nav.pageFor(title))
        }
    }

    @Test
    fun toolbarProfileDoesNotReopenTheArticleAfterFollowingAnAnimeLink() {
        modal.showProfile(SiteMenuAction.News.publicArea)
        val article = modal.profileVisit
        modal.openSubscribedAnime(me.yummydroid.app.YummyDroidUiState(), 13)
        assertTrue(modal.hasSubscriptionReturn)
        modal.openProfile()
        assertFalse(modal.hasSubscriptionReturn)
        assertNull(modal.profileEntry)
        assertTrue(modal.profileVisit != article)
    }

    @Test
    fun userCollectionsRestoreOnlyTheProfileThatWasActuallyOpen() {
        nav.open(CatalogTarget.UserCollections, 7, CatalogOrigin.User)
        assertTrue(nav.stack.none { it.sourceVisit != null })
        nav.close(nav.stack.single()) { error("Unexpected menu") }
        assertFalse(modal.profileDialogOpen)
        modal.showProfile(SiteMenuAction.Users.publicArea)
        val people = modal.profileVisit
        nav.open(CatalogTarget.UserCollections, 7, CatalogOrigin.User)
        assertEquals(1, nav.stack.count { it.sourceVisit != null })
        modal.openProfile()
        nav.open(CatalogTarget.Subscriptions, origin = CatalogOrigin.Profile)
        assertEquals(2, nav.stack.mapNotNull { it.sourceVisit }.distinct().size)
        nav.close(nav.stack.last()) { error("Unexpected menu") }
        assertNull(modal.profileEntry)
        assertEquals(1, nav.stack.count { it.sourceVisit != null })
        modal.closeAllDialogs()
        nav.close(nav.stack.single()) { error("Unexpected menu") }
        assertTrue(nav.stack.none { it.sourceVisit != null })
        assertTrue(modal.profileDialogOpen)
        assertEquals(ProfileArea.People, modal.profileEntry)
        assertEquals(people, modal.profileVisit)
    }
}
