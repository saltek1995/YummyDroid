package me.yummydroid.app

import kotlin.test.Test
import kotlin.test.assertTrue
import kotlin.test.assertFalse

class RootCatalogExitTest {
    @Test
    fun onlySettledRootCatalogAtTopCanExit() {
        val catalog = ClientHomeBack(BrowseSection.Catalog, HomeBackAction.None)
        assertTrue(catalog.canExitAtRoot(hasParent = false, canScrollToTop = false))
        assertFalse(catalog.canExitAtRoot(hasParent = true, canScrollToTop = false))
        assertFalse(catalog.canExitAtRoot(hasParent = false, canScrollToTop = true))
        assertFalse(ClientHomeBack(BrowseSection.Catalog, HomeBackAction.None, settled = false).canExitAtRoot(false, false))
        assertFalse(ClientHomeBack(BrowseSection.Schedule, HomeBackAction.ReturnToCatalog).canExitAtRoot(false, false))
        assertFalse(ClientHomeBack(BrowseSection.Catalog, HomeBackAction.ClearCatalogSearch).canExitAtRoot(false, false))
    }
}
