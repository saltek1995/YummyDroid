package me.yummydroid.app.ui

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import me.yummydroid.app.BrowseSection
import me.yummydroid.app.FeedSection
import me.yummydroid.app.data.AnimeSort
import me.yummydroid.app.data.BrowseFilters

class PersonalFeedRoutesTest {
    @Test
    fun signedInViewerCanOpenEveryHeadingAndGuestsKeepOnlyPublicLists() {
        val targets = mapOf(
            FeedSection.Latest to CatalogTarget.Latest,
            FeedSection.Recommendations to CatalogTarget.Recommendations,
            FeedSection.Upcoming to CatalogTarget.Announcements,
            FeedSection.Collections to CatalogTarget.Collections,
            FeedSection.Library to CatalogTarget.Library,
            FeedSection.History to CatalogTarget.All,
            FeedSection.Schedule to CatalogTarget.All,
        )
        assertEquals(FeedSection.entries.toSet(), targets.keys)
        for ((section, target) in targets) {
            val entry = checkNotNull(section.destination(42, 7, BrowseSection.Downloads))
            assertEquals(target, entry.target)
            assertEquals(42L, entry.owner)
            assertEquals(CatalogOrigin.Parent, entry.origin)
            val guest = section.destination(42, null, BrowseSection.Downloads)
            if (section == FeedSection.Library) assertNull(guest) else assertEquals(entry, guest)
            if (target == CatalogTarget.All) {
                assertEquals(BrowseSection.Downloads, entry.returnSection)
                assertEquals(if (section == FeedSection.History) BrowseSection.History else BrowseSection.Schedule, entry.primarySection)
            } else assertNull(entry.primarySection)
        }
    }

    @Test
    fun backFromAFeedHeadingRestoresTheUnderlyingHomeTabAndKeepsTheFeed() {
        val navigation = CatalogNavigation()
        assertTrue(navigation.openMenuItem(SiteMenuAction.Home))
        val feed = navigation.stack.single()
        for (heading in listOf(FeedSection.History, FeedSection.Schedule)) {
            val page = checkNotNull(heading.destination(null, null, BrowseSection.Downloads))
            assertTrue(navigation.open(page))
            val opened = checkNotNull(navigation.activePageFor(AppScreenKey.Home))
            assertEquals(page, opened)
            val selected = mutableListOf<BrowseSection>()
            navigation.leavePrimary(opened, { error("The feed was opened from Home") }) { selected += it }
            assertEquals(listOf(BrowseSection.Downloads), selected)
            assertEquals(feed, navigation.activePageFor(AppScreenKey.Home))
        }
    }

    @Test
    fun recentlyAddedMakesAnIndependentSortedRequestAndTopStillStopsAtOneHundred() = runBlocking {
        assertNull(CatalogTarget.Latest.menu)
        val calls = mutableListOf<SiteMenuQuery>()
        for ((target, offset) in listOf(CatalogTarget.Latest to 24, CatalogTarget.Top to 96, CatalogTarget.Top to 100)) {
            val page = target.loadSelectionPage(emptyList(), offset) { query ->
                calls += query
                emptyList()
            }
            assertTrue(page.titles.isEmpty())
            assertNull(page.nextOffset)
        }
        assertEquals(listOf(
            SiteMenuQuery(BrowseFilters(sort = AnimeSort.Id), 24, SitePageSize),
            SiteMenuQuery(BrowseFilters(sort = AnimeSort.Top), 96, 4),
        ), calls)
    }
}
