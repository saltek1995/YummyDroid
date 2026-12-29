package me.yummydroid.app.ui

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import me.yummydroid.app.data.AnimeSort

class SiteMenuRoutesTest {
    @Test
    fun eachMenuPageReturnsToItsOwnRowAndCannotBeOpenedTwice() {
        val navigation = CatalogNavigation(YummyDroidAppModalState()).apply { owner = AppScreenKey.Home }
        val pages = mapOf(
            SiteMenuAction.Home to CatalogTarget.Feed,
            SiteMenuAction.Recommendations to CatalogTarget.Recommendations,
            SiteMenuAction.Ongoing to CatalogTarget.Ongoing,
            SiteMenuAction.Announcements to CatalogTarget.Announcements,
            SiteMenuAction.Top to CatalogTarget.Top,
            SiteMenuAction.News to CatalogTarget.News,
            SiteMenuAction.Reviews to CatalogTarget.Reviews,
            SiteMenuAction.Videos to CatalogTarget.Videos,
            SiteMenuAction.Collections to CatalogTarget.Collections,
        )
        for (item in SiteMenuAction.entries) {
            val page = pages[item]
            assertEquals(page != null, navigation.openMenuItem(item), item.name)
            if (page != null) {
                assertTrue(navigation.openMenuItem(item))
                val entry = navigation.stack.single()
                assertEquals(page, entry.target)
                val returned = mutableListOf<SiteMenuAction>()
                navigation.close(entry) { returned += it }
                assertEquals(listOf(item), returned)
            }
            assertTrue(navigation.stack.isEmpty())
        }
    }
}
