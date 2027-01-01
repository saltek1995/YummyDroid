package me.yummydroid.app

import kotlin.test.Test
import kotlin.test.assertEquals

class RootHomeBackActionTest {
    private fun rootBack(
        canScroll: Boolean = false,
        canReturnToCatalog: Boolean = false,
        canExit: Boolean = false,
    ) = resolveAppBackAction(
        hasModal = false,
        canHidePlayerControls = false,
        canNavigateBack = false,
        canScrollRootHomeToTop = canScroll,
        canReturnRootHomeToCatalog = canReturnToCatalog,
        canExitApp = canExit,
    )

    @Test
    fun rootScrollBeatsReturnToCatalog() {
        assertEquals(AppBackAction.ScrollRootHomeToTop, rootBack(canScroll = true, canReturnToCatalog = true))
    }

    @Test
    fun rootNonCatalogAtTopReturnsToCatalog() {
        assertEquals(AppBackAction.ReturnRootHomeToCatalog, rootBack(canReturnToCatalog = true))
    }

    @Test
    fun rootCatalogAtTopCanExitApp() {
        assertEquals(AppBackAction.ExitApp, rootBack(canExit = true))
    }

    @Test
    fun rootAtTopWithNoDestinationIsIgnored() {
        assertEquals(AppBackAction.Ignore, rootBack(canExit = false))
    }
}
