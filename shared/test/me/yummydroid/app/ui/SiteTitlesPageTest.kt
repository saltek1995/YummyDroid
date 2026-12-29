package me.yummydroid.app.ui

import kotlin.test.Test
import kotlinx.coroutines.runBlocking
import me.yummydroid.app.CatalogLoad
import kotlin.test.assertEquals
import kotlin.test.assertNull
import me.yummydroid.app.data.Anime

class SiteTitlesPageTest {
    private fun title(id: Long) = Anime(
        id = id, title = "Anime $id", description = "", posterUrl = "", animeUrl = "", year = null,
        rating = null, views = 0, status = "", type = "", genres = emptyList(), blockedIn = emptyList(),
    )

    @Test
    fun failedContinuationRetainsItsCursorAcrossTitleVisitsAndRetriesOnlyOnRequest() = runBlocking {
        val nav = CatalogNavigation()
        nav.open(CatalogTarget.Ongoing)
        val entry = nav.stack.single()
        val shelf = nav.selection(entry)
        val offsets = mutableListOf<Int>()
        suspend fun load(query: SiteMenuQuery): List<Anime> {
            offsets += query.offset
            if (offsets.size == 2) error("network")
            return List(if (query.offset == 0) 24 else 1) { title((it + 1 + query.offset).toLong()) }
        }
        checkNotNull(shelf.load(this, CatalogLoad.Enter, ::load)).join()
        val more = checkNotNull(shelf.load(this, CatalogLoad.More, ::load))
        assertNull(shelf.load(this, CatalogLoad.More, ::load))
        more.join()
        assertEquals("network", shelf.error)
        assertEquals(24, shelf.page?.titles?.size)
        assertNull(nav.selection(entry).load(this, CatalogLoad.Enter, ::load))
        assertNull(shelf.load(this, CatalogLoad.More, ::load))
        checkNotNull(shelf.load(this, CatalogLoad.Refresh, ::load)).join()
        assertEquals((1L..25L).toList(), shelf.page?.titles?.map { it.id })
        assertNull(shelf.page?.nextOffset)
        assertNull(shelf.error)
        assertEquals(listOf(0, 24, 24), offsets)
        nav.close(entry) {}
        nav.open(CatalogTarget.Ongoing)
        assertNull(nav.selection(nav.stack.single()).page)
    }

    @Test
    fun topUsesOnlyTheRemainingSlotsInTheLastRequest() {
        var page = SiteTitlesPage()
        val action = SiteMenuAction.Top
        val requests = mutableListOf<Int>()
        for (start in listOf(0, 24, 48, 72, 96)) {
            if (start > 0) assertEquals(start, page.nextOffset)
            requests += action.pageLimit(start)
            page = page.withBatch(action, start, List(24) { title((start + it + 1).toLong()) })
        }
        assertEquals(listOf(24, 24, 24, 24, 4), requests)
        assertEquals((1L..100L).toList(), page.titles.map { it.id })
        assertNull(page.nextOffset)
    }

    @Test
    fun paginationUsesSourceOffsetsAndStopsOnShortOrRepeatedPages() {
        val action = SiteMenuAction.Ongoing
        val initial = (1L..24L).map(::title)
        val first = SiteTitlesPage().withBatch(action, 0, initial)
        val second = first.withBatch(action, 24, (24L..47L).map(::title))
        assertEquals((1L..47L).toList(), second.titles.map { it.id })
        assertEquals(48, second.nextOffset)
        val last = second.withBatch(action, 48, listOf(title(48)))
        assertNull(last.nextOffset)
        assertEquals(48, last.titles.size)
        assertNull(first.withBatch(action, 24, initial).nextOffset)
        assertEquals(initial, last.withBatch(action, 0, initial).titles)
    }

    @Test
    fun invalidRowsStillAdvanceTheSourceOffsetAndRandomNeverOpensASecondTitle() {
        val action = SiteMenuAction.Announcements
        val first = SiteTitlesPage().withBatch(action, 0, (0L..23L).map(::title))
        assertEquals((1L..23L).map(::title), first.titles)
        assertEquals(24, first.nextOffset)
        val random = SiteTitlesPage().withBatch(SiteMenuAction.Random, 0, listOf(title(51), title(52)))
        assertEquals(listOf(title(51)), random.titles)
        assertNull(random.nextOffset)
        assertEquals(emptyList(), SiteTitlesPage().withBatch(SiteMenuAction.Random, 0, listOf(title(0))).titles)
    }
}
