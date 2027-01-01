package me.yummydroid.app.ui

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class SiteMenuRoutesTest {
    @Test
    fun eachMenuPageReturnsToItsOwnRowAndCannotBeOpenedTwice() {
        val navigation = CatalogNavigation(YummyDroidAppModalState()).apply { owner = AppScreenKey.Home }
        for (item in SiteMenuAction.entries) {
            val page = expectedSiteCatalogTargets[item]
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
