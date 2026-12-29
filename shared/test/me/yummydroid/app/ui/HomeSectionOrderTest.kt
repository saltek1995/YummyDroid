package me.yummydroid.app.ui

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import me.yummydroid.app.BrowseSection
import me.yummydroid.app.data.AppSettings
import me.yummydroid.app.effectiveHomeSection

class HomeSectionOrderTest {
    private val defaults = listOf(BrowseSection.Catalog, BrowseSection.History, BrowseSection.Schedule, BrowseSection.Downloads)

    @Test fun guestAndProfilesHaveIndependentOrdersAndResetOnlyClearsTheCurrentViewer() {
        val settings = AppSettings()
            .withHomeSectionOrder(null, defaults.reversed())
            .withHomeSectionOrder(5, defaults.drop(1) + defaults.first())
        assertEquals(defaults.reversed(), homeSectionOrder(settings.savedHomeSectionOrder(null)))
        assertEquals(defaults.drop(1) + defaults.first(), homeSectionOrder(settings.savedHomeSectionOrder(5)))
        assertEquals(defaults, homeSectionOrder(settings.savedHomeSectionOrder(6)))
        val reset = settings.withHomeSectionOrder(5, defaults)
        assertNull(reset.savedHomeSectionOrder(5))
        assertEquals(settings.savedHomeSectionOrder(null), reset.savedHomeSectionOrder(null))
    }

    @Test fun invalidOrderCannotHideCatalogOrDownloadsAndOfflineStillShowsOnlyDownloads() {
        val names = defaults.map { it.name }
        for (invalid in listOf(emptyList(), names.drop(1), names.drop(1) + "History", names.dropLast(1) + "OldPage")) {
            assertEquals(defaults, homeSectionOrder(invalid))
        }
        assertEquals(listOf(BrowseSection.Downloads), homeSectionOrder(names.reversed(), offline = true))
        val reordered = homeSectionOrder(names.reversed())
        assertEquals(defaults.reversed(), reordered)
        assertEquals(BrowseSection.Schedule, resolveHorizontalBrowseSection(reordered, 0, VisualGridDirection.Right))
        assertEquals(BrowseSection.History, resolveHorizontalBrowseSection(reordered, 3, VisualGridDirection.Left))
        assertEquals(BrowseSection.Catalog, resolveHomeBrowseBackState(BrowseSection.Catalog, reordered, 3f, true).visualSection)
    }

    @Test fun changingConnectivityLeavesAvailableTabsSelectedAndCorrectsUnavailableTabs() {
        for (tab in defaults) {
            assertEquals(tab, tab.effectiveHomeSection(offline = false))
            assertEquals(BrowseSection.Downloads, tab.effectiveHomeSection(offline = true))
        }
    }
}
