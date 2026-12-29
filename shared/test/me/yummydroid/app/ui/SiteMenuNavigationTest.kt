package me.yummydroid.app.ui

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertSame
import kotlin.test.assertTrue
import me.yummydroid.app.BrowseSection

class SiteMenuNavigationTest {
    @Test
    fun refreshIsOnlyShownOnTheMainCatalogEvenWhenANestedPageUsesTheCatalogTab() {
        val nested = CatalogTarget.entries.map { ClientRoute.Page(CatalogEntry(null, it)) }
        val routes = nested + listOf(
            ClientRoute.Page(CatalogEntry(7, CatalogTarget.All, primarySection = BrowseSection.Catalog)),
            ClientRoute.Title(7), ClientRoute.Player, ClientRoute.Home,
        )
        for (route in routes) for (section in BrowseSection.entries) {
            for (loading in listOf(false, true)) {
                val catalog = SiteMenuCatalog(route, section, loading) { error("Unexpected refresh") }
                assertEquals(
                    route == ClientRoute.Home && section == BrowseSection.Catalog,
                    catalog.showRefresh, "$route / $section / loading=$loading",
                )
            }
        }
    }

    @Test
    fun onlyPublicProfileAreasRestoreTheCorrespondingSiteMenuItem() {
        val sections = SiteMenuAction.entries.mapNotNull { it.publicArea }
        assertEquals(sections.size, sections.distinct().size)
        for (area in ProfileArea.entries) {
            assertEquals(area.takeIf { it in sections }, area.siteEntry?.publicArea)
        }
        assertEquals(SiteMenuAction.Collections, ProfileArea.Collections.siteEntry)
        assertEquals(null, ProfileArea.Messages.siteEntry)
    }

    @Test
    fun closedPageCannotDismissOrRevealTheOwnerOfAnIdenticalNewVisit() {
        val nav = CatalogNavigation().apply { owner = AppScreenKey.Details(7) }
        val link = CatalogEntry(7, CatalogTarget.All, primarySection = BrowseSection.Catalog)
        assertTrue(nav.open(link))
        val old = nav.stack.single()
        nav.close(old) { error("No menu") }
        assertTrue(nav.open(link))
        val current = nav.stack.single()
        assertEquals(old, current)
        assertFalse(nav.showOwner(old, 7))
        nav.leavePrimary(old, { error("Stale back") }) { error("Stale selection") }
        nav.close(old) { error("Stale menu") }
        assertSame(current, nav.stack.single())
        assertFalse(nav.open(link))
        assertSame(current, nav.stack.single())
        assertTrue(nav.showOwner(current, 7))
        assertTrue(nav.restoreSource(AppScreenKey.Details(7)))
        assertSame(current, nav.stack.single())
        var returned = false
        nav.leavePrimary(current, { returned = true }) { error("Unexpected tab change") }
        assertTrue(returned)
        assertTrue(nav.stack.isEmpty())
    }

    @Test
    fun eachVisibleRowDispatchesOnceAndPublicFeedsOpenInTheMainArea() {
        val destinations = mapOf(
            SiteMenuAction.Home to CatalogTarget.Feed,
            SiteMenuAction.Recommendations to CatalogTarget.Recommendations,
            SiteMenuAction.Ongoing to CatalogTarget.Ongoing,
            SiteMenuAction.Announcements to CatalogTarget.Announcements,
            SiteMenuAction.Top to CatalogTarget.Top,
            SiteMenuAction.Random to SiteMenuRoute.Random,
            SiteMenuAction.About to "/pages/about-yummy",
            SiteMenuAction.Videos to CatalogTarget.Videos,
            SiteMenuAction.Users to ProfileArea.People,
            SiteMenuAction.News to CatalogTarget.News,
            SiteMenuAction.Reviews to CatalogTarget.Reviews,
            SiteMenuAction.Collections to CatalogTarget.Collections,
        )
        val opened = mutableListOf<Any>()
        val navigation = SiteMenuNavigation(
            openCatalog = { opened += it },
            openCommunity = { opened += it },
            openBrowser = { opened += it },
        )
        for (action in SiteMenuAction.entries) {
            opened.clear()
            navigation.select(action) { opened += SiteMenuRoute.Random }
            assertEquals(listOf(destinations.getValue(action)), opened, action.name)
        }
    }

    @Test
    fun onlyListsWithMenuEntriesRestoreASelection() {
        val targets = CatalogTarget.entries.mapNotNull { it.menu }
        val actions = SiteMenuAction.entries.filter { it.catalogTarget != null }
        assertEquals(actions.size, targets.size)
        assertEquals(actions.toSet(), targets.toSet())
        for (action in actions) assertEquals(action, action.catalogTarget?.menu)
        assertEquals(
            listOf(SiteMenuAction.Recommendations, SiteMenuAction.Ongoing, SiteMenuAction.Announcements, SiteMenuAction.Top),
            CatalogTarget.entries.mapNotNull { it.siteAction },
        )
    }
}
