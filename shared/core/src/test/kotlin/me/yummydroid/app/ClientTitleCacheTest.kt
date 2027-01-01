package me.yummydroid.app

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import me.yummydroid.app.data.Anime
import me.yummydroid.app.data.BrowseFilters
import me.yummydroid.app.data.ContentLanguage
import me.yummydroid.app.data.OfflineTitle
import me.yummydroid.app.ui.APP_LAYER_STACK_LIMIT

class ClientTitleCacheTest {
    private val first = ContentContext(42, 1, ContentLanguage.Russian)
    private val target = AnimeOpenTarget(7)
    private var context = first
    private val cache = ClientTitleCache<String> { context }

    @Test fun localAccessFollowsOnlyTheOpenedTitleAndNeverChangesBrowseMode() {
        for (viewer in listOf(first, ContentContext())) {
            assertEquals(TitleAccess(false, null), viewer.titleAccess(7, offlineContent = false))
            assertEquals(TitleAccess(true, 7L), viewer.titleAccess(7, offlineContent = true))
            assertEquals(TitleAccess(true, 7L), viewer.titleAccess(7, offlineContent = false, savedTitleId = 7))
            assertEquals(TitleAccess(false, null), viewer.titleAccess(8, offlineContent = false, savedTitleId = 7))
            assertFalse(viewer.offline)
            val forced = viewer.copy(offline = true)
            assertEquals(TitleAccess(true, null), forced.titleAccess(7, offlineContent = true))
            assertEquals(TitleAccess(true, null), forced.titleAccess(7, offlineContent = false))
            assertEquals(TitleAccess(true, 7L), forced.titleAccess(7, offlineContent = true, savedTitleId = 7))
        }
    }

    @Test fun changingViewerLanguageModeOrSessionRejectsOldResponses() {
        for (next in listOf(first.copy(profileId = null), first.copy(profileId = 43),
            first.copy(sessionRevision = 2), first.copy(language = ContentLanguage.English), first.copy(offline = true))) {
            context = first
            cache.save(7, first, "first")
            context = next
            assertNull(cache.open(target))
            cache.save(7, next, "next")
            cache.save(7, first, "late")
            assertEquals("next", cache.open(target))
        }
    }

    @Test fun savedFilesAndAliasesBypassOnlineDataAndExplicitReloadInvalidatesIt() {
        val anime = Anime(7, "Title", "", "", "", null, null, views = 0, status = "", type = "",
            genres = emptyList(), blockedIn = emptyList())
        cache.save(7, first, "ready")
        assertNull(cache.open(target.copy(savedTitle = OfflineTitle(anime, emptyList()))))
        assertNull(cache.open(target.copy(animeAlias = "other")))
        assertEquals("ready", cache.open(target))
        assertNull(cache.open(target, reload = true))
        assertNull(cache.open(target))
    }

    @Test fun savedCardsRequireTheCurrentInventoryAndVisibleCatalogOrDownloadsPage() {
        val anime = Anime(7, "Title", "", "", "", null, null, views = 0, status = "", type = "",
            genres = emptyList(), blockedIn = emptyList())
        val saved = OfflineTitle(anime, emptyList())
        val otherViewer = OfflineTitle(anime, emptyList())
        val page = AnimePageState(LoadState.Ready(listOf(anime)), PagingUiState(savedTitles = true))
        val catalog = ClientCatalogView(first, BrowseCriteria(), page)
        val home = NavigationEntry(AppRoute.Home, BrowseSection.Catalog, BrowseFilters(), "", null)
        assertTrue(home.canOpenSavedTitle(saved, saved, catalog))
        for (section in listOf(BrowseSection.History, BrowseSection.Schedule)) {
            assertFalse(home.copy(homeSection = section).canOpenSavedTitle(saved, saved, catalog))
        }
        assertFalse(home.canOpenSavedTitle(saved, otherViewer, catalog))
        assertFalse(home.canOpenSavedTitle(saved, null, catalog))
        assertFalse(home.canOpenSavedTitle(saved, saved, catalog.copy(visible = false)))
        assertFalse(home.canOpenSavedTitle(saved, saved, catalog.copy(catalog = page.copy(paging = PagingUiState()))))
        val search = catalog.copy(criteria = BrowseCriteria("query"), search = page.copy(items = LoadState.Ready(emptyList())))
        assertFalse(home.canOpenSavedTitle(saved, saved, search))
        assertTrue(home.canOpenSavedTitle(saved, saved, search.copy(search = page)))
        val downloads = home.copy(homeSection = BrowseSection.Downloads)
        assertTrue(downloads.canOpenSavedTitle(saved, saved))
        assertFalse(downloads.canOpenSavedTitle(saved, otherViewer))
        assertFalse(downloads.copy(route = AppRoute.Details(7)).canOpenSavedTitle(saved, saved))
    }

    @Test fun evictionRetainsRecentlyRevisitedTitles() {
        for (id in 1L..APP_LAYER_STACK_LIMIT.toLong()) cache.save(id, first, id.toString())
        assertEquals("1", cache[1])
        cache.save(APP_LAYER_STACK_LIMIT + 1L, first, "new")
        assertEquals("1", cache[1])
        assertNull(cache[2])
    }
}
